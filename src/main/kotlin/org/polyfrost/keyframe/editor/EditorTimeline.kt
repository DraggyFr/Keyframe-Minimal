@file:OptIn(ExperimentalOneConfigUiApi::class, ExperimentalComposeUiApi::class)

package org.polyfrost.keyframe.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.minecraft.client.Minecraft
import org.polyfrost.keyframe.KeyframeConfig
import org.polyfrost.compose.backend.asComposeImageBitmap
import org.polyfrost.compose.render.PolyBitmap
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.tick
*///?}
//? if <1.21.11 {
import org.polyfrost.keyframe.compat.hasAltDown
import org.polyfrost.keyframe.compat.hasControlDown
import org.polyfrost.keyframe.compat.hasShiftDown
//?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.screen
//?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
*///?}
import org.polyfrost.keyframe.recording.Clip
import org.polyfrost.keyframe.recording.RecordingInfo
import org.polyfrost.keyframe.recording.Thumbnail
import org.polyfrost.keyframe.recording.Thumbnails
import org.polyfrost.keyframe.recording.thumbnailOrLatest
import org.polyfrost.keyframe.recording.activityPeak
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import org.polyfrost.oneconfig.api.ui.v1.theme.concentric
import kotlin.math.abs
import kotlin.math.ceil

private val RULER_HEIGHT = 16.dp
private val TITLE_LANE = 22.dp
private val BLUR_LANE = 22.dp
private val CAMERA_LANE = 16.dp
private val KEY_SIZE = 9.dp
private val KEY_GRAB = 6.dp
private val CLIP_GAP = 5.dp
private val GRIP_HEIGHT = 22.dp
private val MENU_FLOOR = 2.dp
private val HIGHLIGHT_WIDTH = 2.dp
private val HIGHLIGHT_HEIGHT = 8.dp
private val ACTIVITY_STEP = 3.dp
private val RULER_LABEL_GAP = 64.dp
private val TICK_MARK_GAP = 4.dp
private const val ACTIVITY_HEIGHT = 0.7f
private const val ACTIVITY_OVER_THUMBNAILS = 0.35f
private const val SELECT_MILLIS = 150
private const val WHEEL_ZOOM = 1.25f
private const val WHEEL_DISTANCE = 4f
private const val WHEEL_HORIZONTAL_BOOST = 4f
private const val THUMBNAIL_CACHE = 256
private val EDGE_GRAB = 6.dp
private val LABEL_MIN_WIDTH = 64.dp
private const val DRAG_SLOP = 4f
private val TITLE_COLOR = Color(0xFF8E6BD8)
private val RULER_SECONDS = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800)

internal sealed interface Hit {
	data object Ruler : Hit
	data class Edge(val index: Int, val atEnd: Boolean) : Hit
	data class Grip(val index: Int) : Hit
	data class Body(val index: Int) : Hit
	data class Title(val index: Int) : Hit
	data class TitleEdge(val index: Int, val atEnd: Boolean) : Hit
	data class Blur(val index: Int) : Hit
	data class BlurEdge(val index: Int, val atEnd: Boolean) : Hit
	data class CameraKey(val ref: KeyRef) : Hit
	data class Audio(val index: Int) : Hit
	data class AudioEdge(val index: Int, val atEnd: Boolean) : Hit
	data object AudioLane : Hit
}

private val Hit.clip: Int?
	get() = when (this) {
		is Hit.Body -> index
		is Hit.Grip -> index
		is Hit.Edge -> index
		is Hit.CameraKey -> ref.clip
		else -> null
	}

private val Hit.title: Int?
	get() = when (this) {
		is Hit.Title -> index
		is Hit.TitleEdge -> index
		else -> null
	}

private val Hit.blur: Int?
	get() = when (this) {
		is Hit.Blur -> index
		is Hit.BlurEdge -> index
		else -> null
	}

private fun cursor(hit: Hit): PointerIcon = when {
	Editor.blade && hit is Hit.Body -> PointerIcon.Crosshair
	hit is Hit.Edge || hit is Hit.TitleEdge || hit is Hit.BlurEdge || hit is Hit.AudioEdge -> PointerIcon.Crosshair
	hit is Hit.Grip || hit is Hit.Title || hit is Hit.Blur || hit is Hit.CameraKey || hit is Hit.Audio -> PointerIcon.Hand
	else -> PointerIcon.Default
}

