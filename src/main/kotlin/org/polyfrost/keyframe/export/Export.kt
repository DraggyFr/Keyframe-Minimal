package org.polyfrost.keyframe.export

//? if >=1.21.1
import com.mojang.blaze3d.systems.RenderSystem
//? if <1.21.11
import org.polyfrost.keyframe.compat.GlDevice
//? if >=1.21.11 {
/*import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.buffers.GpuFence
*///?}
//? if >=26.2
//import com.mojang.blaze3d.textures.GpuTextureView
//? if >=1.21.1
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import com.mojang.blaze3d.platform.Window
import org.lwjgl.glfw.GLFW
import org.lwjgl.system.MemoryStack
import net.minecraft.util.TimeSource
import net.minecraft.Util
//? if >=1.21.11 <26.4 {
/*import net.minecraft.client.renderer.chunk.SectionRenderDispatcher
*///?}
import org.polyfrost.keyframe.KeyframeConfig
import org.polyfrost.keyframe.editor.EditorScreen
import org.polyfrost.keyframe.editor.EditorExport
import org.polyfrost.keyframe.compat.FENCE_NO_TIMEOUT
import org.polyfrost.keyframe.compat.backBufferProblem
import org.polyfrost.keyframe.compat.maxTextureSize
import org.polyfrost.keyframe.compat.realNanos
import org.polyfrost.keyframe.compat.resizeRenderTargets
import org.polyfrost.keyframe.compat.setTimeSource
//? if >=1.21.1 <1.21.11 {
import net.minecraft.client.gui.GuiGraphics
import org.polyfrost.keyframe.compat.popMatrix
import org.polyfrost.keyframe.compat.pushMatrix
import org.polyfrost.oneconfig.api.hud.v1.HudViewport
//?}
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.execute
import org.polyfrost.keyframe.compat.gameWindow
import org.polyfrost.keyframe.compat.hasRenderedAllSections
import org.polyfrost.keyframe.compat.open
import org.polyfrost.keyframe.compat.tickRateManager
*///?}
//? if <1.21.11 {
import org.polyfrost.keyframe.compat.GpuBuffer
import org.polyfrost.keyframe.compat.GpuFence
import org.polyfrost.keyframe.compat.colorTexture
//?}
//? if <26.1 {
//?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.hud
import org.polyfrost.keyframe.compat.mainRenderTarget
//?}
//? if >=1.21.1 <1.21.11 {
import org.polyfrost.keyframe.compat.init
//?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
import org.polyfrost.keyframe.compat.submit
*///?}
import org.polyfrost.keyframe.playback.FreeCamera
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.playback.Voice
import org.polyfrost.oneconfig.api.hud.v1.HudManager
import org.polyfrost.oneconfig.api.notifications.v1.Notifications
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.ceil

internal val ffmpegInstallRoot: Path get() = Minecraft.getInstance().gameDirectory.toPath().resolve("keyframe/ffmpeg")

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val MIN_NANOS_PER_TICK = 50_000_000L
private const val READBACK_SLOTS = 6
private const val WRITE_CHUNK = 1 shl 20
private const val CHUNK_WAIT_TIMEOUT = 250_000_000L
internal const val MAX_PRE_ROLL_TICKS = 40
private const val HEAP_HEADROOM = 128L shl 20

internal class TickSchedule(private val fps: Int) {
	private var residualTimesFps = 0L
	private var tickTimesFps = MIN_NANOS_PER_TICK * fps

	fun step(nanosPerTick: Long, speed: Float = 1f): Int {
		tickTimesFps = (maxOf(nanosPerTick, MIN_NANOS_PER_TICK) / speed.toDouble()).toLong() * fps
		residualTimesFps += NANOS_PER_SECOND
		val ticks = minOf(residualTimesFps / tickTimesFps, ceil(speed.toDouble()).toLong()).toInt()
		if (ticks == 0) return 0
		residualTimesFps = minOf(residualTimesFps - ticks * tickTimesFps, tickTimesFps - 1)
		return ticks
	}

	fun partial(): Float = residualTimesFps.toFloat() / tickTimesFps
}

internal fun frameNanos(frame: Long, fps: Int): Long = frame * NANOS_PER_SECOND / fps

internal fun audioSamples(frame: Long, fps: Int): Int =
	((frame + 1) * AUDIO_SAMPLE_RATE / fps - frame * AUDIO_SAMPLE_RATE / fps).toInt()

internal fun preRollFrames(startTick: Int, fps: Int): Int = minOf(startTick, MAX_PRE_ROLL_TICKS) * fps / 20

private val HOME = System.getProperty("user.home").orEmpty().trimEnd('/', '\\')

internal fun hideHome(text: String): String = if (HOME.length < 2) text else text.replace(HOME, "~", ignoreCase = true)

data class ExportProgressSnapshot(
	val frame: Int,
	val totalFrames: Int,
	val framesRendered: Int,
	val fps: Double,
	val etaSeconds: Int?,
	val message: String,
	val paused: Boolean,
	val complete: Boolean,
)

object Export {
	private val LOGGER = LoggerFactory.getLogger("Keyframe")
	private val READINESS_TIMEOUT = TimeUnit.SECONDS.toNanos(30)
	private val STATUS_INTERVAL = TimeUnit.MILLISECONDS.toNanos(500)
	private val sodium = FabricLoader.getInstance().isModLoaded("sodium")
	private val silenceBuffer = ByteBuffer.allocate(8192)

	private var session: Session? = null

	private var wasWindowed = false
	@Volatile
	private var fullscreenLocked = false

	@Volatile
	var busy = false
		private set

	@Volatile
	private var child: Process? = null

	@Volatile
	private var paused = false

	@Volatile
	private var pausedProgress: ExportProgressSnapshot? = null

	@Volatile
	private var capturingFrame = false

	@Volatile
	private var finalizingSession: Session? = null

	@Volatile
	private var startGeneration = 0L

	@Volatile
	private var lastProgress: ExportProgressSnapshot? = null

	@Volatile
	var lastOutput: Path? = null
		private set

	init {
		Runtime.getRuntime().addShutdownHook(Thread { child?.destroyForcibly() })
		//? if >=1.21.1
		ClientLifecycleEvents.CLIENT_STOPPING.register { cancel() }
	}

	@JvmStatic
	val active: Boolean get() = session != null

	@JvmStatic
	val isCapturingFrame: Boolean get() = capturingFrame

	val ticking: Boolean get() = session?.ticking == true

	var screenWidth = 0
		private set

	var screenHeight = 0
		private set

	private var renderTargetsOverridden = false
	@Volatile
	private var exportRenderPassActive = false
	private data class ExportRenderPassState(
		val width: Int,
		val height: Int,
		val guiWidth: Int,
		val guiHeight: Int,
		val guiScale: Double,
		val targetWidth: Int,
		val targetHeight: Int,
	)
	private var exportRenderPassState: ExportRenderPassState? = null

	@JvmStatic
	fun isExportRenderPassActive(): Boolean = exportRenderPassActive

	@JvmStatic
	fun isFullscreenLocked(): Boolean = fullscreenLocked

	@Volatile
	private var editorFullscreenHold = false

	private fun lockFullscreenForExport() {
		if (fullscreenLocked) return
		val mc = Minecraft.getInstance()
		val window = mc.window
		wasWindowed = !window.isFullscreen
		if (wasWindowed) {
			window.toggleFullScreen()
		}
		fullscreenLocked = true
	}

