package org.polyfrost.keyframe.playback

import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.Util
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
//? if >=1.21.1 {
import net.minecraft.network.chat.Component
import net.minecraft.client.gui.screens.LevelLoadingScreen
//?}
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.Connection
import org.polyfrost.compose.minecraft.screen.ComposeScreen
import org.polyfrost.keyframe.Channels
import org.polyfrost.keyframe.decodeChannel
import org.polyfrost.keyframe.KeyframeMod
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.Component
import org.polyfrost.keyframe.compat.LevelLoadingScreen
import org.polyfrost.keyframe.compat.disconnect
import org.polyfrost.keyframe.compat.open
import org.polyfrost.keyframe.compat.tick
*///?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.hud
import org.polyfrost.keyframe.compat.overlay
import org.polyfrost.keyframe.compat.screen
import org.polyfrost.keyframe.compat.setScreen
//?}
import org.polyfrost.keyframe.editor.Editor
import org.polyfrost.keyframe.editor.EditorScreen
import org.polyfrost.keyframe.editor.EditorExport
import org.polyfrost.keyframe.export.AudioCapture
import org.polyfrost.keyframe.export.Export
import org.polyfrost.keyframe.export.ExportSettings
import org.polyfrost.keyframe.export.MAX_PRE_ROLL_TICKS
import org.polyfrost.keyframe.export.PreviewTexture
import org.polyfrost.keyframe.export.exportFrames
import org.polyfrost.keyframe.recording.Clip
import org.polyfrost.keyframe.recording.ClipBoot
import org.polyfrost.keyframe.recording.EntryTracker
import org.polyfrost.keyframe.recording.Recorder
import org.polyfrost.keyframe.recording.ReplayFile
import org.polyfrost.keyframe.recording.ReplayHeader
import org.polyfrost.keyframe.recording.ReplayReader
import org.polyfrost.keyframe.recording.ReplayRecord
import org.polyfrost.keyframe.recording.ReplayPreloader
import org.polyfrost.keyframe.recording.ServerPacks
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.BitSet
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.security.MessageDigest
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.concurrent.thread
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.ceil

private const val ROLL_BUDGET_NANOS = 25_000_000L
private const val BAKE_ROLL_BUDGET_NANOS = 12_000_000L
private const val BAKE_WORLD_TIMEOUT_NANOS = 30_000_000_000L
private const val CATCH_UP_GAP_NANOS = 500_000L
private const val SETTLE_TICKS = 5
private const val INITIAL_WORLD_SETTLE_TICKS = 20
private const val BAKED_CHECKPOINT_TICKS = 150
private const val EXPORT_PRUNE_INTERVAL_TICKS = 200
private const val EXPORT_HISTORY_TAIL_TICKS = 40
private val CARRIED_TYPES = setOf(ReplayFile.SNAPSHOT, ReplayFile.SCREEN_TRANSITION, ReplayFile.SCREEN_STATE, ReplayFile.CHANNEL, ReplayFile.CHAT_HISTORY)
private const val MAX_CHECKPOINTS = 256
private const val SKIP_AHEAD_TICKS = 600

internal fun checkpointBakeProgress(tick: Int, start: Int, end: Int): Float {
	val length = (end - start).coerceAtLeast(1)
	val elapsed = (tick - start).coerceIn(0, length)
	if (elapsed == length) return 1f
	val total = (length + BAKED_CHECKPOINT_TICKS - 1) / BAKED_CHECKPOINT_TICKS
	if (total == 1) return elapsed.toFloat() / length
	// Count completed checkpoint intervals from zero so progress starts at 0%.
	val checkpoint = (elapsed / BAKED_CHECKPOINT_TICKS).coerceAtMost(total - 1)
	val checkpointStart = checkpoint * BAKED_CHECKPOINT_TICKS
	val currentLength = minOf(BAKED_CHECKPOINT_TICKS, length - checkpointStart)
	val currentProgress = (elapsed - checkpointStart).toFloat() / currentLength
	return ((checkpoint + currentProgress) / total).coerceIn(0f, 0.999f)
}

internal fun entryBefore(entries: List<Int>, tick: Int): Int = entries.lastOrNull { it <= tick } ?: 0

internal fun packetId(payload: ByteArray): Int {
	var value = 0
	for (i in 0 until minOf(payload.size, 5)) {
		val byte = payload[i].toInt()
		value = value or ((byte and 0x7F) shl (7 * i))
		if (byte and 0x80 == 0) return value
	}
	return -1
}

internal interface CapturedWorld

internal class SavedChunk(val hash: Long, val size: Int, val deflated: ByteArray) {
	fun matches(bytes: ByteArray) = size == bytes.size && hash == hashOf(bytes)

	fun inflate(): ByteArray = Inflater().run {
		setInput(deflated)
		val out = ByteArray(size)
		var read = 0
		while (read < size) read += inflate(out, read, size - read)
		end()
		out
	}
}

internal class SavedWorld(val players: Set<UUID>, val chunks: Map<Long, SavedChunk>, val frames: List<ByteArray>, val titleTime: Int = 0) : CapturedWorld

internal fun <T> packChunks(raw: Map<Long, T>, previous: SavedWorld?, encode: (T) -> ByteArray): Map<Long, SavedChunk> = raw.mapValues { (pos, chunk) ->
	val bytes = encode(chunk)
	previous?.chunks?.get(pos)?.takeIf { it.matches(bytes) } ?: SavedChunk(hashOf(bytes), bytes.size, deflate(bytes))
}

internal fun hashOf(bytes: ByteArray): Long {
	val crc = CRC32().apply { update(bytes) }.value
	val adler = Adler32().apply { update(bytes) }.value
	return (crc shl 32) or adler
}

internal fun deflate(bytes: ByteArray): ByteArray {
	val deflater = Deflater(Deflater.BEST_SPEED)
	deflater.setInput(bytes)
	deflater.finish()
	val out = ByteArrayOutputStream(bytes.size / 4)
	val buffer = ByteArray(64 * 1024)
	while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
	deflater.end()
	return out.toByteArray()
}

private const val MAX_BLOB_LEN = 32 shl 20

internal fun DataOutputStream.writeBlob(bytes: ByteArray) {
	writeInt(bytes.size)
	write(bytes)
}

internal fun DataInputStream.readBlob(): ByteArray {
	val size = readInt()
	if (size !in 0..MAX_BLOB_LEN) throw IOException("Bad blob length $size")
	return readNBytes(size).also { if (it.size != size) throw IOException("Truncated blob") }
}

internal fun DataOutputStream.writeSavedWorld(world: SavedWorld) {
	writeInt(world.players.size)
	for (uuid in world.players) {
		writeLong(uuid.mostSignificantBits)
		writeLong(uuid.leastSignificantBits)
	}
	writeInt(world.chunks.size)
	for ((pos, chunk) in world.chunks) {
		writeLong(pos)
		writeLong(chunk.hash)
		writeInt(chunk.size)
		writeBlob(chunk.deflated)
	}
	writeInt(world.frames.size)
	world.frames.forEach { writeBlob(it) }
	writeInt(world.titleTime)
}

