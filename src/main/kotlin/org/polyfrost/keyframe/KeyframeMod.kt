package org.polyfrost.keyframe

import net.fabricmc.api.ClientModInitializer
import org.polyfrost.keyframe.editor.Editor
import org.polyfrost.keyframe.editor.EditorExport
import org.polyfrost.keyframe.editor.stopRecordingAndName
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.recording.Highlights
import org.polyfrost.keyframe.recording.Recorder
import org.polyfrost.keyframe.recording.RecordingHud
import org.polyfrost.keyframe.recording.ShadowReplay
import org.polyfrost.keyframe.recording.Thumbnails
import org.slf4j.LoggerFactory
//? if >=1.21.1 {
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component
//? if <26.2 {
import org.polyfrost.keyframe.compat.toggle
//?}
//? if >=1.21.1 <26.2 {
import org.polyfrost.keyframe.compat.screen
import org.polyfrost.keyframe.compat.setScreen
//?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
*///?}
//?}

object KeyframeMod : ClientModInitializer {
	const val MOD_ID: String = "keyframe"
	private val LOGGER = LoggerFactory.getLogger(MOD_ID)
	//? if >=1.21.4 {
	private var initialReloadObserved = false
	private var initialReloadCompleted = false
	private var initialReloadFailed = false
	private var initialReloadStartedAt = 0L
	private var initialReloadFailureLogged = false
	private var titleScreenCreated = false
	private var titleScreenRenderedAfterReload = false
	private var lastLoggedLoadFinished: Boolean? = null
	private var lastLoggedReloadState: String? = null
	private var lastLoggedScreen: String? = null
	private var startMenuRecordingNextTick = false
	private var startupReady = false
	private var configInitialized = false
	private var recordingHudRegistered = false
	private var menuRecordingStarted = false
	private var menuRecordingAttemptLogged = false
	//?} else {
	private var startupReady = true
	//?}

	@JvmStatic
	fun isStartupReady(): Boolean = startupReady

	//? if >=1.21.4 {
	@JvmStatic
	fun observeStartupState(client: Minecraft, pendingReload: java.util.concurrent.CompletableFuture<Void>?) {
		if (startupReady) return

		when {
			pendingReload != null -> {
				initialReloadObserved = true
				if (!pendingReload.isDone && initialReloadStartedAt == 0L) {
					initialReloadStartedAt = System.nanoTime()
					LOGGER.info("Minecraft initial resource reload started")
				}
				if (pendingReload.isDone && !pendingReload.isCompletedExceptionally && !pendingReload.isCancelled) {
					markInitialReloadComplete()
				} else if ((pendingReload.isCompletedExceptionally || pendingReload.isCancelled) && !initialReloadFailureLogged) {
					initialReloadFailed = true
					initialReloadFailureLogged = true
					LOGGER.error("Minecraft initial resource reload completed exceptionally or was cancelled")
				}
			}
			initialReloadObserved && !initialReloadFailed && !initialReloadCompleted -> markInitialReloadComplete()
		}

		val screenName = client.gui.screen()?.javaClass?.simpleName ?: "none"
		val reloadState = when {
			pendingReload == null -> "none"
			pendingReload.isDone -> if (pendingReload.isCompletedExceptionally || pendingReload.isCancelled) "failed" else "complete"
			else -> "active"
		}
		val loadFinished = client.isGameLoadFinished()
		if (loadFinished != lastLoggedLoadFinished || reloadState != lastLoggedReloadState || screenName != lastLoggedScreen) {
			LOGGER.info(
				"Minecraft startup state: loadFinished={}, reload={}, screen={}, titleCreated={}, titleRenderedAfterReload={}",
				loadFinished, reloadState, screenName, titleScreenCreated, titleScreenRenderedAfterReload,
			)
			lastLoggedLoadFinished = loadFinished
			lastLoggedReloadState = reloadState
			lastLoggedScreen = screenName
		}
	}

	private fun markInitialReloadComplete() {
		if (initialReloadCompleted || initialReloadFailed) return
		initialReloadCompleted = true
		val elapsedMs = if (initialReloadStartedAt == 0L) 0L else (System.nanoTime() - initialReloadStartedAt) / 1_000_000
		LOGGER.info("Minecraft initial resource reload completed in {} ms", elapsedMs)
	}