internal class Layout(
	val clips: List<TimelineClip>,
	val titles: List<TimelineTitle>,
	val blurs: List<TimelineBlur>,
	val audio: List<TimelineAudioClip>,
	val pixelsPerTick: Float,
	val rulerHeight: Float,
	val titleHeight: Float,
	val blurHeight: Float,
	val cameraHeight: Float,
	val edgeGrab: Float,
	val gripHeight: Float,
	val keyGrab: Float,
	val trackHeight: Float,
	val audioHeight: Float,
) {
	val starts: IntArray = starts(clips)
	val blurTop: Float get() = rulerHeight + titleHeight
	val cameraTop: Float get() = blurTop + blurHeight
	val clipTop: Float get() = cameraTop + cameraHeight
	val audioTop: Float get() = maxOf(clipTop + 8f, trackHeight - audioHeight)
	val videoBottom: Float get() = audioTop

	fun keyX(clip: Int, tick: Int): Float = (starts[clip] + clips[clip].timelineOffset(tick)) * pixelsPerTick

	fun left(index: Int): Float = starts[index] * pixelsPerTick

	fun right(index: Int): Float = (starts[index] + clips[index].duration) * pixelsPerTick

	fun audioLeft(index: Int): Float = audio[index].start * pixelsPerTick

	fun audioRight(index: Int): Float = audio[index].end * pixelsPerTick

	fun timeAt(x: Float): Int = (x / pixelsPerTick).toInt()

	fun snapTime(tick: Int, excludedClip: Int? = null, excludedAudio: Int? = null): Int {
		if (!Editor.magnet) return tick
		val targets = ArrayList<Int>(clips.size * 2 + titles.size * 2 + blurs.size * 2 + 1)
		targets += Editor.playhead
		clips.forEachIndexed { index, clip ->
			if (index != excludedClip) {
				targets += starts[index]
				targets += starts[index] + clip.duration
			}
		}
		titles.forEach { targets += it.start; targets += it.end }
		blurs.forEach { targets += it.start; targets += it.end }
		audio.forEachIndexed { index, clip -> if (index != excludedAudio) { targets += clip.start; targets += clip.end } }
		val nearest = targets.minByOrNull { abs(it - tick) } ?: return tick
		return nearest.takeIf { abs(it - tick) <= 2 } ?: tick
	}

	fun cutX(position: Offset): Float? {
		val index = (hit(position) as? Hit.Body)?.index ?: return null
		val clip = clips[index]
		val cut = clip.sourceTick(timeAt(position.x) - starts[index])
		return if (cut > clip.start && cut < clip.end) keyX(index, cut) else null
	}

	fun hit(position: Offset): Hit {
		if (position.y < rulerHeight) return Hit.Ruler
		if (position.y >= audioTop) {
			for (index in audio.indices.reversed()) {
				val left = audioLeft(index)
				val right = audioRight(index)
				if (position.x !in left..right) continue
				return edgeHit(left, right, position.x)?.let { Hit.AudioEdge(index, it) } ?: Hit.Audio(index)
			}
			return Hit.AudioLane
		}
		if (position.y >= cameraTop && position.y < clipTop) {
			var best: Hit.CameraKey? = null
			var bestDistance = keyGrab
			clips.forEachIndexed { clip, timelineClip ->
				timelineClip.camera.forEachIndexed { key, cameraKey ->
					if (cameraKey.tick !in timelineClip.start..timelineClip.end) return@forEachIndexed
					val distance = abs(keyX(clip, cameraKey.tick) - position.x)
					if (distance <= bestDistance) {
						bestDistance = distance
						best = Hit.CameraKey(KeyRef(clip, key))
					}
				}
			}
			return best ?: Hit.Ruler
		}
		if (position.y >= blurTop && position.y < cameraTop) {
			for (index in blurs.indices.reversed()) {
				val left = blurs[index].start * pixelsPerTick
				val right = blurs[index].end * pixelsPerTick
				if (position.x !in left..right) continue
				return edgeHit(left, right, position.x)?.let { Hit.BlurEdge(index, it) } ?: Hit.Blur(index)
			}
			return Hit.Ruler
		}
		if (position.y < blurTop) {
			for (index in titles.indices.reversed()) {
				val left = titles[index].start * pixelsPerTick
				val right = titles[index].end * pixelsPerTick
				if (position.x !in left..right) continue
				return edgeHit(left, right, position.x)?.let { Hit.TitleEdge(index, it) } ?: Hit.Title(index)
			}
			return Hit.Ruler
		}
		for (index in clips.indices.reversed()) {
			val left = left(index)
			val right = right(index)
			if (position.x !in left..right) continue
			edgeHit(left, right, position.x)?.let { return Hit.Edge(index, it) }
			return if (position.y < clipTop + gripHeight) Hit.Grip(index) else Hit.Body(index)
		}
		return Hit.Ruler
	}

	private fun edgeHit(left: Float, right: Float, x: Float): Boolean? {
		val grab = minOf(edgeGrab, (right - left) / 3)
		return when {
			x - left < grab -> false
			right - x < grab -> true
			else -> null
		}
	}

	fun slotAt(x: Float): Int = dropSlot(clips.indices.map { (left(it) + right(it)) / 2 }, x)
}

internal object ThumbnailImages {
	private val images = object : LinkedHashMap<Thumbnail, ImageBitmap?>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Thumbnail, ImageBitmap?>): Boolean = size > THUMBNAIL_CACHE
	}

	operator fun get(thumbnail: Thumbnail): ImageBitmap? {
		if (thumbnail in images) return images[thumbnail]
		return PolyBitmap.decode(thumbnail.jpeg)?.asComposeImageBitmap().also { images[thumbnail] = it }
	}
}

