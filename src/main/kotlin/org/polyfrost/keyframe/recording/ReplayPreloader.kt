package org.polyfrost.keyframe.recording

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps a bounded, parsed copy of recently imported replay timelines in memory.
 * Readers share these immutable records; when a file is too large to predecode,
 * the compressed-byte cache remains available as a lower-memory fallback.
 */
internal object ReplayPreloader {
	private data class Entry(
		val bytes: ByteArray?,
		val decoded: PredecodedReplay?,
		val modified: Long,
		val size: Long,
		val cost: Long,
	)

	private val entries = ConcurrentHashMap<Path, Entry>()
	private val cacheLock = Any()
	private val usedBytes = AtomicLong()
	private val generation = AtomicLong()
	// Leave room for the 768 MiB checkpoint cache and the active import session.
	private val budgetBytes: Long
		get() {
			val runtime = Runtime.getRuntime()
			val usedHeap = runtime.totalMemory() - runtime.freeMemory()
			return (runtime.maxMemory() * 3L / 4L - usedHeap).coerceAtLeast(0L)
		}
	private val executor = Executors.newSingleThreadExecutor { task ->
		Thread(task, "Keyframe Replay Preloader").apply { isDaemon = true }
	}

	@Volatile
	var loading: Boolean = false
		private set

	private fun current(path: Path): Entry? = synchronized(cacheLock) {
		val normalized = path.toAbsolutePath().normalize()
		val entry = entries[normalized] ?: return@synchronized null
		try {
			if (Files.size(normalized) != entry.size || Files.getLastModifiedTime(normalized).toMillis() != entry.modified) {
				if (entries.remove(normalized, entry)) usedBytes.addAndGet(-entry.cost)
				null
			} else entry
		} catch (_: IOException) {
			if (entries.remove(normalized, entry)) usedBytes.addAndGet(-entry.cost)
			null
		}
	}

	fun predecoded(path: Path): PredecodedReplay? = current(path)?.decoded

	/** Estimated bytes advanced by the checkpoint baker for this replay tick range. */
	fun bakeWorkBytes(path: Path, startTick: Int, endTick: Int): Long =
		predecoded(path)?.records?.asSequence()
			?.filter { it.type != ReplayFile.WORLD && it.tick in startTick..endTick }
			?.sumOf(::recordWorkBytes)
			?: 0L

	fun recordWorkBytes(record: ReplayRecord): Long = record.payload.size.toLong() + 6L

	fun cached(path: Path): ByteArray? = current(path)?.bytes

	fun preload(
		paths: List<Path>,
		onProgress: (Float) -> Unit,
		onFailure: (Path, String) -> Unit = { _, _ -> },
		onReady: () -> Unit = {},
	) {
		val unique = paths.map { it.toAbsolutePath().normalize() }.distinct()
		if (unique.isEmpty()) {
			onProgress(1f)
			onReady()
			return
		}
		val token = generation.incrementAndGet()
		loading = true
		// Serialize workers: a cancelled decoder must unwind and release its
		// temporary chunks before another import can allocate its decode buffers.
		executor.execute {
			if (generation.get() != token) return@execute
			var succeeded = false
			try {
				val sizes = unique.associateWith { path -> runCatching { Files.size(path) }.getOrDefault(0L) }
				val total = sizes.values.sum().coerceAtLeast(1L)
				var completed = 0L
				unique.forEach { path ->
					if (generation.get() != token) return@execute
					val size = sizes[path] ?: 0L
					if (size <= 0L) {
						if (generation.get() == token) onFailure(path, "The recording is empty or unavailable")
						return@execute
					}
					val cached = current(path)
					if (cached?.decoded == null) {
						cached?.let {
							synchronized(cacheLock) {
								if (entries.remove(path, it)) usedBytes.addAndGet(-it.cost)
							}
						}
						val available = budgetBytes
						val decoded = try {
							predecodeReplay(
								path,
								available,
								cancelled = { generation.get() != token },
								onProgress = { read ->
									if (generation.get() == token) {
										val now = (completed + read).coerceAtMost(total)
										onProgress(now.toFloat() / total)
									}
								},
							)
						} catch (e: IOException) {
							if (generation.get() == token) onFailure(path, e.message ?: "Could not decode the recording")
							return@execute
						}
						if (generation.get() != token) return@execute
						if (decoded == null) {
							if (generation.get() == token) onFailure(path, "The decoded replay exceeds the available in-memory preload budget")
							return@execute
						}
						val modified = Files.getLastModifiedTime(path).toMillis()
						val entry = Entry(null, decoded, modified, size, decoded.memoryBytes)
						val inserted = synchronized(cacheLock) {
							if (generation.get() != token) false
							else {
								if (entries.putIfAbsent(path, entry) == null) usedBytes.addAndGet(entry.cost)
								true
							}
						}
						if (!inserted) return@execute
					}
					if (generation.get() != token) return@execute
					completed = (completed + size).coerceAtMost(total)
					onProgress(completed.toFloat() / total)
				}
				succeeded = true
			} finally {
				if (generation.get() == token) {
					loading = false
					if (succeeded) {
						onProgress(1f)
						onReady()
					}
				}
			}
		}
	}

	fun cancel() {
		generation.incrementAndGet()
		loading = false
	}

	fun unload(paths: Collection<Path>) {
		synchronized(cacheLock) {
			paths.forEach { raw ->
				val path = raw.toAbsolutePath().normalize()
				entries.remove(path)?.let { usedBytes.addAndGet(-it.cost) }
			}
		}
	}

	fun clear() {
		generation.incrementAndGet()
		loading = false
		synchronized(cacheLock) {
			entries.clear()
			usedBytes.set(0L)
		}
	}

	internal fun cachedBytes(): Long = usedBytes.get()
}