internal fun DataInputStream.readSavedWorld(): SavedWorld {
	val players = List(readInt()) { UUID(readLong(), readLong()) }.toSet()
	val chunks = HashMap<Long, SavedChunk>()
	repeat(readInt()) { chunks[readLong()] = SavedChunk(readLong(), readInt(), readBlob()) }
	return SavedWorld(players, chunks, List(readInt()) { readBlob() }, readInt())
}

internal class WorldRecord(val key: String, val latest: Map<Int, ByteArray>, val transition: ByteArray?, val chat: ByteArray?, val world: ByteArray) {
	fun encode(): ByteArray {
		val bytes = ByteArrayOutputStream()
		DataOutputStream(bytes).use { out ->
			out.writeUTF(key)
			out.writeInt(latest.size)
			for ((id, frame) in latest) {
				out.writeInt(id)
				out.writeBlob(frame)
			}
			for (optional in listOf(transition, chat)) {
				out.writeBoolean(optional != null)
				optional?.let { out.writeBlob(it) }
			}
			out.write(world)
		}
		return bytes.toByteArray()
	}

	companion object {
		fun decode(payload: ByteArray): WorldRecord = DataInputStream(ByteArrayInputStream(payload)).use { input ->
			val key = input.readUTF()
			val latest = LinkedHashMap<Int, ByteArray>()
			repeat(input.readInt()) { latest[input.readInt()] = input.readBlob() }
			val transition = if (input.readBoolean()) input.readBlob() else null
			val chat = if (input.readBoolean()) input.readBlob() else null
			WorldRecord(key, latest, transition, chat, input.readAllBytes())
		}
	}
}

internal class Checkpoint(
	val tick: Int,
	val world: CapturedWorld,
	val latest: Map<Int, ByteArray>,
	val carried: Map<String, ReplayRecord>,
	val slots: Map<Int, ByteArray>,
	val chat: ByteArray?,
)

/**
 * Holds client-thread baked snapshots independently of a live replay session.
 * The cache is bounded conservatively because each snapshot may reference many
 * compressed chunks and packet payloads.
 */
internal object ReplayCheckpointCache {
	private const val MAX_BYTES = 768L shl 20

	private data class Entry(
		val modified: Long,
		val size: Long,
		val checkpoints: List<Checkpoint>,
		val cost: Long,
	)

	private const val CACHE_MAGIC = 0x4B464331
	private const val CACHE_VERSION = 1
	private const val MAX_DISK_CHECKPOINTS = 200_000
	private val entries = LinkedHashMap<Path, Entry>(8, 0.75f, true)
	private var cachedBytes = 0L
	private val diskLock = Any()

	private fun cachePath(file: Path, modified: Long, size: Long): Path {
		val normalized = file.toAbsolutePath().normalize().toString()
		val key = MessageDigest.getInstance("SHA-256").digest("$normalized|$modified|$size".toByteArray())
		val name = key.joinToString("") { "%02x".format(it.toInt() and 0xff) } + ".kfcache"
		return Minecraft.getInstance().gameDirectory.toPath().resolve("config/keyframe/cache").resolve(name)
	}

	@Synchronized
	fun store(file: Path, checkpoints: List<Checkpoint>): Boolean {
		if (checkpoints.isEmpty()) return false
		val path = file.toAbsolutePath().normalize()
		val metadata = runCatching { Files.getLastModifiedTime(path).toMillis() to Files.size(path) }.getOrNull() ?: return false
		val snapshots = checkpoints.toList()
		val cost = estimate(snapshots)
		if (cost <= 0L) return false
		val entry = Entry(metadata.first, metadata.second, snapshots, cost)
		persist(path, entry)
		if (cost > MAX_BYTES) return false
		remember(path, entry)
		return true
	}

	private fun remember(path: Path, entry: Entry) {
		entries.remove(path)?.let { cachedBytes -= it.cost }
		while (cachedBytes + entry.cost > MAX_BYTES && entries.isNotEmpty()) {
			val iterator = entries.entries.iterator()
			val oldest = iterator.next()
			cachedBytes -= oldest.value.cost
			iterator.remove()
		}
		entries[path] = entry
		cachedBytes += entry.cost
	}

	@Synchronized
	fun load(file: Path): List<Checkpoint> {
		val path = file.toAbsolutePath().normalize()
		val metadata = runCatching { Files.getLastModifiedTime(path).toMillis() to Files.size(path) }.getOrNull() ?: return emptyList()
		val cached = entries[path]
		if (cached != null) {
			if (cached.modified == metadata.first && cached.size == metadata.second) return cached.checkpoints
			entries.remove(path)
			cachedBytes -= cached.cost
		}
		val snapshots = readDisk(path, metadata.first, metadata.second) ?: return emptyList()
		val cost = estimate(snapshots)
		if (cost in 1..MAX_BYTES) remember(path, Entry(metadata.first, metadata.second, snapshots, cost))
		return snapshots
	}

	@Synchronized
	fun invalidate(file: Path) {
		val path = file.toAbsolutePath().normalize()
		entries.remove(path)?.let { cachedBytes -= it.cost }
		val metadata = runCatching { Files.getLastModifiedTime(path).toMillis() to Files.size(path) }.getOrNull()
		if (metadata != null) runCatching { Files.deleteIfExists(cachePath(path, metadata.first, metadata.second)) }
	}

