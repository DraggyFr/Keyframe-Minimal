package org.polyfrost.keyframe.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvents
import org.polyfrost.keyframe.KeyframeMod
import org.polyfrost.keyframe.KeyframeConfig
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.execute
import org.polyfrost.keyframe.compat.open
import org.polyfrost.keyframe.compat.tick
*///?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
*///?}
import org.polyfrost.keyframe.export.Export
import org.polyfrost.keyframe.export.ExportSettings
import org.polyfrost.keyframe.export.Ffmpeg
import org.polyfrost.keyframe.export.ColorFormat
import org.polyfrost.keyframe.export.VideoEncoder
import org.polyfrost.keyframe.export.TitleSpan
import org.polyfrost.keyframe.export.BlurSpan
import org.polyfrost.keyframe.export.ffmpegInstallRoot
import org.polyfrost.keyframe.export.hideHome
import org.polyfrost.keyframe.export.exportFrames
import org.polyfrost.keyframe.export.roughExportBytes
import org.polyfrost.keyframe.export.withBestEncoder
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.recording.Clip
import org.polyfrost.keyframe.recording.Recorder
import org.polyfrost.oneconfig.api.notifications.v1.Notifications
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.io.path.extension

internal data class EditorExportStatus(
	val progress: Float,
	val framesRendered: Int,
	val totalFrames: Int,
	val fps: Double,
	val etaSeconds: Int?,
	val message: String,
	val complete: Boolean,
)

object EditorExport {
	private val LOGGER = LoggerFactory.getLogger(KeyframeMod.MOD_ID)

	private var job: Job? = null
	private var finishing = false
	private var finalStatus: EditorExportStatus? = null
	private var panelVisible by mutableStateOf(false)

	@JvmStatic
	fun overlayVisible(): Boolean = panelVisible

	fun dismiss() {
		// Dismissal is only exposed after the job has completed.
		job = null
		finishing = false
		finalStatus = null
		panelVisible = false
		Editor.exportPage = false
	}

	private fun expectedFrames(job: Job): Int =
		job.clips.sumOf { exportFrames(it.length, job.settings.fps, it.speed).toLong() }
			.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

	internal fun status(): EditorExportStatus? {
		if (!panelVisible) return null
		val active = job ?: return finalStatus
		val totalFrames = expectedFrames(active)
		if (finishing) return EditorExportStatus(1f, totalFrames, totalFrames, 0.0, null, "Finalizing MP4...", false)
		var rendered = 0
		active.clips.forEachIndexed { index, clip ->
			if (partFile(active, index) != null) rendered += exportFrames(clip.length, active.settings.fps, clip.speed)
		}
		val currentIndex = (active.next - 1).takeIf { it in active.clips.indices && partFile(active, it) == null }
		val current = if (currentIndex != null && Export.busy) Export.progressSnapshot() else null
		if (currentIndex != null) rendered += current?.framesRendered ?: 0
		rendered = rendered.coerceIn(0, totalFrames)
		val fps = current?.fps ?: 0.0
		val eta = if (fps > 0.0) ceil((totalFrames - rendered).coerceAtLeast(0) / fps).toInt() else null
		val message = when {
			currentIndex != null && current != null -> current.message
			active.next == 0 -> "Preparing..."
			active.next < active.clips.size -> "Preparing clip ${active.next + 1} of ${active.clips.size}..."
			else -> "Finalizing MP4..."
		}
		return EditorExportStatus((rendered.toFloat() / totalFrames).coerceIn(0f, 1f), rendered, totalFrames, fps, eta, message, false)
	}

	fun cancel() {
		val active = job ?: return
		val (finalOutput, untrackedOutput, process) = synchronized(active) {
			active.cancelled = true
			Triple(
				active.finalOutput,
				Export.lastOutput?.takeIf { active.next > 0 && active.partFiles.getOrNull(active.next - 1) == null },
				active.process,
			)
		}
		job = null
		finishing = false
		finalStatus = null
		panelVisible = false
		Editor.exportPage = false
		// Always invalidate an in-flight renderer/preparation task, including
		// transitions where the busy flag has already been cleared.
		Export.cancel()
		Editor.returnFromExport()
		Export.endEditorExportFullscreen()
		thread(name = "Keyframe Cancel Export", isDaemon = true) {
			process?.let { running -> Export.terminateProcess(running) }
			untrackedOutput?.let { path -> runCatching { Files.deleteIfExists(path) } }
			finalOutput?.let { path -> runCatching { Files.deleteIfExists(path) } }
			// A user cancellation must remove partial parts even if a join log exists.
			runCatching { clean(active) }
		}
	}

