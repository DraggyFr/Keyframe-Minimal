package org.polyfrost.keyframe.editor

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.Gson
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen
import org.polyfrost.keyframe.KeyframeMod
import org.polyfrost.keyframe.KeyframeConfig
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.execute
import org.polyfrost.keyframe.compat.isWindowActive
import org.polyfrost.keyframe.compat.open
import org.polyfrost.keyframe.compat.tick
*///?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.screen
import org.polyfrost.keyframe.compat.setScreen
//?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
*///?}
import org.polyfrost.keyframe.export.Export
import org.polyfrost.keyframe.export.Ffmpeg
import org.polyfrost.keyframe.export.PreviewTexture
import org.polyfrost.keyframe.export.SizeTarget
import org.polyfrost.keyframe.export.ffmpegInstallRoot
import org.polyfrost.keyframe.export.formatProblem
import org.polyfrost.keyframe.export.hideHome
import org.polyfrost.keyframe.playback.FreeCamera
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.playback.ReplayCheckpointCache
import org.polyfrost.keyframe.playback.ScreenReplay
import org.polyfrost.keyframe.playback.LocalEvents
import org.polyfrost.keyframe.playback.Voice
import org.polyfrost.keyframe.recording.Clip
import org.polyfrost.keyframe.recording.HighlightKind
import org.polyfrost.keyframe.recording.Recorder
import org.polyfrost.keyframe.recording.RecordingInfo
import org.polyfrost.keyframe.recording.ReplayFile
import org.polyfrost.keyframe.recording.ReplayReader
import org.polyfrost.keyframe.recording.ReplayPreloader
import org.polyfrost.keyframe.recording.copyRecords
import org.polyfrost.keyframe.recording.decodeClip
import org.polyfrost.keyframe.recording.THUMBNAIL_TICKS
import org.polyfrost.keyframe.recording.canonicalRecordingPath
import org.polyfrost.keyframe.recording.deduplicateRecordingEntries
import org.polyfrost.keyframe.recording.recordedTime
import org.polyfrost.keyframe.recording.scanRecording
import org.polyfrost.keyframe.recording.scanRecordings
import org.polyfrost.keyframe.recording.thumbnailAt
import org.polyfrost.keyframe.recording.thumbnailFile
import org.polyfrost.keyframe.recording.Thumbnails
import org.polyfrost.oneconfig.api.hud.v1.HudManager
import org.polyfrost.oneconfig.api.notifications.v1.Notifications
import org.polyfrost.oneconfig.utils.v1.NetworkUtils
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import java.awt.GraphicsEnvironment
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

private const val MAX_SHUTTLE = 8
private const val REVERSE_STEP_TICKS = TICKS_PER_SECOND / 2
internal const val MAX_ZOOM = 64f
private const val TITLE_TICKS = 3 * TICKS_PER_SECOND
private const val SWEEP_DELAY_TICKS = 2 * TICKS_PER_SECOND
private const val STUCK_TICKS = 10 * TICKS_PER_SECOND

private const val MENU_SOUND_TICKS = 3
private const val CHECKPOINT_BAKE_IDLE_TIMEOUT_NANOS = 45_000_000_000L

data class ContextMenu(val x: Float, val y: Float, val clip: Int?, val title: Int?, val time: Int, val key: KeyRef? = null)

data class KeyRef(val clip: Int, val key: Int)

private data class EditorPrefs(val names: Map<String, String> = emptyMap(), val starred: List<String>? = null, val project: String? = null, val timelineHeightDp: Float = 270f, val libraryWidthDp: Float = 0f)
private data class PlaybackSpeedAnchor(val clipIndex: Int, val timelineTime: Int, val sourceTime: Int)

private const val DEFAULT_PROJECT = "Untitled"
private const val IMPORT_DECODE_WEIGHT = 0.05f
internal const val NAME_UNSAFE = "<>:\"/\\|?*"

enum class LibraryTab(val title: String) {
	ALL("All"),
	RECORDINGS("Recordings"),
	CLIPS("Clips"),
	STARRED("Favorites"),
}

internal enum class ClipFilter(val title: String, val matches: (HighlightKind?) -> Boolean) {
	ALL("All", { true }),
	MANUAL("Manual", { it == null }),
	AUTO("Auto", { it != null }),
	COMBO("Combos", { it == HighlightKind.COMBO }),
	KILL("Kills", { it == HighlightKind.KILL || it == HighlightKind.FINAL_KILL }),
	BED("Beds", { it == HighlightKind.BED }),
}

object Editor {
	private val LOGGER = LoggerFactory.getLogger(KeyframeMod.MOD_ID)
	private val GSON = Gson()

	private val history = History()
	private val scans = HashMap<Path, RecordingInfo>()
	private val stamps = HashMap<Path, List<Pair<Long, Long>?>>()
	private var opened = false
	private var closing = false
	private var retainedPreviewOnNextOpen = false
	var away = false
		private set
	private var previewFile: Path? = null
	private var pendingFile: Path? = null
	private var exportReturnFile: Path? = null
	private var exportReturnTick = 0
	private var exportReturnPlayhead = 0
	private var exportReturnIndex = -1
	private var pendingTick = 0
	private var probedFfmpeg: String? = null
	private var scrubbing = false
	private var clipboard: TimelineClip? = null
	private var playingIndex = -1
	private var detour: Pair<Path, Int>? = null
	private var detourTicks = 0
	private var quietTicks = 0
	private val unreachable = HashSet<Pair<Path, Int>>()
	private var projectLoaded = false

	var frozen = false
		private set

	var project by mutableStateOf(Project())
		private set
	var projectName by mutableStateOf(DEFAULT_PROJECT)
		private set
	var projects by mutableStateOf(emptyList<String>())
		private set
	val clips: List<TimelineClip> get() = project.clips
	val titles: List<TimelineTitle> get() = project.titles
	val blurs: List<TimelineBlur> get() = project.blurs
	var library by mutableStateOf(emptyList<RecordingInfo>())
		private set
	var scanning by mutableStateOf(true)
		private set
	var preloadProgress by mutableStateOf<Float?>(null)
		private set
	var preloadStatus by mutableStateOf("Decoding replay data")
		private set
	var preloading by mutableStateOf(false)
		private set
	private var pendingImportSeek: Int? = null
	private var preloadingClips: List<TimelineClip>? = null
	private var preloadInfos: List<RecordingInfo> = emptyList()
	private var preloadPendingClips: List<TimelineClip> = emptyList()
	private var preloadDecodeComplete = false
	private var preloadBakeIndex = 0
	private var preloadBakingFile: Path? = null
	private val importGenerationId = AtomicLong()
	private var preloadBakeLastProgress = 0f
	private var preloadBakeLastProgressAt = 0L
	private var preloadBakeTotalBytes = 0L
	private var preloadBakeCompletedBytes = 0L
	private var preloadBakeCurrentBytes = 0L
	private var preloadCompletedCheckpoints = 0
	private var preloadTotalCheckpoints = 0
	private var preloadFinishPending = false
	private var preloadWarmupStarted = false
	private var preloadWarmupStartedAtNanos = 0L
	private var preloadRenderWarmupPending = false
	internal val bakingCheckpoints: Boolean get() = preloading && preloadDecodeComplete
	internal val importPanelVisible: Boolean get() = preloading || preloadFinishPending
	var importProgressAnimationComplete by mutableStateOf(false)
		private set

	fun markImportProgressAnimationComplete() {
		if (!importProgressAnimationComplete) importProgressAnimationComplete = true
	}
	private var selectedClip by mutableStateOf<Int?>(null)
	private var selectedTitleIndex by mutableStateOf<Int?>(null)
	private var selectedKeyRef by mutableStateOf<KeyRef?>(null)
	private var selectedBlurIndex by mutableStateOf<Int?>(null)
	var focusNewTitle = false
	var marked by mutableStateOf(emptySet<Int>())
		private set
	val clipSelection: Set<Int> get() = marked.ifEmpty { setOfNotNull(selected) }
	var selected: Int?
		get() = selectedClip
		set(value) {
			selectedClip = value
			marked = emptySet()
			if (value != null) {
				selectedTitleIndex = null
				selectedKeyRef = null
				selectedBlurIndex = null
			}
		}
	var selectedTitle: Int?
		get() = selectedTitleIndex
		set(value) {
			selectedTitleIndex = value
			if (value != null) {
				selectedClip = null
				marked = emptySet()
				selectedKeyRef = null
				selectedBlurIndex = null
			}
		}
	var selectedKey: KeyRef?
		get() = selectedKeyRef
		set(value) {
			selectedKeyRef = value
			if (value != null) {
				selectedClip = null
				marked = emptySet()
				selectedTitleIndex = null
				selectedBlurIndex = null
			}
		}
	var selectedBlur: Int?
		get() = selectedBlurIndex
		set(value) {
			selectedBlurIndex = value
			if (value != null) {
				selectedClip = null
				selectedTitleIndex = null
				selectedKeyRef = null
				marked = emptySet()
			}
		}
	var flying by mutableStateOf(false)
		private set
	var steering by mutableStateOf(false)
		private set
	var flySpeed by mutableFloatStateOf(FreeCamera.speed.toFloat())
		private set
	var menu by mutableStateOf<ContextMenu?>(null)
	var playhead by mutableIntStateOf(0)
		private set
	var playing by mutableStateOf(false)
		private set
	var canUndo by mutableStateOf(false)
		private set
	var canRedo by mutableStateOf(false)
		private set
	var zoom by mutableFloatStateOf(1f)
	var timelineHeightDp by mutableFloatStateOf(270f)
		private set
	var libraryWidthDp by mutableFloatStateOf(0f)
		private set
	var moreSettings by mutableStateOf(false)
	var exportPage by mutableStateOf(false)
	var blade by mutableStateOf(false)
	var deleting by mutableStateOf<List<RecordingInfo>?>(null)
	var shortcuts by mutableStateOf(false)
	var guides by mutableStateOf(false)
	var path by mutableStateOf(false)
	var libraryTab by mutableStateOf(LibraryTab.ALL)
	internal var clipFilter by mutableStateOf(ClipFilter.ALL)
	var worldFilter by mutableStateOf<String?>(null)
	var starred by mutableStateOf(emptySet<String>())
		private set
	var picked by mutableStateOf(emptySet<String>())
	var speed by mutableIntStateOf(1)
		private set
	var playbackRate by mutableFloatStateOf(1f)
		private set
	private var playbackSpeedAnchor: PlaybackSpeedAnchor? = null
	var magnet by mutableStateOf(true)
	var zoomCenterRequested by mutableStateOf(false)
		private set
	var reversing by mutableStateOf(false)
		private set
	var waiting by mutableStateOf(false)
		private set
	var live by mutableStateOf(false)
		private set
	var exportWidth by mutableIntStateOf(KeyframeConfig.width)
		private set
	var exportHeight by mutableIntStateOf(KeyframeConfig.height)
		private set
	var exportFps by mutableIntStateOf(KeyframeConfig.frameRate)
		private set
	var exportProblem by mutableStateOf<String?>(null)
		private set

