package org.polyfrost.keyframe.recording

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.sounds.SoundEvents
import org.polyfrost.keyframe.KeyframeConfig
import org.polyfrost.keyframe.decodeChannel
import org.polyfrost.keyframe.compat.sendOverlayMessage
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.execute
import org.polyfrost.keyframe.compat.tick
*///?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.map
*///?}
import org.polyfrost.keyframe.editor.TICKS_PER_SECOND
import org.polyfrost.keyframe.export.MAX_PRE_ROLL_TICKS
import org.polyfrost.keyframe.playback.packetId
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.Deflater
import java.util.BitSet

internal fun mergeClip(pending: List<Clip>, clip: Clip): List<Clip> {
	val (overlapping, rest) = pending.partition { it.start <= clip.end && clip.start <= it.end }
	return rest + overlapping.fold(clip) { merged, other -> Clip(minOf(merged.start, other.start), maxOf(merged.end, other.end)) }
}

internal fun clipsAtClose(pending: List<Clip>, tick: Int): List<Clip> =
	pending.map { it.copy(end = minOf(it.end, tick)) }.filter { it.end > it.start }

private const val CLIP_TAIL_TICKS = 20
private val KEPT_BEFORE_CLIP = setOf(
	ReplayFile.SNAPSHOT,
	ReplayFile.SCREEN_TRANSITION,
	ReplayFile.SCREEN_STATE,
	ReplayFile.CHANNEL,
	ReplayFile.CHAT_HISTORY,
	ReplayFile.WINDOW_SIZE,
	ReplayFile.RESOURCE_PACKS,
	ReplayFile.CONFIG_CHANGE,
)

internal class ClipBoot(
	val login: BitSet,
	val respawn: BitSet,
	val chunk: BitSet,
	val spawn: BitSet,
	val position: BitSet,
	val expand: (payload: ByteArray, tick: Int) -> List<ReplayRecord>?,
)

private class ClipWindow(val from: Int, val fromTick: Int, val to: Int, val world: List<ReplayRecord>?)

private fun clipWindows(from: Path, protocol: Int, clips: List<Clip>, boot: ClipBoot): List<ClipWindow> {
	val targets = clips.map { maxOf(it.start - MAX_PRE_ROLL_TICKS, 0) to it.end + CLIP_TAIL_TICKS }.sortedBy { it.first }
	val windows = ArrayList<ClipWindow>()
	val entries = EntryTracker()
	var boundary = 0
	var boundaryTick = 0
	var world: ReplayRecord? = null
	var worldOrdinal = 0
	var ordinal = -1
	var next = 0
	fun assign() {
		val end = targets[next++].second
		val expanded = world?.let { boot.expand(it.payload, it.tick) }
		windows += if (expanded != null) ClipWindow(worldOrdinal, world!!.tick, end, expanded) else ClipWindow(boundary, boundaryTick, end, null)
	}
	ReplayReader(from, protocol).use { reader ->
		while (next < targets.size) {
			val record = reader.next { type, _ -> type == ReplayFile.WORLD } ?: break
			ordinal++
			while (next < targets.size && record.tick > targets[next].first) assign()
			val entry = entries.isEntry(record)
			when {
				record.type == ReplayFile.SESSION_BREAK -> {
					// A disconnected/menu segment starts at this boundary, not at
					// the beginning of the entire recording.
					boundary = ordinal
					boundaryTick = record.tick
					world = null
				}
				entry -> {
					boundary = ordinal
					boundaryTick = record.tick
					world = null
				}
				record.type == ReplayFile.WORLD -> {
					world = record
					worldOrdinal = ordinal
				}
			}
		}
	}
	while (next < targets.size) assign()
	return windows.fold(emptyList()) { merged, window ->
		val last = merged.lastOrNull()
		if (last != null && window.fromTick <= last.to) merged.dropLast(1) + ClipWindow(last.from, last.fromTick, maxOf(last.to, window.to), last.world)
		else merged + window
	}
}