@Composable
internal fun Timeline(modifier: Modifier = Modifier) {
	val clipShape = OneConfigTheme.current.backgroundShape.concentric(PANEL_PADDING)
	BoxWithConstraints(modifier.clip(clipShape)) {
		val viewportWidth = maxWidth
		val density = LocalDensity.current
		val project by remember {
			derivedStateOf(structuralEqualityPolicy()) {
				Editor.project.let { it.copy(titles = it.titles.map { title -> TimelineTitle(title.text, title.start, title.end) }) }
			}
		}
		val total = maxOf(totalTicks(project), 1)
		val viewportPx = with(density) { viewportWidth.toPx() }
		val zoom by animateFloatAsState(Editor.zoom, panelMotion())
		val pixelsPerTick = viewportPx / total * zoom
		val layout = with(density) {
			Layout(project.clips, project.titles, project.blurs, project.audio, pixelsPerTick, RULER_HEIGHT.toPx(), TITLE_LANE.toPx(), BLUR_LANE.toPx(), CAMERA_LANE.toPx(), EDGE_GRAB.toPx(), GRIP_HEIGHT.toPx(), KEY_GRAB.toPx(), maxHeight.toPx(), 40.dp.toPx())
		}
		val current by rememberUpdatedState(layout)
		var dragging by remember { mutableStateOf<Int?>(null) }
		var band by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
		var slot by remember { mutableIntStateOf(0) }
		var hover by remember { mutableStateOf<Hit>(Hit.Ruler) }
		var pointer by remember { mutableStateOf<Offset?>(null) }
		var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
		val theme = OneConfigTheme.current
		val accent = OneConfigTheme.accent
		val secondary = theme.textColorSecondary
		val clipColor = theme.chipBackground
		val contentWidth = with(density) { (viewportPx * zoom).toDp() }
		val selection = remember { Animatable(1f) }

		LaunchedEffect(Editor.selected, Editor.marked, Editor.selectedTitle, Editor.selectedKey, Editor.selectedBlur, Editor.selectedAudio) {
			selection.snapTo(0f)
			selection.animateTo(1f, tween(SELECT_MILLIS))
		}

		var zoomAnchor by remember { mutableStateOf<Offset?>(null) }

		LaunchedEffect(Editor.playhead, zoom, Editor.zoomCenterRequested) {
			if (Editor.zoomCenterRequested) {
				Editor.scroll.scrollTo((Editor.playhead * pixelsPerTick - viewportPx / 2f).toInt().coerceAtLeast(0))
				Editor.consumeZoomCenterRequest()
				zoomAnchor = null
				return@LaunchedEffect
			}
			zoomAnchor?.let {
				Editor.scroll.scrollTo((it.x * pixelsPerTick - it.y).toInt())
				if (zoom == Editor.zoom) zoomAnchor = null
				return@LaunchedEffect
			}
			val x = (Editor.playhead * pixelsPerTick).toInt()
			if (x !in Editor.scroll.value..<Editor.scroll.value + viewportPx.toInt()) Editor.scroll.scrollTo(x - viewportPx.toInt() / 2)
		}

		Box(Modifier.width(viewportWidth).fillMaxHeight()) {
			Box(
				Modifier.fillMaxSize()
					.pointerInput(Unit) {
						awaitPointerEventScope {
							while (true) {
								val event = awaitPointerEvent(PointerEventPass.Initial)
								if (event.type != PointerEventType.Scroll) continue
								val change = event.changes.first()
								val notch = change.scrollDelta.x * WHEEL_HORIZONTAL_BOOST + change.scrollDelta.y
								val mc = Minecraft.getInstance()
								if (mc.hasControlDown() || mc.hasAltDown()) {
									val before = Editor.zoom
									Editor.zoomAroundPlayhead(if (notch < 0) WHEEL_ZOOM else 1 / WHEEL_ZOOM)
									if (Editor.zoom == before) zoomAnchor = null
								} else {
									Editor.scroll.dispatchRawDelta(notch * WHEEL_DISTANCE * density.density)
								}
								change.consume()
							}
						}
					}
					.horizontalScroll(Editor.scroll),
			) {
				Box(Modifier.width(contentWidth).fillMaxHeight()) {
					Canvas(
						Modifier.fillMaxSize()
							.onGloballyPositioned { coordinates = it }
							.pointerHoverIcon(cursor(hover))
							.pointerInput(Unit) {
								awaitEachGesture {
									val down = awaitFirstDown()
									val start = down.position
									val hit = current.hit(start)
									if (currentEvent.button == PointerButton.Secondary) {
										val root = coordinates?.localToRoot(start) ?: start
										if (hit is Hit.CameraKey) {
											Editor.selectedKey = hit.ref
											Editor.menu = ContextMenu(root.x, root.y, null, null, current.timeAt(start.x), hit.ref)
											return@awaitEachGesture
										}
										hit.clip?.let { Editor.selected = it }
										hit.title?.let { Editor.selectedTitle = it }
										Editor.menu = ContextMenu(root.x, root.y, hit.clip, hit.title, current.timeAt(start.x))
										return@awaitEachGesture
									}
									if (specialPress(hit, start.x, current)) return@awaitEachGesture
									val shift = Minecraft.getInstance().hasShiftDown()
									if (start.y >= current.clipTop && (hit == Hit.Ruler || (shift && (hit is Hit.Body || hit is Hit.Grip)))) {
										marquee(hit.clip, shift, start) { band = it }
										val range = band
										band = null
										if (range != null) {
											val picked = current.clips.indices.filterTo(HashSet()) { current.right(it) > range.start && current.left(it) < range.endInclusive }
											Editor.selectClips(if (shift) Editor.clipSelection + picked else picked)
										}
										return@awaitEachGesture
									}
									when (hit) {
										Hit.Ruler -> {
											if (start.y >= current.cameraTop) {
												Editor.selected = null
												Editor.selectedTitle = null
												Editor.selectedKey = null
											}
											scrub(start.x) { current }
										}
										is Hit.Edge -> trim(hit, start.x) { current }
										is Hit.Body -> {
											Editor.selected = hit.index
											scrub(start.x) { current }
										}
										is Hit.Grip -> {
											val target = reorder(start, { current }) {
												dragging = hit.index
												slot = it
											}
											dragging = null
											if (target != null) {
												Editor.moveClip(hit.index, target)
											} else {
												Editor.selected = hit.index
												Editor.seek(current.timeAt(start.x))
											}
										}
										is Hit.Title -> dragTitle(hit.index, null, start) { current }
										is Hit.TitleEdge -> dragTitle(hit.index, hit.atEnd, start) { current }
										is Hit.Blur -> dragBlur(hit.index, null, start) { current }
										is Hit.BlurEdge -> dragBlur(hit.index, hit.atEnd, start) { current }
										is Hit.CameraKey -> dragKey(hit.ref, start) { current }
										is Hit.AudioEdge -> trimAudio(hit, start) { current }
										is Hit.Audio -> dragAudio(hit.index, start) { current }
										Hit.AudioLane -> Editor.toggleGameAudio()
									}
								}
							}
							.pointerInput(Unit) {
								awaitPointerEventScope {
									while (true) {
										val event = awaitPointerEvent()
										val change = event.changes.firstOrNull() ?: continue
										if (change.type != PointerType.Mouse) continue
										hover = current.hit(change.position)
										pointer = change.position.takeIf { event.type != PointerEventType.Exit }
									}
								}
							},
					) {
						val visible = Editor.scroll.value.toFloat()..Editor.scroll.value + viewportPx
						drawRuler(layout, secondary, density.density, visible)
						layout.titles.forEachIndexed { index, title ->
							val highlight = if (Editor.selectedTitle == index) selection.value else 0f
							drawTitle(layout, title, clipShape, highlight, accent)
						}
						layout.blurs.forEachIndexed { index, blur ->
							val highlight = if (Editor.selectedBlur == index) selection.value else 0f
							drawBlur(layout, blur, highlight)
						}
						layout.clips.forEachIndexed { index, clip ->
							val highlight = if (index in Editor.clipSelection) selection.value else 0f
							drawClip(layout, index, clip, clipShape, lerp(clipColor, accent.copy(alpha = 0.45f), highlight), highlight, accent, secondary, dragging == index, visible)
						}
						for (index in 0 until layout.clips.lastIndex) {
							val first = layout.clips[index]
							val second = layout.clips[index + 1]
							if (first.file == second.file && first.end == second.start) {
								val seam = layout.left(index + 1)
								val top = layout.clipTop
								val height = minOf(18.dp.toPx(), size.height - top)
								val edge = accent.copy(alpha = 0.95f)
								val halfGap = CLIP_GAP.toPx() / 2f + 1.dp.toPx()
								drawLine(edge, Offset(seam - halfGap, top + 2.dp.toPx()), Offset(seam - halfGap, top + height), 2.dp.toPx())
								drawLine(edge, Offset(seam + halfGap, top + 2.dp.toPx()), Offset(seam + halfGap, top + height), 2.dp.toPx())
								drawLine(edge, Offset(seam - halfGap, top + height), Offset(seam - halfGap + 4.dp.toPx(), top + height), 2.dp.toPx())
								drawLine(edge, Offset(seam + halfGap, top + height), Offset(seam + halfGap - 4.dp.toPx(), top + height), 2.dp.toPx())
							}
						}
						drawCrossfades(layout, accent)
						drawCameraLane(layout, Editor.selectedKey, selection.value, accent, secondary)
						drawAudioLane(layout, accent, secondary, KeyframeConfig.audio)
						if (project.range != null) drawExportRange(layout, exportRange(project), accent)
						band?.let {
							drawRect(accent.copy(alpha = 0.2f), Offset(it.start, layout.clipTop), Size(it.endInclusive - it.start, layout.videoBottom - layout.clipTop))
						}
						dragging?.let {
							val x = if (slot < layout.clips.size) layout.left(slot) else layout.right(layout.clips.lastIndex)
							drawRect(accent, Offset(x - 1.dp.toPx(), layout.clipTop), Size(2.dp.toPx(), layout.videoBottom - layout.clipTop))
						}
						if (Editor.blade) pointer?.let(layout::cutX)?.let {
							drawRect(theme.textColor, Offset(it - 1.dp.toPx(), layout.clipTop), Size(2.dp.toPx(), layout.videoBottom - layout.clipTop))
						}
					}
					RulerLabels(layout, viewportPx)
					layout.titles.forEachIndexed { index, title ->
						val left = title.start * pixelsPerTick
						val width = with(density) { ((title.end - title.start) * pixelsPerTick).toDp() }
						if (width >= 24.dp) {
							Label(
								title.text.ifBlank { "Title" },
								Modifier.offset { IntOffset(left.toInt(), layout.rulerHeight.toInt()) }
									.padding(start = 6.dp, top = 3.dp)
									.width(width - 10.dp),
								Color.White,
								10.sp,
								FontWeight.Medium,
							)
						}
					}
					layout.blurs.forEachIndexed { index, blur ->
						val width = with(density) { ((blur.end - blur.start) * pixelsPerTick).toDp() }
						if (width >= 32.dp) Label(
							"Blur",
							Modifier.offset { IntOffset((blur.start * pixelsPerTick).toInt(), layout.blurTop.toInt()) }
								.padding(start = 7.dp, top = 3.dp).width(width - 12.dp),
							Color.White, 10.sp, FontWeight.Medium,
						)
					}
					Label(if (KeyframeConfig.audio) "Game Audio" else "Game Audio · muted", Modifier.offset { IntOffset(6, layout.audioTop.toInt()) }.padding(top = 4.dp), secondary, 9.sp, FontWeight.Medium)
					layout.audio.forEachIndexed { index, clip ->
						val width = with(density) { (clip.duration * pixelsPerTick).toDp() }
						if (width >= 36.dp) Label(
							"Audio",
							Modifier.offset { IntOffset(layout.audioLeft(index).toInt(), layout.audioTop.toInt()) }
								.padding(start = 8.dp, top = 16.dp).width(width - 12.dp),
							theme.textColor, 10.sp, FontWeight.Medium,
						)
					}
					layout.clips.forEachIndexed { index, clip ->
						val width = with(density) { (clip.duration * pixelsPerTick).toDp() }
						if (width >= LABEL_MIN_WIDTH) {
							val speed = if (clip.speed != 1f) "  ${formatSpeed(clip.speed)}" else ""
							Label(
								"${Editor.label(clip, index)}  ${formatTime(clip.duration)}$speed",
								Modifier.offset { IntOffset(layout.left(index).toInt(), layout.clipTop.toInt()) }
									.padding(start = 8.dp, top = 5.dp)
									.width(width - 12.dp),
								theme.textColor,
								11.sp,
								FontWeight.Medium,
							)
						}
					}
					Canvas(
						Modifier.offset {
							val half = with(density) { 5.dp.roundToPx() }
							IntOffset((Editor.playhead * pixelsPerTick).toInt() - half, 0)
						}.width(10.dp).fillMaxHeight(),
					) {
						val centerX = size.width / 2f
						val stroke = 3.dp.toPx()
						drawLine(accent, Offset(centerX, 0f), Offset(centerX, size.height), stroke)
						val topMarker = Path().apply {
							moveTo(0f, 0f)
							lineTo(size.width, 0f)
							lineTo(centerX, 7.dp.toPx())
							close()
						}
						val bottomMarker = Path().apply {
							moveTo(0f, size.height)
							lineTo(size.width, size.height)
							lineTo(centerX, size.height - 7.dp.toPx())
							close()
						}
						drawPath(topMarker, accent)
						drawPath(bottomMarker, accent)
					}
				}
			}
			HorizontalScrollbar(
				adapter = rememberScrollbarAdapter(Editor.scroll),
				modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).width(viewportWidth).height(8.dp),
			)
		}
	}
}