	private val names = mutableStateMapOf<String, String>()

	val scroll = ScrollState(0)

	val total: Int get() = totalTicks(clips)
	val exportRange: Clip get() = exportRange(project)
	val canExport: Boolean get() = clips.isNotEmpty() && exportProblem == null

	private val recordings: Path get() = Recorder.directory
	private val keyframeDir: Path get() = Minecraft.getInstance().gameDirectory.toPath().resolve("keyframe")
	private val projectsDir: Path get() = keyframeDir.resolve("projects")
	private val projectFile: Path get() = projectFileOf(projectName)
	private val prefsFile: Path
		get() = Minecraft.getInstance().gameDirectory.toPath().resolve("keyframe/editor.json")

	fun open() {
		closing = false
		val resumePreview = retainedPreviewOnNextOpen && Keyframe.previewing && previewFile != null
		val fromMainMenu = Minecraft.getInstance().gui.screen() is TitleScreen
		if (!resumePreview && (fromMainMenu || !away)) {
			opened = false
			away = false
			cancelImport()
			if (Keyframe.active) Keyframe.stop(TitleScreen())
		}
		retainedPreviewOnNextOpen = false
		if (resumePreview) away = false
		Recorder.finish(wait = false)
		opened = true
		load()
		if (resumePreview) {
			Keyframe.playing = false
			ScreenReplay.flush()
			// The replay session and framebuffer are still live; seeking to the
			// same tick would clear the retained preview texture (notably at t=0).
		}
		scanLibrary()
		probeEncoders()
		Minecraft.getInstance().gui.setScreen(EditorScreen())
	}

	fun returnFromExport() {
		if (Keyframe.active) Keyframe.stop(EditorScreen())
		closing = false
		away = false
		opened = true
		playhead = exportReturnPlayhead.coerceIn(0, total)
		if (exportReturnIndex in clips.indices) playingIndex = exportReturnIndex
		val file = exportReturnFile?.takeIf { Files.exists(it) }
		if (file != null) {
			previewFile = null
			pendingFile = file
			pendingTick = exportReturnTick
		}
		exportReturnFile = null
		exportReturnTick = 0
		exportReturnIndex = -1
		Minecraft.getInstance().gui.setScreen(EditorScreen())
	}

	fun open(recording: Path) {
		open()
		val name = recording.fileName.toString()
		val existing = clips.indexOfFirst { it.file == name }
		val index = if (existing >= 0) existing else {
			val info = cachedScan(recording) ?: scanRecording(recording, protocol())
			if (!info.playable) return
			add(info)
			clips.lastIndex
		}
		selected = index
		val destination = startTime(clips, index)
		if (preloading) pendingImportSeek = destination else seek(destination)
	}

	fun openElsewhere(open: () -> Unit) {
		stepAside()
		open()
	}

	fun stepAside() {
		if (!opened || away) return
		stop()
		releaseMouse()
		away = true
	}

	/** Keeps the current replay preview alive while the user visits the title menu. */
	fun retainPreviewForMenu(): Boolean {
		if (!opened || closing || away || !Keyframe.previewing || previewFile == null) return false
		retainedPreviewOnNextOpen = true
		return true
	}

	fun close() {
		if (closing) return
		closing = true
		exportPage = false
		if (!preloading && Keyframe.previewing && previewFile != null) {
			stop()
			FreeCamera.stopFlying()
			syncFlying()
			releaseMouse()
			opened = false
			away = false
			retainedPreviewOnNextOpen = false
			menu = null
			selectedKey = null
			selectedBlur = null
			KeyframeConfig.save()
			Keyframe.stop(TitleScreen())
			return
		}
		if (preloading || preloadFinishPending || preloadBakingFile != null) cancelImport() else resetImportLifecycle()
		leave()
		if (Keyframe.active) Keyframe.stop(TitleScreen()) else Minecraft.getInstance().gui.setScreen(TitleScreen())
	}

	fun export() {
		setFrame(exportWidth, exportHeight)
		val settings = try {
			KeyframeConfig.exportSettings()
		} catch (e: InvalidPathException) {
			Notifications.error("Keyframe", "The output folder isn't a valid path: ${e.reason}")
			return
		}
		EditorExport.start(project, settings)?.let { problem ->
			Notifications.error("Keyframe", hideHome(problem))
			return
		}
		val restoreTarget = target()
		exportReturnFile = previewFile ?: restoreTarget?.second
		exportReturnTick = if (previewFile != null && Keyframe.previewing) Keyframe.tick else restoreTarget?.third ?: pendingTick
		exportReturnPlayhead = playhead
		exportReturnIndex = restoreTarget?.first ?: playingIndex
		suspendForExport()
		if (Keyframe.active) Keyframe.stop(EditorScreen())
	}

	private fun suspendForExport() {
		FreeCamera.stopFlying()
		syncFlying()
		selectedKey = null
		selectedBlur = null
		opened = false
		away = false
		playing = false
		reversing = false
		scrubbing = false
		deleting = null
		menu = null
		pendingFile = null
		detour = null
		frozen = false
		if (Keyframe.baking || Keyframe.bakeFailed) Keyframe.cancelBaking()
		PreviewTexture.close()
		HudManager.viewport = null
		KeyframeConfig.save()
	}

	private fun leave() {
		importGenerationId.incrementAndGet()
		preloadFinishPending = false
		FreeCamera.stopFlying()
		syncFlying()
		selectedKey = null
		selectedBlur = null
		opened = false
		away = false
		playing = false
		reversing = false
		deleting = null
		menu = null
		pendingFile = null
		previewFile = null
		detour = null
		frozen = false
		if (Keyframe.baking || Keyframe.bakeFailed) Keyframe.cancelBaking()
		PreviewTexture.close()
		ReplayPreloader.clear()
		ReplayCheckpointCache.clear()
		preloadProgress = null
		preloadFinishPending = false
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
		preloadBakeTotalBytes = 0L
		preloadBakeCompletedBytes = 0L
		preloadBakeCurrentBytes = 0L
		preloadCompletedCheckpoints = 0
		preloadTotalCheckpoints = 0
		preloadRenderWarmupPending = false
		preloadWarmupStarted = false
		preloadWarmupStartedAtNanos = 0L
		preloading = false
		pendingImportSeek = null
		preloadingClips = null
		preloadInfos = emptyList()
		preloadPendingClips = emptyList()
		preloadDecodeComplete = false
		preloadBakeIndex = 0
		preloadBakingFile = null
		HudManager.viewport = null
		KeyframeConfig.save()
	}

	private fun syncImportRenderMode() {
		val client = Minecraft.getInstance()
		val screen = client.gui.screen() as? EditorScreen ?: return
		// ComposeScreen's render mode is fixed at construction. Keep its render loop
		// alive for every frame that advances preview playback or an active timeline
		// scrub; ON_DEMAND is only appropriate while the editor is idle.
		val shouldRenderContinuously = preloading || preloadFinishPending || preloadRenderWarmupPending || bakingCheckpoints || playing || reversing || scrubbing
		if (screen.importRendering != shouldRenderContinuously) {
			client.gui.setScreen(EditorScreen(importRendering = shouldRenderContinuously))
		}
	}

	fun tick() {
		if (!opened) return
		if (away) return comeBack()
		syncImportRenderMode()
		if (preloading || preloadFinishPending) {
			if (preloadFinishPending) {
				if (!preloadWarmupStarted) {
					val destination = pendingImportSeek ?: 0
					pendingImportSeek = null
					preloading = false
					if (clips.isNotEmpty()) {
						seek(destination)
						val file = pendingFile
						if (file != null) {
							pendingFile = null
							startPreview(file)
						}
					}
					preloadWarmupStarted = true
					preloadWarmupStartedAtNanos = System.nanoTime()
					waiting = false
					live = Keyframe.previewing
					return
				}
				if (!importProgressAnimationComplete) {
					waiting = false
					live = Keyframe.previewing
					return
				}
				// Close the modal as soon as its displayed progress reaches 100%.
				// Keep continuous rendering alive separately until the first preview
				// texture is ready, avoiding a blank-preview flash after the overlay.
				preloadRenderWarmupPending = clips.isNotEmpty() && Keyframe.previewing
				preloadFinishPending = false
				preloadProgress = null
				preloadStatus = "Decoding replay data"
				preloadWarmupStarted = false
				if (!preloadRenderWarmupPending) preloadWarmupStartedAtNanos = 0L
				waiting = false
				live = Keyframe.previewing
				return
			}
			tickCheckpointBake()
			waiting = false
			live = Keyframe.previewing
			return
		}
		if (preloadRenderWarmupPending) {
			val previewReady = Keyframe.previewing && Keyframe.settled && PreviewTexture.filled
			val warmupTimedOut = preloadWarmupStartedAtNanos != 0L &&
				System.nanoTime() - preloadWarmupStartedAtNanos >= 15_000_000_000L
			if (!previewReady && !warmupTimedOut) {
				waiting = false
				live = Keyframe.previewing
				return
			}
			preloadRenderWarmupPending = false
			preloadWarmupStartedAtNanos = 0L
		}
		exportProblem = formatProblem(KeyframeConfig.chosenEncoder(), KeyframeConfig.container, KeyframeConfig.colorFormat, KeyframeConfig.sizeTarget != SizeTarget.BEST || KeyframeConfig.maxFileSizeMb > 0)
		update()
		if (FreeCamera.steering && !Minecraft.getInstance().isWindowActive) FreeCamera.releaseMouse()
		syncFlying()
		flySpeed = FreeCamera.speed.toFloat()
		waiting = !frozen && (pendingFile != null || (Keyframe.previewing && !Keyframe.settled && !scrubbing))
		live = Keyframe.previewing || frozen
	}