	@JvmStatic
	fun beginEditorExportFullscreen() {
		val mc = Minecraft.getInstance()
		val begin = Runnable {
			if (!fullscreenLocked) lockFullscreenForExport()
			editorFullscreenHold = true
		}
		if (RenderSystem.isOnRenderThread()) begin.run() else mc.execute(begin)
	}

	@JvmStatic
	fun endEditorExportFullscreen() {
		editorFullscreenHold = false
		restoreFullscreenAfterExport()
	}

	private fun restoreFullscreenAfterExport() {
		if (editorFullscreenHold) return
		val mc = Minecraft.getInstance()
		if (!RenderSystem.isOnRenderThread()) {
			mc.execute { restoreFullscreenAfterExport() }
			return
		}
		val restoreWindowed = wasWindowed
		wasWindowed = false
		fullscreenLocked = false
		if (restoreWindowed) {
			val window = mc.window
			if (window.isFullscreen) window.toggleFullScreen()
			synchronizeWindowForUi(resizeDisplay = true)
		}
	}

	private fun calculateWindowScale(window: Window, mc: Minecraft) {
		window.calculateScale(mc.options.guiScale().get(), mc.isEnforceUnicode)
	}

	private fun synchronizeWindowForUi(resizeDisplay: Boolean) {
		val mc = Minecraft.getInstance()
		val synchronize = Runnable {
			val window = mc.window
			val windowSize = MemoryStack.stackPush().use { stack ->
				val width = stack.mallocInt(1)
				val height = stack.mallocInt(1)
				GLFW.glfwGetWindowSize(window.window, width, height)
				width.get(0) to height.get(0)
			}
			val framebufferSize = MemoryStack.stackPush().use { stack ->
				val width = stack.mallocInt(1)
				val height = stack.mallocInt(1)
				GLFW.glfwGetFramebufferSize(window.window, width, height)
				width.get(0) to height.get(0)
			}
			if (windowSize.first <= 0 || windowSize.second <= 0 || framebufferSize.first <= 0 || framebufferSize.second <= 0) return@Runnable
			window.width = windowSize.first
			window.height = windowSize.second
			window.setWidth(framebufferSize.first)
			window.setHeight(framebufferSize.second)
			calculateWindowScale(window, mc)
			if (resizeDisplay) mc.resizeDisplay()
			val scaledWidth = window.guiScaledWidth
			val scaledHeight = window.guiScaledHeight
			if (scaledWidth > 0 && scaledHeight > 0) {
				(mc.screen as? EditorScreen)?.resize(mc, scaledWidth.coerceIn(1, 200000), scaledHeight.coerceIn(1, 200000))
			}
		}
		if (RenderSystem.isOnRenderThread()) synchronize.run() else mc.execute(synchronize)
	}


	/** Switch the complete Minecraft render surface to export-space dimensions. */
	@JvmStatic
	fun enterExportRenderPass() {
		val active = session ?: return
		if (exportRenderPassActive) return
		val mc = Minecraft.getInstance()
		val window = mc.window
		val target = mc.gameRenderer.mainRenderTarget().colorTexture!!
		val state = ExportRenderPassState(
			window.width,
			window.height,
			window.guiScaledWidth,
			window.guiScaledHeight,
			window.guiScale,
			target.getWidth(0),
			target.getHeight(0),
		)
		exportRenderPassState = state
		exportRenderPassActive = true
		try {
			window.width = active.settings.width
			window.height = active.settings.height
			calculateWindowScale(window, mc)
			if (state.targetWidth != active.settings.width || state.targetHeight != active.settings.height) {
				resizeRenderTargets(active.settings.width, active.settings.height)
			}
			RenderSystem.viewport(0, 0, active.settings.width, active.settings.height)
		} catch (failure: Throwable) {
			exportRenderPassActive = false
			exportRenderPassState = null
			window.width = state.width
			window.height = state.height
			window.guiScaledWidth = state.guiWidth
			window.guiScaledHeight = state.guiHeight
			window.guiScale = state.guiScale
			throw failure
		}
	}

	/** Restore the live GLFW surface before the backdrop and editor overlay draw. */
	@JvmStatic
	fun exitExportRenderPass() {
		if (!exportRenderPassActive) return
		val state = exportRenderPassState ?: run {
			exportRenderPassActive = false
			return
		}
		val mc = Minecraft.getInstance()
		val window = mc.window
		exportRenderPassActive = false
		exportRenderPassState = null
		// A resize callback may have arrived while export dimensions were active.
		window.refreshFramebufferSize()
		val liveWidth = window.width
		val liveHeight = window.height
		if (liveWidth > 0 && liveHeight > 0) {
			val target = mc.gameRenderer.mainRenderTarget().colorTexture!!
			if (target.getWidth(0) != liveWidth || target.getHeight(0) != liveHeight) {
				resizeRenderTargets(liveWidth, liveHeight)
			}
			if (liveWidth == state.width && liveHeight == state.height) {
				window.guiScaledWidth = state.guiWidth
				window.guiScaledHeight = state.guiHeight
				window.guiScale = state.guiScale
			} else {
				calculateWindowScale(window, mc)
			}
			RenderSystem.viewport(0, 0, liveWidth, liveHeight)
		}
		HudManager.viewport = null
		HudManager.invalidate()
	}
	private var exportGuiWidth = 0
	private var exportGuiHeight = 0

	@JvmStatic
	fun exportWidth(): Int = if (exportRenderPassActive) session?.settings?.width ?: 0 else 0

	@JvmStatic
	fun exportHeight(): Int = if (exportRenderPassActive) session?.settings?.height ?: 0 else 0

	// Window.calculateScale must always use the actual GLFW dimensions. Export
	// GUI scaling is applied only while drawing the encoded HUD.
	@JvmStatic
	@Suppress("UNUSED_PARAMETER")
	fun guiScale(guiScale: Int, height: Int): Int = guiScale

	@JvmStatic
	fun outputGuiScale(guiScale: Int, width: Int, height: Int, referenceHeight: Int, enforceUnicode: Boolean): Int {
		val limit = normalizedGuiScale(guiScale, height, referenceHeight)
		var scale = 1
		while (scale != limit && width / (scale + 1) >= 320 && height / (scale + 1) >= 240) scale++
		if (enforceUnicode && scale != 1 && scale % 2 != 0) scale--
		return scale.coerceAtLeast(1)
	}

	/**
	 * Refresh the editor layout without changing Window.width/height. Those
	 * fields always represent the live GLFW framebuffer, including during export.
	 */
	@JvmStatic
	fun restoreWindowForUi() {
		synchronizeWindowForUi(resizeDisplay = false)
	}

