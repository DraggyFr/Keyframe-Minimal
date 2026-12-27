@file:OptIn(org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi::class)

package org.polyfrost.keyframe.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import kotlin.math.abs

private data class BlurPreviewBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
	fun corners() = listOf(Offset(left, top), Offset(right, top), Offset(left, bottom), Offset(right, bottom))
}

private fun blurPreviewBox(blur: TimelineBlur) = BlurPreviewBox(
	(blur.x - blur.width / 2f).coerceIn(0f, 1f),
	(blur.y - blur.height / 2f).coerceIn(0f, 1f),
	(blur.x + blur.width / 2f).coerceIn(0f, 1f),
	(blur.y + blur.height / 2f).coerceIn(0f, 1f),
)

@Composable
internal fun BlurHandles(aspect: Float, modifier: Modifier = Modifier) {
	if (!Editor.live || !Keyframe.previewing || Editor.flying) return
	val accent = OneConfigTheme.accent
	Canvas(
		modifier.pointerInput(aspect) {
			awaitEachGesture {
				val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
				val width = size.width.toFloat().coerceAtLeast(1f)
				val height = size.height.toFloat().coerceAtLeast(1f)
				val start = Offset(down.position.x / width, down.position.y / height)
				val visible = Editor.blurs.indices.filter { index ->
					val blur = Editor.blurs[index]
					Editor.playhead >= blur.start && Editor.playhead < blur.end
				}
				val grab = 9.dp.toPx()
				val cornerIndex = visible.lastOrNull { candidate ->
					blurPreviewBox(Editor.blurs[candidate]).corners().any {
						abs(it.x - start.x) * width <= grab && abs(it.y - start.y) * height <= grab
					}
				}
				val resizeIndex = Editor.selectedBlur?.takeIf { selected ->
					selected in visible && blurPreviewBox(Editor.blurs[selected]).corners().any {
						abs(it.x - start.x) * width <= grab && abs(it.y - start.y) * height <= grab
					}
				}
				val index = resizeIndex ?: cornerIndex ?: visible.lastOrNull { candidate ->
					val box = blurPreviewBox(Editor.blurs[candidate])
					start.x in box.left..box.right && start.y in box.top..box.bottom
				} ?: return@awaitEachGesture
				down.consume()
				Editor.selectedBlur = index
				val before = Editor.blurs
				val blur = before.getOrNull(index) ?: return@awaitEachGesture
				val box = blurPreviewBox(blur)
				val resizing = resizeIndex != null || cornerIndex == index
				var moved = false
				drag(down.id) { change ->
					if (!moved && (change.position - down.position).getDistance() < 2.dp.toPx()) return@drag
					moved = true
					val at = Offset(change.position.x / width, change.position.y / height)
					val next = if (resizing) {
						blur.copy(
							width = (abs(at.x - (box.left + box.right) / 2f) * 2f).coerceIn(0.01f, 1f),
							height = (abs(at.y - (box.top + box.bottom) / 2f) * 2f).coerceIn(0.01f, 1f),
						).normalized()
					} else {
						blur.copy(
							x = (blur.x + at.x - start.x).coerceIn(blur.width / 2f, 1f - blur.width / 2f),
							y = (blur.y + at.y - start.y).coerceIn(blur.height / 2f, 1f - blur.height / 2f),
						).normalized()
					}
					Editor.previewBlurs(before.toMutableList().apply { set(index, next) })
					change.consume()
				}
				if (moved) Editor.finishBlurEdit(before)
			}
		},
	) {
		val selected = Editor.selectedBlur?.takeIf { it in Editor.blurs.indices } ?: return@Canvas
		val blur = Editor.blurs[selected]
		if (Editor.playhead !in blur.start until blur.end) return@Canvas
		val box = blurPreviewBox(blur)
		val left = box.left * size.width
		val top = box.top * size.height
		val boxWidth = (box.right - box.left) * size.width
		val boxHeight = (box.bottom - box.top) * size.height
		val line = 1.dp.toPx()
		val corner = 6.dp.toPx()
		drawRect(accent, Offset(left, top), Size(boxWidth, boxHeight), style = Stroke(line))
		box.corners().forEach {
			drawRect(accent, Offset(it.x * size.width - corner / 2f, it.y * size.height - corner / 2f), Size(corner, corner))
		}
	}
}
