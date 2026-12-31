package org.polyfrost.keyframe.recording

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

internal object ReplayFileLock {
	val monitor = Any()
}

object ReplayFile {
	const val CONFIG_FRAME = 0
	const val PLAY_FRAME = 1
	const val TABLES = 2
	const val SNAPSHOT = 3
	const val EVENT = 4
	const val CAMERA = 5
	const val MARKER = 6
	const val INPUT = 7
	const val SCREEN_TRANSITION = 8
	const val CLIP = 9
	const val HIGHLIGHT = 10
	const val SESSION_BREAK = 11
	const val SCREEN_STATE = 12
	const val CHANNEL = 13
	const val THUMBNAIL = 14
	const val CHAT_HISTORY = 15
	const val VOICE = 16
	const val WINDOW_SIZE = 17
	const val CHAT_LINE = 18
	const val WORLD = 19
	const val RESOURCE_PACKS = 20
	const val WORLD_STATE = 21
	const val CONFIG_CHANGE = 22
	const val LAST_TYPE = CONFIG_CHANGE

	const val MARKER_STOP: Byte = 0
	const val MARKER_START: Byte = 1
	const val MARKER_PAUSE: Byte = 2
	const val MARKER_RESUME: Byte = 3
	const val MARKER_CANCEL: Byte = 4

	const val EXTENSION = "pbrm"
}

private val MAGIC = "PBRM".toByteArray(Charsets.US_ASCII)
private const val FORMAT_VERSION = 3
private const val ROLL_BYTES = 1 shl 20
private const val ROLL_TICKS = 100
private const val MAX_PAYLOAD_LEN = 32 shl 20
private const val MAX_RAW_LEN = 64 shl 20
private const val MAX_COMPRESSED_LEN = MAX_RAW_LEN + (MAX_RAW_LEN shr 8)
private const val CHUNK_HEADER_LEN = 16
internal const val COPY_QUEUE_CAPACITY = 4096
private const val CLIP_PAYLOAD_LEN = 8
private const val RESERVED_TIMEOUT_SECONDS = 30L
private val EMPTY = ByteArray(0)

data class ReplayHeader(
	val protocol: Int,
	val gameVersion: String,
	val uuid: UUID,
	val name: String,
	val isLocalServer: Boolean,
	val world: String = "",
)

class ReplayRecord(val type: Int, val tick: Int, val payload: ByteArray)

data class Clip(val start: Int, val end: Int)

data class Highlight(val tick: Int, val colour: Int, val description: String)

internal fun encodeClip(clip: Clip): ByteArray = ByteBuffer.allocate(CLIP_PAYLOAD_LEN).putInt(clip.start).putInt(clip.end).array()

internal fun decodeClip(payload: ByteArray): Clip = ByteBuffer.wrap(payload).run { Clip(int, int) }

class VoicePosition(val entity: UUID?, val x: Double, val y: Double, val z: Double, val distance: Float)

class VoiceFrame(val stream: Int, val track: String, val stereo: Boolean, val position: VoicePosition?, val opus: ByteArray)

private const val VOICE_MONO = 0
private const val VOICE_STEREO = 1
private const val VOICE_LOCATED = 2
private const val VOICE_ENTITY = 3

internal fun encodeVoice(frame: VoiceFrame): ByteArray {
	val position = frame.position
	val bytes = ByteArrayOutputStream()
	DataOutputStream(bytes).run {
		writeInt(frame.stream)
		writeUTF(frame.track)
		writeByte(
			when {
				position?.entity != null -> VOICE_ENTITY
				position != null -> VOICE_LOCATED
				frame.stereo -> VOICE_STEREO
				else -> VOICE_MONO
			},
		)
		position?.entity?.let {
			writeLong(it.mostSignificantBits)
			writeLong(it.leastSignificantBits)
		}
		position?.let {
			writeDouble(it.x)
			writeDouble(it.y)
			writeDouble(it.z)
			writeFloat(it.distance)
		}
		write(frame.opus)
	}
	return bytes.toByteArray()
}

internal fun decodeVoice(payload: ByteArray): VoiceFrame = DataInputStream(ByteArrayInputStream(payload)).run {
	val stream = readInt()
	val track = readUTF()
	val kind = readByte().toInt()
	val entity = if (kind == VOICE_ENTITY) UUID(readLong(), readLong()) else null
	val position = if (kind == VOICE_ENTITY || kind == VOICE_LOCATED) VoicePosition(entity, readDouble(), readDouble(), readDouble(), readFloat()) else null
	VoiceFrame(stream, track, kind == VOICE_STEREO, position, readAllBytes())
}