	private fun persist(file: Path, entry: Entry) {
		val diskFile = runCatching { cachePath(file, entry.modified, entry.size) }.getOrNull() ?: return
		thread(name = "Keyframe Checkpoint Cache", isDaemon = true) {
			synchronized(diskLock) {
				val temporary = diskFile.resolveSibling(diskFile.fileName.toString() + ".tmp")
				try {
					Files.createDirectories(diskFile.parent)
					DataOutputStream(Files.newOutputStream(temporary, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)).use { output ->
						output.writeInt(CACHE_MAGIC)
						output.writeInt(CACHE_VERSION)
						output.writeLong(entry.modified)
						output.writeLong(entry.size)
						output.writeInt(entry.checkpoints.size)
						for (checkpoint in entry.checkpoints) {
							val world = checkpoint.world as? SavedWorld ?: throw IOException("Unsupported checkpoint world format")
							output.writeInt(checkpoint.tick)
							output.writeSavedWorld(world)
							output.writeInt(checkpoint.latest.size)
							for ((id, payload) in checkpoint.latest) {
								output.writeInt(id)
								output.writeBlob(payload)
							}
							output.writeInt(checkpoint.carried.size)
							for ((key, record) in checkpoint.carried) {
								output.writeUTF(key)
								output.writeInt(record.type)
								output.writeInt(record.tick)
								output.writeBlob(record.payload)
							}
							output.writeInt(checkpoint.slots.size)
							for ((slot, payload) in checkpoint.slots) {
								output.writeInt(slot)
								output.writeBlob(payload)
							}
							output.writeBoolean(checkpoint.chat != null)
							checkpoint.chat?.let(output::writeBlob)
						}
					}
					try {
						Files.move(temporary, diskFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
					} catch (_: IOException) {
						Files.move(temporary, diskFile, StandardCopyOption.REPLACE_EXISTING)
					}
				} catch (e: Exception) {
					runCatching { Files.deleteIfExists(temporary) }
					LoggerFactory.getLogger(KeyframeMod.MOD_ID).warn("Could not persist checkpoint cache for {}", file.fileName, e)
				}
			}
		}
	}

	private fun readDisk(file: Path, modified: Long, size: Long): List<Checkpoint>? {
		val diskFile = runCatching { cachePath(file, modified, size) }.getOrNull() ?: return null
		if (!Files.isRegularFile(diskFile)) return null
		return try {
			DataInputStream(Files.newInputStream(diskFile).buffered()).use { input ->
				if (input.readInt() != CACHE_MAGIC || input.readInt() != CACHE_VERSION) return null
				if (input.readLong() != modified || input.readLong() != size) return null
				val count = input.readInt()
				if (count !in 1..MAX_DISK_CHECKPOINTS) return null
				val checkpoints = ArrayList<Checkpoint>(count)
				repeat(count) {
					val tick = input.readInt()
					val world = input.readSavedWorld()
					val latestCount = input.readInt()
					if (latestCount !in 0..8192) throw IOException("Invalid checkpoint packet count")
					val latest = LinkedHashMap<Int, ByteArray>(latestCount)
					repeat(latestCount) { latest[input.readInt()] = input.readBlob() }
					val carriedCount = input.readInt()
					if (carriedCount !in 0..4096) throw IOException("Invalid carried packet count")
					val carried = LinkedHashMap<String, ReplayRecord>(carriedCount)
					repeat(carriedCount) {
						val key = input.readUTF()
						carried[key] = ReplayRecord(input.readInt(), input.readInt(), input.readBlob())
					}
					val slotCount = input.readInt()
					if (slotCount !in 0..8192) throw IOException("Invalid slot packet count")
					val slots = HashMap<Int, ByteArray>(slotCount)
					repeat(slotCount) { slots[input.readInt()] = input.readBlob() }
					val chat = if (input.readBoolean()) input.readBlob() else null
					checkpoints += Checkpoint(tick, world, latest, carried, slots, chat)
				}
				if (input.read() != -1) throw IOException("Unexpected data after checkpoint cache")
				checkpoints
			}
		} catch (e: Exception) {
			LoggerFactory.getLogger(KeyframeMod.MOD_ID).warn("Ignoring invalid checkpoint cache for {}", file.fileName, e)
			runCatching { Files.deleteIfExists(diskFile) }
			null
		}
	}

	@Synchronized
	fun clear() {
		entries.clear()
		cachedBytes = 0L
	}

	private fun estimate(checkpoints: List<Checkpoint>): Long {
		// Checkpoints intentionally share unchanged compressed chunks and several
		// immutable packet payload arrays. Count each backing object once so the
		// bounded cache reflects retained heap rather than logical snapshot size.
		val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
		var bytes = 0L
		fun add(value: Any?, payloadBytes: Int, overhead: Long) {
			if (value != null && seen.add(value)) bytes += payloadBytes.toLong() + overhead
		}
		for (checkpoint in checkpoints) {
			bytes += 512L
			val world = checkpoint.world as? SavedWorld
			world?.let {
				bytes += it.players.size * 32L
				for ((_, chunk) in it.chunks) {
					add(chunk, 0, 48L)
					add(chunk.deflated, chunk.deflated.size, 16L)
				}
				it.frames.forEach { frame -> add(frame, frame.size, 24L) }
				bytes += it.chunks.size * 40L
			}
			checkpoint.latest.values.forEach { payload -> add(payload, payload.size, 24L) }
			checkpoint.carried.values.forEach { record ->
				add(record, 0, 48L)
				add(record.payload, record.payload.size, 24L)
			}
			checkpoint.slots.values.forEach { payload -> add(payload, payload.size, 24L) }
			checkpoint.chat?.let { add(it, it.size, 24L) }
		}
		return bytes
	}
}

private fun carryKey(record: ReplayRecord): String? = when (record.type) {
	ReplayFile.SNAPSHOT -> "snapshot"
	ReplayFile.SCREEN_TRANSITION -> "transition"
	ReplayFile.SCREEN_STATE -> "state"
	ReplayFile.CHANNEL -> decodeChannel(record.payload)?.let { "channel:${it.first}" }
	else -> null
}

abstract class KeyframeCore {
	private val logger = LoggerFactory.getLogger(KeyframeMod.MOD_ID)

	protected abstract val blockedConfig: BitSet?
	protected abstract val blockedPlay: BitSet
	protected abstract val loginPlay: BitSet
	protected abstract val worldChangePlay: BitSet
	protected abstract val noisyPlay: BitSet
	protected abstract val chatPlay: BitSet
	internal open val latestPlay = BitSet()
	internal open val bundlePlay = BitSet()

	protected open val hidesLoadingScreen = false

	protected open val levelReady: Boolean
		get() = true

	protected abstract fun openChannel(header: ReplayHeader): Pair<EmbeddedChannel, Connection>

	protected abstract fun frame(payload: ByteArray, skips: (Int) -> Boolean): Any?

	internal abstract fun clearWorld(level: ClientLevel, player: LocalPlayer)

	internal abstract fun scaleTicks(session: Session, rate: Float)

	protected open fun started() {}

	protected open fun stopped() {}

	protected open fun ticked(tick: Int) {}

	open fun sampleChatHistory(): ByteArray? = null

	protected open fun onChatHistory(payload: ByteArray) {}

	protected open fun onChatLine(payload: ByteArray) {}

	internal open fun captureWorld(channel: EmbeddedChannel, previous: CapturedWorld?): CapturedWorld? = null

	internal open fun restoreWorld(channel: EmbeddedChannel, world: CapturedWorld): List<ByteArray>? = null

	internal open fun restored(world: CapturedWorld) {}

	internal open fun captureLive(previous: CapturedWorld?): (() -> CapturedWorld)? = null

	internal open fun worldKey(): String? = null

	internal open fun encodeWorld(world: CapturedWorld): ByteArray? = null

	internal open fun decodeWorld(bytes: ByteArray): CapturedWorld? = null

	internal open fun observeRecorded(payload: ByteArray, id: Int) {}

	protected open fun skipsFrame(payload: ByteArray, id: Int) = false

	internal open val chunkPlay = BitSet()

	internal open val spawnPlay = BitSet()