	fun start(settings: ExportSettings, totalFrames: Int, startTick: Int) {
		val useFullChromaH264 = settings.container in VideoEncoder.X264.codec.containers
		val exportSettings = if (useFullChromaH264) {
			settings.copy(encoder = VideoEncoder.X264, colorFormat = ColorFormat.YUV444, autoEncoder = false)
		} else settings
		val problem = if (busy) "an export is already running" else problem(exportSettings, totalFrames)
		if (problem != null) {
			report("Export failed: $problem")
			return
		}
		busy = true
		lockFullscreenForExport()
		paused = false
		pausedProgress = null
		capturingFrame = false
		finalizingSession = null
		val generationId = ++startGeneration
		lastOutput = null
		lastProgress = ExportProgressSnapshot(0, totalFrames, 0, 0.0, null, "Preparing...", false, false)

		val mc = Minecraft.getInstance()
		screenWidth = mc.window.width
		screenHeight = mc.window.height
		exportGuiWidth = mc.window.guiScaledWidth
		exportGuiHeight = mc.window.guiScaledHeight
		val nv12 = try {
			if (exportSettings.colorFormat == ColorFormat.YUV420) {
				Nv12Converter.create(exportSettings.width, exportSettings.height, mc.gameRenderer.mainRenderTarget().colorTexture!!)
			} else null
		} catch (e: Exception) {
			restoreFullscreenAfterExport()
			done("Export failed: ${e.message ?: e}")
			return
		} catch (e: OutOfMemoryError) {
			restoreFullscreenAfterExport()
			done("Export failed: not enough memory for ${settings.width}x${settings.height}")
			return
		}
		thread(name = "Keyframe Export", isDaemon = true) {
			try {
				val ffmpeg = Ffmpeg.resolve(exportSettings.ffmpegPath, ffmpegInstallRoot)
				val resolvedSettings = if (useFullChromaH264) exportSettings else exportSettings.withBestEncoder(ffmpeg)
				Files.createDirectories(resolvedSettings.outputDir)
				val gpuMotionBlur =
					//? if <1.21.11 {
					true
					//?} else {
					false
					//?}
				LOGGER.info("[Keyframe Export] using {} at {} FPS", resolvedSettings.encoder.ffmpegName, resolvedSettings.fps)
				val session = Session(resolvedSettings, totalFrames, startTick, ffmpeg, nv12, gpuMotionBlur)
				mc.execute {
					if (generationId == startGeneration && busy) begin(session)
					else discard(session)
				}
			} catch (e: Exception) {
				mc.execute {
					nv12?.close()
					if (generationId == startGeneration && busy) done("Export failed: ${e.message ?: e}")
				}
			} catch (e: OutOfMemoryError) {
				mc.execute {
					nv12?.close()
					if (generationId == startGeneration && busy) done("Export failed: not enough memory for ${settings.width}x${settings.height}")
				}
			}
		}
	}

	fun pause() {
		val active = session ?: return
		if (!busy || paused || active.finishingReadbacks) return
		pausedProgress = progressSnapshot()
		paused = true
		active.armed = false
		active.pendingTicks = 0
	}

	fun resume() {
		if (!busy || !paused) return
		paused = false
		pausedProgress = null
	}

	fun togglePause() {
		if (paused) resume() else pause()
	}

	fun isPaused(): Boolean = paused

	fun progressSnapshot(): ExportProgressSnapshot? {
		if (paused) return pausedProgress?.copy(message = "Paused", paused = true)
		val active = session
		if (active == null) return lastProgress?.takeIf { busy || it.complete }
		// captured counts complete output frames after motion-blur samples are collapsed.
		// Render-sample indices include pre-roll and extra blur samples, so they are
		// not a reliable output-frame progress cursor.
		val displayFrames = active.captured.coerceIn(0, active.totalFrames)
		val now = System.nanoTime()
		val elapsed = (now - active.firstCapture).coerceAtLeast(1L)
		val averageFps = if (active.firstCapture > 0L) active.captured * NANOS_PER_SECOND.toDouble() / elapsed else 0.0
		// Freeze the live FPS indicator once all output frames have been captured;
		// FFmpeg may still be encoding and muxing while the export shows 100%.
		val captureComplete = displayFrames >= active.totalFrames
		val fps = if (captureComplete || active.finishingReadbacks) 0.0 else active.recentFps.takeIf { it > 0.0 } ?: averageFps
		val eta = if (captureComplete || active.finishingReadbacks) 0 else if (fps > 0.0) ceil((active.totalFrames - displayFrames).coerceAtLeast(0) / fps).toInt() else null
		val message = when {
			active.frame < 0 -> "Preparing..."
			paused -> "Paused"
			active.finishingReadbacks -> "Flushing captured frames..."
			active.backpressured -> "Waiting for GPU readback..."
			active.waiting -> "Waiting for chunks at frame $displayFrames/${active.totalFrames}"
			else -> "Rendering..."
		}
		return ExportProgressSnapshot(displayFrames, active.totalFrames, displayFrames, fps, eta, message, paused, false)
	}

	private fun closeControls() {
		paused = false
		pausedProgress = null
	}

	@JvmStatic
	fun beginCaptureFrame() {
		capturingFrame = true
	}

	@JvmStatic
	fun endCaptureFrame() {
		capturingFrame = false
	}

	fun cancel() {
		startGeneration++
		val activeSession = session
		if (activeSession == null) {
			finalizingSession?.let {
				cancelFinalizing(it)
				return
			}
			val process = child
			child = null
			restoreFullscreenAfterExport()
			busy = false
			lastProgress = null
			lastOutput = null
			capturingFrame = false
			closeControls()
			process?.let { running ->
				thread(name = "Keyframe Cancel Process", isDaemon = true) { terminateProcess(running) }
			}
			return
		}
		activeSession.cancelled = true
		activeSession.writer.interrupt()
		restore(activeSession)
		finalizingSession = null
		child = null
		busy = false
		lastProgress = null
		lastOutput = null
		capturingFrame = false
		closeControls()
		thread(name = "Keyframe Cancel Export", isDaemon = true) {
			activeSession.writer.interrupt()
			terminateProcess(activeSession.process)
			if (activeSession.writer.isAlive) runCatching { activeSession.writer.join(2_000) }
			runCatching { deleteTemps(activeSession) }
			runCatching { Files.deleteIfExists(activeSession.log) }
		}
	}

	private fun cancelFinalizing(active: Session) {
		val alreadyPublished = synchronized(active) {
			if (active.completed) true else {
				active.cancelled = true
				false
			}
		}
		val mux = active.muxProcess
		if (finalizingSession === active) finalizingSession = null
		child = null
		busy = false
		lastProgress = null
		lastOutput = null
		capturingFrame = false
		closeControls()
		thread(name = "Keyframe Cancel Finalize", isDaemon = true) {
			if (alreadyPublished) {
				runCatching { Files.deleteIfExists(active.output) }
			} else {
				mux?.let(::terminateProcess)
				terminateProcess(active.process)
				active.writer.interrupt()
				if (active.writer.isAlive) runCatching { active.writer.join(2_000) }
				runCatching {
					deleteTemps(active)
					Files.deleteIfExists(active.output)
					Files.deleteIfExists(active.log)
				}
			}
		}
	}

	@JvmStatic
	fun beginFrame(): Int {
		val session = session ?: return 0
		enterExportRenderPass()
		val samples = session.settings.blurSamples.coerceAtLeast(1)
		val finalBlurSample = session.frame >= 0 && (samples == 1 || session.frame % samples == samples - 1)
		session.hudVisibleForFrame = finalBlurSample && session.settings.hud && FreeCamera.current == null
		session.handVisibleForFrame = finalBlurSample && session.settings.hand && FreeCamera.current == null
		// Offscreen export must continue while GLFW is unfocused (Alt+Tab).
		if (session.finishingReadbacks) {
			session.armed = true
			session.ticking = true
			return 0
		}
		if (paused) {
			session.armed = false
			session.pendingTicks = 0
			return 0
		}
		session.overlayCaptureAttempted = false
		session.overlayCaptureSucceeded = false
		val mc = Minecraft.getInstance()
		// Server transfers temporarily unload the client level. Keep the export
		// alive so ScreenReplay can capture the vanilla loading transition (or
		// a black loading frame) instead of aborting the export.

		// Keep Window.width/height tied to the real GLFW framebuffer. Only the
		// offscreen render targets are resized for the encoded video.
		val target = mc.gameRenderer.mainRenderTarget().colorTexture!!
		if (target.getWidth(0) != session.settings.width || target.getHeight(0) != session.settings.height) {
			renderTargetsOverridden = true
			resizeRenderTargets(session.settings.width, session.settings.height)
		}

		session.armed = true
		session.ticking = true
		session.readyBefore = ready()
		return (if (session.backpressured) 0 else session.pendingTicks).also { session.pendingTicks = 0 }
	}