internal fun voiceTrack(payload: ByteArray): String = DataInputStream(ByteArrayInputStream(payload)).run {
	readInt()
	readUTF()
}

internal fun encodeHighlight(colour: Int, description: String): ByteArray {
	val bytes = ByteArrayOutputStream()
	DataOutputStream(bytes).run {
		writeInt(colour)
		writeUTF(description)
	}
	return bytes.toByteArray()
}

internal fun decodeHighlight(tick: Int, payload: ByteArray): Highlight =
	DataInputStream(ByteArrayInputStream(payload)).run { Highlight(tick, readInt(), readUTF()) }

private class FastByteArrayOutputStream(initialSize: Int) : ByteArrayOutputStream(initialSize) {
	val bytes: ByteArray get() = buf
	val byteCount: Int get() = count
}

class ReplayWriter(
	path: Path,
	header: ReplayHeader,
	capacity: Int = Int.MAX_VALUE,
	private val compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
) : Closeable {
	private val queue = LinkedBlockingQueue<Any>(capacity)
	private val output = BufferedOutputStream(
		Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
		1 shl 18,
	)
	private val raw = ByteArrayOutputStream()
	private val thread = Thread(::drain, "Keyframe Recorder")
	private var firstTick = 0
	private var lastTick = 0

	@Volatile
	var failure: IOException? = null
		private set

	init {
		try {
			output.write(encodeHeader(header))
		} catch (e: IOException) {
			output.close()
			throw e
		}
		thread.isDaemon = true
		thread.start()
	}

	fun write(type: Int, tick: Int, payload: ByteArray) {
		if (failure == null && payload.size <= MAX_PAYLOAD_LEN) {
			queue.put(ReplayRecord(type, tick, payload))
		}
	}

	fun reserve(): CompletableFuture<ReplayRecord?> = CompletableFuture<ReplayRecord?>().also { if (failure == null) queue.put(it) else it.complete(null) }

	fun afterFlush(action: Runnable) {
		if (failure == null) queue.put(action)
	}

	override fun close() {
		queue.put(END)
		thread.join()
	}

	private fun drain() {
		try {
			output.use {
				while (true) {
					when (val item = queue.take()) {
						END -> break
						is Runnable -> {
							flushChunk()
							output.flush()
							item.run()
						}
						is CompletableFuture<*> -> reserved(item)?.let(::append)
						else -> append(item as ReplayRecord)
					}
				}
				flushChunk()
			}
		} catch (e: IOException) {
			failure = e
			queue.clear()
		}
	}

	private fun reserved(slot: CompletableFuture<*>): ReplayRecord? = try {
		slot.get(RESERVED_TIMEOUT_SECONDS, TimeUnit.SECONDS) as ReplayRecord?
	} catch (_: TimeoutException) {
		// The game drops queued tasks on some disconnects. Without this the recorder would wait for the slot forever.
		slot.cancel(false)
		null
	} catch (_: Exception) {
		null
	}?.takeIf { it.payload.size <= MAX_PAYLOAD_LEN }

	private fun append(record: ReplayRecord) {
		val tick = maxOf(record.tick, lastTick)
		if (raw.size() == 0) {
			firstTick = tick
			lastTick = tick
		}
		raw.write(record.type)
		raw.writeVarInt(tick - lastTick)
		raw.writeVarInt(record.payload.size)
		raw.write(record.payload)
		lastTick = tick
		if (raw.size() >= ROLL_BYTES || tick - firstTick >= ROLL_TICKS || record.type == ReplayFile.CLIP) flushChunk()
	}

	private fun flushChunk() {
		if (raw.size() == 0) return
		val compressed = FastByteArrayOutputStream(raw.size())
		val deflater = Deflater(compressionLevel)
		try {
			DeflaterOutputStream(compressed, deflater, 1 shl 18).use(raw::writeTo)
		} finally {
			deflater.end()
		}
		val compressedBytes = compressed.bytes
		val compressedLength = compressed.byteCount
		val crc = CRC32().apply { update(compressedBytes, 0, compressedLength) }.value.toInt()
		val header = ByteBuffer.allocate(CHUNK_HEADER_LEN)
			.putInt(compressedLength)
			.putInt(crc)
			.putInt(firstTick)
			.putInt(raw.size())
		output.write(header.array())
		output.write(compressedBytes, 0, compressedLength)
		raw.reset()
	}

	private companion object {
		val END = ReplayRecord(-1, 0, ByteArray(0))
	}
}