	private fun comeBack() {
		val mc = Minecraft.getInstance()
		if (retainedPreviewOnNextOpen && mc.gui.screen() is TitleScreen) return
		when (mc.gui.screen()) {
			null, is TitleScreen -> mc.gui.setScreen(EditorScreen())
			!is EditorScreen -> return
		}
		away = false
	}

	private fun update() {
		val mc = Minecraft.getInstance()
		if (preloading) return
		val file = pendingFile
		if (file != null) {
			if (!Keyframe.active && mc.level == null) startPreview(file)
			return
		}
		if (!Keyframe.previewing) return
		if (Thumbnails.packsChanged()) {
			quietTicks = 0
			if (detour != null) return leaveDetour()
		}
		if (Keyframe.loaded && mc.gui.screen() !is EditorScreen) mc.gui.setScreen(EditorScreen())
		if (playing || reversing || scrubbing) {
			quietTicks = 0
			if (detour != null) return leaveDetour()
		}
		Keyframe.playing = playing && !scrubbing
		Keyframe.speed = speed
		Keyframe.playbackRate = 1f
		val activeClip = clips.getOrNull(playingIndex)
		Keyframe.clipSpeed = activeClip?.speed ?: playbackRate
		Keyframe.gameAudioMuted = activeClip?.gameAudioMuted == true
		Voice.volumes = activeClip?.volumes.orEmpty()
		Voice.playbackRate = Keyframe.audioPlaybackRate
		val cameraClip = clips.getOrNull(playingIndex)?.takeIf { detour == null }
		FreeCamera.load(if (cameraClip == null) emptyList() else linkedCamera(clips, playingIndex), cameraClip?.cameraEase ?: CameraEase.SMOOTH)
		if (!Keyframe.settled) return
		if (detour == null) frozen = false
		when {
			scrubbing -> followScrub()
			reversing -> stepBack()
			playing -> follow()
			else -> sweep()
		}
	}

	private fun sweep() {
		if (FreeCamera.fly != null) return run { quietTicks = 0 }
		if (quietTicks < SWEEP_DELAY_TICKS) return run { quietTicks++ }
		if (!Thumbnails.working) return
		val next = nextMissing() ?: return run { if (detour != null) leaveDetour() }
		if (next == detour) {
			if (++detourTicks > STUCK_TICKS) unreachable += next
			return
		}
		if (detour == null && !Export.ready()) return
		detour = next
		detourTicks = 0
		frozen = true
		show(next.first, next.second)
	}

	private fun nextMissing(): Pair<Path, Int>? {
		val here = Keyframe.tick
		return clips.flatMap { clip ->
			val info = info(clip) ?: return@flatMap emptyList()
			val thumbnails = Thumbnails.of(info)
			(clip.start until clip.end step THUMBNAIL_TICKS)
				.map { minOf(it + THUMBNAIL_TICKS / 2, clip.end - 1) }
				.filter { thumbnailAt(thumbnails, it) == null }
				.map { info.path to it }
		}.filter { it !in unreachable }.minWithOrNull(compareBy({ it.first != previewFile }, { it.second < here }, { it.second }))
	}

	private fun leaveDetour() {
		detour = null
		val (index, file, tick) = target() ?: return release()
		playingIndex = index
		show(file, tick)
	}

	private fun stepBack() {
		if (playhead <= 0 || !Keyframe.canRewind) return stop()
		seek(playhead - speed * REVERSE_STEP_TICKS)
	}

	private fun followScrub() {
		val (index, file, tick) = target() ?: return
		if (file != previewFile) return
		val clip = clips[index]
		if (Keyframe.gameAudioMuted != clip.gameAudioMuted) LocalEvents.stopWorldSounds()
		playingIndex = index
		Keyframe.gameAudioMuted = clip.gameAudioMuted
		if (tick < Keyframe.tick && !Keyframe.held) return
		Keyframe.moveTo(tick)
	}

	private fun follow() {
		val clip = clips.getOrNull(playingIndex) ?: return play(false)
		val start = startTime(clips, playingIndex)
		val next = if (playingIndex < clips.lastIndex) startTime(clips, playingIndex + 1) else Int.MAX_VALUE
		val anchor = playbackSpeedAnchor?.takeIf { it.clipIndex == playingIndex }
		val time = if (anchor != null) {
			anchoredTimelineTime(anchor.timelineTime, anchor.sourceTime, Keyframe.tick, clip.speed)
		} else {
			start + clip.timelineOffset(Keyframe.tick)
		}
		// Forward preview time must never move backward or exceed the timeline end.
		val clampedTime = time.coerceIn(0, total)
		val monotonicTime = maxOf(playhead, clampedTime).coerceAtMost(total)
		when {
			playingIndex == clips.lastIndex && (Keyframe.tick >= clip.end || monotonicTime >= total) -> {
				playhead = total
				play(false)
			}
			Keyframe.tick < clip.end && time < next -> playhead = monotonicTime
			playingIndex < clips.lastIndex -> {
				val after = clips[playingIndex + 1]
				if (after.file != clip.file || after.start != clip.end || after.gameAudioMuted != clip.gameAudioMuted) LocalEvents.stopWorldSounds()
				seek(next)
			}
			else -> {
				playhead = total
				play(false)
			}
		}
	}

	private fun startPreview(file: Path) {
		val info = cachedScan(file) ?: scanRecording(file, protocol())
		pendingFile = null
		try {
			Keyframe.start(file, range = Clip(pendingTick, info.lastTick), preview = true, entries = info.entries, worlds = info.worlds)
			previewFile = file
		} catch (e: Exception) {
			LOGGER.error("Could not load {}", file, e)
			Notifications.error("Keyframe", hideHome("This recording could not be loaded: ${e.message}"))
		}
	}

	fun togglePlaying() {
		if (clips.isEmpty()) return
		if (reversing) return stop()
		speed = 1
		if (!playing && playhead >= total) seek(0)
		play(!playing)
	}

	fun stop() {
		reversing = false
		speed = 1
		playbackSpeedAnchor = null
		play(false)
	}

	fun cyclePlaybackRate(reverse: Boolean = false) {
		val activeIndex = locate(clips, playhead)?.index?.takeIf { it in clips.indices } ?: playingIndex
		val current = clips.getOrNull(activeIndex)?.speed ?: playbackRate
		val index = SPEEDS.indexOf(current).takeIf { it >= 0 } ?: SPEEDS.indexOf(1f)
		val next = SPEEDS[if (reverse) Math.floorMod(index - 1, SPEEDS.size) else (index + 1) % SPEEDS.size]
		val timelineTime = playhead
		val keepPreview = activeIndex in clips.indices &&
			Keyframe.previewing &&
			activeIndex == playingIndex &&
			previewFile == Recorder.replayFile(clips[activeIndex].file)
		playbackSpeedAnchor = if (keepPreview) PlaybackSpeedAnchor(activeIndex, timelineTime, Keyframe.tick) else null
		playbackRate = next
		if (activeIndex in clips.indices) {
			val updated = clips.toMutableList().apply { this[activeIndex] = this[activeIndex].copy(speed = next) }
			commit(project.copy(clips = updated), seekAfter = !keepPreview)
		}
		movePlayhead(timelineTime)
		Keyframe.clipSpeed = next
		Keyframe.playbackRate = 1f
	}

	fun zoomAroundPlayhead(factor: Float) {
		val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
		if (next == zoom) return
		zoom = next
		zoomCenterRequested = true
	}

	fun consumeZoomCenterRequest() {
		zoomCenterRequested = false
	}

	fun toggleGameAudio(index: Int) {
		changeClip(index) { it.copy(gameAudioMuted = !it.gameAudioMuted) }
	}

	fun shuttleForward() {
		if (clips.isEmpty()) return
		if (reversing && speed > 1) return run { speed /= 2 }
		speed = if (playing) minOf(speed * 2, MAX_SHUTTLE) else 1
		reversing = false
		if (!playing && playhead >= total) seek(0)
		play(true)
	}

	fun shuttleBack() {
		if (clips.isEmpty()) return
		if (playing && speed > 1) return run { speed /= 2 }
		speed = if (reversing) minOf(speed * 2, MAX_SHUTTLE) else 1
		play(false)
		reversing = true
	}

	private fun play(value: Boolean) {
		playing = value
		Keyframe.playing = value
	}

	fun step(ticks: Int) {
		stop()
		seek(playhead + ticks)
	}

	fun previousEdit() = seek(editBefore(clips, playhead))

	fun nextEdit() = seek(editAfter(clips, playhead))