	fun start(full: Project, base: ExportSettings): String? {
		Export.beginEditorExportFullscreen()
		val project = cropped(full)
		if (project.clips.isEmpty()) {
			Export.endEditorExportFullscreen()
			return "The export range is too short to render"
		}
		val seconds = totalTicks(project.clips).toDouble() / TICKS_PER_SECOND
		val tracks = project.clips.flatMap { Editor.info(it)?.tracks.orEmpty() }.distinct()
		// A zero ceiling is an explicit request for quality-based rate control.
		// Keep the live quality selected by the export UI and do not revive a size preset.
		val sizeCeiling = KeyframeConfig.maxFileSizeMb.coerceAtLeast(0)
		val sizeSettings = base.copy(tracks = tracks, quality = base.quality, maxFileSizeMb = sizeCeiling)
		val canStreamCopy = project.clips.size > 1 && project.clips.indices.none { overlap(project.clips, it) > 0 }
		val bitrate = if (canStreamCopy) Ffmpeg.sizeLimitedVideoBitrate(sizeSettings, seconds) else null
		val settings = sizeSettings.copy(
			videoBitrate = bitrate ?: sizeSettings.videoBitrate.takeIf { sizeCeiling > 0 } ?: 0L,
		)
		val needed = roughExportBytes(settings, seconds)
		val free = freeBytes(settings.outputDir)
		if (free < needed) {
			Export.endEditorExportFullscreen()
			return "Not enough disk space: this video needs about ${needed shr 20} MB and only ${free shr 20} MB is free. Free some up or pick another output folder"
		}
		val stem = Editor.projectName
		panelVisible = true
		finalStatus = null
		finishing = false
		job = Job(project, settings, stem, settings.outputDir.resolve(".$stem-parts"))
		return null
	}

	private fun freeBytes(dir: Path): Long {
		var existing: Path? = dir.toAbsolutePath()
		while (existing != null && !Files.exists(existing)) existing = existing.parent
		return existing?.let { runCatching { Files.getFileStore(it).usableSpace }.getOrNull() } ?: Long.MAX_VALUE
	}

	@JvmStatic
	fun onFinalFrameRendered() {
		val active = job ?: return
		// Earlier clips still need the editor's fullscreen capture session.
		// Only the final clip reaching its last readback releases the lock.
		if (active.next == active.clips.size) Export.endEditorExportFullscreen()
	}

	fun tick() {
		val job = job ?: return
		val mc = Minecraft.getInstance()
		if (finishing || Keyframe.active || Export.busy || mc.level != null) return

		if (job.next > 0 && partFile(job, job.next - 1) == null) return abort(job)
		if (job.next == job.clips.size) return finish(job)
		startPart(job)
	}

	private fun startPart(job: Job) {
		val index = job.next++
		val clip = job.clips[index]
		val file = Recorder.replayFile(clip.file)
		try {
			Keyframe.start(file, partSettings(job, index), Clip(clip.start, clip.end), entries = Editor.info(clip)?.entries.orEmpty())
		} catch (e: Exception) {
			LOGGER.error("Could not render {}", clip.file, e)
			Notifications.error("Keyframe", hideHome("Could not render part ${index + 1}: ${e.message}"))
			abort(job)
		}
	}

