package org.polyfrost.keyframe.recording

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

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
	private val usedBytes = AtomicLong()
	private val generation = AtomicLong()
	private val budgetBytes: Long
		get() = minOf(768L shl 20, Runtime.getRuntime().maxMemory() / 5).coerceAtLeast(64L shl 20)

	@Volatile
	var loading: Boolean = false
		private set

	private fun current(path: Path): Entry? {
		val normalized = path.toAbsolutePath().normalize()
		val entry = entries[normalized] ?: return null
		return try {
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

	fun cached(path: Path): ByteArray? = current(path)?.bytes

	fun preload(paths: List<Path>, onProgress: (Float) -> Unit) {
		val unique = paths.map { it.toAbsolutePath().normalize() }.distinct()
		if (unique.isEmpty()) {
			onProgress(1f)
			return
		}
		val token = generation.incrementAndGet()
		thread(name = "Keyframe Replay Preloader", isDaemon = true) {
			if (generation.get() != token) return@thread
			loading = true
			try {
				val sizes = unique.associateWith { path -> runCatching { Files.size(path) }.getOrDefault(0L) }
				val total = sizes.values.sum().coerceAtLeast(1L)
				var completed = 0L
				unique.forEach { path ->
					if (generation.get() != token) return@thread
					val size = sizes[path] ?: 0L
					if (current(path) == null && size > 0L) {
						val available = (budgetBytes - usedBytes.get()).coerceAtLeast(0L)
						val decoded = try {
							predecodeReplay(
								path,
								available,
								cancelled = { generation.get() != token },
								onProgress = { read ->
									val now = (completed + read).coerceAtMost(total)
									onProgress(now.toFloat() / total)
								},
							)
						} catch (_: IOException) {
							null
						}
						if (generation.get() != token) return@thread
						val modified = Files.getLastModifiedTime(path).toMillis()
						val entry = if (decoded != null && decoded.memoryBytes <= available) {
							Entry(null, decoded, modified, size, decoded.memoryBytes)
						} else if (size <= available) {
							try {
								val out = ByteArrayOutputStream(size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
								Files.newInputStream(path).buffered().use { input ->
										val buffer = ByteArray(1 shl 20)
										var read: Int
										while (input.read(buffer).also { read = it } >= 0) {
											if (generation.get() != token) return@thread
											if (read == 0) continue
											out.write(buffer, 0, read)
											completed = (completed + read).coerceAtMost(total)
											onProgress(completed.toFloat() / total)
										}
								}
								val bytes = out.toByteArray()
								Entry(bytes, null, modified, bytes.size.toLong(), bytes.size.toLong())
							} catch (_: IOException) {
								null
							}
						} else null
						if (entry != null && generation.get() == token && entries.putIfAbsent(path, entry) == null) {
							usedBytes.addAndGet(entry.cost)
						}
					}
					if (generation.get() != token) return@thread
					completed = (completed + size).coerceAtMost(total)
					onProgress(completed.toFloat() / total)
				}
			} finally {
				if (generation.get() == token) {
					loading = false
					onProgress(1f)
				}
			}
		}
	}

	fun cancel() {
		generation.incrementAndGet()
		loading = false
	}

	fun unload(paths: Collection<Path>) {
		paths.forEach { raw ->
			val path = raw.toAbsolutePath().normalize()
			entries.remove(path)?.let { usedBytes.addAndGet(-it.cost) }
		}
	}

	fun clear() {
		cancel()
		entries.clear()
		usedBytes.set(0L)
	}

	internal fun cachedBytes(): Long = usedBytes.get()
}
