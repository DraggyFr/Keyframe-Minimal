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
//? if >=1.21.1 {
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractStringWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.network.chat.Component
import net.minecraft.ChatFormatting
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

	override fun onInitializeClient() {
		KeyframeConfig.preload()
		RecordingHud.register(KeyframeConfig.id) { Recorder.recording && !Recorder.paused }
		Channels.install()
		//? if >=1.21.1 {
		Highlights.register()
		ClientLifecycleEvents.CLIENT_STOPPING.register {
			Recorder.finish()
			Thumbnails.stop()
		}
		ClientTickEvents.START_CLIENT_TICK.register {
			Recorder.ensureMenuRecording()
		}
		ClientTickEvents.END_CLIENT_TICK.register { client ->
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
				val menu = widgets.filter { it !is AbstractStringWidget }
				val right = menu.maxOfOrNull { it.right } ?: return@register
				val rows = menu.filter { it.right == right }.map { it.y }.distinct().sorted()
				val recording = Keyframe.active || Recorder.recording
				val paused = !Keyframe.active && Recorder.paused
				val y = rows[if (rows.size >= 4) 1 else 0]
				fun add(index: Int, label: String, tooltip: String, action: () -> Unit) {
					widgets.add(Button.builder(Component.literal(label)) {
						Minecraft.getInstance().gui.setScreen(null)
						action()
					}.bounds(right + 4 + index * 24, y, 20, 20).tooltip(Tooltip.create(Component.literal(tooltip))).build())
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
