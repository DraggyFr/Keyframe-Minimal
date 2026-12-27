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
	val paused: Boolean,
	val complete: Boolean,
)

object EditorExport {
	private val LOGGER = LoggerFactory.getLogger(KeyframeMod.MOD_ID)

	private var job: Job? = null
	private var finishing = false
	private var userPaused = false
	private var finalStatus: EditorExportStatus? = null
	private var panelVisible by mutableStateOf(false)

	internal fun overlayVisible(): Boolean = panelVisible

	fun dismiss() {
		// Dismissal is only exposed after the job has completed.
		job = null
		finishing = false
		userPaused = false
		finalStatus = null
		panelVisible = false
		Editor.exportPage = false
	}

	internal fun status(): EditorExportStatus? {
		if (!panelVisible) return null
		if (userPaused && Export.active && !Export.isPaused()) Export.pause()
		val active = job ?: return finalStatus
		val totalFrames = active.totalFrames.coerceAtLeast(1)
		if (finishing) return EditorExportStatus(1f, totalFrames, totalFrames, 0.0, null, "Finalizing MP4...", userPaused, false)
		var rendered = 0
		active.clips.forEachIndexed { index, clip ->
			if (partFile(active, index) != null) rendered += exportFrames(clip.length, active.settings.fps, clip.speed)
		}
		active.audioTasks.forEachIndexed { taskIndex, clipIndex ->
			val clip = active.audioClips[clipIndex]
			if (audioPartFile(active, taskIndex) != null) rendered += exportFrames(clip.sourceEnd - clip.sourceStart, active.settings.fps, clip.speed)
		}
		val currentTask = (active.next - 1).takeIf { it in 0 until active.totalTasks }
		val currentComplete = currentTask?.let { task ->
			if (task < active.clips.size) partFile(active, task) != null
			else audioPartFile(active, task - active.clips.size) != null
		} ?: true
		val current = if (currentTask != null && !currentComplete && Export.busy) Export.progressSnapshot() else null
		if (current != null) rendered += current.framesRendered
		rendered = rendered.coerceIn(0, totalFrames)
		val fps = current?.fps ?: 0.0
		val eta = if (fps > 0.0) ceil((totalFrames - rendered).coerceAtLeast(0) / fps).toInt() else null
		val message = when {
			current != null -> current.message
			active.next == 0 -> "Preparing..."
			active.next < active.clips.size -> "Preparing clip ${active.next + 1} of ${active.clips.size}..."
			active.next < active.totalTasks -> "Preparing audio clip ${active.next - active.clips.size + 1} of ${active.audioClips.size}..."
			else -> "Finalizing MP4..."
		}
		return EditorExportStatus(rendered.toFloat() / totalFrames, rendered, totalFrames, fps, eta, if (userPaused) "Paused" else message, userPaused || (current?.paused ?: false), false)
	}

	fun togglePause() {
		userPaused = !userPaused
		if (userPaused) Export.pause() else Export.resume()
	}