	private fun partSettings(job: Job, index: Int): ExportSettings {
		val clip = job.clips[index]
		val start = startTime(job.clips, index)
		val titles = job.project.titles.filter { it.end > start && it.start < start + clip.duration }.map {
			TitleSpan(it.text, (it.start - start).toFloat() / TICKS_PER_SECOND, (it.end - start).toFloat() / TICKS_PER_SECOND, it.x, it.y, it.height, it.background, it.color)
		}
		val blurs = job.project.blurs.filter { it.end > start && it.start < start + clip.duration }.map {
			BlurSpan(
				(maxOf(it.start, start) - start).toFloat() / (TICKS_PER_SECOND * clip.speed),
				(minOf(it.end, start + clip.duration) - start).toFloat() / (TICKS_PER_SECOND * clip.speed),
				it.x, it.y, it.width, it.height, it.radius,
			)
		}
		return job.settings.copy(
			outputDir = job.settings.outputDir,
			speed = clip.speed,
			fadeIn = clip.fadeIn.toFloat() / TICKS_PER_SECOND,
			fadeOut = clip.fadeOut.toFloat() / TICKS_PER_SECOND,
			titles = titles,
			blurs = blurs,
			trackVolumes = clip.volumes,
			muteGameAudio = clip.gameAudioMuted,
			camera = linkedCamera(job.clips, index),
			cameraEase = clip.cameraEase,
			blurSamples = if (clip.skipBlur) 1 else job.settings.blurSamples,
			part = if (job.clips.size > 1) "Rendering clip ${index + 1} of ${job.clips.size}" else null,
			quietLeadIn = job.clips.getOrNull(index - 1).let { it == null || it.file != clip.file || it.end != clip.start },
			maxFileSizeMb = if (job.clips.size == 1) job.settings.maxFileSizeMb else 0,
		)
	}

	private fun abort(job: Job) {
		this.job = null
		finishing = false
		finalStatus = EditorExportStatus(0f, 0, expectedFrames(job), 0.0, null, "Export Failed", true)
		panelVisible = true
		if (!failedWithLog(job)) clean(job)
		Editor.returnFromExport()
		Export.endEditorExportFullscreen()
	}