private fun rulerStep(layout: Layout, density: Float): Int {
	val minSeconds = RULER_LABEL_GAP.value * density / (layout.pixelsPerTick * TICKS_PER_SECOND)
	return RULER_SECONDS.firstOrNull { it >= minSeconds } ?: RULER_SECONDS.last()
}

@Composable
private fun RulerLabels(layout: Layout, viewportPx: Float) {
	val density = LocalDensity.current.density
	val step = rulerStep(layout, density)
	val stepPx = step * TICKS_PER_SECOND * layout.pixelsPerTick
	val first = (Editor.scroll.value / stepPx).toInt()
	val last = ((Editor.scroll.value + viewportPx) / stepPx).toInt()
	val color = muted()
	for (mark in first..last) {
		Label(
			formatTime(mark * step * TICKS_PER_SECOND),
			Modifier.offset { IntOffset((mark * stepPx).toInt(), 0) }.padding(start = 3.dp, top = 1.dp),
			color,
			9.sp,
		)
	}
}

private suspend fun AwaitPointerEventScope.specialPress(hit: Hit, x: Float, layout: Layout): Boolean {
	when {
		currentEvent.button == PointerButton.Tertiary -> pan()
		Editor.blade && hit is Hit.Body -> Editor.cutAt(layout.timeAt(x))
		else -> return false
	}
	return true
}