	fun cancel() {
		val active = job ?: return
		synchronized(active) { active.cancelled = true }
		val finalOutput = active.finalOutput
		val untrackedOutput = Export.lastOutput?.takeIf {
			active.next > 0 && active.partFiles.getOrNull(active.next - 1) == null
		}
		val process = active.process
		job = null
		finishing = false
		userPaused = false
		finalStatus = null
		panelVisible = false
		Editor.exportPage = false
		if (Export.busy) Export.cancel()
		Editor.returnFromExport()
		thread(name = "Keyframe Cancel Export", isDaemon = true) {
			process?.let { running ->
				runCatching { running.destroyForcibly() }
				runCatching { running.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
			}
			untrackedOutput?.let { path -> runCatching { Files.deleteIfExists(path) } }
			finalOutput?.let { path -> runCatching { Files.deleteIfExists(path) } }
			if (!failedWithLog(active)) runCatching { clean(active) }
		}
	}

	fun start(full: Project, base: ExportSettings): String? {
		val project = cropped(full)
		if (project.clips.isEmpty()) return "The export range is too short to render"
		val seconds = totalTicks(project).toDouble() / TICKS_PER_SECOND
		val audioTracks = project.audio.flatMap { Editor.audioInfo(it)?.tracks.orEmpty() }.distinct()
		val sizeCeiling = KeyframeConfig.maxFileSizeMb.takeIf { it > 0 } ?: KeyframeConfig.sizeTarget.megabytes
		val settings = base.copy(tracks = audioTracks, maxFileSizeMb = sizeCeiling)
		val needed = roughExportBytes(settings, seconds)
		val free = freeBytes(settings.outputDir)
		if (free < needed) return "Not enough disk space: this video needs about ${needed shr 20} MB and only ${free shr 20} MB is free. Free some up or pick another output folder"
		val stem = Editor.projectName
		panelVisible = true
		finalStatus = null
		finishing = false
		userPaused = false
		job = Job(project, settings, stem, settings.outputDir.resolve(".$stem-parts"))
		return null
	}

	private fun freeBytes(dir: Path): Long {
		var existing: Path? = dir.toAbsolutePath()
		while (existing != null && !Files.exists(existing)) existing = existing.parent
		return existing?.let { runCatching { Files.getFileStore(it).usableSpace }.getOrNull() } ?: Long.MAX_VALUE
	}

	fun tick() {
		val job = job ?: return
		val mc = Minecraft.getInstance()
		if (userPaused || finishing || Keyframe.active || Export.busy || mc.level != null) return

		if (job.next > 0) {
			val previous = job.next - 1
			val ready = if (previous < job.clips.size) partFile(job, previous) != null
			else audioPartFile(job, previous - job.clips.size) != null
			if (!ready) return abort(job)
		}
		if (job.next == job.totalTasks) return finish(job)
		startPart(job)
	}

	private fun startPart(job: Job) {
		val index = job.next++
		if (index < job.clips.size) {
			val clip = job.clips[index]
			val file = Recorder.replayFile(clip.file)
			try {
				Keyframe.start(file, partSettings(job, index), Clip(clip.start, clip.end), entries = Editor.info(clip)?.entries.orEmpty())
			} catch (e: Exception) {
				LOGGER.error("Could not render video part {}", clip.file, e)
				Notifications.error("Keyframe", hideHome("Could not render video part ${index + 1}: ${e.message}"))
				abort(job)
			}
			return
		}

		val audioTaskIndex = index - job.clips.size
		val audioIndex = job.audioTasks[audioTaskIndex]
		val audio = job.audioClips[audioIndex]
		val info = Editor.audioInfo(audio)
		if (info == null) {
			LOGGER.warn("Could not find source metadata for audio clip {}", audio.file)
			return abort(job)
		}
		val directory = job.audioDirectory(audioTaskIndex)
		try {
			Files.createDirectories(directory)
			val settings = job.settings.copy(
				width = 128,
				height = 72,
				outputDir = directory,
				speed = audio.speed,
				fadeIn = 0f,
				fadeOut = 0f,
				titles = emptyList(),
				blurs = emptyList(),
				tracks = info.tracks.distinct(),
				trackVolumes = emptyMap(),
				blurSamples = 1,
				shutter = 1f,
				audio = true,
				hud = false,
				hand = false,
				preview = false,
				camera = emptyList(),
				part = "Rendering audio clip ${audioIndex + 1} of ${job.audioClips.size}",
				quietLeadIn = true,
				maxFileSizeMb = 0,
			)
			Keyframe.start(
				Recorder.replayFile(audio.file),
				settings,
				Clip(audio.sourceStart, audio.sourceEnd),
				entries = info.entries,
				worlds = info.worlds,
			)
		} catch (e: Exception) {
			LOGGER.error("Could not render audio source {}", audio.file, e)
			Notifications.error("Keyframe", hideHome("Could not render audio clip ${audioIndex + 1}: ${e.message}"))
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
			audio = job.settings.audio,
			tracks = Editor.info(clip)?.tracks.orEmpty(),
			speed = clip.speed,
			fadeIn = clip.fadeIn.toFloat() / TICKS_PER_SECOND,
			fadeOut = clip.fadeOut.toFloat() / TICKS_PER_SECOND,
			titles = titles,
			blurs = blurs,
			trackVolumes = clip.volumes,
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
		userPaused = false
		finalStatus = EditorExportStatus(0f, 0, job.totalFrames.coerceAtLeast(1), 0.0, null, "Export Failed", false, true)
		panelVisible = true
		if (!failedWithLog(job)) clean(job)
		Editor.returnFromExport()
	}

	private fun finish(job: Job) {
		if (finishing) return
		finishing = true
		val settings = job.settings
		val mc = Minecraft.getInstance()
		val parts = job.clips.indices.map { partFile(job, it) ?: return abort(job) }
		val audioParts = job.audioTasks.indices.map { audioPartFile(job, it) ?: return abort(job) }
		val output = outputFile(settings.outputDir, job.stem, settings.container.extension)
		job.finalOutput = output
		thread(name = "Keyframe Export", isDaemon = true) {
			val failure = try {
				join(Ffmpeg.resolve(settings.ffmpegPath, ffmpegInstallRoot), job, parts, audioParts, output)
			} catch (e: Exception) {
				e.message ?: e.toString()
			}
			if (failure == null) clean(job, preserve = output)
			else LOGGER.warn(hideHome("Could not finalize the project export in ${job.parts}: $failure"))
			mc.execute {
				if (this.job !== job) return@execute
				this.job = null
				finishing = false
				userPaused = false
				if (failure == null) {
					val total = job.totalFrames.coerceAtLeast(1)
					finalStatus = EditorExportStatus(1f, total, total, 0.0, 0, "Export Complete", false, true)
					mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.0f, 1.0f))
				} else {
					finalStatus = EditorExportStatus(0f, 0, job.totalFrames.coerceAtLeast(1), 0.0, null, "Export Failed", false, true)
					panelVisible = true
					if (!failedWithLog(job)) clean(job, preserveLog = true)
					Notifications.error("Keyframe", hideHome("Could not finalize the export: ${failure.lines().last().take(200)}. Temporary files are in ${job.parts}"))
				}
				Editor.returnFromExport()
			}
		}
	}