	private fun finish(job: Job) {
		if (finishing) return
		finishing = true
		// Rendering has reached 100%; do not keep F11/fullscreen locked while
		// the remaining MP4 mux/finalization work runs in the background.
		Export.endEditorExportFullscreen()
		val settings = job.settings
		val mc = Minecraft.getInstance()
		val parts = job.clips.indices.map { partFile(job, it) ?: return abort(job) }
		val output = outputFile(settings.outputDir, job.stem, settings.container.extension)
		job.finalOutput = output
		if (parts.size == 1) {
			try {
				Files.move(parts.single(), output, StandardCopyOption.ATOMIC_MOVE)
				this.job = null
				finishing = false
				finalStatus = EditorExportStatus(1f, expectedFrames(job), expectedFrames(job), 0.0, 0, "Export Complete", true)
				clean(job, preserve = output)
				mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.0f, 1.0f))
				Editor.returnFromExport()
				Export.endEditorExportFullscreen()
			} catch (e: IOException) {
				this.job = null
				finishing = false
				finalStatus = EditorExportStatus(0f, 0, expectedFrames(job), 0.0, null, "Export Failed", true)
				panelVisible = true
				LOGGER.warn("Could not finalize single-clip export", e)
				Notifications.error("Keyframe", hideHome("Could not finalize export: ${e.message}"))
				clean(job, preserveLog = true)
				Editor.returnFromExport()
				Export.endEditorExportFullscreen()
			}
			return
		}
		thread(name = "Keyframe Export", isDaemon = true) {
			val failure = try {
				join(Ffmpeg.resolve(settings.ffmpegPath, ffmpegInstallRoot), job, parts, output)
			} catch (e: IOException) {
				e.message ?: e.toString()
			}
			if (failure == null) clean(job, preserve = output) else LOGGER.warn(hideHome("Could not join the parts in ${job.parts}: $failure"))
			mc.execute {
				if (this.job !== job) return@execute
				this.job = null
				finishing = false
						if (failure == null) {
					val total = expectedFrames(job)
					finalStatus = EditorExportStatus(1f, total, total, 0.0, 0, "Export Complete", true)
					mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.0f, 1.0f))
				} else {
					finalStatus = EditorExportStatus(0f, 0, expectedFrames(job), 0.0, null, "Export Failed", true)
					panelVisible = true
					if (!failedWithLog(job)) clean(job, preserveLog = true)
					Notifications.error("Keyframe", hideHome("Could not join the parts: ${failure.lines().last().take(200)}. They are in ${job.parts}"))
				}
				Editor.returnFromExport()
				Export.endEditorExportFullscreen()
			}
		}
	}

	private fun fitJoinedOutput(
		ffmpeg: Path,
		input: Path,
		fitted: Path,
		log: Path,
		settings: ExportSettings,
		job: Job,
		durationSeconds: Double,
		timeoutSeconds: Long,
	): String? {
		val maximumFileSizeMb = settings.maxFileSizeMb
		if (maximumFileSizeMb <= 0) return null
		val maximumBytes = maximumFileSizeMb.toLong() * 1_000_000L
		var outputBytes = Files.size(input)
		if (outputBytes <= maximumBytes) return null
		if (!durationSeconds.isFinite() || durationSeconds <= 0.0) {
			return "cannot fit the joined export with an invalid duration"
		}

		val audioBitrate = if (settings.audio) {
			settings.audioKbps.toLong() * 1_000L * settings.audioStreams
		} else 0L
		var targetVideoBitrate = (
			maximumBytes.toDouble() * 0.94 * 8.0 / durationSeconds - audioBitrate.toDouble()
		).toLong().coerceAtLeast(64_000L)
		val qsv = settings.encoder == VideoEncoder.QSV_H264 || settings.encoder == VideoEncoder.QSV_HEVC
		var useQsv = qsv
		var triedSoftwareFallback = false

		for (attempt in 0 until 5) {
			if (job.cancelled) return "cancelled"
			Files.deleteIfExists(fitted)
			val command = Ffmpeg.sizeFitCommand(ffmpeg, input, fitted, targetVideoBitrate, settings, useQsv)
			val process = synchronized(job) {
				if (job.cancelled) null else ProcessBuilder(command)
					.redirectErrorStream(true)
					.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
					.start()
					.also { job.process = it }
			} ?: return "cancelled"
			try {
				process.outputStream.close()
				if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
					Export.terminateProcess(process)
					return "ffmpeg timed out while fitting joined clips to the maximum file size"
				}
				if (job.cancelled) return "cancelled"
				val exit = process.exitValue()
				if (exit != 0) {
					if (useQsv && !triedSoftwareFallback) {
						LOGGER.warn("[Keyframe Export] Quick Sync join size-fit failed; retrying with libx264")
						useQsv = false
						triedSoftwareFallback = true
						targetVideoBitrate = (targetVideoBitrate * 0.85).toLong().coerceAtLeast(64_000L)
						continue
					}
					return Files.readString(log).trim().ifEmpty {
						"ffmpeg exited with code $exit while fitting the joined export"
					}
				}
				if (!Files.isRegularFile(fitted) || Files.size(fitted) <= 0L) {
					return "ffmpeg did not create a valid size-fitted joined export"
				}
				Files.move(fitted, input, StandardCopyOption.REPLACE_EXISTING)
				outputBytes = Files.size(input)
				if (outputBytes <= maximumBytes) {
					LOGGER.info("[Keyframe Export] joined size-fit completed: {} bytes (limit {} bytes)", outputBytes, maximumBytes)
					return null
				}
				targetVideoBitrate = (
					targetVideoBitrate.toDouble() * maximumBytes / outputBytes * 0.88
				).toLong().coerceAtLeast(64_000L)
				LOGGER.warn(
					"[Keyframe Export] joined size-fit pass {} produced {} bytes above {}; retrying at {} bps",
					attempt + 1, outputBytes, maximumBytes, targetVideoBitrate,
				)
			} finally {
				synchronized(job) {
					if (job.process === process) job.process = null
				}
			}
		}
		return if (outputBytes <= maximumBytes) null
		else "could not fit the joined export under the configured $maximumFileSizeMb MB maximum after five size-fit passes"
	}

	private fun join(ffmpeg: Path, job: Job, parts: List<Path>, output: Path): String? {
		val log = job.parts.resolveSibling("${job.parts.fileName}.join.log")
		val joined = job.parts.resolveSibling("${job.parts.fileName}.joined.tmp")
		val fitted = job.parts.resolveSibling("${job.parts.fileName}.joined.fit.tmp")
		val crossfades = job.clips.indices.map { overlap(job.clips, it).toDouble() / TICKS_PER_SECOND }
		val settings = if (job.settings.container in VideoEncoder.X264.codec.containers) {
			job.settings.copy(encoder = VideoEncoder.X264, colorFormat = ColorFormat.YUV444, autoEncoder = false)
		} else {
			job.settings.withBestEncoder(ffmpeg)
		}
		val durations = job.clips.map { exportFrames(it.length, settings.fps, it.speed).toDouble() / settings.fps }
		val command = Ffmpeg.transitionCommand(
			ffmpeg, parts, Ffmpeg.transitionGraph(durations, crossfades, settings), settings, joined, durations.sum(),
		)
		val process = synchronized(job) {
			if (job.cancelled) return "cancelled"
			ProcessBuilder(command)
				.redirectErrorStream(true)
				.redirectOutput(log.toFile())
				.start()
				.also { job.process = it }
		}
		return try {
			// No input is expected by the joiner. Close stdin immediately and
			// bound final muxing so a short/muted audio stream cannot leave the
			// editor stuck forever at 100 percent.
			process.outputStream.close()
			val timeoutSeconds = ((durations.sum() * 4.0).toLong() + 120L).coerceIn(120L, 1_800L)
			val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
			if (!finished) {
				Export.terminateProcess(process)
				"ffmpeg timed out while joining timeline clips after $timeoutSeconds seconds"
			} else {
				val exit = process.exitValue()
				if (exit != 0) Files.readString(log).trim().ifEmpty { "ffmpeg exited with code $exit" }
				else {
				val fitFailure = fitJoinedOutput(ffmpeg, joined, fitted, log, settings, job, durations.sum() - crossfades.sum(), timeoutSeconds)
				if (fitFailure != null) {
					Files.deleteIfExists(fitted)
					Files.deleteIfExists(joined)
					fitFailure
				} else {
					val published = synchronized(job) {
						if (job.cancelled) false else {
							Files.move(joined, output, StandardCopyOption.ATOMIC_MOVE)
							true
						}
					}
					if (published) null else {
						Files.deleteIfExists(joined)
						"cancelled"
					}
				}
				}
			}
		} finally {
			job.process = null
		}
	}

	private fun outputFile(dir: Path, stem: String, extension: String): Path =
		generateSequence(1) { it + 1 }
			.map { dir.resolve(if (it == 1) "$stem.$extension" else "$stem $it.$extension") }
			.first { !Files.exists(it) }

	private fun partFile(job: Job, index: Int): Path? {
		job.partFiles[index]?.takeIf(Files::exists)?.let { return it }
		val output = Export.lastOutput?.takeIf { it.parent == job.settings.outputDir && Files.exists(it) } ?: return null
		job.partFiles[index] = output
		return output
	}

	private fun failedWithLog(job: Job): Boolean =
		Files.exists(job.parts.resolveSibling("${job.parts.fileName}.join.log"))

	private fun clean(job: Job, preserve: Path? = null, preserveLog: Boolean = false) {
		job.partFiles.filterNotNull().distinct().filter { it != preserve }.forEach { path ->
			runCatching { Files.deleteIfExists(path) }
		}
		listOf(
			job.parts.resolveSibling("${job.parts.fileName}.txt"),
			job.parts.resolveSibling("${job.parts.fileName}.joined.tmp"),
			job.parts.resolveSibling("${job.parts.fileName}.joined.fit.tmp"),
		).forEach { runCatching { Files.deleteIfExists(it) } }
		if (!preserveLog) runCatching { Files.deleteIfExists(job.parts.resolveSibling("${job.parts.fileName}.join.log")) }
	}

	private class Job(val project: Project, val settings: ExportSettings, val stem: String, val parts: Path) {
		val clips: List<TimelineClip> get() = project.clips
		val partFiles: MutableList<Path?> = MutableList(clips.size) { null }
		@Volatile var process: Process? = null
		var next = 0
		@Volatile var cancelled = false
		@Volatile var finalOutput: Path? = null
	}
}