	fun zoomBy(factor: Float) {
		zoom = Math.clamp(zoom * factor, 1f, MAX_ZOOM)
	}

	fun scrub(time: Int) {
		if (preloading) {
			pendingImportSeek = time
			movePlayhead(time)
			return
		}
		scrubbing = true
		movePlayhead(time)
	}

	private fun movePlayhead(time: Int) {
		playhead = Math.clamp(time.toLong(), 0, total)
	}

	private fun target(): Triple<Int, Path, Int>? {
		val (index, offset) = locate(clips, playhead) ?: return null
		val clip = clips[index]
		return Triple(index, Recorder.replayFile(clip.file), clip.sourceTick(offset).coerceAtMost(clip.lastPlayable))
	}

	fun seek(time: Int) {
		playbackSpeedAnchor = null
		if (preloading) {
			scrubbing = false
			movePlayhead(time)
			pendingImportSeek = time
			return
		}
		scrubbing = false
		detour = null
		frozen = false
		quietTicks = 0
		movePlayhead(time)
		val (index, file, tick) = target() ?: return release()
		playingIndex = index
		playbackRate = clips[index].speed
		if (Keyframe.gameAudioMuted != clips[index].gameAudioMuted) LocalEvents.stopWorldSounds()
		Keyframe.gameAudioMuted = clips[index].gameAudioMuted
		show(file, tick)
	}

	private fun show(file: Path, tick: Int) {
		if (Keyframe.previewing && previewFile == file && Keyframe.moveTo(tick)) return
		pendingFile = file
		pendingTick = tick
		if (Keyframe.active) Keyframe.stop(EditorScreen())
	}

	private fun release() {
		FreeCamera.stopFlying()
		pendingFile = null
		previewFile = null
		play(false)
		if (Keyframe.active) Keyframe.stop(EditorScreen())
	}

	fun add(info: RecordingInfo) = add(listOf(info))

	fun add(infos: List<RecordingInfo>) = beginImport(infos, addClips = true)

	fun reimportCheckpoints() {
		if (preloading) return
		val infos = clips.mapNotNull { clip -> scans[Recorder.replayFile(clip.file)] }
			.distinctBy { it.path }
		if (infos.isEmpty()) {
			Notifications.info("Keyframe", "Import a recording before rebuilding its checkpoints")
			return
		}
		infos.forEach { ReplayCheckpointCache.invalidate(it.path) }
		beginImport(infos, addClips = false)
	}

	private fun beginImport(infos: List<RecordingInfo>, addClips: Boolean) {
		if (preloading) cancelPreload()
		val files = infos.map { it.path }.distinct()
		val before = clips
		val generationId = if (files.isNotEmpty()) importGenerationId.incrementAndGet() else importGenerationId.get()
		if (files.isNotEmpty()) {
			stop()
			pendingFile = null
			if (Keyframe.active && Keyframe.previewing) Keyframe.stop(EditorScreen(importRendering = true))
			preloading = true
			preloadFinishPending = false
			importProgressAnimationComplete = false
			preloadProgress = 0f
			preloadStatus = "Decoding replay data"
			preloadingClips = before
			preloadInfos = infos.distinctBy { it.path }
			preloadDecodeComplete = false
			preloadBakeIndex = 0
			preloadBakingFile = null
			preloadBakeLastProgress = 0f
			preloadBakeLastProgressAt = 0L
			preloadBakeTotalBytes = 0L
			preloadBakeCompletedBytes = 0L
			preloadBakeCurrentBytes = 0L
			preloadCompletedCheckpoints = 0
			preloadTotalCheckpoints = 0
			preloadRenderWarmupPending = false
			preloadWarmupStarted = false
			preloadWarmupStartedAtNanos = 0L
			pendingImportSeek = null
			ReplayPreloader.clear()
			ReplayCheckpointCache.clear()
		}
		preloadPendingClips = if (addClips) infos.flatMap { info ->
			info.clips.ifEmpty { listOf(Clip(info.firstTick, info.lastTick)) }.map { TimelineClip(info.fileName, it.start, it.end) }
		} else emptyList()
		if (files.isNotEmpty()) {
			val client = Minecraft.getInstance()
			// The import panel needs a continuous render loop before checkpoint baking starts.
			(client.gui.screen() as? EditorScreen)?.let { screen ->
				if (!screen.importRendering) client.gui.setScreen(EditorScreen(importRendering = true))
			}
			ReplayPreloader.preload(
				files,
				onProgress = { value ->
					client.execute {
						if (generationId != importGenerationId.get() || !preloading || preloadDecodeComplete) return@execute
						preloadProgress = value.coerceIn(0f, 1f) * IMPORT_DECODE_WEIGHT
					}
				},
				onFailure = { file, reason ->
					client.execute {
						if (generationId != importGenerationId.get() || !preloading) return@execute
						val previous = preloadingClips
						if (preloadBakingFile != null && Keyframe.active && Keyframe.file == preloadBakingFile) Keyframe.cancelBaking(preloadBakingFile)
						ReplayPreloader.clear()
						ReplayCheckpointCache.clear()
						preloading = false
						preloadProgress = null
						preloadStatus = "Decoding replay data"
						preloadFinishPending = false
						preloadingClips = null
						preloadInfos = emptyList()
						preloadPendingClips = emptyList()
						preloadDecodeComplete = false
						preloadBakeIndex = 0
						preloadBakingFile = null
						preloadBakeLastProgress = 0f
						preloadBakeLastProgressAt = 0L
						preloadBakeTotalBytes = 0L
						preloadBakeCompletedBytes = 0L
						preloadBakeCurrentBytes = 0L
						preloadCompletedCheckpoints = 0
						preloadTotalCheckpoints = 0
						preloadRenderWarmupPending = false
						preloadWarmupStarted = false
						preloadWarmupStartedAtNanos = 0L
						pendingImportSeek = null
						previous?.let(::commitClips)
						selected = null
						Notifications.error("Keyframe", hideHome("Could not fully decode ${file.fileName}: $reason. The recording was not added."))
					}
				},
				onReady = {
					client.execute {
						if (generationId != importGenerationId.get() || !preloading) return@execute
						preloadDecodeComplete = true
						preloadBakeTotalBytes = preloadInfos.sumOf { info ->
							ReplayPreloader.bakeWorkBytes(info.path, info.firstTick, info.lastTick)
						}
						preloadBakeCompletedBytes = 0L
						preloadBakeCurrentBytes = preloadInfos.firstOrNull()?.let { info ->
							ReplayPreloader.bakeWorkBytes(info.path, info.firstTick, info.lastTick)
						} ?: 0L
						preloadProgress = IMPORT_DECODE_WEIGHT
						preloadStatus = "Preparing checkpoint bake"
					}
				},
			)
		}
	}


	private fun resetImportLifecycle() {
		val hadPartialImport = preloading || preloadFinishPending || preloadBakingFile != null
		importGenerationId.incrementAndGet()
		if (hadPartialImport) ReplayPreloader.clear()
		if (Keyframe.baking || Keyframe.bakeFailed) Keyframe.cancelBaking()
		preloading = false
		preloadProgress = null
		preloadStatus = "Decoding replay data"
		preloadFinishPending = false
		preloadingClips = null
		preloadInfos = emptyList()
		preloadPendingClips = emptyList()
		preloadDecodeComplete = false
		preloadBakeIndex = 0
		preloadBakingFile = null
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
		preloadBakeTotalBytes = 0L
		preloadBakeCompletedBytes = 0L
		preloadBakeCurrentBytes = 0L
		preloadCompletedCheckpoints = 0
		preloadTotalCheckpoints = 0
		preloadRenderWarmupPending = false
		preloadWarmupStarted = false
		preloadWarmupStartedAtNanos = 0L
		pendingImportSeek = null
	}

	fun cancelImport() {
		val hadPartialSession = preloading || preloadFinishPending || preloadBakingFile != null || Keyframe.baking || Keyframe.bakeFailed
		// Dismiss first so the overlay is gone on the next composition, before session teardown.
		preloading = false
		preloadProgress = null
		preloadFinishPending = false
		importGenerationId.incrementAndGet()
		ReplayPreloader.cancel()
		pendingFile = null
		previewFile = null
		detour = null
		preloadStatus = "Decoding replay data"
		preloadingClips = null
		preloadInfos = emptyList()
		preloadPendingClips = emptyList()
		preloadDecodeComplete = false
		preloadBakeIndex = 0
		preloadBakingFile = null
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
		preloadBakeTotalBytes = 0L
		preloadBakeCompletedBytes = 0L
		preloadBakeCurrentBytes = 0L
		preloadCompletedCheckpoints = 0
		preloadTotalCheckpoints = 0
		preloadRenderWarmupPending = false
		preloadWarmupStarted = false
		preloadWarmupStartedAtNanos = 0L
		pendingImportSeek = null
		if (hadPartialSession) {
			val client = Minecraft.getInstance()
			client.execute {
				if (Keyframe.baking || Keyframe.bakeFailed) Keyframe.cancelBaking()
				if (Keyframe.active) Keyframe.stop(TitleScreen())
				ReplayCheckpointCache.clear()
				stop()
			}
		} else {
			ReplayCheckpointCache.clear()
			stop()
		}
		selected = null
	}