	private fun join(ffmpeg: Path, job: Job, parts: List<Path>, audioParts: List<Path>, output: Path): String? {
		val log = job.parts.resolveSibling("${job.parts.fileName}.join.log")
		val videoList = job.parts.resolveSibling("${job.parts.fileName}.video.txt")
		val videoIntermediate = job.parts.resolveSibling("${job.parts.fileName}.video.tmp")
		val crossfades = job.clips.indices.map { overlap(job.clips, it).toDouble() / TICKS_PER_SECOND }
		val needsVideoJoin = parts.size > 1
		val needsTransition = needsVideoJoin && (crossfades.any { it > 0.0 } || job.settings.maxFileSizeMb > 0)
		var videoInput = parts.singleOrNull()
		if (needsVideoJoin) {
			val videoSettings = job.settings.copy(audio = false, tracks = emptyList())
			val command = if (needsTransition) {
				val optimized = videoSettings.withBestEncoder(ffmpeg)
				val durations = job.clips.map { exportFrames(it.length, optimized.fps, it.speed).toDouble() / optimized.fps }
				val duration = (durations.sum() - crossfades.sum()).coerceAtLeast(0.001)
				Ffmpeg.transitionCommand(
					ffmpeg,
					parts,
					Ffmpeg.videoTransitionGraph(durations, crossfades, optimized),
					optimized,
					videoIntermediate,
					duration,
				)
			} else {
				Files.writeString(videoList, Ffmpeg.concatList(parts))
				Ffmpeg.videoOnlyConcatCommand(ffmpeg, videoList, videoIntermediate)
			}
			val videoFailure = runFfmpeg(job, command, log)
			if (videoFailure != null) {
				Files.deleteIfExists(videoIntermediate)
				return videoFailure
			}
			videoInput = videoIntermediate
		}
		val sourceVideo = videoInput ?: return "No rendered video parts were produced"
		if (job.audioClips.isEmpty()) {
			val published = synchronized(job) {
				if (job.cancelled) false else {
					Files.move(sourceVideo, output, StandardCopyOption.ATOMIC_MOVE)
					true
				}
			}
			if (!published) {
				if (sourceVideo == videoIntermediate) Files.deleteIfExists(videoIntermediate)
				return "cancelled"
			}
			return null
		}

		val audioSources = job.audioClips.mapIndexed { index, clip ->
			val videoIndex = job.videoSourceIndex(index)
			if (videoIndex != null) {
				val sourceClip = job.clips[videoIndex]
				val sourceInfo = Editor.info(sourceClip)
				Triple(parts[videoIndex], ((clip.sourceStart - sourceClip.start) / (TICKS_PER_SECOND * sourceClip.speed)).toDouble(), sourceInfo?.tracks.orEmpty())
			} else {
				val taskIndex = job.audioTasks.indexOf(index)
				val sourceInfo = Editor.audioInfo(clip)
				Triple(audioPartFile(job, taskIndex) ?: return "Missing rendered audio source for clip ${index + 1}", 0.0, sourceInfo?.tracks.orEmpty())
			}
		}
		val segments = job.audioClips.mapIndexed { index, clip ->
			val sourceTracks = audioSources[index].third
			val sourceStreams = listOf(0, 1) + job.settings.tracks.map { track ->
				sourceTracks.indexOf(track).let { if (it < 0) -1 else it + 2 }
			}
			Ffmpeg.AudioTimelineSegment(
				inputIndex = index + 1,
				sourceOffsetSeconds = audioSources[index].second,
				durationSeconds = exportFrames(clip.sourceEnd - clip.sourceStart, job.settings.fps, clip.speed).toDouble() / job.settings.fps,
				timelineStartSeconds = clip.start.toDouble() / TICKS_PER_SECOND,
				sourceStreams = sourceStreams,
			)
		}
		val audioSettings = job.settings.copy(audio = true)
		val durationSeconds = totalTicks(job.project).toDouble() / TICKS_PER_SECOND
		val muxCommand = Ffmpeg.audioTimelineMuxCommand(
			ffmpeg,
			sourceVideo,
			audioSources.map { it.first },
			segments,
			audioSettings,
			output,
			durationSeconds,
		)
		val muxFailure = runFfmpeg(job, muxCommand, log)
		if (sourceVideo == videoIntermediate) Files.deleteIfExists(videoIntermediate)
		if (muxFailure != null) {
			Files.deleteIfExists(output)
			return muxFailure
		}
		val published = synchronized(job) { !job.cancelled }
		if (!published) {
			Files.deleteIfExists(output)
			return "cancelled"
		}
		return null
	}

