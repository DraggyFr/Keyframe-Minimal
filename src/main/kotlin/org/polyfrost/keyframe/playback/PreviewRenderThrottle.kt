package org.polyfrost.keyframe.playback

import org.polyfrost.keyframe.editor.Editor

private const val PREVIEW_FRAME_INTERVAL_NANOS = 1_000_000_000L / 60L

/**
 * Limits only the replay preview's expensive 3D world pass. GUI composition,
 * timeline interaction, and normal non-replay rendering remain uncapped.
 */
object PreviewRenderThrottle {
	private var lastRenderNanos = 0L
	private var lastReplayTick = Int.MIN_VALUE
	private var lastPlayhead = Int.MIN_VALUE
	private var lastCamera: org.polyfrost.keyframe.editor.CameraPose? = null

	@JvmStatic
	fun shouldRenderWorld(): Boolean {
		if (!Keyframe.previewing) {
			lastRenderNanos = 0L
			lastReplayTick = Int.MIN_VALUE
			lastPlayhead = Int.MIN_VALUE
			lastCamera = null
			return true
		}

		val now = System.nanoTime()
		val tick = Keyframe.tick
		val playhead = Editor.playhead
		val camera = FreeCamera.current
		val changed = tick != lastReplayTick || playhead != lastPlayhead || camera != lastCamera
		val moving = Keyframe.playing || Editor.playing || FreeCamera.steering || FreeCamera.held.isNotEmpty()

		// Once a paused frame is current, keep displaying its framebuffer without
		// invoking the 3D renderer again until replay or camera state changes.
		if (!moving && !changed && lastRenderNanos != 0L) return false
		if (lastRenderNanos != 0L && now - lastRenderNanos < PREVIEW_FRAME_INTERVAL_NANOS) return false

		lastRenderNanos = now
		lastReplayTick = tick
		lastPlayhead = playhead
		lastCamera = camera
		return true
	}
}