	fun cancelPreload() {
		if (!preloading) return
		importGenerationId.incrementAndGet()
		val previous = preloadingClips
		val activeFile = preloadBakingFile
		ReplayPreloader.clear()
		if (activeFile != null && Keyframe.active && Keyframe.file == activeFile) {
			Keyframe.cancelBaking(activeFile)
		} else if (Keyframe.baking) {
			Keyframe.cancelBaking()
		}
		ReplayCheckpointCache.clear()
		preloading = false
		preloadProgress = null
		preloadStatus = "Decoding replay data"
		preloadFinishPending = false
		preloadingClips = null
		preloadInfos = emptyList()
		preloadDecodeComplete = false
		preloadBakeIndex = 0
		preloadBakingFile = null
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
		preloadBakeTotalBytes = 0L
		preloadBakeCompletedBytes = 0L
		preloadBakeCurrentBytes = 0L
		preloadCompletedCheckpoints = 0
		preloadTotalCheckpoints = 0
		preloadRenderWarmupPending = false
		preloadWarmupStarted = false
		preloadWarmupStartedAtNanos = 0L
		pendingImportSeek = null
		previous?.let(::commitClips)
		selected = null
	}

	private fun setImportCheckpointCounter(completed: Int, total: Int) {
		preloadTotalCheckpoints = total.coerceAtLeast(0)
		preloadCompletedCheckpoints = completed.coerceIn(0, preloadTotalCheckpoints)
		preloadStatus = "$preloadCompletedCheckpoints / $preloadTotalCheckpoints"
	}

	private fun updateCheckpointBakeProgress(progress: Float) {
		val infos = preloadInfos
		if (infos.isEmpty()) return
		val clamped = progress.coerceIn(0f, 1f)
		val fraction = if (preloadBakeTotalBytes > 0L) {
			val processed = preloadBakeCompletedBytes.toDouble() +
				preloadBakeCurrentBytes.toDouble() * clamped.toDouble()
			(processed / preloadBakeTotalBytes).toFloat()
		} else {
			(preloadBakeIndex + clamped) / infos.size.toFloat()
		}
		val weighted = IMPORT_DECODE_WEIGHT + (1f - IMPORT_DECODE_WEIGHT) * fraction
		preloadProgress = maxOf(preloadProgress ?: IMPORT_DECODE_WEIGHT, weighted.coerceIn(IMPORT_DECODE_WEIGHT, 1f))
	}

	private fun completeCheckpointBakeFile() {
		if (preloadBakeTotalBytes > 0L) {
			preloadBakeCompletedBytes = (preloadBakeCompletedBytes + preloadBakeCurrentBytes)
				.coerceAtMost(preloadBakeTotalBytes)
		}
		preloadBakeIndex = (preloadBakeIndex + 1).coerceAtMost(preloadInfos.size)
		preloadBakeCurrentBytes = preloadInfos.getOrNull(preloadBakeIndex)?.let { info ->
			ReplayPreloader.bakeWorkBytes(info.path, info.firstTick, info.lastTick)
		} ?: 0L
		updateCheckpointBakeProgress(0f)
	}

	private fun skipCheckpointBake(file: Path, reason: String) {
		LOGGER.warn("Skipping dense checkpoint bake for {}: {}", file.fileName, reason)
		if (Keyframe.active && Keyframe.file == file) {
			setImportCheckpointCounter(Keyframe.bakeCompletedCheckpoints, Keyframe.bakeCheckpointTotal)
			Keyframe.cancelBaking(file)
		}
		preloadBakingFile = null
		completeCheckpointBakeFile()
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
	}

	/**
	 * Refreshes the visible import progress from the active replay session.
	 * The import panel calls this once per rendered frame so its readout does
	 * not depend solely on the client tick cadence.
	 */
	fun refreshImportProgressOnRenderThread() {
		if (!preloading || preloadFinishPending || !preloadDecodeComplete) return
		val infos = preloadInfos
		if (infos.isEmpty()) return
		val activeFile = preloadBakingFile ?: return
		if (!Keyframe.baking || Keyframe.file != activeFile) return
		val progress = Keyframe.bakeProgress().coerceIn(0f, 1f)
		setImportCheckpointCounter(Keyframe.bakeCompletedCheckpoints, Keyframe.bakeCheckpointTotal)
		updateCheckpointBakeProgress(progress)
	}

	private fun tickCheckpointBake() {
		if (preloadFinishPending || !preloadDecodeComplete) return
		val infos = preloadInfos
		if (infos.isEmpty()) return finishPreload(importGenerationId.get())

		val activeFile = preloadBakingFile
		if (activeFile != null) {
			if (Keyframe.bakeFailed) {
				return skipCheckpointBake(activeFile, Keyframe.bakeFailureReason ?: "The replay bake failed")
			}
			if (Keyframe.baking) {
				val now = System.nanoTime()
				val progress = Keyframe.bakeProgress().coerceIn(0f, 1f)
				if (progress > preloadBakeLastProgress + 0.000001f) {
					preloadBakeLastProgress = progress
					preloadBakeLastProgressAt = now
				} else if (preloadBakeLastProgressAt != 0L && now - preloadBakeLastProgressAt >= CHECKPOINT_BAKE_IDLE_TIMEOUT_NANOS) {
					return skipCheckpointBake(activeFile, "No replay ticks advanced for 45 seconds")
				}
				refreshImportProgressOnRenderThread()
				if (!Keyframe.bakeComplete) return
				setImportCheckpointCounter(Keyframe.bakeCompletedCheckpoints, Keyframe.bakeCheckpointTotal)
				try {
					val count = Keyframe.finishBaking()
					if (count == 0) LOGGER.warn("No dense checkpoints were retained for {}", activeFile.fileName)
				} catch (e: Exception) {
					LOGGER.warn("Could not finalize dense checkpoints for {}", activeFile.fileName, e)
					ReplayCheckpointCache.clear()
				} finally {
					if (Keyframe.active && Keyframe.file == activeFile) Keyframe.stop(EditorScreen(importRendering = true))
				}
				preloadBakingFile = null
				completeCheckpointBakeFile()
				preloadBakeLastProgress = 0f
				preloadBakeLastProgressAt = 0L
				return
			}
			if (Keyframe.active && Keyframe.file == activeFile) {
				return skipCheckpointBake(activeFile, "The replay session stopped baking unexpectedly")
			}
			return skipCheckpointBake(activeFile, "The replay session ended before checkpoint baking completed")
		}

		if (Keyframe.active) {
			if (Keyframe.previewing) {
				Keyframe.stop(EditorScreen(importRendering = true))
				return
			}
			return finishPreload(importGenerationId.get())
		}

		val mc = Minecraft.getInstance()
		if (mc.level != null) {
			LOGGER.info("Skipping dense replay checkpoint bake while a non-Keyframe world is loaded")
			return finishPreload(importGenerationId.get())
		}
		if (preloadBakeIndex >= infos.size) return finishPreload(importGenerationId.get())

		val info = infos[preloadBakeIndex]
		if (info.lastTick <= info.firstTick) {
			setImportCheckpointCounter(0, 0)
			completeCheckpointBakeFile()
			return
		}
		try {
			Keyframe.start(
				info.path,
				range = Clip(info.firstTick, info.lastTick),
				preview = true,
				entries = info.entries,
				worlds = info.worlds,
				bakeCheckpoints = true,
			)
			preloadBakingFile = info.path
			preloadBakeLastProgress = Keyframe.bakeProgress()
			preloadBakeLastProgressAt = System.nanoTime()
			setImportCheckpointCounter(0, Keyframe.bakeCheckpointTotal)
		} catch (e: Exception) {
			if (Keyframe.active && Keyframe.file == info.path) {
				setImportCheckpointCounter(Keyframe.bakeCompletedCheckpoints, Keyframe.bakeCheckpointTotal)
				Keyframe.cancelBaking(info.path)
			}
			LOGGER.warn("Could not start checkpoint bake for {}", info.path.fileName, e)
			completeCheckpointBakeFile()
		}
	}

	private fun finishPreload(generationId: Long) {
		if (generationId != importGenerationId.get()) return
		// Import is not complete until the initial editor frame has been requested.
		// Default to the first timeline frame unless the user explicitly scrubbed
		// while the asynchronous decode/bake was running.
		if (preloadPendingClips.isNotEmpty()) {
			val nextClips = clips + preloadPendingClips
			history.push(project)
			project = project.copy(clips = nextClips)
			selected = nextClips.lastIndex
			marked = emptySet()
			afterEdit()
			preloadPendingClips = emptyList()
		}
		if (clips.isNotEmpty() && pendingImportSeek == null) pendingImportSeek = 0
		preloadProgress = 1f
		if (preloadTotalCheckpoints == 0) setImportCheckpointCounter(0, 0)
		else preloadStatus = "$preloadCompletedCheckpoints / $preloadTotalCheckpoints"
		preloadFinishPending = true
		preloadWarmupStarted = false
		preloadWarmupStartedAtNanos = 0L
		preloadingClips = null
		preloadInfos = emptyList()
		preloadDecodeComplete = false
		preloadBakeIndex = 0
		preloadBakingFile = null
		preloadBakeLastProgress = 0f
		preloadBakeLastProgressAt = 0L
		preloadBakeTotalBytes = 0L
		preloadBakeCompletedBytes = 0L
		preloadBakeCurrentBytes = 0L
	}

	val worlds: List<String> get() = library.map { it.world }.filter { it.isNotEmpty() }.distinct().sorted()

	val activeWorld: String? get() = worldFilter?.takeIf { it in worlds }

	fun shown(tab: LibraryTab): List<RecordingInfo> {
		val world = activeWorld
		val inWorld = if (world == null) library else library.filter { it.world == world }
		return when (tab) {
			LibraryTab.ALL -> inWorld
			LibraryTab.RECORDINGS -> inWorld.filter { !it.isClipFile }
			LibraryTab.CLIPS -> inWorld.filter { it.isClipFile && clipFilter.matches(it.highlightKind) }
			LibraryTab.STARRED -> inWorld.filter { it.key in starred }
		}
	}

	fun toggleStar(info: RecordingInfo) {
		starred = if (info.key in starred) starred - info.key else starred + info.key
		savePrefs()
	}

	fun togglePick(info: RecordingInfo) {
		picked = if (info.key in picked) picked - info.key else picked + info.key
	}