	@JvmStatic
	fun endFrame() {
		exitExportRenderPass()
		val session = session ?: return
		if (!session.armed) return
		session.armed = false
		if (session.finishingReadbacks) finishReadbacks(session) else advance(session)
		// The last GPU readback can finish during the editor-overlay capture hook.
		// Restore fullscreen only after this frame has exited the export render
		// pass, so Compose receives the live window dimensions and scale.
		if (editorFullscreenHold && session.captured >= session.outputFrames) {
			EditorExport.onFinalFrameRendered()
		}
		if (this.session === session) refreshStatus(session)
	}

	private fun writeSilence(output: FileChannel?, samples: Int) {
		output ?: return
		val bytes = silenceBuffer.duplicate()
		var remaining = samples.toLong() * 2 * Float.SIZE_BYTES
		while (remaining > 0L) {
			bytes.clear()
			bytes.limit(minOf(bytes.capacity().toLong(), remaining).toInt())
			while (bytes.hasRemaining()) output.write(bytes)
			remaining -= bytes.limit()
		}
	}

	private fun advance(session: Session) {
		session.waiting = false
		if (session.frame < 0) {
			session.lastReady = System.nanoTime()
		} else {
			val ready = session.readyBefore && ready()
			if (!ready && !waitedOut(session)) {
				session.waiting = true
				return
			}

			try {
				val captured = when {
					session.overlayCaptureAttempted -> session.overlayCaptureSucceeded
					// The editor is rendered after this hook. Never fall back to a
					// post-screen framebuffer that may contain ExportStatusPanel.
					Minecraft.getInstance().screen is EditorScreen -> false
					else -> capture(session)
				}
				if (!captured) {
					session.backpressured = true
					session.pendingTicks = 0
					session.waiting = false
					return
				}
				session.backpressured = false
				if (!ready) session.frameWaitStarted = 0L
			} catch (e: Exception) {
				abort(session, e.message ?: e.toString())
				return
			}

			if (ready) {
				session.frameWaitStarted = 0L
				session.lastReady = System.nanoTime()
				session.warned = false
			}
		}

		if (session.settings.audio) {
			try {
				val samples = audioSamples(session.frame.toLong(), session.settings.renderFps)
				AudioCapture.render(samples, session.pcmOut.takeIf { session.frame >= 0 && !session.settings.muteGameAudio })
				if (session.frame >= 0 && session.settings.muteGameAudio) writeSilence(session.pcmOut, samples)
				Voice.render(samples, session.trackOut.takeIf { session.frame >= 0 })
			} catch (e: Exception) {
				abort(session, e.message ?: e.toString())
				return
			}

		}

		session.frame++
		if (session.frame >= session.renderFrames) {
			try {
				session.frozenFps = if (session.firstCapture > 0L) session.captured * NANOS_PER_SECOND.toDouble() / (System.nanoTime() - session.firstCapture).coerceAtLeast(1L) else 0.0
				GlDevice.createCommandEncoder().submit()
				session.finishingReadbacks = true
				session.ticking = true
				LOGGER.info("[Keyframe Export] render loop reached its end: {}/{} render samples; {}/{} output frames captured",
					session.frame, session.renderFrames, session.captured, session.outputFrames)
			} catch (e: Exception) {
				abort(session, e.message ?: e.toString())
			}
			return
		}

		session.pendingTicks = session.schedule.step(nanosPerTick(), if (session.frame >= 0) session.settings.speed else 1f)
		session.now = session.origin + frameNanos((session.frame - session.firstFrame).toLong(), session.settings.renderFps)
	}

	//? if >=1.21.11 <26.4 {
	/*@JvmStatic
	fun completeSyncTask(section: SectionRenderDispatcher.RenderSection) {
		section.lastRebuildTask?.isCompleted?.set(true)
	}
	*///?}

	@JvmStatic
	fun nanos(): Long = Util.getNanos()

	fun speed(): Float? = session?.let { if (it.frame >= 0) it.settings.speed else 1f }

	@JvmStatic
	fun fps(): Int = session?.settings?.renderFps ?: 0

	@JvmStatic
	fun discardsFrame(): Boolean {
		val session = session ?: return false
		return session.armed && session.frame >= 0 && !session.readyBefore && System.nanoTime() - session.lastReady < READINESS_TIMEOUT
	}

	@JvmStatic
	fun partialTick(): Float = session?.schedule?.partial() ?: 0f

	/**
	 * Capture the clean replay frame immediately before the editor screen is
	 * drawn. The centered export controls can then remain visible without
	 * becoming part of the encoded video.
	 */
	@JvmStatic
	fun captureBeforeEditorOverlay() {
		val active = session ?: return
		if (!active.armed || active.frame < 0 || active.finishingReadbacks || active.overlayCaptureAttempted) return
		active.overlayCaptureAttempted = true
		// Never fall back to a post-screen capture when the editor is visible.
		// Wait for chunks at this pre-overlay hook so the progress card cannot
		// be copied into the encoded MP4.
		val frameReady = active.readyBefore && ready()
		if (!frameReady && !waitedOut(active)) {
			active.waiting = true
			return
		}
		active.waiting = false
		try {
			active.overlayCaptureSucceeded = capture(active)
		} catch (e: Exception) {
			abort(active, e.message ?: e.toString())
		} finally {
			exitExportRenderPass()
		}
	}

	@JvmStatic
	// Keep Minecraft's normal window surface active during export. The centered
	// editor progress card is the only user-facing export UI; swapping in the
	// legacy preview texture hid that card behind a black status screen.
	fun acquireSurface(): Boolean = true

	fun titleSeconds(): Float? = session?.takeIf { it.frame >= 0 }?.let { it.frame.toFloat() / it.settings.renderFps }

	val titles: List<TitleSpan> get() = session?.settings?.titles.orEmpty()

	@JvmStatic
	fun renderHud(): Boolean {
		val active = session
		return active?.hudVisibleForFrame ?: (FreeCamera.current == null && (!Keyframe.previewing || KeyframeConfig.hud))
	}

	@JvmStatic
	fun renderHand(): Boolean {
		val active = session
		return active?.handVisibleForFrame ?: (FreeCamera.current == null && (!Keyframe.previewing || KeyframeConfig.hand))
	}