internal fun trimClips(from: Path, to: Path, protocol: Int, clips: List<Clip>, lastTick: Int, boot: ClipBoot) {
	val windows = clipWindows(from, protocol, clips, boot)
	val selectedClips = clips.toHashSet()
	val writtenClips = HashSet<Clip>()
	val temp = to.resolveSibling("${to.fileName}.tmp")
	Files.deleteIfExists(temp)
	ReplayReader(from, protocol).use { reader ->
		val writer = ReplayWriter(temp, reader.header, COPY_QUEUE_CAPACITY, Deflater.BEST_SPEED)
		val entries = EntryTracker()
		val config = ArrayList<ReplayRecord>()
		val login = ArrayList<ReplayRecord>()
		val respawn = ArrayList<ReplayRecord>()
		var run: MutableList<ReplayRecord>? = null
		var position: ReplayRecord? = null
		val latest = LinkedHashMap<Any, ReplayRecord>()
		var index = 0
		var ordinal = -1
		var opened = false
		fun writeAt(tick: Int, records: Collection<ReplayRecord>) = records.forEach { writer.write(it.type, tick, it.payload) }
		while (true) {
			val record = reader.next() ?: break
			ordinal++
			val requestedClipMarker = record.type == ReplayFile.CLIP && decodeClip(record.payload) in selectedClips
			if (record.tick > lastTick && !requestedClipMarker) continue
			while (index < windows.size && record.tick > windows[index].to) index++
			val window = windows.getOrNull(index)
			if (window != null && ordinal == window.from) {
				if (opened) writer.write(ReplayFile.SESSION_BREAK, record.tick, ByteArray(0))
				opened = true
				if (window.world != null) {
					writeAt(record.tick, config)
					writeAt(record.tick, login)
					writeAt(record.tick, respawn)
					position?.let { writeAt(record.tick, listOf(it)) }
				}
				writeAt(record.tick, latest.values)
				window.world?.let { writeAt(record.tick, it) }
			}
			if (entries.isEntry(record) || record.type == ReplayFile.SESSION_BREAK) {
				config.clear()
				login.clear()
				respawn.clear()
				run = null
				position = null
			}
			when (record.type) {
				ReplayFile.CONFIG_FRAME -> config += record
				ReplayFile.PLAY_FRAME -> {
					val id = packetId(record.payload)
					when {
						id < 0 -> {}
						boot.login[id] -> {
							login.clear()
							respawn.clear()
							position = null
							run = login
						}
						boot.respawn[id] -> {
							respawn.clear()
							position = null
							run = respawn
						}
						boot.chunk[id] -> run = null
						boot.position[id] -> position = record
					}
					if (id >= 0 && !boot.spawn[id] && !boot.position[id]) run?.add(record)
				}
				in KEPT_BEFORE_CLIP -> latest[if (record.type == ReplayFile.CHANNEL) "channel:${decodeChannel(record.payload)?.first}" else record.type] = record
			}
			if (record.type == ReplayFile.MARKER) continue
			if (record.type == ReplayFile.CLIP) {
				val clip = decodeClip(record.payload)
				if (clip in selectedClips) {
					writer.write(record.type, record.tick, record.payload)
					writtenClips += clip
				}
				continue
			}
			if (window != null && ordinal >= window.from) writer.write(record.type, record.tick, record.payload)
		}
		writer.close()
		writer.failure?.let { throw it }
	}
	if (!writtenClips.containsAll(selectedClips)) {
		Files.deleteIfExists(temp)
		throw IOException("The trimmed replay did not retain its requested clip boundary")
	}
	Files.move(temp, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

private const val DOUBLE_TAP_TICKS = 8
private const val MARKER_COLOUR = 0xFFFFFF

object ShadowReplay {
	private var lastSave = Int.MIN_VALUE / 2

	var paused = false
		private set
	internal var resumedAt = 0

	val keepsClips: Boolean get() = KeyframeConfig.shadowReplay && !paused

	fun setEnabled(enabled: Boolean) {
		if (KeyframeConfig.shadowReplay == enabled) return
		KeyframeConfig.shadowReplay = enabled
		onEnabledChanged(enabled)
		KeyframeConfig.save()
	}

	internal fun onEnabledChanged(enabled: Boolean) {
		paused = false
		resumedAt = Recorder.currentTick
		if (enabled) Recorder.ensureMenuRecording() else Recorder.stopShadowReplay()
	}

	fun statusLabel(): String = when {
		!KeyframeConfig.shadowReplay -> "Shadow Replay: OFF"
		paused -> "Shadow Replay: PAUSED"
		else -> "Shadow Replay: ON"
	}

	fun saveLast() = saveExact(KeyframeConfig.clipLength.coerceIn(5, 120))

	fun save(seconds: Int) = saveDuration(seconds, allowDoubleTap = true)

	fun saveExact(seconds: Int) = saveDuration(seconds, allowDoubleTap = false)

	private fun saveDuration(seconds: Int, allowDoubleTap: Boolean) {
		if (seconds <= 0) return
		val player = Minecraft.getInstance().player
		if (paused) {
			player?.sendOverlayMessage("Shadow Replay is paused")
			return
		}
		if (!KeyframeConfig.shadowReplay) return
		val now = Recorder.currentTick
		val doubled = allowDoubleTap && now - lastSave <= DOUBLE_TAP_TICKS
		lastSave = if (allowDoubleTap && doubled) Int.MIN_VALUE / 2 else now
		val length = if (doubled) seconds * 2 else seconds
		val end = if (doubled || !allowDoubleTap) now else now + DOUBLE_TAP_TICKS
		if (Recorder.requestClip(maxOf(now - length * TICKS_PER_SECOND, resumedAt), end)) {
			player?.sendOverlayMessage("Saving the last $length seconds")
		}
	}

	fun addMarker() {
		if (!Recorder.writeHighlight(MARKER_COLOUR, "Marker")) return
		Minecraft.getInstance().player?.sendOverlayMessage("Marker added")
	}

	internal fun offer(kind: HighlightKind, clip: Clip) {
		// Automatic event highlights are intentionally disabled. Clips are
		// created only by an explicit manual save keybind.
	}

	fun acceptOffer() = Unit

	fun declineOffer() = Unit

	fun togglePause() {
		paused = !paused
		if (!paused) resumedAt = Recorder.currentTick
		Minecraft.getInstance().player?.sendOverlayMessage(if (paused) "Shadow Replay paused" else "Shadow Replay resumed")
	}

	internal fun announceSaved() {
		val volume = (KeyframeConfig.clipSoundVolume / 100f).coerceIn(0f, 1f)
		if (volume <= 0f) return
		Minecraft.getInstance().execute {
			Minecraft.getInstance().soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME.value(), 1f, volume))
		}
	}
}