	val pickedInfos: List<RecordingInfo> get() = library.filter { it.key in picked }

	fun addPicked() {
		add(pickedInfos)
		picked = emptySet()
	}

	fun addBlur(at: Int = playhead) {
		val start = at.coerceAtMost(maxOf(total - 1, 0))
		val end = maxOf(minOf(start + 3 * TICKS_PER_SECOND, total), start + 1)
		val lane = (0..15).firstOrNull { row -> blurs.none { it.lane == row && it.start < end && it.end > start } } ?: 15
		val blur = TimelineBlur(start, end, lane = lane)
		commit(project.copy(blurs = blurs + blur))
		selectedBlur = blurs.lastIndex
	}

	fun changeBlur(index: Int, change: (TimelineBlur) -> TimelineBlur) {
		val blur = blurs.getOrNull(index) ?: return
		commit(project.copy(blurs = blurs.toMutableList().apply { set(index, change(blur).normalized()) }))
	}

	fun previewBlurs(next: List<TimelineBlur>) {
		project = project.copy(blurs = next)
	}

	fun finishBlurEdit(before: List<TimelineBlur>) {
		if (blurs == before) return
		history.push(project.copy(blurs = before))
		afterEdit()
	}
	fun clearTimeline() {
		if (clips.isEmpty() && titles.isEmpty() && blurs.isEmpty()) return
		if (Keyframe.active) Keyframe.stop(EditorScreen())
		pendingFile = null
		previewFile = null
		play(false)
		selected = null
		selectedTitle = null
		selectedKey = null
		selectedBlur = null
		focusNewTitle = false
		playhead = 0
		commit(Project())
	}

	fun cutAt(time: Int) = commitClips(split(clips, time))

	val hasMenuTime: Boolean
		get() = clips.any { clip -> info(clip)?.screens.orEmpty().any { it.start < clip.end && it.end > clip.start } }

	fun removeMenus() {
		val before = total
		selected = null
		selectedKey = null
		commitClips(clips.flatMap { withoutSpans(it, info(it)?.screens.orEmpty().map { span -> Clip(span.start - MENU_SOUND_TICKS, span.end + MENU_SOUND_TICKS) }) })
		val removed = before - total
		if (removed > 0) Notifications.info("Keyframe", "Removed ${formatTimecode(removed)} where a menu was open")
	}

	fun changeClip(index: Int, change: (TimelineClip) -> TimelineClip) {
		val clip = clips.getOrNull(index) ?: return
		commitClips(clips.toMutableList().apply { set(index, change(clip)) })
	}

	fun duplicate(index: Int) {
		val clip = clips.getOrNull(index) ?: return
		commitClips(clips.take(index + 1) + clip.copy(fadeIn = 0) + clips.drop(index + 1))
		selected = index + 1
	}

	fun addTitle(at: Int = playhead) {
		val start = at.coerceAtMost(maxOf(total - 1, 0))
		val end = maxOf(minOf(start + TITLE_TICKS, total), start + 1)
		val lane = (0..15).firstOrNull { row -> titles.none { it.lane == row && it.start < end && it.end > start } } ?: 15
		val title = TimelineTitle("Title", start, end, lane = lane)
		commit(project.copy(titles = titles + title))
		focusNewTitle = true
		selectedTitle = titles.lastIndex
	}

	fun changeTitle(index: Int, change: (TimelineTitle) -> TimelineTitle) {
		val title = titles.getOrNull(index) ?: return
		commit(project.copy(titles = titles.toMutableList().apply { set(index, change(title)) }))
	}

	fun previewTitles(next: List<TimelineTitle>) {
		project = project.copy(titles = next)
	}

	fun finishTitleEdit(before: List<TimelineTitle>) {
		if (titles == before) return
		history.push(project.copy(titles = before))
		afterEdit()
	}

	fun markIn(at: Int = playhead) {
		val end = exportRange.end
		setRange(Clip(at, if (end > at) end else total))
	}

	fun markOut(at: Int = playhead) {
		val start = exportRange.start
		setRange(Clip(if (start < at) start else 0, at))
	}

	fun clearRange() = commit(project.copy(range = null))

	private fun setRange(range: Clip) {
		val end = minOf(range.end, total)
		if (range.start >= end) return
		commit(project.copy(range = Clip(range.start, end).takeIf { it != Clip(0, total) }))
	}

	fun trimToPlayhead(atEnd: Boolean) {
		val (index, offset) = locate(clips, playhead) ?: return
		val clip = clips[index]
		val cut = clip.sourceTick(offset)
		val next = if (atEnd) {
			trimEnd(clips, index, cut, info(clip)?.lastTick ?: clip.end)
		} else {
			trimStart(clips, index, cut, info(clip)?.firstTick ?: clip.start)
		}
		if (!atEnd) movePlayhead(startTime(clips, index))
		commitClips(next)
	}

	val canPaste: Boolean get() = clipboard != null

	fun copySelected() {
		clipboard = selected?.let(clips::getOrNull)
	}

	fun cutSelected() {
		copySelected()
		deleteSelected()
	}

	fun paste() {
		val clip = clipboard ?: return
		val index = locate(clips, playhead)?.let { it.index + 1 } ?: 0
		commitClips(clips.take(index) + clip + clips.drop(index))
		selected = index
	}

	fun selectClips(indices: Set<Int>) {
		selected = indices.minOrNull()
		if (indices.size > 1) marked = indices
	}

	fun deleteSelected() {
		selectedKey?.let { ref ->
			selectedKey = null
			changeClip(ref.clip) { it.copy(camera = it.camera.filterIndexed { i, _ -> i != ref.key }) }
			return
		}
		selectedTitle?.let { index ->
			selectedTitle = null
			commit(project.copy(titles = titles.filterIndexed { i, _ -> i != index }))
			return
		}
		selectedBlur?.let { index ->
			selectedBlur = null
			commit(project.copy(blurs = blurs.filterIndexed { i, _ -> i != index }))
			return
		}
		val doomed = clipSelection.ifEmpty { return }
		selected = null
		commitClips(clips.filterIndexed { i, _ -> i !in doomed })
	}

	fun clear() {
		if (Keyframe.active) Keyframe.stop(EditorScreen())
		pendingFile = null
		previewFile = null
		play(false)
		selected = null
		selectedTitle = null
		selectedKey = null
		selectedBlur = null
		commit(Project())
	}

	val canFly: Boolean get() = Keyframe.previewing && Keyframe.settled && !waiting

	fun toggleFlying() {
		if (FreeCamera.fly != null) FreeCamera.stopFlying() else if (canFly) FreeCamera.startFlying(null)
		syncFlying()
	}

	fun grabMouse() {
		if (canFly) FreeCamera.grabMouse()
		syncFlying()
	}

	fun releaseMouse() {
		FreeCamera.releaseMouse()
		syncFlying()
	}

	private fun syncFlying() {
		flying = FreeCamera.fly != null
		steering = FreeCamera.steering
	}

	fun changeFlySpeed(steps: Float) {
		FreeCamera.changeSpeed(steps)
		flySpeed = FreeCamera.speed.toFloat()
	}

	fun addCameraKey() {
		val (index, offset) = locate(clips, playhead) ?: return
		val pose = FreeCamera.seen
		if (!canFly || pose == null) {
			Notifications.info("Keyframe", "Wait for the preview to catch up, then add the keyframe")
			return
		}
		val tick = clips[index].sourceTick(offset).coerceAtMost(clips[index].lastPlayable)
		val camera = clips[index].camera
		val player = FreeCamera.fly == null && camera.any { !it.player && it.tick < tick }
		val keys = withKey(camera, CameraKey(tick, pose, player))
		changeClip(index) { it.copy(camera = keys) }
		selectedKey = KeyRef(index, keys.indexOfFirst { it.tick == tick })
	}

	fun cameraKey(ref: KeyRef): CameraKey? = clips.getOrNull(ref.clip)?.camera?.getOrNull(ref.key)

	fun changeCameraKey(ref: KeyRef, change: (CameraKey) -> CameraKey) {
		val key = cameraKey(ref) ?: return
		val next = change(key)
		val keys = withKey(clips[ref.clip].camera.filterIndexed { i, _ -> i != ref.key }, next)
		changeClip(ref.clip) { it.copy(camera = keys) }
		selectedKey = KeyRef(ref.clip, keys.indexOf(next))
	}

	fun setKeyToView(ref: KeyRef) {
		val pose = FreeCamera.seen ?: return
		changeCameraKey(ref) { it.copy(pose = pose, player = false) }
	}

	fun keyTime(ref: KeyRef): Int? {
		val clip = clips.getOrNull(ref.clip) ?: return null
		val key = clip.camera.getOrNull(ref.key) ?: return null
		return startTime(clips, ref.clip) + clip.timelineOffset(key.tick)
	}

	fun jumpToKey(ref: KeyRef) {
		keyTime(ref)?.let(::seek)
	}

	private fun keyTimes(): List<Int> = clips.flatMapIndexed { index, clip ->
		clip.camera.indices.filter { clip.camera[it].tick in clip.start..clip.end }.mapNotNull { keyTime(KeyRef(index, it)) }
	}.sorted()

	fun previousKey() {
		keyTimes().lastOrNull { it < playhead }?.let(::seek)
	}

	fun nextKey() {
		keyTimes().firstOrNull { it > playhead }?.let(::seek)
	}

	fun clearCamera(index: Int) {
		if (selectedKey?.clip == index) selectedKey = null
		changeClip(index) { it.copy(camera = emptyList()) }
	}

	fun finishCameraEdit(before: List<TimelineClip>, ref: KeyRef?) {
		if (clips == before) return
		history.push(project.copy(clips = before))
		afterEdit()
		selectedKey = ref
	}