internal class EntryTracker {
	private var lastFrame = -1

	fun isEntry(record: ReplayRecord): Boolean {
		if (record.type == ReplayFile.SESSION_BREAK) lastFrame = -1
		if (record.type != ReplayFile.CONFIG_FRAME && record.type != ReplayFile.PLAY_FRAME) return false
		val entry = lastFrame < 0 || (record.type == ReplayFile.CONFIG_FRAME && lastFrame == ReplayFile.PLAY_FRAME)
		lastFrame = record.type
		return entry
	}
}

private class ChunkHeader(val compressedLen: Int, val crc: Int, val tick: Int, val rawLen: Int)

internal data class PredecodedReplayChunk(val firstTick: Int, val records: List<ReplayRecord>)

internal data class PredecodedReplay(
	val header: ReplayHeader,
	val chunks: List<PredecodedReplayChunk>,
	val records: List<ReplayRecord>,
	val tickOffsets: Map<Int, Int>,
	val memoryBytes: Long,
) {
	/**
	 * Return the first in-memory record at or after a replay tick. Exact ticks
	 * use the prebuilt hash index; gaps use a binary search over ordered records.
	 */
	fun indexAtOrAfter(tick: Int): Int {
		tickOffsets[tick]?.let { return it }
		var low = 0
		var high = records.size
		while (low < high) {
			val middle = (low + high) ushr 1
			if (records[middle].tick < tick) low = middle + 1 else high = middle
		}
		return low
	}
}

/**
 * Decodes the compressed replay file into immutable chunk records without Minecraft state.
 * All side readers can then share the parsed payload arrays instead of inflating/parsing again.
 * Returns null when the caller cancels or the configured memory budget would be exceeded.
 */
internal fun predecodeReplay(
	path: Path,
	maximumMemoryBytes: Long,
	cancelled: () -> Boolean,
	onProgress: (Long) -> Unit,
): PredecodedReplay? {
	val fileSize = Files.size(path).coerceAtLeast(1L)
	DataInputStream(Files.newInputStream(path).buffered()).use { input ->
		val header = input.readHeader()
		val chunks = ArrayList<PredecodedReplayChunk>()
		val allRecords = ArrayList<ReplayRecord>()
		val tickOffsets = HashMap<Int, Int>()
		var consumedBytes = 0L
		var estimatedMemory = 0L
		while (true) {
			if (cancelled()) return null
			val compressedLength = try {
				input.readInt()
			} catch (_: EOFException) {
				break
			}
			val crc = input.readInt()
			val firstTick = input.readInt()
			val rawLength = input.readInt()
			if (compressedLength !in 0..MAX_COMPRESSED_LEN || rawLength !in 0..MAX_RAW_LEN) {
				throw IOException("Chunk too large")
			}
			val compressed = ByteArray(compressedLength)
			input.readFully(compressed)
			val chunkStart = consumedBytes + CHUNK_HEADER_LEN
			consumedBytes = chunkStart + compressedLength
			if (CRC32().apply { update(compressed) }.value.toInt() != crc) {
				throw IOException("Bad chunk CRC")
			}
			val raw = InflaterInputStream(ByteArrayInputStream(compressed)).use { it.readNBytes(rawLength + 1) }
			if (raw.size != rawLength) throw IOException("Chunk length mismatch")
			// Account for payload arrays plus record/list object overhead conservatively.
			estimatedMemory += rawLength.toLong() * 2L + 1024L
			if (estimatedMemory > maximumMemoryBytes) return null

			val buffer = ByteBuffer.wrap(raw)
			var tick = firstTick
			var recordCount = 0
			var lastProgressPosition = 0
			val records = ArrayList<ReplayRecord>()
			while (buffer.hasRemaining()) {
				if ((recordCount++ and 255) == 0 && cancelled()) return null
				val type = buffer.get().toInt() and 0xFF
				val delta = buffer.readVarInt()
				val length = buffer.readVarInt()
				if (delta < 0 || length !in 0..buffer.remaining()) throw IOException("Malformed record")
				tick += delta
				if (type > ReplayFile.LAST_TYPE) {
					buffer.position(buffer.position() + length)
				} else {
					val payload = ByteArray(length)
					buffer.get(payload)
					val record = ReplayRecord(type, tick, payload)
					if (!tickOffsets.containsKey(tick)) tickOffsets[tick] = allRecords.size
					allRecords += record
					records += record
				}
				if (buffer.position() - lastProgressPosition >= (128 shl 10)) {
					lastProgressPosition = buffer.position()
					val indexedBytes = buffer.position().toLong() * compressedLength / rawLength.coerceAtLeast(1)
					onProgress(chunkStart + indexedBytes)
				}
			}
			onProgress(consumedBytes.coerceAtMost(fileSize))
			// Include per-record object and payload-array headers in the cache estimate.
			estimatedMemory += records.size.toLong() * 80L
			if (estimatedMemory > maximumMemoryBytes) return null
			chunks += PredecodedReplayChunk(firstTick, records)
		}
		if (cancelled()) return null
		// The flat record list shares every decoded payload with the chunk
		// lists; only references and the tick->offset index are added.
		estimatedMemory += allRecords.size.toLong() * 8L + tickOffsets.size.toLong() * 48L
		if (estimatedMemory > maximumMemoryBytes) return null
		if (cancelled()) return null
		onProgress(fileSize)
		return PredecodedReplay(header, chunks, allRecords, tickOffsets, estimatedMemory)
	}
}