private suspend fun AwaitPointerEventScope.marquee(clip: Int?, shift: Boolean, start: Offset, onBand: (ClosedFloatingPointRange<Float>) -> Unit) {
	var moved = false
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		onBand(minOf(start.x, change.position.x)..maxOf(start.x, change.position.x))
	}
	if (moved) return
	when {
		clip != null -> Editor.selectClips(Editor.clipSelection.let { if (clip in it) it - clip else it + clip })
		!shift -> {
			Editor.selected = null
			Editor.selectedTitle = null
			Editor.selectedKey = null
		}
	}
}

private suspend fun AwaitPointerEventScope.pan() {
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) return
		Editor.scroll.dispatchRawDelta(-change.positionChange().x)
		change.consume()
	}
}

private suspend fun AwaitPointerEventScope.scrub(x: Float, layout: () -> Layout) {
	var last = x
	Editor.scrub(layout().snapTime(layout().timeAt(last)))
	while (true) {
		val change = awaitPointerEvent().changes.first()
		last = change.position.x
		if (change.changedToUp()) break
		// Editor.scrub overwrites the current target. Keyframe seeks happen
		// once per client tick using only this most recent position.
		Editor.scrub(layout().snapTime(layout().timeAt(last)))
	}
	Editor.seek(layout().snapTime(layout().timeAt(last)))
}

private suspend fun AwaitPointerEventScope.trim(hit: Hit.Edge, x: Float, layout: () -> Layout) {
	Editor.selected = hit.index
	val before = layout().clips
	val clip = before[hit.index]
	val info = Editor.info(clip)
	val pixelsPerTick = layout().pixelsPerTick
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		val snappedTimeline = layout().snapTime(layout().timeAt(change.position.x), hit.index)
		val snappedSource = clip.sourceTick(snappedTimeline - layout().starts[hit.index])
		Editor.preview(
			if (hit.atEnd) {
				trimEnd(before, hit.index, snappedSource, info?.lastTick ?: clip.end)
			} else {
				trimStart(before, hit.index, snappedSource, info?.firstTick ?: clip.start)
			},
		)
	}
	Editor.finishTrim(before, hit.index, hit.atEnd)
}

private suspend fun AwaitPointerEventScope.dragAudio(index: Int, start: Offset, layout: () -> Layout) {
	Editor.selectAudio(index)
	val before = Editor.audioClips
	val clip = before.getOrNull(index) ?: return
	val pixelsPerTick = layout().pixelsPerTick
	var moved = false
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		val delta = ((change.position.x - start.x) / pixelsPerTick).toInt()
		val maxStart = (totalTicks(Editor.clips) - clip.duration).coerceAtLeast(0)
		val desired = layout().snapTime((clip.start + delta).coerceIn(0, maxStart), excludedAudio = index)
		Editor.previewAudio(before.toMutableList().apply { set(index, clip.copy(start = desired.coerceIn(0, maxStart))) })
		change.consume()
	}
	if (moved) Editor.finishAudioEdit(before) else Editor.selectAudio(index)
}

private suspend fun AwaitPointerEventScope.trimAudio(hit: Hit.AudioEdge, start: Offset, layout: () -> Layout) {
	Editor.selectAudio(hit.index)
	val before = Editor.audioClips
	val clip = before.getOrNull(hit.index) ?: return
	val info = Editor.audioInfo(clip)
	val pixelsPerTick = layout().pixelsPerTick
	var moved = false
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		val at = layout().snapTime(layout().timeAt(change.position.x), excludedAudio = hit.index)
		val next = if (hit.atEnd) {
			val offset = (at - clip.start).coerceAtLeast(1)
			val maximumSource = maxOf(clip.sourceStart + 1, info?.lastTick ?: clip.sourceEnd)
			val sourceEnd = (clip.sourceStart + (offset * clip.speed).toInt())
				.coerceIn(clip.sourceStart + 1, maximumSource)
			clip.copy(sourceEnd = sourceEnd)
		} else {
			val sourceStart = (clip.sourceStart + ((at - clip.start) * clip.speed).toInt())
				.coerceIn(info?.firstTick ?: 0, clip.sourceEnd - 1)
			val delta = ((sourceStart - clip.sourceStart) / clip.speed).toInt()
			clip.copy(start = (clip.start + delta).coerceAtLeast(0), sourceStart = sourceStart)
		}
		Editor.previewAudio(before.toMutableList().apply { set(hit.index, next) })
		change.consume()
	}
	if (moved) Editor.finishAudioEdit(before)
}