	//? if >=1.21.1 <1.21.11 {
	/**
	 * Render the encoded HUD using export-space GUI coordinates. The GLFW Window
	 * dimensions and its display projection remain untouched for the editor UI.
	 */
	@JvmStatic
	fun fitHud(graphics: GuiGraphics, extract: Runnable) {
		val active = session ?: return extract.run()
		val mc = Minecraft.getInstance()
		val window = mc.window
		// Anchor HUD transforms to the GUI dimensions captured when export began.
		// GLFW resize/minimize callbacks must not alter the encoded HUD layout.
		val liveWidth = exportGuiWidth
		val liveHeight = exportGuiHeight
		if (liveWidth <= 0 || liveHeight <= 0) return extract.run()

		val previousScale = window.guiScale
		val previousWidth = window.guiScaledWidth
		val previousHeight = window.guiScaledHeight
		val previousViewport = HudManager.viewport
		val scale = outputGuiScale(mc.options.guiScale().get(), active.settings.width, active.settings.height, screenHeight, mc.isEnforceUnicode)
		val exportGuiWidth = ceil(active.settings.width.toDouble() / scale).toInt().coerceAtLeast(1)
		val exportGuiHeight = ceil(active.settings.height.toDouble() / scale).toInt().coerceAtLeast(1)
		val scaleX = liveWidth.toFloat() / exportGuiWidth
		val scaleY = liveHeight.toFloat() / exportGuiHeight

		graphics.pose().pushMatrix()
		try {
			graphics.pose().scale(scaleX, scaleY, 1f)
			//? if >=1.21.11 {
			/*window.guiScale = scale
			*///?} else
			window.guiScale = scale.toDouble()
			window.guiScaledWidth = exportGuiWidth
			window.guiScaledHeight = exportGuiHeight
			HudManager.viewport = HudViewport(0f, 0f, exportGuiWidth.toFloat(), exportGuiHeight.toFloat(), scale.toFloat())
			extract.run()
		} finally {
			graphics.pose().popMatrix()
			window.guiScale = previousScale
			window.guiScaledWidth = previousWidth
			window.guiScaledHeight = previousHeight
			HudManager.viewport = previousViewport
		}
	}
	//?}

	private fun problem(settings: ExportSettings, totalFrames: Int): String? {
		val maxSize = maxTextureSize()
		return when {
			Minecraft.getInstance().level == null && !Keyframe.inMenu -> "no world is loaded"
			totalFrames <= 0 -> "nothing to export"
			settings.fps < 20 -> "the frame rate must be at least 20 fps, got ${settings.fps}"
			settings.width <= 0 || settings.height <= 0 -> "invalid size ${settings.width}x${settings.height}"
			settings.width % 2 != 0 || settings.height % 2 != 0 -> "width and height must be even, got ${settings.width}x${settings.height}"
			settings.width > maxSize || settings.height > maxSize -> "this GPU supports at most ${maxSize}x$maxSize, got ${settings.width}x${settings.height}"
			settings.width.toLong() * settings.height * 4 > Int.MAX_VALUE -> "${settings.width}x${settings.height} is too large to read back"
			freeHeap() < heapNeeded(settings) -> "not enough memory for ${settings.width}x${settings.height} (needs ${heapNeeded(settings) shr 20} MB, ${freeHeap() shr 20} MB free). Lower the resolution or give Minecraft more memory"
			else -> backBufferProblem(settings.width, settings.height) ?: formatProblem(settings.encoder, settings.container, settings.colorFormat)
		}
	}

	private fun freeHeap(): Long = Runtime.getRuntime().let { it.maxMemory() - it.totalMemory() + it.freeMemory() }

	private fun heapNeeded(settings: ExportSettings): Long = settings.width.toLong() * settings.height * 4 * 2 + HEAP_HEADROOM

	private fun begin(session: Session) {
		val mc = Minecraft.getInstance()
		if (mc.level == null && !Keyframe.inMenu) {
			discard(session)
			done("Export failed: the world was unloaded")
			return
		}

		val settings = session.settings
		try {
			val target = mc.gameRenderer.mainRenderTarget().colorTexture!!
			renderTargetsOverridden = target.getWidth(0) != settings.width || target.getHeight(0) != settings.height
			if (renderTargetsOverridden) resizeRenderTargets(settings.width, settings.height)
			repeat(READBACK_SLOTS) {
				session.slots += Readback(GlDevice.createBuffer(
					{ "Keyframe readback" },
					GpuBuffer.USAGE_MAP_READ or GpuBuffer.USAGE_COPY_DST,
					//? if >=1.21.11 {
					/*session.frameBytes.toLong(),
					*///?} else
					session.frameBytes,
				))
			}
			session.idle += session.slots
		} catch (e: RuntimeException) {
			LOGGER.warn("Could not allocate export targets", e)
			closeReadbacks(session)
			restoreSize()
			discard(session)
			done("Export failed: not enough GPU memory for ${settings.width}x${settings.height}")
			return
		}

		//? if >=1.21.11 {
		/*val fadeIn = mc.options.chunkSectionFadeInTime()
		session.fadeIn = fadeIn.get()
		fadeIn.set(0.0)
		*///?}

		session.origin = Util.getNanos()
		session.now = session.origin
		setTimeSource(TimeSource.NanoTimeSource { session.now })

		session.hudVisibleForFrame = session.settings.hud && FreeCamera.current == null
		session.handVisibleForFrame = session.settings.hand && FreeCamera.current == null
		session.lastReady = System.nanoTime()
		session.statusTime = session.lastReady
		session.startTime = session.lastReady
		session.writer.start()
		this.session = session
	}

	private fun refreshStatus(session: Session) {
		val now = System.nanoTime()
		val elapsed = now - session.statusTime
		if (elapsed < STATUS_INTERVAL) return
		val frames = session.captured - session.statusFrames
		session.recentFps = frames.coerceAtLeast(0) * NANOS_PER_SECOND.toDouble() / elapsed.coerceAtLeast(1L)

		session.statusTime = now
		session.statusFrames = session.captured
		session.totalReadbackNanos += session.readbackNanos
		session.totalFfmpegNanos += session.ffmpegNanos
		session.readbackNanos = 0
		session.ffmpegNanos = 0
	}

	private fun nanosPerTick(): Long {
		val tickRate = Minecraft.getInstance().level?.tickRateManager()
		return if (tickRate != null && tickRate.runsNormally()) tickRate.nanosecondsPerTick() else MIN_NANOS_PER_TICK
	}