	internal open val positionPlay = BitSet()

	internal open fun seedWorld(world: CapturedWorld): Pair<List<ByteArray>, CapturedWorld>? = null

	internal open fun seeded(world: CapturedWorld) = restored(world)

	internal val clipBoot by lazy { ClipBoot(loginPlay, worldChangePlay, chunkPlay, spawnPlay, positionPlay, ::expandWorld) }

	private fun expandWorld(payload: ByteArray, tick: Int): List<ReplayRecord>? = try {
		val record = WorldRecord.decode(payload)
		decodeWorld(record.world)?.let(::seedWorld)?.let { (frames, state) ->
			(record.latest.values + frames).map { ReplayRecord(ReplayFile.PLAY_FRAME, tick, it) } +
				listOfNotNull(
					encodeWorld(state)?.let { ReplayRecord(ReplayFile.WORLD_STATE, tick, it) },
					record.chat?.let { ReplayRecord(ReplayFile.CHAT_HISTORY, tick, it) },
					record.transition?.let { ReplayRecord(ReplayFile.SCREEN_TRANSITION, tick, it) },
				)
		}
	} catch (e: Exception) {
		logger.warn("Could not expand the world snapshot at tick {} for a clip", tick, e)
		null
	}

	private var session: Session? = null
	private var tickEnded = 0L
	private var burst = 0

	val active: Boolean
		get() = session != null

	private var optionsSaveDeferred = false

	fun deferOptionsSave(): Boolean {
		if (active) optionsSaveDeferred = true
		return active
	}

	val tick: Int
		get() = session?.tick ?: 0

	val baking: Boolean
		get() = session?.baking == true

	val bakeComplete: Boolean
		get() = session?.let { it.baking && it.tick >= it.bakeEndTick } == true

	val bakeFailed: Boolean
		get() = session?.bakeFailure != null

	val bakeFailureReason: String?
		get() = session?.bakeFailure

	val bakeCheckpointTotal: Int
		get() = session?.let { (((it.bakeEndTick - it.bakeStartTick).coerceAtLeast(1) + BAKED_CHECKPOINT_TICKS - 1) / BAKED_CHECKPOINT_TICKS).coerceAtLeast(1) } ?: 1

	val bakeCheckpointIndex: Int
		get() = session?.let { ((it.tick - it.bakeStartTick).coerceAtLeast(0) / BAKED_CHECKPOINT_TICKS + 1).coerceAtMost(bakeCheckpointTotal) } ?: 1

	val bakeCompletedCheckpoints: Int
		get() = session?.checkpoints?.size?.coerceAtMost(bakeCheckpointTotal) ?: 0

	fun cancelBaking(file: Path? = null) {
		val active = session ?: return
		if (file != null && active.file.toAbsolutePath().normalize() != file.toAbsolutePath().normalize()) return
		if (!active.baking && active.bakeFailure == null) return
		active.bakeCancelled = true
		active.baking = false
		active.checkpoints.clear()
		stop(if (Editor.importPanelVisible) EditorScreen(importRendering = true) else EditorScreen())
	}

	private fun failBake(active: Session, reason: String, cause: Throwable? = null) {
		if (active.bakeFailure != null || active.bakeCancelled) return
		active.bakeFailure = reason
		active.baking = false
		active.checkpoints.clear()
		if (cause == null) logger.warn("Checkpoint bake aborted for {}: {}", active.file.fileName, reason)
		else logger.warn("Checkpoint bake aborted for {}: {}", active.file.fileName, reason, cause)
	}

	fun bakeProgress(): Float {
		val active = session?.takeIf { it.baking } ?: return 0f
		if (active.bakeTotalWorkBytes > 0L) {
			return (active.bakeProcessedWorkBytes.toDouble() / active.bakeTotalWorkBytes)
				.toFloat().coerceIn(0f, 1f)
		}
		return checkpointBakeProgress(active.tick, active.bakeStartTick, active.bakeEndTick)
	}

	fun finishBaking(): Int {
		val active = session?.takeIf { it.baking && it.tick >= it.bakeEndTick } ?: return 0
		val stored = ReplayCheckpointCache.store(active.file, active.checkpoints)
		active.baking = false
		ScreenReplay.flush()
		return if (stored) active.checkpoints.size else 0
	}

	private var animationTime = 0L
	private var animationSampled = Util.getNanos()

	fun animationNanos(): Long {
		val now = Util.getNanos()
		val preview = session?.takeIf { it.preview }
		val rate = Export.speed() ?: preview?.let { if (it.playing) it.clipSpeed * it.speed * it.playbackRate else 0f } ?: 1f
		animationTime += ((now - animationSampled).coerceAtLeast(0) * rate.toDouble()).toLong()
		animationSampled = now
		return animationTime
	}

	fun time(partialTick: Float): Double {
		val session = session ?: return 0.0
		if (session.fastSeeking || (session.preview && !session.playing)) {
			return if (session.preview) session.tick.toDouble().coerceIn(0.0, session.clip.end.toDouble()) else session.tick.toDouble()
		}
		if (session.preview) {
			// Partial ticks follow replay speed and the accumulated fractional tick.
			val rate = session.clipSpeed * session.speed * session.playbackRate
			return (session.tick + session.playbackAccumulator + partialTick.toDouble() * rate)
				.coerceIn(0.0, session.clip.end.toDouble())
		}
		return session.tick + partialTick.toDouble()
	}

	val previewing: Boolean
		get() = session?.preview == true

	val exporting: Boolean
		get() = session?.export != null

	val fastSeeking: Boolean
		get() = session?.fastSeeking == true

	val file: Path?
		get() = session?.file

	val silentExport: Boolean
		get() = session?.export?.audio == false

	val blocksInput: Boolean
		get() = active && !previewing

	private var replayingChat = false

	val blocksChat: Boolean
		get() = active && !replayingChat

	val mutesChatEvents: Boolean
		get() = session?.let { it.export == null } == true

	val loaded: Boolean
		get() = Minecraft.getInstance().let { it.level != null && it.gui.screen() !is LevelLoadingScreen } && levelReady

	val inMenu: Boolean
		get() = session?.worldChanged == true && Minecraft.getInstance().level == null

	val settled: Boolean
		get() = session?.let { (loaded || inMenu) && it.tick >= it.rollTo && it.settle == 0 } == true

	val rolling: Boolean
		get() = session?.let { it.preview && it.tick < it.rollTo } == true

	val quietLeadIn: Boolean
		get() = session?.let { it.export?.quietLeadIn == true && it.tick < it.clip.start } == true

	val canRewind: Boolean
		get() = session?.let { !it.worldChanged || it.checkpoints.any { checkpoint -> checkpoint.tick < it.tick } || fileWorld(it, it.tick - 1) != null } == true

	val held: Boolean
		get() = session?.let { it.preview && !it.playing && it.settle == 0 && it.tick >= it.rollTo && loaded } == true