class ReplayReader(path: Path, protocol: Int) : Closeable {
	private val decoded = ReplayPreloader.predecoded(path)
	private val input: DataInputStream? = if (decoded == null) {
		DataInputStream((ReplayPreloader.cached(path)?.inputStream() ?: Files.newInputStream(path)).buffered())
	} else null
	private var decodedRecordIndex = 0
	private var chunk: ByteBuffer = ByteBuffer.allocate(0)
	private var peeked: ChunkHeader? = null
	private var atEnd = false
	private var tick = 0
	private var ended = false

	val header: ReplayHeader = try {
		(decoded?.header ?: input!!.readHeader()).also {
			if (it.protocol != protocol) {
				throw IOException("Recorded with protocol ${it.protocol} (${it.gameVersion}), this game uses $protocol")
			}
		}
	} catch (e: IOException) {
		input?.close()
		throw e
	}

	fun next(): ReplayRecord? = next { _, _ -> true }

	fun next(keepPayload: (type: Int, tick: Int) -> Boolean): ReplayRecord? {
		if (ended) return null
		decoded?.let { replay ->
			if (decodedRecordIndex >= replay.records.size) {
				ended = true
				return null
			}
			val record = replay.records[decodedRecordIndex++]
			return if (keepPayload(record.type, record.tick)) record else ReplayRecord(record.type, record.tick, EMPTY)
		}
		try {
			while (true) {
				while (!chunk.hasRemaining()) chunk = readChunk()
				val type = chunk.get().toInt() and 0xFF
				val delta = chunk.readVarInt()
				val length = chunk.readVarInt()
				if (delta < 0 || length !in 0..chunk.remaining()) throw IOException("Malformed record")
				tick += delta
				if (type > ReplayFile.LAST_TYPE) {
					chunk.position(chunk.position() + length)
					continue
				}
				if (!keepPayload(type, tick)) {
					chunk.position(chunk.position() + length)
					return ReplayRecord(type, tick, EMPTY)
				}
				val payload = ByteArray(length)
				chunk.get(payload)
				return ReplayRecord(type, tick, payload)
			}
		} catch (_: IOException) {
			ended = true
			return null
		}
	}

	fun skipBefore(target: Int) {
		decoded?.let { replay ->
			if (ended || decodedRecordIndex != 0) return
			decodedRecordIndex = replay.indexAtOrAfter(target)
			return
		}
		if (ended || chunk.hasRemaining() || peeked != null || atEnd) return
		try {
			var current = readHeader() ?: return run { atEnd = true }
			var data = readCompressed(current)
			while (true) {
				val next = readHeader()
				if (next == null || next.tick >= target) {
					peeked = next
					atEnd = next == null
					chunk = inflate(current, data)
					tick = current.tick
					return
				}
				current = next
				data = readCompressed(next)
			}
		} catch (_: IOException) {
			ended = true
		}
	}

