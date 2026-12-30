@file:OptIn(ExperimentalOneConfigUiApi::class)

package org.polyfrost.keyframe.editor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.polyfrost.oneconfig.api.ui.v1.components.Select
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.sp
import net.minecraft.client.Minecraft
import org.polyfrost.keyframe.compat.videoOptionsScreen
import kotlinx.coroutines.delay
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.open
*///?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.setScreen
//?}
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.OneConfigUI
import org.polyfrost.oneconfig.api.ui.v1.components.onClick
import org.polyfrost.oneconfig.api.ui.v1.components.rememberInteractionSource
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme

private val BAR_HEIGHT = 48.dp
private val TIMELINE_HEIGHT = 332.dp
private val TRACK_HEIGHT = 205.dp
private val TRACK_HEIGHT_EXTRA = TRACK_HEIGHT - 148.dp
private val TIMELINE_DIVIDER_HEIGHT = 6.dp
private val MIN_PREVIEW_HEIGHT = 100.dp
private val INSPECTOR_WIDTH = 248.dp
private val MIN_RECORDINGS_WIDTH = 264.dp
private val MIN_VIDEO_WIDTH = 220.dp
private val TAB_LINE = 2.dp
private const val WIDE_ASPECT = 16f / 9f
private val PROJECT_WIDTH = 180.dp
private const val MAX_PROJECT_NAME = 64

@Composable
internal fun EditorPages() {
	if (EditorExport.overlayVisible()) {
		ExportStatusPanel()
		return
	}
	val exporting = Editor.exportPage && Editor.clips.isNotEmpty()
	BoxWithConstraints(Modifier.fillMaxSize()) {
		val density = LocalDensity.current
		val availableWidth = maxWidth
		val availableHeight = maxHeight
		var inspectorWidthOverride by remember { mutableStateOf<Dp?>(null) }
		val maxTimelineHeight = (availableHeight - BAR_HEIGHT - 1.dp - TIMELINE_DIVIDER_HEIGHT - MIN_PREVIEW_HEIGHT).coerceAtLeast(112.dp)
		val maxBaseTimelineHeight = (maxTimelineHeight - TRACK_HEIGHT_EXTRA).coerceAtLeast(112.dp)
		val boundedTimelineHeight = Editor.timelineHeightDp.dp.coerceIn(112.dp, maxBaseTimelineHeight)
		val paneWidth = { bottom: Dp, min: Dp ->
			val stageHeight = maxHeight - BAR_HEIGHT - bottom - 2.dp
			val frameWidth = stageHeight * WIDE_ASPECT
			maxOf(min, maxWidth - frameWidth - 1.dp)
		}
		val baseLibraryWidth = paneWidth(TIMELINE_HEIGHT, MIN_RECORDINGS_WIDTH)
		val maxSideWidth = maxOf(MIN_RECORDINGS_WIDTH, maxWidth * 0.55f)
		val savedLibraryWidth = Editor.libraryWidthDp.takeIf { it >= MIN_RECORDINGS_WIDTH.value }?.dp
		val recordingsWidth = (savedLibraryWidth ?: baseLibraryWidth).coerceIn(MIN_RECORDINGS_WIDTH, maxSideWidth)
		val overlayInspecting = !exporting && (Editor.selectedTitle != null || Editor.selectedBlur != null)
		val inspectorWidth = (inspectorWidthOverride ?: INSPECTOR_WIDTH).coerceIn(160.dp, maxOf(160.dp, availableWidth * 0.45f))
		val videoWidth = paneWidth(BAR_HEIGHT, MIN_VIDEO_WIDTH)
		Column(Modifier.fillMaxSize().releasesFocus()) {
			TopBar(exporting)
			HorizontalLine()
			Row(Modifier.fillMaxWidth().weight(1f)) {
				SlidePane(!exporting, recordingsWidth, Alignment.End) {
					Label("Library", Modifier.padding(bottom = PANEL_GAP), size = 15.sp, weight = FontWeight.SemiBold)
					RecordingList()
				}
				if (!exporting) {
					ResizeDivider(
						vertical = true,
						onDelta = { delta ->
							val change = with(density) { delta.toDp() }
							Editor.updateLibraryWidthDp((recordingsWidth + change).coerceIn(MIN_RECORDINGS_WIDTH, maxSideWidth).value)
						},
						onDragStopped = Editor::persistLibraryWidthDp,
					)
				}
				PreviewArea(Modifier.weight(1f).fillMaxHeight())
				if (overlayInspecting) {
					ResizeDivider(
						vertical = true,
						onDelta = { delta ->
							val change = with(density) { delta.toDp() }
							inspectorWidthOverride = (inspectorWidth - change).coerceIn(160.dp, maxOf(160.dp, availableWidth * 0.45f))
						},
					)
				}
				SlidePane(overlayInspecting, inspectorWidth, Alignment.Start) { Inspector() }
				SlidePane(exporting, videoWidth, Alignment.Start) {
					VideoSettings(OneConfigTheme.current.sidebarBackground)
					ExportFooter()
				}
			}
			ResizeDivider(
				vertical = false,
				onDelta = { delta ->
					val change = with(density) { delta.toDp() }
					Editor.updateTimelineHeightDp((boundedTimelineHeight - change).coerceIn(112.dp, maxBaseTimelineHeight).value)
				},
				onDragStopped = Editor::persistTimelineHeightDp,
			)
			TimelinePane(exporting, boundedTimelineHeight)
		}
	}
}