	var playing: Boolean
		get() = session?.playing == true
		set(value) {
			session?.playing = value
		}

	var speed: Int
		get() = session?.speed ?: 1
		set(value) {
			session?.speed = value
		}

	var clipSpeed: Float
		get() = session?.clipSpeed ?: 1f
		set(value) {
			session?.clipSpeed = value
		}

	var playbackRate: Float
		get() = session?.playbackRate ?: 1f
		set(value) {
			session?.playbackRate = value.coerceIn(0.25f, 4f)
		}

	var gameAudioMuted: Boolean
		get() = session?.takeIf { it.preview }?.let { replay ->
			replay.gameAudioMuted || !replay.playing || !replay.initialWorldPrimed || replay.settle > 0
		} == true
		set(value) {
			session?.takeIf { it.preview }?.gameAudioMuted = value
		}

	val audioPlaybackRate: Float
		get() = session?.takeIf { it.preview && it.playing }?.let {
			(it.clipSpeed * it.speed * it.playbackRate).coerceIn(0.25f, 4f)
		} ?: 1f

	/**
	 * Returns the fractional source-tick offset and playback rate for slow
	 * preview interpolation. Entity rendering should span only the replay
	 * fraction advanced during the current client tick.
	 */
	internal val previewPositionInterpolation: Pair<Double, Double>?
		get() {
			val active = session?.takeIf {
				it.preview && it.playing && !it.fastSeeking && it.tick >= it.rollTo && it.settle == 0
			} ?: return null
			val rate = active.clipSpeed * active.speed * active.playbackRate
			if (rate <= 0f || rate > 0.5f) return null
			return active.playbackAccumulator.coerceIn(0.0, 1.0) to rate.toDouble()
		}

	@JvmOverloads
	fun start(
		file: Path,
		export: ExportSettings? = null,
		range: Clip? = null,
		preview: Boolean = false,
		entries: List<Int> = emptyList(),
		worlds: List<Int> = emptyList(),
		bakeCheckpoints: Boolean = false,
	) {
		val mc = Minecraft.getInstance()
		check(session == null && mc.level == null) { "Keyframe starts only from outside a world" }
		Recorder.finish()
		val protocol = SharedConstants.getCurrentVersion().protocolVersion
		val clip = range ?: ReplayReader(file, protocol).use { it.lastClip() } ?: error("$file has no recorded clip")
		if (export?.audio == true) AudioCapture.arm()
		val reader = ReplayReader(file, protocol)
		val (channel, connection) = openChannel(reader.header)
		val session = Session(file, reader, channel, connection, clip, export, preview, entries, worlds)
		session.origin = entryBefore(entries, session.rollTo)
		this.session = session
		if (preview) {
			LocalEvents.clearLoops()
			LocalEvents.stopWorldSounds()
			PreviewTexture.clear()
		}
		FreeCamera.reset()
		export?.let { FreeCamera.load(it.camera, it.cameraEase) }
		Puppet.begin(sideReader(session))
		ScreenReplay.begin(sideReader(session))
		Voice.begin(sideReader(session), export != null)
		skipToOrigin(session)
		if (bakeCheckpoints && preview && export == null) {
			session.baking = true
			session.bakeStartTick = maxOf(session.tick, clip.start)
			session.bakeEndTick = clip.end
			session.bakeTotalWorkBytes = ReplayPreloader.bakeWorkBytes(file, session.bakeStartTick, session.bakeEndTick)
			// First replay only through the clip start so Minecraft can finish
			// constructing the client world. The full bake begins once loaded.
			session.rollTo = clip.start
			session.settle = 0
		} else if (preview && export == null) {
			session.checkpoints.addAll(ReplayCheckpointCache.load(file))
		}
		ServerPacks.replay(file, protocol, clip.start)
		ConfigReplay.begin(file, protocol)
		started()
	}

	fun moveTo(tick: Int): Boolean {
		val session = session ?: return false
		if (tick != session.tick || tick == 0) {
			// Forward seeking and timeline scrubbing continue the existing replay
			// session. Resetting ScreenReplay here tears down and reconstructs its
			// detached GUI every time the playhead moves; actual rewind/checkpoint
			// restoration already resets it in swapReaders().
			PreviewTexture.clear()
		}
		session.fastSeeking = tick < session.tick
		val entry = entryBefore(session.entries, tick)
		val checkpoint = session.checkpoints.lastOrNull { it.tick <= tick }
		if (tick >= session.tick) {
			if (checkpoint != null && checkpoint.tick - session.tick > SKIP_AHEAD_TICKS && restore(session, checkpoint, tick)) return true
			if (entry > session.tick) return false
			seek(tick)
			return true
		}
		val world = fileWorld(session, tick)
		val restored = (world != null && (checkpoint == null || world > checkpoint.tick) && restoreFile(session, world, tick)) ||
			(checkpoint != null && restore(session, checkpoint, tick)) ||
			(entry == session.origin && rewind(tick))
		if (!restored) session.fastSeeking = false
		return restored
	}

	private fun seek(tick: Int) {
		val session = session ?: return
		if (tick <= session.tick) return
		session.rollTo = tick
		session.settle = SETTLE_TICKS
	}

	private fun rewind(tick: Int, initialLoad: Boolean = false): Boolean {
		val session = session ?: return false
		val mc = Minecraft.getInstance()
		val level = mc.level ?: return false
		val player = mc.player ?: return false
		if ((!session.preview && session.export == null) || !loaded || session.worldChanged) return false
		val readers = openReaders(session, 0, session.origin) ?: return false
		swapReaders(session, readers)
		session.tick = 0
		session.pending = null
		session.rollTo = tick
		session.settle = if (initialLoad) INITIAL_WORLD_SETTLE_TICKS else SETTLE_TICKS
		session.initialWorldPrimed = true
		session.rewound = true
		session.latest.clear()
		session.carried.clear()
		clearWorld(level, player)
		skipToOrigin(session)
		return true
	}

	private fun restore(session: Session, checkpoint: Checkpoint, tick: Int): Boolean {
		val mc = Minecraft.getInstance()
		val level = mc.level ?: return false
		val player = mc.player ?: return false
		if (!session.preview || !loaded) return false
		val frames = try {
			restoreWorld(session.channel, checkpoint.world)
		} catch (e: Exception) {
			logger.warn("Could not restore checkpoint at tick {}", checkpoint.tick, e)
			null
		} ?: return false
		val readers = openReaders(session, checkpoint.tick + 1, checkpoint.tick) ?: return false
		swapReaders(session, readers)
		session.tick = checkpoint.tick
		session.rollTo = maxOf(tick, checkpoint.tick)
		session.settle = SETTLE_TICKS
		session.rewound = true
		session.latest = LinkedHashMap(checkpoint.latest)
		session.carried = LinkedHashMap(checkpoint.carried)
		clearWorld(level, player)
		session.latest.values.forEach(::feedFrame)
		frames.forEach(::feedFrame)
		restored(checkpoint.world)
		checkpoint.chat?.let(::onChatHistory)
		for (key in listOf("transition", "state")) checkpoint.carried[key]?.let { carry(session, it) }
		checkpoint.carried.filterKeys { it.startsWith("channel:") }.values.forEach { carry(session, it) }
		checkpoint.carried["snapshot"]?.let { carry(session, it) }
		Puppet.restoreSlots(checkpoint.slots)
		session.pending = generateSequence { session.reader.next { _, recordTick -> recordTick > checkpoint.tick } }.firstOrNull { it.tick > checkpoint.tick }
		return true
	}