	fun lastClip(): Clip? {
		var start = -1
		var clip: Clip? = null
		var last = 0
		while (true) {
			val record = next() ?: break
			last = record.tick
			if (record.type == ReplayFile.CLIP) clip = decodeClip(record.payload)
			if (record.type != ReplayFile.MARKER) continue
			when (record.payload[0]) {
				ReplayFile.MARKER_START, ReplayFile.MARKER_RESUME -> start = record.tick
				ReplayFile.MARKER_CANCEL -> start = -1
				else -> if (start >= 0) {
					clip = Clip(start, record.tick)
					start = -1
				}
			}
		}
		return if (start >= 0) Clip(start, last) else clip
	}

	private fun readChunk(): ByteBuffer {
		val header = peeked ?: (if (atEnd) null else readHeader()) ?: throw EOFException()
		peeked = null
		tick = header.tick
		return inflate(header, readCompressed(header))
	}

	private fun readHeader(): ChunkHeader? {
		val stream = input ?: throw EOFException()
		val compressedLen = try {
			stream.readInt()
		} catch (_: EOFException) {
			return null
		}
		val header = ChunkHeader(compressedLen, stream.readInt(), stream.readInt(), stream.readInt())
		if (header.compressedLen !in 0..MAX_COMPRESSED_LEN || header.rawLen !in 0..MAX_RAW_LEN) throw IOException("Chunk too large")
		return header
	}

	private fun readCompressed(header: ChunkHeader): ByteArray = ByteArray(header.compressedLen).also { bytes ->
		(input ?: throw EOFException()).readFully(bytes)
	}

	private fun inflate(header: ChunkHeader, compressed: ByteArray): ByteBuffer {
		if (CRC32().apply { update(compressed) }.value.toInt() != header.crc) throw IOException("Bad chunk CRC")
		val raw = InflaterInputStream(ByteArrayInputStream(compressed)).use { it.readNBytes(header.rawLen + 1) }
		if (raw.size != header.rawLen) throw IOException("Chunk length mismatch")
		return ByteBuffer.wrap(raw)
	}

	override fun close() { input?.close() }
}

private fun encodeHeader(header: ReplayHeader): ByteArray {
	val bytes = ByteArrayOutputStream()
	DataOutputStream(bytes).run {
		write(MAGIC)
		writeShort(FORMAT_VERSION)
		writeInt(header.protocol)
		writeUTF(header.gameVersion)
		writeLong(header.uuid.mostSignificantBits)
		writeLong(header.uuid.leastSignificantBits)
		writeUTF(header.name)
		writeBoolean(header.isLocalServer)
		writeUTF(header.world)
	}
	return bytes.toByteArray()
}

private fun DataInputStream.readHeader(): ReplayHeader {
	val magic = ByteArray(MAGIC.size)
	readFully(magic)
	if (!magic.contentEquals(MAGIC)) throw IOException("Not a Keyframe recording")
	val version = readUnsignedShort()
	if (version != 2 && version != FORMAT_VERSION) throw IOException("Unsupported recording format $version")
	return ReplayHeader(readInt(), readUTF(), UUID(readLong(), readLong()), readUTF(), readBoolean(), if (version >= 3) readUTF() else "")
}

private fun ByteArrayOutputStream.writeVarInt(value: Int) {
	var rest = value
	while (rest and 0x7F.inv() != 0) {
		write(rest and 0x7F or 0x80)
		rest = rest ushr 7
	}
	write(rest)
}

private fun ByteBuffer.readVarInt(): Int {
	var value = 0
	for (shift in 0..28 step 7) {
		if (!hasRemaining()) break
		val byte = get().toInt()
		value = value or ((byte and 0x7F) shl shift)
		if (byte >= 0) return value
	}
	throw IOException("Malformed varint")
}

internal fun copyRecords(from: Path, to: Path, protocol: Int, keep: (ReplayRecord) -> Boolean) {
	val temp = to.resolveSibling("${to.fileName}.tmp")
	Files.deleteIfExists(temp)
	ReplayReader(from, protocol).use { reader ->
		val writer = ReplayWriter(temp, reader.header, COPY_QUEUE_CAPACITY)
		generateSequence(reader::next).filter(keep).forEach { writer.write(it.type, it.tick, it.payload) }
		writer.close()
		writer.failure?.let { throw it }
	}
	Files.move(temp, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