private suspend fun AwaitPointerEventScope.dragBlur(index: Int, atEnd: Boolean?, start: Offset, layout: () -> Layout) {
	Editor.selectedBlur = index
	val before = Editor.blurs
	val blur = before[index]
	val pixelsPerTick = layout().pixelsPerTick
	val total = maxOf(Editor.total, blur.end)
	var moved = false
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		val delta = ((change.position.x - start.x) / pixelsPerTick).toInt()
		val next = when (atEnd) {
			null -> {
				val length = blur.end - blur.start
				val from = Math.clamp((blur.start + delta).toLong(), 0, maxOf(total - length, 0))
				blur.copy(start = from, end = from + length)
			}
			false -> blur.copy(start = Math.clamp((blur.start + delta).toLong(), 0, blur.end - 1))
			true -> blur.copy(end = Math.clamp((blur.end + delta).toLong(), blur.start + 1, total))
		}.normalized()
		val snapped = when (atEnd) {
			null -> {
				val from = layout().snapTime(next.start)
				next.copy(start = from, end = from + (next.end - next.start))
			}
			false -> next.copy(start = layout().snapTime(next.start))
			true -> next.copy(end = layout().snapTime(next.end))
		}.normalized()
		Editor.previewBlurs(before.toMutableList().apply { set(index, snapped) })
	}
	if (moved) Editor.finishBlurEdit(before)
}

private suspend fun AwaitPointerEventScope.dragTitle(index: Int, atEnd: Boolean?, start: Offset, layout: () -> Layout) {
	Editor.selectedTitle = index
	val before = Editor.titles
	val title = before[index]
	val pixelsPerTick = layout().pixelsPerTick
	val total = maxOf(Editor.total, title.end)
	var moved = false
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		val delta = ((change.position.x - start.x) / pixelsPerTick).toInt()
		val next = when (atEnd) {
			null -> {
				val length = title.end - title.start
				val from = Math.clamp((title.start + delta).toLong(), 0, maxOf(total - length, 0))
				title.copy(start = from, end = from + length)
			}
			false -> title.copy(start = Math.clamp((title.start + delta).toLong(), 0, title.end - 1))
			true -> title.copy(end = Math.clamp((title.end + delta).toLong(), title.start + 1, total))
		}
		val snapped = when (atEnd) {
			null -> {
				val from = layout().snapTime(next.start)
				next.copy(start = from, end = from + (next.end - next.start))
			}
			false -> next.copy(start = layout().snapTime(next.start))
			true -> next.copy(end = layout().snapTime(next.end))
		}
		Editor.previewTitles(before.toMutableList().apply { set(index, snapped) })
	}
	if (moved) Editor.finishTitleEdit(before)
}

private suspend fun AwaitPointerEventScope.dragKey(ref: KeyRef, start: Offset, layout: () -> Layout) {
	Editor.selectedKey = ref
	val before = Editor.clips
	val clip = before[ref.clip]
	val key = clip.camera[ref.key]
	val pixelsPerTick = layout().pixelsPerTick
	var moved = false
	var placed = key
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) break
		if (!moved && (change.position - start).getDistance() < DRAG_SLOP) continue
		moved = true
		val delta = ((change.position.x - start.x) / pixelsPerTick * clip.speed).toInt()
		val tick = Math.clamp((key.tick + delta).toLong(), clip.start, clip.lastPlayable)
		val others = clip.camera.filterIndexed { i, _ -> i != ref.key }
		if (others.any { it.tick == tick }) continue
		placed = key.copy(tick = tick)
		Editor.preview(before.toMutableList().apply { set(ref.clip, clip.copy(camera = withKey(others, placed))) })
	}
	if (!moved) return Editor.jumpToKey(ref)
	val index = Editor.clips[ref.clip].camera.indexOf(placed)
	Editor.finishCameraEdit(before, KeyRef(ref.clip, index))
	Editor.jumpToKey(KeyRef(ref.clip, index))
}

private suspend fun AwaitPointerEventScope.reorder(start: Offset, layout: () -> Layout, onSlot: (Int) -> Unit): Int? {
	var target: Int? = null
	while (true) {
		val change = awaitPointerEvent().changes.first()
		if (change.changedToUp()) return target
		if (target == null && (change.position - start).getDistance() < DRAG_SLOP) continue
		target = layout().slotAt(change.position.x).also(onSlot)
	}
}

private fun DrawScope.drawRuler(layout: Layout, color: Color, density: Float, visible: ClosedFloatingPointRange<Float>) {
	val step = rulerStep(layout, density)
	val minor = maxOf(step / 5, 1)
	var second = (visible.start / (TICKS_PER_SECOND * layout.pixelsPerTick)).toInt() / minor * minor
	while (second * TICKS_PER_SECOND * layout.pixelsPerTick < minOf(visible.endInclusive, size.width)) {
		val x = second * TICKS_PER_SECOND * layout.pixelsPerTick
		val major = second % step == 0
		val tall = if (major) 6 else 3
		drawRect(color.copy(alpha = if (major) 0.6f else 0.3f), Offset(x, layout.rulerHeight - tall * density), Size(density, tall * density))
		second += minor
	}
	if (layout.pixelsPerTick < TICK_MARK_GAP.value * density) return
	var tick = (visible.start / layout.pixelsPerTick).toInt()
	while (tick * layout.pixelsPerTick < minOf(visible.endInclusive, size.width)) {
		if (tick % TICKS_PER_SECOND != 0) drawRect(color.copy(alpha = 0.2f), Offset(tick * layout.pixelsPerTick, layout.rulerHeight - 2 * density), Size(density, 2 * density))
		tick++
	}
}

