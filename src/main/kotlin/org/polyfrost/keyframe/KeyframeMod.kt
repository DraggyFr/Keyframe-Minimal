package org.polyfrost.keyframe

import net.fabricmc.api.ClientModInitializer
import org.polyfrost.keyframe.editor.Editor
import org.polyfrost.keyframe.editor.EditorExport
import org.polyfrost.keyframe.editor.stopRecordingAndName
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.recording.Highlights
import org.polyfrost.keyframe.recording.Recorder
import org.polyfrost.keyframe.recording.RecordingHud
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
import net.minecraft.client.gui.screens.TitleScreen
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
		ClientTickEvents.END_CLIENT_TICK.register {
			Editor.tick()
			EditorExport.tick()
		}
		ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
			if (screen is TitleScreen && KeyframeConfig.enabled) {
				val widgets = Screens.getButtons(screen)
				val realms = widgets.firstOrNull { it.message.string.contains("Realms", ignoreCase = true) }
				val realmsNotificationsButton = realms?.let { label ->
					widgets.asSequence()
						.filter { it !== label && it.width in 16..24 && it.height in 16..24 && kotlin.math.abs(it.y - label.y) <= 3 && it.x >= label.right }
						.minByOrNull { it.x }
				}
				val modsButton = widgets.firstOrNull { it.message.string.equals("Mods", ignoreCase = true) }
				val x = realmsNotificationsButton?.x ?: (realms?.right?.plus(4) ?: 4)
				// Keep the diamond on the Mods row; the old fixed offset placed
				// it over the Accessibility control on the lower row.
				val y = modsButton?.y ?: (realmsNotificationsButton?.let { it.y + 24 } ?: (realms?.bottom?.plus(4) ?: 4))
				widgets.add(
					Button.builder(Component.literal("◆").withStyle(ChatFormatting.AQUA)) { Editor.open() }
						.bounds(x, y, 20, 20)
						.tooltip(Tooltip.create(Component.literal("Open Keyframe")))
						.build()
				)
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
