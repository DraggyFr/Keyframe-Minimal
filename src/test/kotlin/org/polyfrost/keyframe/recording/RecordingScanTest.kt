package org.polyfrost.keyframe.recording

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class RecordingScanTest {
	@Test
	fun oneClipRecordingWithoutSelectedClipStillDeduplicatesItsClipContainer() {
		val directory = createTempDirectory("keyframe-recording-scan")
		try {
			val recordingPath = directory.resolve("2026-12-28_02-20-00-000.pbrm")
			val clipPath = directory.resolve("2026-12-28_02-20-00-000.clip.pbrm")
			Files.createFile(recordingPath)
			Files.createFile(clipPath)
			val clip = Clip(40, 140)
			val recording = info(recordingPath, clip).withClips(listOf(clip), clip = null)
			val clipContainer = info(clipPath, clip)

			val entries = deduplicateRecordingEntries(listOf(clipContainer, recording))

			assertEquals(listOf(recordingPath), entries.map { it.path })
		} finally {
			Files.deleteIfExists(directory.resolve("2026-12-28_02-20-00-000.pbrm"))
			Files.deleteIfExists(directory.resolve("2026-12-28_02-20-00-000.clip.pbrm"))
			Files.deleteIfExists(directory)
		}
	}

	@Test
	fun libraryEntriesPreferTheRecordingOverItsSameTimeClipContainer() {
		val directory = createTempDirectory("keyframe-recording-scan")
		try {
			val recordingPath = directory.resolve("2026-12-28_02-20-00-000.pbrm")
			val clipPath = directory.resolve("2026-12-28_02-20-00-000.clip.pbrm")
			Files.createFile(recordingPath)
			Files.createFile(clipPath)
			val clip = Clip(0, 100)
			val recording = info(recordingPath, clip)
			val clipContainer = info(clipPath, clip)

			val entries = deduplicateRecordingEntries(listOf(clipContainer, recording, recording))

			assertEquals(listOf(recordingPath), entries.map { it.path })
		} finally {
			Files.deleteIfExists(directory.resolve("2026-12-28_02-20-00-000.pbrm"))
			Files.deleteIfExists(directory.resolve("2026-12-28_02-20-00-000.clip.pbrm"))
			Files.deleteIfExists(directory)
		}
	}

	private fun info(path: Path, clip: Clip) = RecordingInfo(
		path = path,
		clips = listOf(clip),
		firstTick = clip.start,
		lastTick = clip.end,
		activity = FloatArray(0),
		screens = emptyList(),
		highlights = emptyList(),
		playable = true,
		clip = clip,
	)
}