	internal fun ready(): Boolean {
		if (Minecraft.getInstance().level == null) return true
		val levelRenderer = Minecraft.getInstance().levelRenderer
		if (!levelRenderer.hasRenderedAllSections()) return false
		if (sodium) return true
		//? if >=1.21.11 {
		/*return levelRenderer.visibleSections.none { section ->
			//? if >=26.4 {
			/*section.hasCompileTaskScheduled()
			*///?} else {
			val task = section.lastRebuildTask
			task != null && !task.isCompleted.get() && !task.isCancelled.get()
			//?}
		}
		*///?} else
		return true
	}

	private fun waitedOut(session: Session): Boolean {
		val now = System.nanoTime()
		if (session.frameWaitStarted == 0L) session.frameWaitStarted = now
		if (now - session.frameWaitStarted < CHUNK_WAIT_TIMEOUT) return false
		if (!session.warned) {
			LOGGER.warn("World chunks were not ready after {} ms at frame {}, capturing anyway", CHUNK_WAIT_TIMEOUT / 1_000_000, session.frame)
			session.warned = true
		}
		return true
	}

	private fun capture(session: Session): Boolean {
		val previousCaptureState = capturingFrame
		capturingFrame = true
		try {
			session.writeFailure?.let { throw it }
			val start = System.nanoTime()
			if (session.captured == 0) session.firstCapture = start
			reclaim(session)
			collect(session, 0)
			val sourceTexture = Minecraft.getInstance().gameRenderer.mainRenderTarget().colorTexture!!
			val frameSeconds = session.frame.toFloat() / session.settings.renderFps
			val texture = if (session.frame >= 0 && session.settings.blurs.isNotEmpty()) {
				PreviewBlurRenderer.applyTimelineBlurs(sourceTexture, session.settings.width, session.settings.height, frameSeconds, session.settings.blurs)
			} else sourceTexture
			val samples = session.settings.blurSamples.coerceAtLeast(1)
			val sampleIndex = session.frame % samples
			val needsReadback =
				//? if <1.21.11 {
				samples == 1 || sampleIndex == samples - 1
				//?} else {
				true
				//?}
			if (needsReadback && session.idle.isEmpty()) {
				session.readbackNanos += System.nanoTime() - start
				return false
			}
			val blurredTexture: Int? =
				//? if <1.21.11 {
				if (samples > 1) PreviewBlurRenderer.accumulateMotionBlur(
					texture,
					session.settings.width,
					session.settings.height,
					sampleIndex,
					samples,
					session.settings.shutter,
				) else null
				//?} else {
				null
				//?}
			if (samples > 1 && blurredTexture == null) {
				//? if <1.21.11 {
				session.readbackNanos += System.nanoTime() - start
				return true
				//?}
			}
			val slot = session.idle.removeFirst()
			val encoder = GlDevice.createCommandEncoder()
			if (session.nv12 != null) {
				if (blurredTexture == null) session.nv12.convert(texture, slot.buffer)
				else {
					//? if <1.21.11 {
					session.nv12.convertTextureId(blurredTexture, slot.buffer)
					//?} else {
					session.nv12.convert(texture, slot.buffer)
					//?}
				}
			} else if (blurredTexture != null) {
				//? if <1.21.11 {
				PreviewBlurRenderer.readAccumulation(slot.buffer, session.settings.width, session.settings.height)
				//?} else {
				encoder.copyTextureToBuffer(texture, slot.buffer, 0, Runnable {}, 0)
				//?}
			} else {
				//? if >=26.4 {
				/*encoder.copyTextureToBuffer(texture, slot.buffer, 0L, 0)
				*///?} elif >=1.21.11 {
				/*encoder.copyTextureToBuffer(texture, slot.buffer, 0L, Runnable {}, 0)
				*///?} else
				encoder.copyTextureToBuffer(texture, slot.buffer, 0, Runnable {}, 0)
			}
			slot.fence = encoder.createFence()
			session.inFlight.addLast(slot)
			session.readbackNanos += System.nanoTime() - start
			collect(session, 0)
			return true
		} finally {
			capturingFrame = previousCaptureState
		}
	}

	private fun collect(session: Session, blockingWaits: Int) {
		var waits = blockingWaits
		while (true) {
			val slot = session.inFlight.firstOrNull() ?: return
			val start = System.nanoTime()
			val fence = slot.fence!!
			if (!fence.awaitCompletion(if (waits-- > 0) FENCE_NO_TIMEOUT else 0L)) return
			val view = slot.buffer.map(true, false)
			slot.view = view
			slot.data = view.data()
			fence.close()
			slot.fence = null
			session.inFlight.removeFirst()
			session.queue.add(slot)
			session.captured++
			if (session.captured >= session.outputFrames && !editorFullscreenHold) {
				// Release the window lock as soon as the last rendered frame is
				// read back, not after FFmpeg's video encode/mux finalization.
				restoreFullscreenAfterExport()
			}
			session.readbackNanos += System.nanoTime() - start
		}
	}

	private fun finishReadbacks(session: Session) {
		if (this.session !== session) return
		try {
			session.writeFailure?.let { throw it }
			reclaim(session)
			collect(session, 0)
			// Do not block Minecraft's render thread waiting for GPU fences or
			// FFmpeg stdin. Poll until every frame has reached the writer thread.
			if (session.captured < session.outputFrames || session.writer.isAlive) return
			LOGGER.info("[Keyframe Export] capture/readback loop exited: {}/{} output frames; writer drained",
				session.captured, session.outputFrames)
			session.waiting = false
			session.backpressured = false
			finalizingSession = session
			restore(session)
			thread(name = "Keyframe Export", isDaemon = true) { encode(session) }
		} catch (e: Exception) {
			abort(session, e.message ?: e.toString())
		}
	}

	private fun reclaim(session: Session) {
		var slot = session.written.poll()
		while (slot != null) {
			slot.view!!.close()
			slot.view = null
			slot.data = null
			session.idle.addLast(slot)
			slot = session.written.poll()
		}
	}

	private fun writeFrames(session: Session) {
		val stdin = session.process.outputStream
		try {
			val chunk = ByteArray(WRITE_CHUNK)
			repeat(session.outputFrames) {
				val slot = session.queue.take()
				val data = slot.data!!.apply { clear() }
				while (data.hasRemaining()) {
					val length = minOf(chunk.size, data.remaining())
					data.get(chunk, 0, length)
					stdin.write(chunk, 0, length)
				}
				session.written.put(slot)
			}
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		} catch (e: IOException) {
			if (!session.cancelled) session.writeFailure = e
		} finally {
			// EOF flushes buffered FFmpeg filters/encoders, including after failure
			// or cancellation. Stdout/stderr are redirected directly to the log.
			try {
				stdin.close()
			} catch (e: IOException) {
				if (!session.cancelled && session.writeFailure == null) session.writeFailure = e
			}
		}
	}

	private fun encodeTimeoutSeconds(session: Session): Long =
		((session.totalFrames.toDouble() / session.settings.fps.coerceAtLeast(1) * 4.0).toLong() + 120L).coerceIn(120L, 1_800L)

	private fun awaitProcess(process: Process, timeoutSeconds: Long, stage: String): Int {
		if (process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) return process.exitValue()
		terminateProcess(process)
		throw IOException("ffmpeg timed out while $stage after $timeoutSeconds seconds")
	}

	private fun fitOversizedOutput(session: Session, timeoutSeconds: Long): Boolean {
		val maximumFileSizeMb = session.settings.maxFileSizeMb
		if (maximumFileSizeMb <= 0) return true
		val maximumFileSizeBytes = maximumFileSizeMb.toLong() * 1_000_000L
		var muxedBytes = Files.size(session.muxed)
		if (muxedBytes <= maximumFileSizeBytes) return true

		val durationSeconds = session.totalFrames.toDouble() / session.settings.fps
		if (!durationSeconds.isFinite() || durationSeconds <= 0.0) {
			throw IOException("cannot size-fit an export with an invalid duration")
		}
		val audioBitrateBps = if (session.settings.audio) {
			session.settings.audioKbps.toLong() * 1_000L * session.settings.audioStreams
		} else 0L
		var targetVideoBps = (
			maximumFileSizeBytes.toDouble() * 0.94 * 8.0 / durationSeconds - audioBitrateBps.toDouble()
		).toLong().coerceAtLeast(64_000L)
		val qsv = session.settings.encoder == VideoEncoder.QSV_H264 || session.settings.encoder == VideoEncoder.QSV_HEVC
		var useQsv = qsv
		var triedSoftwareFallback = false

		for (attempt in 0 until 5) {
			if (session.cancelled) return false
			Files.deleteIfExists(session.fitted)
			val command = Ffmpeg.sizeFitCommand(
				session.ffmpeg, session.muxed, session.fitted, targetVideoBps, session.settings, useQsv,
			)
			val process = synchronized(session) {
				if (session.cancelled) null else launch(command, session.log).also { session.muxProcess = it }
			} ?: return false
			try {
				process.outputStream.close()
				val exit = awaitProcess(process, timeoutSeconds, "fitting the output to its maximum file size")
				if (session.cancelled) return false
				if (exit != 0) {
					if (useQsv && !triedSoftwareFallback) {
						LOGGER.warn("[Keyframe Export] Quick Sync size-fit failed; retrying with libx264")
						useQsv = false
						triedSoftwareFallback = true
						targetVideoBps = (targetVideoBps * 0.85).toLong().coerceAtLeast(64_000L)
						continue
					}
					throw IOException("ffmpeg exited with code $exit while fitting the output to its maximum file size")
				}
				if (!Files.isRegularFile(session.fitted) || Files.size(session.fitted) <= 0L) {
					throw IOException("ffmpeg did not create a valid size-fitted output")
				}
				Files.move(session.fitted, session.muxed, StandardCopyOption.REPLACE_EXISTING)
				muxedBytes = Files.size(session.muxed)
				if (muxedBytes <= maximumFileSizeBytes) {
					LOGGER.info("[Keyframe Export] size-fit completed: {} bytes (limit {} bytes)", muxedBytes, maximumFileSizeBytes)
					return true
				}
				targetVideoBps = (
					targetVideoBps.toDouble() * maximumFileSizeBytes / muxedBytes * 0.88
				).toLong().coerceAtLeast(64_000L)
				LOGGER.warn(
					"[Keyframe Export] size-fit pass {} produced {} bytes above {}; retrying at {} bps",
					attempt + 1, muxedBytes, maximumFileSizeBytes, targetVideoBps,
				)
			} finally {
				synchronized(session) {
					if (session.muxProcess === process) session.muxProcess = null
				}
			}
		}
		if (muxedBytes > maximumFileSizeBytes) {
			throw IOException("could not fit the export under the configured $maximumFileSizeMb MB maximum after five size-fit passes")
		}
		return true
	}

	private fun encode(session: Session) {
		try {
			val timeoutSeconds = encodeTimeoutSeconds(session)
			// The writer closes stdin in its finally block immediately after the
			// final frame. Bound the join as well as both FFmpeg finalization waits.
			LOGGER.info("[Keyframe Export] waiting for frame writer to finish")
			session.writer.join(TimeUnit.SECONDS.toMillis(timeoutSeconds))
			if (session.writer.isAlive) {
				terminateProcess(session.process)
				session.writer.interrupt()
				throw IOException("the video frame writer did not finish after $timeoutSeconds seconds")
			}
			if (session.cancelled) return cancelFinalizing(session)
			LOGGER.info("[Keyframe Export] frame writer finished; waiting for video FFmpeg process exit")
			session.writeFailure?.let { failure ->
				terminateProcess(session.process)
				throw failure
			}
			// The writer owns stdin and closes it after the final frame.
			val videoExit = awaitProcess(session.process, timeoutSeconds, "encoding video")
			LOGGER.info("[Keyframe Export] video FFmpeg process exited with code {}", videoExit)
			if (session.cancelled) return cancelFinalizing(session)
			if (videoExit != 0) {
				failed(session, "ffmpeg exited with code $videoExit")
				return
			}

			session.pcmOut?.close()
			session.trackOut.values.forEach(FileChannel::close)
			val pcm = session.pcm.takeIf { session.settings.audio }
			val tracks = session.settings.tracks.mapNotNull { session.trackPcm[it] }
			LOGGER.info("[Keyframe Export] starting audio/video mux: audio={}, tracks={}", pcm != null, tracks.size)
			val mux = synchronized(session) {
				if (session.cancelled) null else launch(Ffmpeg.muxCommand(session.ffmpeg, session.video, pcm, session.settings, session.muxed, session.totalFrames, tracks), session.log)
					.also { session.muxProcess = it }
			} ?: return cancelFinalizing(session)
			mux.outputStream.close()
			LOGGER.info("[Keyframe Export] waiting for audio/video mux FFmpeg process exit")
			val muxExit = awaitProcess(mux, timeoutSeconds, "muxing the final output")
			LOGGER.info("[Keyframe Export] audio/video mux FFmpeg process exited with code {}", muxExit)
			session.muxProcess = null
			if (session.cancelled) return cancelFinalizing(session)
			if (muxExit != 0) {
				failed(session, "ffmpeg exited with code $muxExit")
				return
			}

			if (!fitOversizedOutput(session, timeoutSeconds)) return cancelFinalizing(session)

			val published = synchronized(session) {
				if (session.cancelled) false else {
					try {
						Files.move(session.muxed, session.output, StandardCopyOption.ATOMIC_MOVE)
					} catch (_: AtomicMoveNotSupportedException) {
						Files.move(session.muxed, session.output)
					}
					session.completed = true
					true
				}
			}
			if (!published) return cancelFinalizing(session)
			if (!Files.isRegularFile(session.output) || Files.size(session.output) <= 0L) {
				throw IOException("finalized output file is missing or empty")
			}
			LOGGER.info("[Keyframe Export] output saved: {} ({} bytes)", session.output, Files.size(session.output))
			lastOutput = session.output
			val duration = ((System.nanoTime() - session.firstCapture).coerceAtLeast(1L)).toDouble() / NANOS_PER_SECOND
			lastProgress = ExportProgressSnapshot(session.totalFrames, session.totalFrames, session.totalFrames, session.totalFrames / duration, 0, "Export Complete", false, true)
			val seconds = (session.endTime - session.startTime) / NANOS_PER_SECOND.toDouble()
			LOGGER.info(
				"Rendered {} frames in {} s, {} fps: readback {} ms, ffmpeg wait {} ms per frame",
				session.totalFrames,
				"%.1f".format(seconds),
				"%.1f".format(session.totalFrames / seconds),
				"%.1f".format(session.totalReadbackNanos / 1e6 / session.totalFrames),
				"%.1f".format(session.totalFfmpegNanos / 1e6 / session.totalFrames),
			)
			busy = false
			finalizingSession = null
			child = null
			closeControls()
			thread(name = "Keyframe Export Cleanup", isDaemon = true) {
				runCatching { deleteTemps(session) }
					.onFailure { LOGGER.debug("Could not clean export temporary files", it) }
			}
			LOGGER.info("Exported {}", session.output.fileName)
		} catch (e: IOException) {
			failed(session, e.message ?: e.toString())
		}
	}

	private fun abort(session: Session, reason: String) {
		stopWriter(session)
		restore(session)
		thread(name = "Keyframe Export", isDaemon = true) {
			terminateProcess(session.process)
			if (session.writer.isAlive) runCatching { session.writer.join(2_000) }
			failed(session, reason)
		}
	}

	private fun failed(session: Session, reason: String) {
		if (session.cancelled) return cancelFinalizing(session)
		val tail = logTail(session.log).takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
		runCatching { deleteTemps(session) }
		if (finalizingSession === session) finalizingSession = null
		child = null
		done("Export failed at frame ${session.frame}: $reason$tail.")
	}

	internal fun terminateProcess(process: Process) {
		// FFmpeg stdout/stderr are redirected to a log file; terminate all
		// descendants as well as the parent so cancellation cannot orphan them.
		val descendants = runCatching { process.toHandle().descendants().toList() }.getOrDefault(emptyList())
		descendants.forEach { handle -> runCatching { handle.destroy() } }
		runCatching { process.destroy() }
		val stopped = runCatching { process.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)
		if (!stopped || descendants.any { runCatching { it.isAlive }.getOrDefault(false) }) {
			descendants.forEach { handle -> runCatching { if (handle.isAlive) handle.destroyForcibly() } }
			runCatching { process.destroyForcibly() }
			runCatching { process.waitFor(2, TimeUnit.SECONDS) }
		}
		runCatching { process.outputStream.close() }
		runCatching { process.inputStream.close() }
		runCatching { process.errorStream.close() }
	}

	private fun stopWriter(session: Session) {
		session.writer.interrupt()
		session.process.destroy()
	}

	private fun discard(session: Session) {
		session.nv12?.close()
		session.writer.interrupt()
		thread(name = "Keyframe Discard Export", isDaemon = true) {
			terminateProcess(session.process)
			if (session.writer.isAlive) runCatching { session.writer.join(2_000) }
			runCatching { deleteTemps(session) }
		}
	}

	private fun deleteTemps(session: Session) {
		session.pcmOut?.close()
		session.trackOut.values.forEach(FileChannel::close)
		session.trackPcm.values.forEach(Files::deleteIfExists)
		Files.deleteIfExists(session.video)
		Files.deleteIfExists(session.pcm)
		Files.deleteIfExists(session.muxed)
		Files.deleteIfExists(session.fitted)
		Files.deleteIfExists(session.log)
		Files.deleteIfExists(session.tempDirectory)
	}

	private fun restore(session: Session) {
		capturingFrame = false
		closeControls()
		lastProgress = ExportProgressSnapshot(session.totalFrames, session.totalFrames, session.captured.coerceAtMost(session.totalFrames), 0.0, null, "Finalizing MP4...", false, false)
		session.armed = false
		session.ticking = false
		session.pendingTicks = 0
		session.overlayCaptureAttempted = false
		session.overlayCaptureSucceeded = false
		this.session = null
		val ahead = maxOf(session.now - realNanos(), 0L)
		setTimeSource(TimeSource.NanoTimeSource { realNanos() + ahead })
		//? if >=1.21.11
		//Minecraft.getInstance().options.chunkSectionFadeInTime().set(session.fadeIn)
		session.endTime = System.nanoTime()
		closeReadbacks(session)
		session.nv12?.close()
		try {
			restoreSize()
		} finally {
			restoreFullscreenAfterExport()
		}
	}

	private fun closeReadbacks(session: Session) {
		session.slots.forEach {
			it.view?.close()
			it.fence?.close()
			it.buffer.close()
		}
		session.slots.clear()
		session.inFlight.clear()
		session.idle.clear()
		session.queue.clear()
		session.written.clear()
	}

	private fun restoreSize() {
		val mc = Minecraft.getInstance()
		val window = mc.window
		val exportWidth = window.width
		val exportHeight = window.height
		//? if >=1.21.1 {
		window.refreshFramebufferSize()
		//?} else {
		/*val size = window.queryFramebufferSize()
		if (size.width() <= 0 || size.height() <= 0) return
		window.width = size.width()
		window.height = size.height()
		*///?}
		restoreWindowForUi()
		//? if >=26.1 || <1.21.1 {
		/*resizeRenderTargets(window.width, window.height)
		mc.resizeGui()
		*///?} else
		if (window.width > 0 && window.height > 0) {
			if (renderTargetsOverridden || window.width != exportWidth || window.height != exportHeight) {
				mc.resizeDisplay()
			}
			renderTargetsOverridden = false
		}
		HudManager.viewport = null
		HudManager.invalidate()
	}

	private fun launch(command: List<String>, log: Path): Process =
		ProcessBuilder(command)
			.redirectErrorStream(true)
			.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
			.start()
			.also { child = it }

	private fun logTail(log: Path): String =
		runCatching { Files.readString(log, StandardCharsets.ISO_8859_1).trim().takeLast(300).trimEnd('.') }.getOrDefault("")

	private fun done(message: String, notify: Boolean = true) {
		busy = false
		capturingFrame = false
		closeControls()
		if (notify) {
			lastOutput = null
			lastProgress = null
		}
		if (notify) report(message)
		restoreFullscreenAfterExport()
	}

	private fun report(raw: String) {
		val message = hideHome(raw)
		LOGGER.warn(message)
		Minecraft.getInstance().execute {
			Notifications.error("Keyframe", message)
		}
	}

	private class Readback(val buffer: GpuBuffer) {
		var fence: GpuFence? = null
		var view: AutoCloseable? = null
		var data: ByteBuffer? = null
	}

	private class Session(
		val settings: ExportSettings,
		val totalFrames: Int,
		startTick: Int,
		val ffmpeg: Path,
		val nv12: Nv12Converter?,
		gpuMotionBlur: Boolean,
	) {
		private val stem = run {
			val base = "keyframe-${Util.getFilenameFormattedDateTime()}"
			generateSequence(1) { it + 1 }
				.map { suffix -> if (suffix == 1) base else "$base-$suffix" }
				.first { candidate ->
					!Files.exists(settings.outputDir.resolve("$candidate.${settings.container.extension}"))
				}
		}
		val tempDirectory: Path = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "keyframe-export-")
		val video: Path = tempDirectory.resolve("$stem.tmp.mkv")
		val pcm: Path = tempDirectory.resolve("$stem.tmp.pcm")
		val muxed: Path = tempDirectory.resolve("$stem.muxed.tmp")
		val fitted: Path = tempDirectory.resolve("$stem.fitted.tmp")
		val log: Path = tempDirectory.resolve("$stem.log")
		val output: Path = settings.outputDir.resolve("$stem.${settings.container.extension}")

		val pcmOut: FileChannel? = if (settings.audio) FileChannel.open(pcm, StandardOpenOption.CREATE, StandardOpenOption.WRITE) else null
		val trackPcm: Map<String, Path> = if (settings.audio) settings.tracks.withIndex().associate { (i, track) -> track to tempDirectory.resolve("$stem.tmp.$i.pcm") } else emptyMap()
		val trackOut: Map<String, FileChannel> = trackPcm.mapValues { FileChannel.open(it.value, StandardOpenOption.CREATE, StandardOpenOption.WRITE) }
		val frameBytes = if (nv12 != null) settings.width * settings.height * 3 / 2 else settings.width * settings.height * 4
		private val videoSettings = settings.copy(blurSamples = if (gpuMotionBlur) 1 else settings.blurSamples)
		val process = launch(Ffmpeg.videoCommand(ffmpeg, videoSettings, video, nv12 != null, totalFrames), log)
		val idle = ArrayDeque<Readback>()
		val inFlight = ArrayDeque<Readback>()
		val slots = mutableListOf<Readback>()
		val queue = ArrayBlockingQueue<Readback>(READBACK_SLOTS)
		val written = ArrayBlockingQueue<Readback>(READBACK_SLOTS)
		val writer = thread(start = false, name = "Keyframe Encoder", isDaemon = true) { writeFrames(this) }

		@Volatile
		var writeFailure: IOException? = null

		@Volatile
		var muxProcess: Process? = null

		@Volatile
		var cancelled = false

		var completed = false

		val schedule = TickSchedule(settings.renderFps)
		val renderFrames = totalFrames * settings.blurSamples
		val outputFrames = totalFrames
		val firstFrame = -preRollFrames(startTick, settings.renderFps)
		var frame = firstFrame
		var pendingTicks = 0
		var backpressured = false
		var overlayCaptureAttempted = false
		var overlayCaptureSucceeded = false
		var finishingReadbacks = false
		var origin = 0L

		@Volatile
		var now = 0L

		@Volatile
		var hudVisibleForFrame = settings.hud

		@Volatile
		var handVisibleForFrame = settings.hand

		var armed = false
		var ticking = false
		var readyBefore = false
		var lastReady = 0L
		var frameWaitStarted = 0L
		var frozenFps = 0.0
		var warned = false
		var fadeIn = 0.0

		var startTime = 0L
		var endTime = 0L
		var waiting = false
		var captured = 0
		var firstCapture = 0L
		var recentFps = 0.0
		var statusTime = 0L
		var statusFrames = 0
		var readbackNanos = 0L
		var totalReadbackNanos = 0L
		var totalFfmpegNanos = 0L
		var ffmpegNanos = 0L
	}
}