	fun moveClip(from: Int, slot: Int) {
		val next = move(clips, from, slot)
		selected = next.indexOfFirst { it === clips[from] }
		commitClips(next)
	}

	fun preview(next: List<TimelineClip>) {
		project = project.copy(clips = next)
	}

	fun finishTrim(before: List<TimelineClip>, index: Int, atEnd: Boolean) {
		if (clips == before) return
		history.push(project.copy(clips = before))
		afterEdit()
		seek(startTime(clips, index) + if (atEnd) clips[index].duration - 1 else 0)
	}

	fun undo() {
		project = history.undo(project) ?: return
		restored()
	}

	fun redo() {
		project = history.redo(project) ?: return
		restored()
	}

	private fun restored() {
		selected = null
		selectedTitle = null
		selectedKey = null
		selectedBlur = null
		afterEdit()
		refreshPreviewAtPlayhead()
	}

	private fun refreshPreviewAtPlayhead() {
		playbackSpeedAnchor = null
		val (index, file, tick) = target() ?: return release()
		val clip = clips[index]
		val samePreviewFrame = Keyframe.previewing && Keyframe.file == file && previewFile == file && Keyframe.tick == tick
		if (!samePreviewFrame) return seek(playhead)

		scrubbing = false
		detour = null
		frozen = false
		quietTicks = 0
		playingIndex = index
		playbackRate = clip.speed
		Keyframe.playing = playing && !scrubbing
		Keyframe.speed = speed
		Keyframe.playbackRate = 1f
		Keyframe.clipSpeed = clip.speed
		if (Keyframe.gameAudioMuted != clip.gameAudioMuted) LocalEvents.stopWorldSounds()
		Keyframe.gameAudioMuted = clip.gameAudioMuted
		Voice.volumes = clip.volumes
		Voice.playbackRate = Keyframe.audioPlaybackRate
	}

	private fun commitClips(next: List<TimelineClip>) = commit(project.copy(clips = next))

	private fun commit(next: Project, seekAfter: Boolean = true) {
		if (next == project) return
		// Invalidate queued decode callbacks before publishing a new project
		// snapshot. A stale preload must never restore clips from an older state.
		importGenerationId.incrementAndGet()
		ReplayPreloader.cancel()
		val removedFiles = clips.mapTo(LinkedHashSet()) { it.file } - next.clips.map { it.file }.toSet()
		if (next.clips.isEmpty() && clips.isNotEmpty()) {
			if (Keyframe.active) Keyframe.stop(EditorScreen())
			pendingFile = null
			previewFile = null
			PreviewTexture.close()
			play(false)
		}
		history.push(project)
		project = next
		marked = emptySet()
		removedFiles.forEach { fileName ->
			val file = Recorder.replayFile(fileName)
			if (previewFile == file || (Keyframe.active && Keyframe.file == file)) {
				if (Keyframe.active && Keyframe.file == file) Keyframe.stop(EditorScreen())
				if (previewFile == file) previewFile = null
				if (pendingFile == file) pendingFile = null
				PreviewTexture.close()
			}
			// The last timeline reference to this recording is gone: release its
			// decoded packets/audio, baked snapshots, and thumbnail strip data.
			ReplayPreloader.unload(listOf(file))
			ReplayCheckpointCache.invalidate(file)
			Thumbnails.forget(file)
		}
		afterEdit()
		if (seekAfter) refreshPreviewAtPlayhead()
	}

	private fun afterEdit() {
		canUndo = history.canUndo
		canRedo = history.canRedo
		save(projectFile, project)
	}

	private fun save(file: Path, value: Any) {
		try {
			Files.createDirectories(file.parent)
			val temporary = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
			try {
				Files.writeString(temporary, GSON.toJson(value))
				try {
					Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
				} catch (_: AtomicMoveNotSupportedException) {
					Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
				}
			} finally {
				Files.deleteIfExists(temporary)
			}
		} catch (e: IOException) {
			LOGGER.warn("Could not save {}", file, e)
		}
	}

	fun info(clip: TimelineClip): RecordingInfo? = scans[Recorder.replayFile(clip.file)]

	fun label(info: RecordingInfo): String = names[info.key] ?: names[takeKey(info)] ?: info.label

	private fun takeKey(info: RecordingInfo) = takeKey(info.fileName, (info.clip ?: info.clips.firstOrNull())?.start)

	private fun takeKey(fileName: String, start: Int?) = "$fileName@$start"

	fun nameTake(file: Path, start: Int, name: String) {
		val trimmed = name.trim().ifEmpty { return }
		load()
		names[takeKey(file.fileName.toString(), start)] = trimmed
		savePrefs()
	}

	fun label(clip: TimelineClip, index: Int): String {
		val info = info(clip) ?: return "Clip ${index + 1}"
		return label(info.splitClips().firstOrNull { part -> part.clip?.let { clip.start in it.start..it.end } == true } ?: info)
	}

	fun reveal(file: Path) {
		val os = System.getProperty("os.name").lowercase()
		val command = when {
			"win" in os -> listOf("explorer.exe", "/select,", file.toString())
			"mac" in os -> listOf("open", "-R", file.toString())
			else -> listOf(
				"dbus-send", "--session", "--print-reply", "--dest=org.freedesktop.FileManager1", "/org/freedesktop/FileManager1",
				"org.freedesktop.FileManager1.ShowItems", "array:string:${file.toUri()}", "string:",
			)
		}
		thread(name = "Keyframe Reveal", isDaemon = true) {
			val shown = try {
				val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
				process.waitFor() == 0 || "win" in os
			} catch (_: IOException) {
				false
			}
			if (!shown) NetworkUtils.browseLink(file.parent.toUri().toString())
		}
	}

	fun openFolder() {
		Files.createDirectories(keyframeDir)
		NetworkUtils.browseLink(keyframeDir.toUri().toString())
	}

