package org.polyfrost.keyframe.recording

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Keeps a bounded copy of recently imported replay files in heap memory.
 *
 * ReplayReader still parses records on demand, but cached reads no longer need to
 * reopen or read compressed chunks from disk during reverse seeks and checkpoints.
 */
internal object ReplayPreloader {
    private data class Entry(
        val bytes: ByteArray,
        val modified: Long,
        val size: Long,
    )

    private val entries = ConcurrentHashMap<Path, Entry>()
    private val usedBytes = AtomicLong()
    private val budgetBytes: Long
        get() = minOf(768L shl 20, Runtime.getRuntime().maxMemory() / 5).coerceAtLeast(64L shl 20)

    @Volatile
    var loading: Boolean = false
        private set

    fun cached(path: Path): ByteArray? {
        val normalized = path.toAbsolutePath().normalize()
        val entry = entries[normalized] ?: return null
        return try {
            val size = Files.size(normalized)
            val modified = Files.getLastModifiedTime(normalized).toMillis()
            if (size != entry.size || modified != entry.modified) {
                if (entries.remove(normalized, entry)) usedBytes.addAndGet(-entry.bytes.size.toLong())
                null
            } else {
                entry.bytes
            }
        } catch (_: IOException) {
            if (entries.remove(normalized, entry)) usedBytes.addAndGet(-entry.bytes.size.toLong())
            null
        }
    }

    fun preload(paths: List<Path>, onProgress: (Float) -> Unit) {
        val unique = paths.map { it.toAbsolutePath().normalize() }.distinct()
        if (unique.isEmpty()) {
            onProgress(1f)
            return
        }
        thread(name = "Keyframe Replay Preloader", isDaemon = true) {
            loading = true
            try {
                val sizes = unique.associateWith { path -> runCatching { Files.size(path) }.getOrDefault(0L) }
                val total = sizes.values.sum().coerceAtLeast(1L)
                var completed = 0L
                unique.forEach { path ->
                    val size = sizes[path] ?: 0L
                    if (cached(path) == null && size > 0L && size <= budgetBytes && usedBytes.get() + size <= budgetBytes) {
                        try {
                            val modified = Files.getLastModifiedTime(path).toMillis()
                            val out = ByteArrayOutputStream(size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                            Files.newInputStream(path).buffered().use { input ->
                                val buffer = ByteArray(1 shl 20)
                                var read: Int
                                while (input.read(buffer).also { read = it } >= 0) {
                                    if (read == 0) continue
                                    out.write(buffer, 0, read)
                                    completed = (completed + read).coerceAtMost(total)
                                    onProgress(completed.toFloat() / total)
                                }
                            }
                            val bytes = out.toByteArray()
                            val entry = Entry(bytes, modified, bytes.size.toLong())
                            if (entries.putIfAbsent(path, entry) == null) usedBytes.addAndGet(bytes.size.toLong())
                        } catch (_: IOException) {
                            completed = (completed + size).coerceAtMost(total)
                        }
                    } else {
                        completed = (completed + size).coerceAtMost(total)
                    }
                    onProgress(completed.toFloat() / total)
                }
            } finally {
                loading = false
                onProgress(1f)
            }
        }
    }

    fun unload(paths: Collection<Path>) {
        paths.forEach { raw ->
            val path = raw.toAbsolutePath().normalize()
            entries.remove(path)?.let { usedBytes.addAndGet(-it.bytes.size.toLong()) }
        }
    }

    fun clear() {
        entries.clear()
        usedBytes.set(0L)
    }

    internal fun cachedBytes(): Long = usedBytes.get()
}