	private fun fileWorld(session: Session, tick: Int): Int? {
		val segment = entryBefore(session.entries, tick)
		if (segment != entryBefore(session.entries, maxOf(session.tick, session.origin))) return null
		return session.worlds.lastOrNull { it <= tick && it !in session.badWorlds && entryBefore(session.entries, it) == segment }
	}

	private fun jumpAhead(session: Session): Boolean {
		val world = fileWorld(session, session.rollTo) ?: return false
		val checkpoint = session.checkpoints.lastOrNull { it.tick <= session.rollTo }?.tick ?: session.tick
		return world - maxOf(session.tick, checkpoint) > SKIP_AHEAD_TICKS && restoreFile(session, world, session.rollTo)
	}

	private fun restoreFile(session: Session, at: Int, tick: Int): Boolean {
		val mc = Minecraft.getInstance()
		val level = mc.level ?: return false
		val player = mc.player ?: return false
		if (!session.preview || !loaded) return false
		val readers = openReaders(session, at, at) ?: return false
		val prepared = try {
			val payload = generateSequence { readers[0].next { type, recordTick -> type == ReplayFile.WORLD && recordTick == at } }
				.takeWhile { it.tick <= at }
				.firstOrNull { it.type == ReplayFile.WORLD && it.tick == at }
				?.payload ?: throw IOException("No world snapshot at tick $at")
			val record = WorldRecord.decode(payload)
			if (record.key != worldKey()) throw IOException("World snapshot at tick $at is in another dimension")
			val world = decodeWorld(record.world) ?: throw IOException("Unreadable world snapshot at tick $at")
			Triple(record, world, restoreWorld(session.channel, world) ?: throw IOException("Could not restore world snapshot at tick $at"))
		} catch (e: Exception) {
			logger.warn("Skipping recorded snapshot at tick {}", at, e)
			readers.forEach(ReplayReader::close)
			session.badWorlds += at
			return false
		}
		val (record, world, frames) = prepared
		swapReaders(session, readers)
		session.tick = at - 1
		session.rollTo = maxOf(tick, at)
		session.settle = SETTLE_TICKS
		session.rewound = true
		session.latest = LinkedHashMap(record.latest)
		session.carried.clear()
		clearWorld(level, player)
		session.latest.values.forEach(::feedFrame)
		frames.forEach(::feedFrame)
		restored(world)
		record.chat?.let(::onChatHistory)
		record.transition?.let { carry(session, ReplayRecord(ReplayFile.SCREEN_TRANSITION, at, it)) }
		return true
	}

	private fun openReaders(session: Session, mainFrom: Int, sideFrom: Int): List<ReplayReader>? {
		val protocol = session.reader.header.protocol
		return try {
			listOf(ReplayReader(session.file, protocol).apply { if (mainFrom > 0) skipBefore(mainFrom) }) +
				List(3) { ReplayReader(session.file, protocol).apply { skipBefore(sideFrom) } }
		} catch (e: IOException) {
			logger.warn("Could not reopen {}", session.file, e)
			null
		}
	}

	private fun swapReaders(session: Session, readers: List<ReplayReader>) {
		session.reader.close()
		Puppet.end()
		ScreenReplay.end()
		Channels.clearReplayed()
		session.reader = readers[0]
		Puppet.begin(readers[1])
		ScreenReplay.begin(readers[2])
		Voice.begin(readers[3], session.export != null)
		LocalEvents.clearLoops()
		session.pending = null
	}

	private fun checkpoint(session: Session) {
		if (!session.baking || session.captureFailed || !loaded) return
		if (session.tick - session.bakeStartTick < BAKED_CHECKPOINT_TICKS) return
		val previous = session.checkpoints.lastOrNull { it.tick <= session.tick }
		if (previous != null && session.tick - previous.tick < BAKED_CHECKPOINT_TICKS) return
		val world = try {
			captureWorld(session.channel, previous?.world)
		} catch (e: Exception) {
			failBake(session, "Could not capture a world checkpoint at tick ${session.tick}", e)
			null
		} ?: return
		val checkpoint = Checkpoint(session.tick, world, LinkedHashMap(session.latest), HashMap(session.carried), HashMap(Puppet.knownSlots), sampleChatHistory())
		val index = session.checkpoints.indexOfFirst { it.tick > session.tick }
		if (index < 0) session.checkpoints += checkpoint else session.checkpoints.add(index, checkpoint)
		if (session.checkpoints.size > MAX_CHECKPOINTS) session.checkpoints.removeAll(session.checkpoints.filterIndexed { i, _ -> i % 2 == 1 }.toSet())
	}

	private fun pruneExportHistory(session: Session) {
		if (session.tick - session.lastPruneTick < EXPORT_PRUNE_INTERVAL_TICKS) return
		val cutoff = session.tick - EXPORT_HISTORY_TAIL_TICKS
		// Export is forward-only: old restore snapshots and carried packet state are
		// no longer needed. Keep the reader's pending future record untouched.
		session.checkpoints.removeAll { it.tick < cutoff }
		session.badWorlds.removeAll { it < cutoff }
		session.latest.clear()
		session.carried.entries.removeAll { it.value.tick < cutoff }
		Puppet.knownSlots.clear()
		WorldCapture.pruneSpawnData()
		session.lastPruneTick = session.tick
	}

	private fun carry(session: Session, record: ReplayRecord) {
		when (record.type) {
			ReplayFile.SNAPSHOT -> Puppet.onSnapshot(record)
			ReplayFile.SCREEN_TRANSITION -> ScreenReplay.onTransition(record)
			ReplayFile.SCREEN_STATE -> ScreenReplay.onState(record)
			ReplayFile.CHANNEL -> Channels.onRecord(record)
			ReplayFile.CHAT_HISTORY -> onChatHistory(record.payload)
		}
		carryKey(record)?.let { session.carried[it] = record }
	}

	private fun sideReader(session: Session) = ReplayReader(session.file, session.reader.header.protocol).apply { skipBefore(session.origin) }