	fun chooseExportFolder() {
		val client = Minecraft.getInstance()
		val initial = KeyframeConfig.outputFolder.ifBlank { Path.of(System.getProperty("user.home")).toString() }
		thread(name = "Keyframe Folder Picker", isDaemon = true) {
			val native = runCatching {
				val type = Class.forName("org.lwjgl.util.tinyfd.TinyFileDialogs")
				val method = type.getMethod("tinyfd_selectFolderDialog", String::class.java, String::class.java)
				true to (method.invoke(null, "Choose export folder", initial) as? String)
			}.getOrNull()
			val selectedPath = if (native != null) native.second else if (GraphicsEnvironment.isHeadless()) null else {
				val result = arrayOfNulls<String>(1)
				SwingUtilities.invokeAndWait {
					val chooser = JFileChooser(initial)
					chooser.dialogTitle = "Choose export folder"
					chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
					chooser.isAcceptAllFileFilterUsed = false
					if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) result[0] = chooser.selectedFile.absolutePath
				}
				result[0]
			}
			if (!selectedPath.isNullOrBlank()) client.execute {
				KeyframeConfig.outputFolder = Path.of(selectedPath).toAbsolutePath().normalize().toString()
				KeyframeConfig.save()
				Notifications.info("Keyframe", "Export folder updated")
			}
		}
	}

	fun openExportFolder() {
		try {
			val folder = KeyframeConfig.exportSettings().outputDir.toAbsolutePath().normalize()
			Files.createDirectories(folder)
			NetworkUtils.browseLink(folder.toUri().toString())
		} catch (e: Exception) {
			Notifications.error("Keyframe", hideHome("Could not open the export folder: ${e.message}"))
		}
	}

	fun rename(info: RecordingInfo, name: String) {
		val trimmed = name.trim()
		names.remove(takeKey(info))
		if (trimmed.isEmpty() || trimmed == info.label) names.remove(info.key) else names[info.key] = trimmed
		savePrefs()
	}

	private fun keepsFile(info: RecordingInfo): Boolean {
		val clip = info.clip ?: return false
		return scans[info.path]?.clips.orEmpty().any { it.start !in clip.start..clip.end }
	}

	fun clipsUsing(infos: List<RecordingInfo>): Int {
		val files = infos.filter { !keepsFile(it) }.mapTo(HashSet()) { it.fileName }
		return clips.count { it.file in files }
	}

	fun confirmDelete() {
		val doomed = deleting ?: return
		deleting = null
		picked = emptySet()
		doomed.forEach(::delete)
		savePrefs()
		seek(playhead)
	}

	private fun delete(info: RecordingInfo) {
		if (pendingFile == info.path) pendingFile = null
		if (previewFile == info.path) {
			previewFile = null
			if (Keyframe.active) Keyframe.stop(EditorScreen())
		}
		val keepFile = keepsFile(info)
		val client = Minecraft.getInstance()
		library = library - info
		names.remove(info.key)
		names.remove(takeKey(info))
		starred -= info.key
		if (!keepFile) {
			scans.remove(info.path)
			stamps.remove(info.path)
			Thumbnails.forget(info.path)
			history.forget(info.fileName)
			if (clipboard?.file == info.fileName) clipboard = null
			selected = null
			project = project.copy(clips = clips.filter { it.file != info.fileName })
			afterEdit()
		}
		thread(name = "Keyframe Clip Delete", isDaemon = true) {
			val failure = runCatching {
				if (keepFile) removeClip(info.path, info.clip!!) else {
					Files.deleteIfExists(info.path)
					Files.deleteIfExists(thumbnailFile(info.path))
					ReplayCheckpointCache.invalidate(info.path)
				}
			}.exceptionOrNull()
			if (failure != null) client.execute {
				LOGGER.warn("Could not delete {}", info.path, failure)
				Notifications.error("Keyframe", hideHome("Could not delete ${label(info)}: ${failure.message}"))
				scanLibrary()
			}
		}
	}

	private fun removeClip(path: Path, clip: Clip) {
		val file = scans.getValue(path)
		val span = clip.start..clip.end
		copyRecords(path, path, protocol()) {
			when (it.type) {
				ReplayFile.CLIP -> decodeClip(it.payload).let { stored -> maxOf(stored.start, file.firstTick) < clip.start || stored.end > clip.end }
				ReplayFile.MARKER -> maxOf(it.tick, file.firstTick) !in span
				else -> true
			}
		}
		Minecraft.getInstance().execute { scans[path] = file.withClips(file.clips.filter { it.start !in span }) }
	}

	fun updateTimelineHeightDp(value: Float) {
		timelineHeightDp = value.takeIf { it.isFinite() }?.coerceAtLeast(112f) ?: 270f
	}

	fun persistTimelineHeightDp() = savePrefs()

	fun updateLibraryWidthDp(value: Float) {
		libraryWidthDp = value.takeIf { it.isFinite() }?.coerceAtLeast(264f) ?: 0f
	}

	fun persistLibraryWidthDp() = savePrefs()

	private fun savePrefs() = save(prefsFile, EditorPrefs(names.toMap(), starred.toList(), projectName, timelineHeightDp, libraryWidthDp))

	private fun projectFileOf(name: String): Path = projectsDir.resolve("$name.json")

	private fun nameTaken(name: String) = projects.any { it.equals(name, ignoreCase = true) && !it.equals(projectName, ignoreCase = true) }

	fun openProject(name: String) {
		if (name == projectName) return
		switchProject(name, readProject(projectFileOf(name)))
	}

	fun newProject() {
		val name = generateSequence(1) { it + 1 }.map { if (it == 1) DEFAULT_PROJECT else "$DEFAULT_PROJECT $it" }.first { n -> projects.none { it.equals(n, ignoreCase = true) } }
		switchProject(name, Project())
	}

	fun renameProject(name: String) {
		val clean = name.filterNot { it in NAME_UNSAFE || it.isISOControl() }.trim().trimEnd('.')
		if (clean.isEmpty() || clean == projectName) return
		if (nameTaken(clean)) {
			Notifications.info("Keyframe", "There's already a project called $clean")
			return
		}
		try {
			Files.createDirectories(projectsDir)
			if (projectFile.exists()) Files.move(projectFile, projectFileOf(clean))
		} catch (e: IOException) {
			LOGGER.warn("Could not rename {}", projectFile, e)
			Notifications.error("Keyframe", hideHome("Could not rename the project: ${e.message}"))
			return
		}
		projectName = clean
		afterEdit()
		projects = listProjects()
		savePrefs()
	}

	fun deleteProject() {
		if (projectName == DEFAULT_PROJECT) return
		val deleted = projectName
		val file = projectFile
		val client = Minecraft.getInstance()
		thread(name = "Keyframe Project Delete", isDaemon = true) {
			val failure = runCatching { Files.deleteIfExists(file) }.exceptionOrNull()
			client.execute {
				if (projectName != deleted) return@execute
				if (failure != null) {
					LOGGER.warn("Could not delete project {}", deleted, failure)
					Notifications.error("Keyframe", hideHome("Could not delete the project $deleted: ${failure.message}"))
					return@execute
				}
				val remaining = listProjects()
				val nextName = remaining.firstOrNull() ?: DEFAULT_PROJECT
				switchProject(nextName, readProject(projectFileOf(nextName)))
				Notifications.info("Keyframe", "Deleted project $deleted")
			}
		}
	}

	private fun switchProject(name: String, next: Project) {
		stop()
		if (preloading) cancelPreload() else importGenerationId.incrementAndGet()
		ReplayPreloader.clear()
		ReplayPreloader.unload(clips.map { Recorder.replayFile(it.file) })
		ReplayCheckpointCache.clear()
		preloadFinishPending = false
		preloadProgress = null
		preloading = false
		menu = null
		selected = null
		selectedTitle = null
		selectedKey = null
		selectedBlur = null
		history.clear()
		projectName = name
		project = next
		afterEdit()
		projects = listProjects()
		savePrefs()
		seek(0)
	}

	private fun listProjects(): List<String> = try {
		if (!projectsDir.exists()) emptyList() else projectsDir.listDirectoryEntries("*.json").map { it.nameWithoutExtension }.sortedWith(String.CASE_INSENSITIVE_ORDER)
	} catch (e: IOException) {
		LOGGER.warn("Could not list projects", e)
		emptyList()
	}

	private fun readProject(file: Path): Project {
		if (!file.exists()) return Project()
		return try {
			val saved = (GSON.fromJson(Files.readString(file), Project::class.java) ?: return Project()).normalized()
			val present = saved.clips.filter { readable(Recorder.replayFile(it.file)) }
			if (present.size < saved.clips.size) Notifications.info("Keyframe", "Some clips were removed because their recordings are gone or from another version")
			saved.copy(clips = present)
		} catch (e: Exception) {
			LOGGER.warn("Could not read {}", file, e)
			Project()
		}
	}

	private fun migrateOldEdit() {
		val old = keyframeDir.resolve("edit.json")
		if (!old.exists() || projectsDir.exists()) return
		try {
			Files.createDirectories(projectsDir)
			Files.move(old, projectFileOf(DEFAULT_PROJECT))
		} catch (e: IOException) {
			LOGGER.warn("Could not move the saved edit into the projects folder", e)
		}
	}

	fun setFrame(width: Int, height: Int) {
		exportWidth = width
		exportHeight = height
		KeyframeConfig.width = width
		KeyframeConfig.height = height
		KeyframeConfig.save()
	}

	fun setFrameRate(fps: Int) {
		exportFps = fps
		KeyframeConfig.fps = fps
		KeyframeConfig.save()
	}

	private fun load() {
		exportWidth = KeyframeConfig.width
		exportHeight = KeyframeConfig.height
		exportFps = KeyframeConfig.frameRate
		val last = loadPrefs()
		if (projectLoaded) return
		projectLoaded = true
		migrateOldEdit()
		projects = listProjects()
		projectName = last?.takeIf { it in projects } ?: projects.firstOrNull() ?: DEFAULT_PROJECT
		project = readProject(projectFile)
	}

	fun savedName(recording: Path): String? =
		runCatching { GSON.fromJson(Files.readString(prefsFile), EditorPrefs::class.java)?.names?.get(recording.fileName.toString()) }.getOrNull()

	private fun loadPrefs(): String? {
		if (!prefsFile.exists()) return null
		return try {
			val prefs = GSON.fromJson(Files.readString(prefsFile), EditorPrefs::class.java) ?: return null
			names.clear()
			names.putAll(prefs.names)
			timelineHeightDp = prefs.timelineHeightDp.takeIf { it.isFinite() && it >= 112f }?.let { if (it == 220f) 270f else it } ?: 270f
			libraryWidthDp = prefs.libraryWidthDp.takeIf { it.isFinite() && it >= 264f } ?: 0f
			starred = prefs.starred.orEmpty().toSet()
			prefs.project
		} catch (e: Exception) {
			LOGGER.warn("Could not read the editor settings", e)
			null
		}
	}

	private fun probeEncoders() {
		val path = KeyframeConfig.ffmpegPath
		if (path == probedFfmpeg) return
		probedFfmpeg = path
		val mc = Minecraft.getInstance()
		thread(name = "Keyframe Encoders", isDaemon = true) {
			try {
				val supported = Ffmpeg.supportedEncoders(Ffmpeg.resolve(path, ffmpegInstallRoot))
				if (supported.isNotEmpty()) mc.execute { KeyframeConfig.limitEncoders(supported) }
			} catch (e: IOException) {
				LOGGER.warn("Could not check which encoders work", e)
				mc.execute { probedFfmpeg = null }
			}
		}
	}

	private fun scanLibrary() {
		scanning = true
		val mc = Minecraft.getInstance()
		val protocol = protocol()
		thread(name = "Keyframe Library", isDaemon = true) {
			val found = try {
				listOf(recordings, Recorder.clipsDirectory).flatMap { dir ->
					Files.createDirectories(dir)
					dir.listDirectoryEntries().filter { it.extension == ReplayFile.EXTENSION && Files.isRegularFile(it) }
				}.distinctBy(::canonicalRecordingPath)
					.sortedWith(compareBy(nullsLast(reverseOrder())) { recordedTime(it) })
			} catch (e: IOException) {
				LOGGER.warn("Could not list recordings", e)
				emptyList()
			}
			val uncached = found.filter { cachedScan(it) == null }
			val scanned = runCatching { scanRecordings(uncached, protocol) }.getOrElse { error ->
				LOGGER.warn("Could not scan recording batch", error)
				emptyList()
			}
			val metadata = uncached.zip(scanned).map { (path, info) -> Triple(path, stamp(path), info) }
			mc.execute {
				metadata.forEach { (path, fileStamp, info) ->
					scans[path] = info
					stamps[path] = fileStamp
					Thumbnails.forget(path)
				}
				library = libraryOf(found)
			}
			mc.execute {
				library = libraryOf(found)
				scanning = false
			}
		}
	}

	private fun stamp(path: Path) = listOf(path, thumbnailFile(path)).map {
		try {
			Files.getLastModifiedTime(it).toMillis() to Files.size(it)
		} catch (_: IOException) {
			null
		}
	}

	private fun cachedScan(path: Path) = scans[path]?.takeIf { stamps[path] == stamp(path) }

	private fun libraryOf(found: List<Path>) = deduplicateRecordingEntries(
		found.mapNotNull(scans::get).filter { it.playable }.flatMap { it.splitClips() },
	)
		.sortedWith(compareBy(nullsLast(reverseOrder())) { it.recordedAt })

	private fun readable(path: Path) = try {
		ReplayReader(path, protocol()).close()
		true
	} catch (_: IOException) {
		false
	}

	private fun protocol() = SharedConstants.getCurrentVersion().protocolVersion
}