@Composable
private fun ExportStatusPanel() {
	var status by remember { mutableStateOf(EditorExport.status()) }
	LaunchedEffect(Unit) {
		while (EditorExport.overlayVisible()) {
			status = EditorExport.status()
			delay(16)
		}
	}
	val current = status ?: return
	val theme = OneConfigTheme.current
	val accent = OneConfigTheme.accent
	val windowSize = LocalWindowInfo.current.containerSize
	val density = LocalDensity.current
	val cardWidth = with(density) { (windowSize.width.toDp() - 32.dp).coerceAtMost(448.dp).coerceAtLeast(240.dp) }
	val progress = current.progress.coerceIn(0f, 1f)
	val eta = current.etaSeconds?.let { seconds ->
		if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
	} ?: "—"
	Box(
		Modifier.fillMaxSize().background(theme.pageBackground.copy(alpha = 1f)),
		contentAlignment = Alignment.Center,
	) {
		Box(
			Modifier.width(cardWidth)
				.clip(RoundedCornerShape(18.dp))
				.background(theme.componentBackground),
		) {
			Column(
				Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 30.dp),
				verticalArrangement = Arrangement.spacedBy(14.dp),
			) {
				Row(
					Modifier.fillMaxWidth(),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(12.dp),
				) {
					Label(
						if (current.complete) current.message else "Exporting video",
						Modifier.weight(1f),
						color = theme.textColor,
						size = 16.sp,
						weight = FontWeight.SemiBold,
					)
					Label("ETA $eta", color = theme.textColorSecondary, size = 11.sp)
				}
				Canvas(Modifier.fillMaxWidth().height(8.dp)) {
					val radius = CornerRadius(size.height / 2f, size.height / 2f)
					drawRoundRect(theme.chipBackground, cornerRadius = radius)
					if (progress > 0f) {
						drawRoundRect(accent, size = Size(size.width * progress, size.height), cornerRadius = radius)
					}
				}
				Box(Modifier.fillMaxWidth().height(22.dp)) {
					Label("${(progress * 100f).toInt()}%", Modifier.align(Alignment.CenterStart), color = theme.textColor, weight = FontWeight.Medium)
					Label("${current.framesRendered} / ${current.totalFrames} frames", Modifier.align(Alignment.Center), color = theme.textColorSecondary, size = 11.sp)
					Label("FPS ${if (current.fps > 0.0) "%.1f".format(current.fps) else "—"}", Modifier.align(Alignment.CenterEnd), color = theme.textColorSecondary, size = 11.sp)
				}
				if (current.complete) {
					ActionButton("Open Folder", "folder", Modifier.fillMaxWidth(), primary = true) { Editor.openExportFolder() }
				}
			}
			if (current.complete) {
				val closeSource = rememberInteractionSource()
				val hovered by closeSource.collectIsHoveredAsState()
				val closeBackground by animateColorAsState(
					if (hovered) Color(0xFFE53935) else Color.Transparent,
					animationSpec = tween(durationMillis = 80),
				)
				Box(
					Modifier.align(Alignment.TopEnd)
						.padding(top = 12.dp, end = 12.dp)
						.size(14.dp)
						.clip(RoundedCornerShape(4.dp))
						.background(closeBackground)
						.onClick(closeSource, true) { EditorExport.dismiss() },
					contentAlignment = Alignment.Center,
				) {
					Canvas(Modifier.fillMaxSize()) {
						val inset = 4.dp.toPx()
						val stroke = 1.4.dp.toPx()
						drawLine(theme.textColor, Offset(inset, inset), Offset(size.width - inset, size.height - inset), strokeWidth = stroke, cap = StrokeCap.Round)
						drawLine(theme.textColor, Offset(size.width - inset, inset), Offset(inset, size.height - inset), strokeWidth = stroke, cap = StrokeCap.Round)
					}
				}
			}
		}
	}
}