private fun DrawScope.drawBlur(layout: Layout, blur: TimelineBlur, highlight: Float) {
	val left = blur.start * layout.pixelsPerTick
	val width = maxOf((blur.end - blur.start) * layout.pixelsPerTick - CLIP_GAP.toPx(), 1f)
	val height = layout.blurHeight - CLIP_GAP.toPx()
	val top = layout.blurTop
	val purple = Color(0xFF9169D8)
	val radius = 5.dp.toPx()
	drawRoundRect(purple.copy(alpha = 0.82f), Offset(left, top), Size(width, height), CornerRadius(radius, radius))
	if (highlight > 0f) drawRoundRect(Color.White.copy(alpha = highlight), Offset(left, top), Size(width, height), CornerRadius(radius, radius), style = Stroke(1.dp.toPx()))
	val gripWidth = 4.dp.toPx()
	val gripHeight = minOf(18.dp.toPx(), height - 4.dp.toPx()).coerceAtLeast(4.dp.toPx())
	val gripTop = top + (height - gripHeight) / 2f
	val gripColor = Color.White.copy(alpha = if (highlight > 0f) 0.95f * highlight else 0.42f)
	drawRoundRect(gripColor, Offset(left + 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
	drawRoundRect(gripColor, Offset(left + width - gripWidth - 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
}

private fun DrawScope.drawTitle(layout: Layout, title: TimelineTitle, shape: Shape, highlight: Float, accent: Color) {
	val left = title.start * layout.pixelsPerTick
	val width = maxOf((title.end - title.start) * layout.pixelsPerTick - CLIP_GAP.toPx(), 1f)
	val height = layout.titleHeight - CLIP_GAP.toPx()
	val outline = shape.createOutline(Size(width, height), layoutDirection, this)
	translate(left, layout.rulerHeight) {
		drawOutline(outline, TITLE_COLOR.copy(alpha = 0.75f))
		if (highlight > 0f) drawOutline(outline, accent.copy(alpha = highlight), style = Stroke(1.dp.toPx()))
		val gripWidth = 4.dp.toPx()
		val gripHeight = minOf(18.dp.toPx(), height - 4.dp.toPx()).coerceAtLeast(4.dp.toPx())
		val gripTop = (height - gripHeight) / 2f
		val gripColor = Color.White.copy(alpha = if (highlight > 0f) 0.95f * highlight else 0.42f)
		drawRoundRect(gripColor, Offset(1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
		drawRoundRect(gripColor, Offset(width - gripWidth - 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
	}
}

private fun DrawScope.drawCameraLane(layout: Layout, selected: KeyRef?, highlight: Float, accent: Color, muted: Color) {
	val top = layout.cameraTop
	val middle = top + layout.cameraHeight / 2
	val half = KEY_SIZE.toPx() / 2
	drawRect(muted.copy(alpha = 0.06f), Offset(0f, top), Size(size.width, layout.cameraHeight - CLIP_GAP.toPx()))
	layout.clips.forEachIndexed { clipIndex, clip ->
		val shown = clip.camera.withIndex().filter { it.value.tick in clip.start..clip.end }
		if (shown.isEmpty()) return@forEachIndexed
		val left = layout.left(clipIndex)
		val right = layout.right(clipIndex) - CLIP_GAP.toPx()
		val keys = shown.map { it.value }
		val edges = listOf(left) + keys.map { layout.keyX(clipIndex, it.tick) } + right
		for (i in 0 until edges.lastIndex) {
			val player = if (i == 0) keys.first().player else keys[i - 1].player
			if (!player) drawLine(accent.copy(alpha = 0.45f), Offset(edges[i], middle), Offset(edges[i + 1], middle), 2.dp.toPx())
		}
		shown.forEach { (keyIndex, key) ->
			val x = layout.keyX(clipIndex, key.tick)
			val isSelected = selected == KeyRef(clipIndex, keyIndex)
			val diamond = Path().apply {
				moveTo(x, middle - half)
				lineTo(x + half, middle)
				lineTo(x, middle + half)
				lineTo(x - half, middle)
				close()
			}
			drawPath(diamond, accent, style = if (key.player) Stroke(2.dp.toPx()) else Fill)
			if (isSelected) drawPath(diamond, Color.White.copy(alpha = highlight), style = Stroke(1.dp.toPx()))
		}
	}
}

private fun DrawScope.drawExportRange(layout: Layout, range: Clip, accent: Color) {
	val from = range.start * layout.pixelsPerTick
	val to = range.end * layout.pixelsPerTick
	val shade = Color.Black.copy(alpha = 0.4f)
	drawRect(shade, size = Size(from, size.height))
	drawRect(shade, Offset(to, 0f), Size(size.width - to, size.height))
	drawRect(accent, Offset(from, 0f), Size(to - from, 3.dp.toPx()))
}

private fun DrawScope.drawCrossfades(layout: Layout, accent: Color) {
	for (index in 0 until layout.clips.lastIndex) {
		val overlap = overlap(layout.clips, index)
		if (overlap <= 0) continue
		val from = layout.left(index + 1)
		val to = from + overlap * layout.pixelsPerTick
		val top = layout.clipTop
		val bottom = top + layout.gripHeight
		drawRect(accent.copy(alpha = 0.35f), Offset(from, top), Size(to - from, layout.gripHeight))
		drawLine(accent, Offset(from, bottom), Offset(to, top), 1.dp.toPx())
		drawLine(accent, Offset(from, top), Offset(to, bottom), 1.dp.toPx())
	}
}

private fun DrawScope.drawAudioLane(layout: Layout, accent: Color, muted: Color, enabled: Boolean) {
	val top = layout.audioTop
	val height = layout.trackHeight - top
	if (height <= 0f) return
	drawRect(muted.copy(alpha = 0.08f), Offset(0f, top), Size(size.width, height))
	drawLine(muted.copy(alpha = 0.24f), Offset(0f, top), Offset(size.width, top), 1.dp.toPx())
	for (index in layout.audio.indices) {
		val left = layout.audioLeft(index)
		val width = (layout.audioRight(index) - left - CLIP_GAP.toPx()).coerceAtLeast(1f)
		val selected = Editor.selectedAudio == index
		val fill = if (enabled) accent.copy(alpha = if (selected) 0.5f else 0.30f) else muted.copy(alpha = 0.14f)
		val blockHeight = (height - 6.dp.toPx()).coerceAtLeast(1f)
		drawRoundRect(fill, Offset(left, top + 3.dp.toPx()), Size(width, blockHeight), CornerRadius(4.dp.toPx()))
		if (selected) drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(left, top + 3.dp.toPx()), Size(width, blockHeight), CornerRadius(4.dp.toPx()), style = Stroke(1.dp.toPx()))
		val gripWidth = 4.dp.toPx()
		val gripHeight = minOf(18.dp.toPx(), blockHeight - 4.dp.toPx()).coerceAtLeast(4.dp.toPx())
		val gripTop = top + (height - gripHeight) / 2f
		val gripColor = Color.White.copy(alpha = if (selected) 0.95f else 0.5f)
		drawRoundRect(gripColor, Offset(left + 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
		drawRoundRect(gripColor, Offset(left + width - gripWidth - 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
	}
}

private fun DrawScope.drawClip(
	layout: Layout,
	index: Int,
	clip: TimelineClip,
	shape: Shape,
	background: Color,
	highlight: Float,
	accent: Color,
	muted: Color,
	dimmed: Boolean,
	visible: ClosedFloatingPointRange<Float>,
) {
	val left = layout.left(index)
	val width = maxOf(layout.right(index) - left - CLIP_GAP.toPx(), 1f)
	val height = layout.videoBottom - layout.clipTop
	val outline = shape.createOutline(Size(width, height), layoutDirection, this)
	val alpha = if (dimmed) 0.4f else 1f
	translate(left, layout.clipTop) {
		drawOutline(outline, background.copy(alpha = background.alpha * alpha))
		clipPath(Path().apply { addOutline(outline) }) {
			val info = Editor.info(clip)
			val thumbnails = info?.let(Thumbnails::of).orEmpty()
			if (thumbnails.isNotEmpty()) {
				drawThumbnails(thumbnails, clip, layout, width, height, alpha, (visible.start - left)..(visible.endInclusive - left))
			}
			drawRect(muted.copy(alpha = 0.12f * alpha), size = Size(width, layout.gripHeight))
			if (info != null) {
				val range = if (thumbnails.isNotEmpty()) ACTIVITY_OVER_THUMBNAILS else ACTIVITY_HEIGHT
				drawActivity(info, clip, width, height, range, muted.copy(alpha = 0.55f * alpha), accent.copy(alpha = alpha), layout.pixelsPerTick, (visible.start - left)..(visible.endInclusive - left))
			}
			drawFades(clip, width, height, layout)
		}
		if (highlight > 0f) drawOutline(outline, accent.copy(alpha = alpha * highlight), style = Stroke(1.dp.toPx()))
		val gripWidth = 4.dp.toPx()
		val gripHeight = minOf(24.dp.toPx(), height - 10.dp.toPx()).coerceAtLeast(4.dp.toPx())
		val gripTop = (height - gripHeight) / 2f
		val gripColor = Color.White.copy(alpha = alpha * if (highlight > 0f) 0.95f * highlight else 0.42f)
		drawRoundRect(gripColor, Offset(1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
		drawRoundRect(gripColor, Offset(width - gripWidth - 1.dp.toPx(), gripTop), Size(gripWidth, gripHeight), CornerRadius(gripWidth, gripWidth))
	}
}

private fun DrawScope.drawThumbnails(
	thumbnails: List<Thumbnail>,
	clip: TimelineClip,
	layout: Layout,
	width: Float,
	height: Float,
	alpha: Float,
	visible: ClosedFloatingPointRange<Float>,
) {
	val top = layout.gripHeight
	val tall = height - top
	val sample = ThumbnailImages[thumbnails.first()] ?: return
	val wide = maxOf(tall * sample.width / sample.height, 8f)
	var x = maxOf(0f, (visible.start / wide).toInt() * wide)
	while (x < minOf(width, visible.endInclusive)) {
		val tick = clip.sourceTick(((x + wide / 2) / layout.pixelsPerTick).toInt())
		val image = thumbnailOrLatest(thumbnails, tick)?.let { ThumbnailImages[it] }
		if (image != null) {
			drawImage(
				image,
				IntOffset.Zero,
				IntSize(image.width, image.height),
				IntOffset(x.toInt(), top.toInt()),
				IntSize(ceil(wide).toInt(), ceil(tall).toInt()),
				alpha = 0.9f * alpha,
			)
		}
		x += wide
	}
}

private fun DrawScope.drawFades(clip: TimelineClip, width: Float, height: Float, layout: Layout) {
	val shade = Color.Black.copy(alpha = 0.35f)
	val fadeIn = minOf(clip.fadeIn, clip.duration) * layout.pixelsPerTick
	fun tri(x0: Float, x1: Float) = drawPath(Path().apply {
		moveTo(x0, 0f)
		lineTo(x1, 0f)
		lineTo(x0, height)
		close()
	}, shade)
	if (fadeIn > 0f) tri(0f, fadeIn)
	val fadeOut = minOf(clip.fadeOut, clip.duration) * layout.pixelsPerTick
	if (fadeOut > 0f) tri(width, width - fadeOut)
}

private fun DrawScope.drawActivity(
	info: RecordingInfo,
	clip: TimelineClip,
	width: Float,
	height: Float,
	range: Float,
	color: Color,
	menuColor: Color,
	pixelsPerTick: Float,
	visible: ClosedFloatingPointRange<Float>,
) {
	val step = ACTIVITY_STEP.toPx()
	val floor = MENU_FLOOR.toPx()
	val peak = height * range
	val first = maxOf(0f, (visible.start / step).toInt() * step)
	val last = minOf(width, visible.endInclusive + step)
	if (first >= last) return
	val graph = Path().apply {
		moveTo(first, height)
		var x = first
		while (x < last) {
			val from = clip.sourceTick((x / pixelsPerTick).toInt())
			val to = clip.sourceTick(((x + step) / pixelsPerTick).toInt())
			lineTo(x, height - maxOf(peak * activityPeak(info.activity, from, to), floor))
			x += step
		}
		lineTo(last, height - floor)
		lineTo(last, height)
		close()
	}
	drawPath(graph, color)
	info.screens.forEach { screen ->
		val start = clip.timelineOffset(maxOf(screen.start, clip.start)) * pixelsPerTick
		val end = minOf(clip.timelineOffset(minOf(screen.end, clip.end)) * pixelsPerTick, width)
		if (end > start) clipRect(start, 0f, end, height) { drawPath(graph, menuColor) }
	}
	val tickSize = Size(HIGHLIGHT_WIDTH.toPx(), HIGHLIGHT_HEIGHT.toPx())
	info.highlights.forEach {
		if (it.tick in clip.start..<clip.end) {
			drawRect(Color(it.colour).copy(alpha = menuColor.alpha), Offset(clip.timelineOffset(it.tick) * pixelsPerTick, height - tickSize.height), tickSize)
		}
	}
}