	private fun skipToOrigin(session: Session) {
		if (session.origin <= 0) return
		val entries = EntryTracker()
		while (true) {
			val record = session.reader.next { type, tick -> tick >= session.origin || type in CARRIED_TYPES } ?: break
			if (entries.isEntry(record) && record.tick >= session.origin) {
				session.pending = record
				session.tick = record.tick - 1
				return
			}
			carry(session, record)
		}
	}

	fun allowsScreen(screen: Screen?): Boolean {
		if (ScreenReplay.clicking) return false
		val leavesReplay = screen?.javaClass?.simpleName.let { it == "MultiplayerScreen" || it == "JoinMultiplayerScreen" }
		if (previewing && screen is TitleScreen && Editor.retainPreviewForMenu()) return true
		if (previewing && screen != null && (screen is TitleScreen || leavesReplay)) {
			stop(screen)
			return false
		}
		if (session?.export != null && EditorExport.overlayVisible()) {
			if (screen is EditorScreen) return true
			if (Minecraft.getInstance().gui.screen() !is EditorScreen) Minecraft.getInstance().gui.setScreen(EditorScreen())
			return false
		}
		if (screen is ComposeScreen && screen !is EditorScreen) Editor.stepAside()
		if ((!previewing && !exporting) || Editor.away || screen is EditorScreen) return true
		if (screen is LevelLoadingScreen) return !hidesLoadingScreen
		ScreenReplay.adopt(screen)
		if (Minecraft.getInstance().gui.screen() !is EditorScreen) Minecraft.getInstance().gui.setScreen(EditorScreen())
		return false
	}

	@JvmOverloads
	fun stop(next: Screen = TitleScreen()) {
		val session = session ?: return
		session.halted = true
		this.session = null
		FreeCamera.reset()
		if (Export.active) Export.cancel()
		LocalEvents.clearLoops()
		session.reader.close()
		Puppet.end()
		ScreenReplay.end()
		Voice.end()
		ConfigReplay.end()
		Channels.clearReplayed()
		session.connection.disconnect(Component.literal("Keyframe ended"))
		Minecraft.getInstance().disconnect(next, false)
		stopped()
		AudioCapture.disarm()
		if (optionsSaveDeferred) {
			optionsSaveDeferred = false
			Minecraft.getInstance().options.save()
		}
	}

	fun endTick() {
		tickEnded = System.nanoTime()
	}

	fun pump(playerAvailable: Boolean, interactionManagerAvailable: Boolean) {
		val client = Minecraft.getInstance()
		if (client.level != null && (!playerAvailable || !interactionManagerAvailable)) return
		pump()
	}

	fun pump() {
		burst = if (System.nanoTime() - tickEnded < CATCH_UP_GAP_NANOS) burst + 1 else 0
		val session = session ?: return
		if (session.halted || this.session !== session) return
		if (!session.channel.isOpen) return stop(Minecraft.getInstance().gui.screen() ?: TitleScreen())
		if (session.baking) {
			try {
				LocalEvents.muted { pump(session) }
			} catch (e: Exception) {
				failBake(session, "An exception interrupted replay checkpoint baking", e)
			}
		} else {
			LocalEvents.muted { pump(session) }
		}
	}

	private fun pump(session: Session) {
		if (session.halted || this.session !== session || session.bakeCancelled || session.bakeFailure != null) return
		if (Minecraft.getInstance().gui.overlay() != null && !session.baking) return
		Voice.pump(session.preview && !session.playing)
		if (Minecraft.getInstance().level == null) session.connection.tick()
		ScreenReplay.flush()

		if (session.baking && session.tick >= session.bakeStartTick && session.tick < session.bakeEndTick) {
			val now = System.nanoTime()
			if (!loaded) {
				if (session.bakeWaitingSinceNanos == 0L) session.bakeWaitingSinceNanos = now
				else if (now - session.bakeWaitingSinceNanos >= BAKE_WORLD_TIMEOUT_NANOS) {
					failBake(session, "The replay world did not finish loading within 30 seconds")
					return
				}
			} else {
				session.bakeWaitingSinceNanos = 0L
			}
		}

		if (session.baking && loaded && session.tick >= session.bakeStartTick && session.rollTo < session.bakeEndTick) {
			session.bakeStartTick = maxOf(session.tick, session.bakeStartTick)
			session.rollTo = session.bakeEndTick
			session.settle = 0
		}

		if (session.baking && session.tick >= session.bakeEndTick) return

		if (session.tick < session.rollTo) {
			if (session.preview && !session.baking && loaded && jumpAhead(session)) return
			val budget = when {
				session.baking -> BAKE_ROLL_BUDGET_NANOS
				session.fastSeeking -> 10_000_000L
				else -> ROLL_BUDGET_NANOS
			}
			val deadline = System.nanoTime() + budget
			do {
				if (session.bakeCancelled || (session.baking && session.tick >= session.bakeEndTick)) break
				val previousTick = session.tick
				advance(session)
				if (session.bakeFailure != null || session.bakeCancelled) break
				if (session.baking && session.tick <= previousTick) {
					failBake(session, "The replay tick cursor did not advance")
					break
				}
			} while (session.tick < session.rollTo && System.nanoTime() < deadline)
			return
		}

		if (session.fastSeeking && session.tick >= session.rollTo) session.fastSeeking = false
		if (settled && !quietLeadIn && (!session.preview || session.playing)) LocalEvents.settleLoops()

		if (session.preview) {
			// Keep applying startup packets until the replay world and nearby chunks
			// exist. If this ran past the requested start while loading, replay the
			// already-primed world from the true clip start before showing frame zero.
			if (!loaded && !inMenu) return advance(session)
			if (!session.baking && !session.initialWorldPrimed) {
				session.initialWorldPrimed = true
				if (loaded && session.tick > session.clip.start && rewind(session.clip.start, initialLoad = true)) return
			}
			if (session.settle > 0 && (loaded || inMenu)) session.settle--
			val rate = session.clipSpeed * if (session.playing) session.speed * session.playbackRate else 0f
			scaleTicks(session, if (session.playing) rate else 1f)
			if (session.playing) {
				session.playbackAccumulator += rate.toDouble()
				val steps = session.playbackAccumulator.toInt().coerceIn(0, 16)
				if (steps > 0) {
					session.playbackAccumulator -= steps
					repeat(steps) {
						if (session.tick < session.clip.end && this.session === session && !session.halted) advance(session)
					}
				}
				// Replayed screens keep their normal UI cadence while replay ticks advance fractionally.
				ScreenReplay.tickPreview()
			}
			return
		}

		if (session.export != null) {
			if (!loaded && !inMenu && !session.exporting) return advance(session)
			if (!session.exporting && !session.initialWorldPrimed) {
				session.initialWorldPrimed = true
				if (loaded && session.tick > session.clip.start && rewind(session.clip.start, initialLoad = true)) return
			}
			// Let the first chunk batch and world renderer settle before Export starts
			// capturing; the 20-tick wait occurs before the first output frame.
			if (!session.exporting && session.settle > 0) {
				if (loaded || inMenu) session.settle--
				return
			}
			if (!holdForExport(session)) return stop(EditorScreen())
			if (!session.exporting) return
		}
		if (session.tick >= session.clip.end) {
			if (session.export == null) stop()
			return
		}
		advance(session)
	}