@Composable
private fun TopBar(exporting: Boolean) {
	val hasClips = Editor.clips.isNotEmpty()
	Row(
		Modifier.fillMaxWidth()
			.height(BAR_HEIGHT)
			.background(OneConfigTheme.current.sidebarBackground)
			.padding(horizontal = PANEL_PADDING),
		verticalAlignment = Alignment.CenterVertically,
	) {
		PanelIcon("left-arrow", "Close the editor") { Editor.close() }
		PageTab("Edit", !exporting, true) { Editor.exportPage = false }
		PageTab("Export", exporting, hasClips) { Editor.exportPage = true }
		Spacer(Modifier.width(16.dp))
		ProjectPicker()
		Spacer(Modifier.weight(1f))
		PanelIcon("folder", "Open the Keyframe folder") { Editor.openFolder() }
		PanelIcon("keyboard", "Keyboard shortcuts (?)") { Editor.shortcuts = true }
		PanelIcon("settings", "Mods") { Editor.openElsewhere { OneConfigUI.open("oneconfig:mods") } }
		PanelIcon("eye", "Video settings") { Editor.openElsewhere { Minecraft.getInstance().gui.setScreen(videoOptionsScreen(EditorScreen())) } }
	}
}

@Composable
private fun ProjectPicker() {
	var renaming by remember { mutableStateOf(false) }
	Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
		Crossfade(renaming, Modifier.width(PROJECT_WIDTH), tween(FADE_MILLIS)) { editing ->
			if (editing) {
				TextInput(Editor.projectName, Modifier.fillMaxWidth(), focusNow = true, filter = { it.filterNot { c -> c in NAME_UNSAFE }.take(MAX_PROJECT_NAME) }) {
					Editor.renameProject(it)
					renaming = false
					Editor.projectName
				}
			} else {
				Select(Editor.projectName, (Editor.projects + Editor.projectName).distinct(), { Editor.openProject(it) }, Modifier.fillMaxWidth(), label = { it })
			}
		}
		PanelIcon("text-input", "Rename this project") { renaming = true }
		PanelIcon("trash", "Delete the current project", enabled = Editor.projectName != "Untitled") { Editor.deleteProject() }
		PanelIcon("refresh-cw", "Re-import and rebuild checkpoint cache", enabled = Editor.clips.isNotEmpty() && !Editor.preloading) { Editor.reimportCheckpoints() }
		PanelIcon("plus", "New project. Your current one stays saved") { Editor.newProject() }
	}
}