	@JvmStatic
	fun onTitleScreenCreated() {
		if (startupReady || titleScreenCreated) return
		titleScreenCreated = true
		LOGGER.info("Minecraft created the initial title screen")
	}

	@JvmStatic
	fun onTitleScreenRendered() {
		if (startupReady || !initialReloadCompleted || titleScreenRenderedAfterReload) return
		titleScreenRenderedAfterReload = true
		LOGGER.info("Minecraft rendered the title screen after its initial resource reload")
	}
	//?}

	override fun onInitializeClient() {
		//? if >=1.21.4 {
		// OneConfig initializes HUD/font resources. Wait for Minecraft's reload future
		// and a post-reload title-screen render, independent of RRLS's overlay.
		Channels.install()
		Highlights.register()
		//?} else {
		KeyframeConfig.preload()
		RecordingHud.register(KeyframeConfig.id) { Recorder.recording && !Recorder.paused }
		Channels.install()
		//? if >=1.21.1 {
		Highlights.register()
		//?}
		//?}
		//? if >=1.21.1 {
		ClientLifecycleEvents.CLIENT_STOPPING.register {
			Recorder.finish()
			Thumbnails.stop()
		}
		ClientTickEvents.START_CLIENT_TICK.register { client ->
			//? if >=1.21.4 {
			if (!startupReady && client.isGameLoadFinished() && initialReloadCompleted &&
				titleScreenRenderedAfterReload && client.gui.screen() is TitleScreen) {
				val configStartedAt = System.nanoTime()
				try {
					KeyframeConfig.preload()
					configInitialized = true
				} finally {
					LOGGER.info("Keyframe config preload took {} ms (initialized={})",
						(System.nanoTime() - configStartedAt) / 1_000_000, configInitialized)
				}

				val hudStartedAt = System.nanoTime()
				try {
					RecordingHud.register(KeyframeConfig.id) { Recorder.recording && !Recorder.paused }
					recordingHudRegistered = true
				} finally {
					LOGGER.info("Keyframe recording HUD registration took {} ms (registered={})",
						(System.nanoTime() - hudStartedAt) / 1_000_000, recordingHudRegistered)
				}

				startupReady = true
				startMenuRecordingNextTick = true
				LOGGER.info("Keyframe startup ready (config={}, recordingHud={})", configInitialized, recordingHudRegistered)
			}
			if (startupReady) {
				if (startMenuRecordingNextTick) startMenuRecordingNextTick = false
				else {
					val recordingStartedAt = if (menuRecordingAttemptLogged) 0L else System.nanoTime()
					Recorder.ensureMenuRecording()
					if (!menuRecordingAttemptLogged) {
						menuRecordingAttemptLogged = true
						LOGGER.info("Keyframe menu recording initialization took {} ms (started={})",
							(System.nanoTime() - recordingStartedAt) / 1_000_000, Recorder.writing)
					}
					if (!menuRecordingStarted && Recorder.writing) {
						menuRecordingStarted = true
						LOGGER.info("Keyframe menu recording is active")
					}
				}
			}
			//?} else {
			if (!startupReady && client.overlay == null) {
				KeyframeConfig.preload()
				RecordingHud.register(KeyframeConfig.id) { Recorder.recording && !Recorder.paused }
				startupReady = true
			}
			if (startupReady) Recorder.ensureMenuRecording()
			//?}
			//?} else {
			Recorder.ensureMenuRecording()
			//?}
		}
		ClientTickEvents.END_CLIENT_TICK.register { client ->
			//? if >=1.21.4
			if (!startupReady) return@register
			Editor.tick()
			EditorExport.tick()
			val activeScreen = client.gui.screen()
			if (activeScreen != null && activeScreen.javaClass.simpleName in setOf("JoinMultiplayerScreen", "MultiplayerScreen")) {
				Screens.getButtons(activeScreen).filterIsInstance<Button>()
					.firstOrNull { it.getMessage().getString().startsWith("Shadow Replay:") }
					?.setMessage(Component.literal(ShadowReplay.statusLabel()))
			}
		}
		ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
			//? if >=1.21.4 {
			if (screen is TitleScreen) {
				onTitleScreenCreated()
				ScreenEvents.afterRender(screen).register { renderedScreen, _, _, _, _ ->
					if (renderedScreen is TitleScreen) onTitleScreenRendered()
				}
			}
			//?}
			// RRLS can expose screens before Minecraft finishes its initial resource reload.
			// Do not let a screen callback read KeyframeConfig before OneConfig is ready.
			//? if >=1.21.4
			if (!startupReady) return@register
			if (screen.javaClass.simpleName in setOf("JoinMultiplayerScreen", "MultiplayerScreen")) {
				val widgets = Screens.getButtons(screen)
				val label = ShadowReplay.statusLabel()
				val font = Minecraft.getInstance().font
				val buttonWidth = listOf("Shadow Replay: ON", "Shadow Replay: OFF", "Shadow Replay: PAUSED")
					.maxOf { font.width(it) } + 16
				val buttonHeight = (widgets.filterIsInstance<Button>().firstOrNull { it.visible }?.height ?: 20)
					.coerceAtMost(screen.height.coerceAtLeast(1))
				val safeWidth = buttonWidth.coerceAtMost((screen.width - 8).coerceAtLeast(1))
				val right = (screen.width - safeWidth - 4).coerceAtLeast(0)
				val bottom = (screen.height - buttonHeight - 4).coerceAtLeast(0)
				var position: Pair<Int, Int>? = null
				var candidateY = bottom
				while (candidateY >= 4 && position == null) {
					var candidateX = right
					while (candidateX >= 4 && position == null) {
						val overlaps = widgets.any { other ->
							other.visible &&
								candidateX < other.x + other.width + 4 &&
								candidateX + safeWidth + 4 > other.x &&
								candidateY < other.y + other.height + 4 &&
								candidateY + buttonHeight + 4 > other.y
						}
						if (!overlaps) position = candidateX to candidateY
						candidateX -= safeWidth + 4
					}
					candidateY -= buttonHeight + 4
				}
				val (buttonX, buttonY) = position ?: (right to bottom)
				widgets.add(Button.builder(Component.literal(label)) {
					ShadowReplay.setEnabled(!KeyframeConfig.shadowReplay)
				}.bounds(buttonX, buttonY, safeWidth, buttonHeight)
					.tooltip(Tooltip.create(Component.literal("Toggle Shadow Replay only; full recording is unchanged.")))
					.build())
			}
			if (screen is PauseScreen && screen.showsPauseMenu() && (Recorder.writing || Keyframe.active)) {
				val widgets = Screens.getButtons(screen)
				val vanillaButtons = widgets.filterIsInstance<Button>()
				val vanillaRight = vanillaButtons.maxOfOrNull { it.x + it.width } ?: (screen.width / 2 + 100)
				val firstButtonY = vanillaButtons.minOfOrNull { it.y } ?: (screen.height / 4 + 24)
				val recording = Keyframe.active || Recorder.recording
				val paused = !Keyframe.active && Recorder.paused
				val buttonCount = if (recording) 3 else 1
				val rowWidth = buttonCount * 20 + (buttonCount - 1) * 4
				val maxX = (screen.width - rowWidth - 4).coerceAtLeast(4)
				val buttonX = (vanillaRight + 6).coerceIn(4, maxX)
				val buttonY = firstButtonY.coerceIn(4, (screen.height - 24).coerceAtLeast(4))
				fun add(index: Int, label: String, tooltip: String, action: () -> Unit) {
					widgets.add(Button.builder(Component.literal(label)) {
						Minecraft.getInstance().gui.setScreen(null)
						action()
					}.bounds(buttonX + index * 24, buttonY, 20, 20)
						.tooltip(Tooltip.create(Component.literal(tooltip))).build())
				}
				add(0, if (recording) "■" else "§c●", if (recording) "Stop Recording" else "Start Recording", if (recording) ::stopRecordingAndName else Recorder::toggle)
				if (recording) {
					add(1, if (paused) "▶" else "||", if (paused) "Resume Recording" else "Pause Recording", Recorder::togglePause)
					add(2, "✕", "Cancel Recording", Recorder::cancel)
				}
			}
		}
		//?}
	}
}