	private fun runFfmpeg(job: Job, command: List<String>, log: Path): String? {
		val process = ProcessBuilder(command)
			.redirectErrorStream(true)
			.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
			.start()
		job.process = process
		return try {
			process.outputStream.close()
			val exit = process.waitFor()
			if (job.cancelled) "cancelled"
			else if (exit != 0) Files.readString(log).trim().ifEmpty { "ffmpeg exited with code $exit" }
			else null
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

	private fun audioPartFile(job: Job, index: Int): Path? {
		job.audioFiles[index]?.takeIf(Files::exists)?.let { return it }
		val directory = job.audioDirectory(index)
		val output = Export.lastOutput?.takeIf { it.parent == directory && Files.exists(it) } ?: return null
		job.audioFiles[index] = output
		return output
	}

	private fun failedWithLog(job: Job): Boolean =
		Files.exists(job.parts.resolveSibling("${job.parts.fileName}.join.log"))

	private fun clean(job: Job, preserve: Path? = null, preserveLog: Boolean = false) {
		job.partFiles.filterNotNull().distinct().filter { it != preserve }.forEach { path ->
			runCatching { Files.deleteIfExists(path) }
		}
		job.audioFiles.filterNotNull().distinct().forEach { path -> runCatching { Files.deleteIfExists(path) } }
		runCatching { job.parts.toFile().deleteRecursively() }
		listOf(
			job.parts.resolveSibling("${job.parts.fileName}.txt"),
			job.parts.resolveSibling("${job.parts.fileName}.video.txt"),
			job.parts.resolveSibling("${job.parts.fileName}.joined.tmp"),
			job.parts.resolveSibling("${job.parts.fileName}.video.tmp"),
		).forEach { runCatching { Files.deleteIfExists(it) } }
		if (!preserveLog) runCatching { Files.deleteIfExists(job.parts.resolveSibling("${job.parts.fileName}.join.log")) }
	}

	private class Job(val project: Project, val settings: ExportSettings, val stem: String, val parts: Path) {
		val clips: List<TimelineClip> get() = project.clips
		val audioClips: List<TimelineAudioClip> get() = if (settings.audio) project.audio else emptyList()
		fun videoSourceIndex(audioIndex: Int): Int? {
			val audio = audioClips.getOrNull(audioIndex) ?: return null
			return clips.indexOfFirst { video ->
				video.file == audio.file &&
					video.start <= audio.sourceStart &&
					video.end >= audio.sourceEnd &&
					video.speed == audio.speed
				}.takeIf { it >= 0 }
		}
		val audioTasks: List<Int> get() = audioClips.indices.filter { videoSourceIndex(it) == null }
		val partFiles: MutableList<Path?> = MutableList(clips.size) { null }
		val audioFiles: MutableList<Path?> = MutableList(audioTasks.size) { null }
		val totalTasks: Int get() = clips.size + audioTasks.size
		val totalFrames: Int get() =
			clips.sumOf { exportFrames(it.length, settings.fps, it.speed) } +
				audioTasks.sumOf { index -> audioClips[index].let { exportFrames(it.sourceEnd - it.sourceStart, settings.fps, it.speed) } }
		fun audioDirectory(index: Int): Path = parts.resolve("audio-$index")
		@Volatile var process: Process? = null
		var next = 0
		@Volatile var cancelled = false
		@Volatile var finalOutput: Path? = null
	}
}