@Composable
private fun PageTab(title: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
	val theme = OneConfigTheme.current
	val line by animateColorAsState(if (selected) OneConfigTheme.accent else Color.Transparent, tween(FADE_MILLIS))
	Box(
		Modifier.fillMaxHeight().onClick(rememberInteractionSource(), enabled, onClick).padding(horizontal = 14.dp),
		contentAlignment = Alignment.Center,
	) {
		Label(
			title,
			color = when {
				!enabled -> theme.textColorSecondary
				selected -> theme.textColor
				else -> muted()
			},
			weight = FontWeight.Medium,
		)
		Box(Modifier.matchParentSize().wrapContentHeight(Alignment.Bottom).height(TAB_LINE).background(line))
	}
}

@Composable
private fun SlidePane(open: Boolean, width: Dp, edge: Alignment.Horizontal, content: @Composable ColumnScope.() -> Unit) {
	val shown by animateDpAsState(if (open) width else 0.dp, panelMotion(Dp.VisibilityThreshold))
	if (shown == 0.dp) return
	val theme = OneConfigTheme.current
	if (edge == Alignment.Start) VerticalLine()
	Box(Modifier.width(shown).fillMaxHeight().clipToBounds().background(theme.sidebarBackground)) {
		Column(
			Modifier.fillMaxHeight()
				.wrapContentWidth(edge, unbounded = true)
				.width(width)
				.padding(PANEL_PADDING),
			content = content,
		)
	}
	if (edge == Alignment.End) VerticalLine()
}

@Composable
private fun TimelinePane(exporting: Boolean, normalHeight: Dp) {
	val height by animateDpAsState(if (exporting) BAR_HEIGHT else normalHeight + TRACK_HEIGHT_EXTRA, panelMotion(Dp.VisibilityThreshold))
	val tools by animateFloatAsState(if (exporting) 0f else 1f, tween(FADE_MILLIS))
	Column(
		Modifier.fillMaxWidth()
			.height(height)
			.clipToBounds()
			.background(OneConfigTheme.current.sidebarBackground)
			.padding(horizontal = PANEL_PADDING),
	) {
		Row(
			Modifier.fillMaxWidth().height(BAR_HEIGHT),
			horizontalArrangement = Arrangement.spacedBy(16.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Transport()
			if (tools > 0f) {
				Row(
					Modifier.weight(1f).graphicsLayer { alpha = tools },
					horizontalArrangement = Arrangement.spacedBy(16.dp),
					verticalAlignment = Alignment.CenterVertically,
				) {
					EditTools()
					Spacer(Modifier.weight(1f))
					ViewTools()
				}
			}
		}
		if (height > BAR_HEIGHT) {
			TimelineTrack(
				Modifier.fillMaxWidth()
					.wrapContentHeight(Alignment.Top, unbounded = true)
					.height(TRACK_HEIGHT),
			)
		}
	}
}

@Composable
private fun ResizeDivider(vertical: Boolean, onDelta: (Float) -> Unit, onDragStopped: () -> Unit = {}) {
	val theme = OneConfigTheme.current
	val modifier = if (vertical) Modifier.width(6.dp).fillMaxHeight() else Modifier.fillMaxWidth().height(6.dp)
	Box(
		modifier
			.background(theme.sidebarBackground)
			.draggable(
				orientation = if (vertical) Orientation.Horizontal else Orientation.Vertical,
				state = rememberDraggableState(onDelta),
				onDragStopped = { onDragStopped() },
			),
		contentAlignment = Alignment.Center,
	) {
		val grip = if (vertical) Modifier.width(1.dp).fillMaxHeight().padding(vertical = 6.dp) else Modifier.fillMaxWidth().height(1.dp).padding(horizontal = 6.dp)
		Box(grip.background(theme.borderColor))
	}
}

@Composable
private fun lineColor(): Color = OneConfigTheme.current.run { borderColor.compositeOver(sidebarBackground) }

@Composable
private fun HorizontalLine() {
	Box(Modifier.fillMaxWidth().height(1.dp).background(lineColor()))
}

@Composable
private fun VerticalLine() {
	Box(Modifier.width(1.dp).fillMaxHeight().background(lineColor()))
}