	private fun holdForExport(session: Session): Boolean {
		if (!session.handedOff) {
			session.handedOff = true
			val ticks = session.clip.end - session.clip.start
			Export.start(session.export!!, exportFrames(ticks, session.export.fps, session.export.speed), session.clip.start)
		}
		if (Export.ticking) {
			session.exporting = true
			return true
		}
		return !session.exporting && Export.busy
	}

	private fun advance(session: Session) {
		advanceRecords(session)
		if (session.preview && session.baking) checkpoint(session)
		if (session.export != null) pruneExportHistory(session)
	}

	private fun advanceRecords(session: Session) {
		if (this.session !== session || session.halted || (session.baking && (session.bakeCancelled || session.tick >= session.bakeEndTick))) return
		session.tick++
		ticked(session.tick)
		ConfigReplay.at(session.tick)
		Voice.advance(session.tick, session.tick >= session.rollTo && (!session.preview || session.playing))
		if (session.tick < session.rollTo && loaded) {
			Minecraft.getInstance().gui.hud.tick(false)
			Puppet.ageWhileRolling()
		}
		while (true) {
			val record = session.pending ?: session.reader.next { type, _ -> type != ReplayFile.WORLD } ?: return
			if (record.tick > session.tick) {
				session.pending = record
				return
			}
			session.pending = null
			if (session.baking && session.bakeTotalWorkBytes > 0L &&
				record.type != ReplayFile.WORLD && record.tick in session.bakeStartTick..session.bakeEndTick
			) {
				session.bakeProcessedWorkBytes = (session.bakeProcessedWorkBytes + ReplayPreloader.recordWorkBytes(record))
					.coerceAtMost(session.bakeTotalWorkBytes)
			}
			when (record.type) {
				ReplayFile.CONFIG_FRAME -> blockedConfig?.let { blocked -> if (!session.rewound) feed(record, null) { blocked[it] } }
				ReplayFile.PLAY_FRAME -> {
					val id = packetId(record.payload)
					if (id >= 0 && latestPlay[id]) {
						session.latest.remove(id)
						session.latest[id] = record.payload
					}
					feed(record, chatPlay) { skipsPlay(session, it) || skipsFrame(record.payload, it) }
				}
				ReplayFile.SNAPSHOT, ReplayFile.SCREEN_TRANSITION, ReplayFile.SCREEN_STATE, ReplayFile.CHANNEL, ReplayFile.CHAT_HISTORY -> carry(session, record)
				ReplayFile.EVENT -> LocalEvents.replay(record, session.tick >= session.rollTo && (!session.preview || session.playing))
				ReplayFile.CHAT_LINE -> onChatLine(record.payload)
				ReplayFile.SESSION_BREAK -> crossBreak(session)
				ReplayFile.WORLD_STATE -> seedState(record)
			}
		}
	}

	private fun seedState(record: ReplayRecord) {
		try {
			decodeWorld(record.payload)?.let(::seeded)
		} catch (e: Exception) {
			logger.warn("Could not apply the clip's world state at tick {}", record.tick, e)
		}
	}

	private fun crossBreak(session: Session) {
		LocalEvents.clearLoops()
		session.worldChanged = true
		session.checkpoints.clear()
		session.rewound = false
		Puppet.clearSnapshot()
		ScreenReplay.adopt(null)
		session.connection.disconnect(Component.literal("Keyframe session ended"))
		val nextScreen = if (session.baking && Editor.importPanelVisible) EditorScreen(importRendering = true) else EditorScreen()
		Minecraft.getInstance().disconnect(nextScreen, false)
		val (channel, connection) = openChannel(session.reader.header)
		session.channel = channel
		session.connection = connection
		ServerPacks.push()
	}

	fun onChannelException(cause: Throwable) {
		logger.error("Replayed packet failed", cause)
	}

	private fun skipsPlay(session: Session, id: Int): Boolean {
		if (worldChangePlay[id]) {
			session.worldChanged = true
			session.checkpoints.clear()
			session.rewound = false
		}
		return blockedPlay[id] ||
			(session.rewound && loginPlay[id]) ||
			(session.preview && session.tick < session.rollTo && noisyPlay[id])
	}

	private fun feedFrame(payload: ByteArray) = feed(ReplayRecord(ReplayFile.PLAY_FRAME, session?.tick ?: 0, payload), null) { false }

	private fun feed(record: ReplayRecord, chat: BitSet?, skips: (Int) -> Boolean) {
		val active = session ?: return
		if (active.halted) return
		val client = Minecraft.getInstance()
		if (client.level != null && (client.player == null || client.gameMode == null)) return
		try {
			var isChat = false
			val packet = frame(record.payload) { id -> isChat = chat?.get(id) == true; skips(id) } ?: return
			if (session !== active || active.halted) return
			replayingChat = isChat
			try {
				active.channel.writeInbound(packet)
			} finally {
				replayingChat = false
			}
		} catch (e: Exception) {
			logger.error("Could not replay frame at tick {}", record.tick, e)
		}
	}

	internal class Session(
		val file: Path,
		var reader: ReplayReader,
		var channel: EmbeddedChannel,
		var connection: Connection,
		val clip: Clip,
		val export: ExportSettings?,
		val preview: Boolean,
		val entries: List<Int>,
		val worlds: List<Int>,
	) {
		var origin = 0
		var rollTo = if (preview) clip.start else clip.start - minOf(clip.start, MAX_PRE_ROLL_TICKS)
		var playing = false
		var speed = 1
		var clipSpeed = 1f
		var playbackRate = 1f
		var gameAudioMuted = false
		var playbackAccumulator = 0.0
		var halted = false
		var fastSeeking = false
		var scaled = false
		var settle = if (preview || export != null) INITIAL_WORLD_SETTLE_TICKS else SETTLE_TICKS
		var initialWorldPrimed = false
		var tick = 0
		var pending: ReplayRecord? = null
		var handedOff = false
		var exporting = false
		var rewound = false
		var worldChanged = false
		var captureFailed = false
		var baking = false
		var bakeCancelled = false
		var bakeFailure: String? = null
		var bakeWaitingSinceNanos = 0L
		var bakeStartTick = clip.start
		var bakeEndTick = clip.end
		var bakeTotalWorkBytes = 0L
		var bakeProcessedWorkBytes = 0L
		var lastPruneTick = clip.start
		val checkpoints = ArrayList<Checkpoint>()
		val badWorlds = HashSet<Int>()
		var latest = LinkedHashMap<Int, ByteArray>()
		var carried = LinkedHashMap<String, ReplayRecord>()
	}
}
