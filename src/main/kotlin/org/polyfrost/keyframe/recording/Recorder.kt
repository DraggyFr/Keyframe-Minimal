package org.polyfrost.keyframe.recording

import com.mojang.authlib.GameProfile
//? if >=1.21.1 {
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
//?}
import net.minecraft.SharedConstants
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
//? if >=1.21.1 {
import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.protocol.PacketFlow
//?}
import org.polyfrost.keyframe.Channels
import org.polyfrost.keyframe.KeyframeMod
import org.polyfrost.keyframe.KeyframeConfig
import org.polyfrost.keyframe.compat.PolyPlusCompat
import org.polyfrost.keyframe.compat.currentWorldName
//? if <1.21.1 {
/*import org.polyfrost.keyframe.compat.execute
import org.polyfrost.keyframe.compat.gameWindow
import org.polyfrost.keyframe.compat.isMemoryConnection
import org.polyfrost.keyframe.compat.open
import org.polyfrost.keyframe.compat.tick
*///?}
//? if <26.2 {
import org.polyfrost.keyframe.compat.screen
import org.polyfrost.keyframe.compat.toggle
//?}
//? if >=1.21.11 <26.2 {
/*import org.polyfrost.keyframe.compat.submit
*///?}
import org.polyfrost.keyframe.editor.Editor
import org.polyfrost.keyframe.editor.TICKS_PER_SECOND
import org.polyfrost.keyframe.export.Export
import org.polyfrost.keyframe.playback.CapturedWorld
import org.polyfrost.keyframe.playback.ChangedPayload
import org.polyfrost.keyframe.playback.Keyframe
import org.polyfrost.keyframe.playback.LocalEvents
import org.polyfrost.keyframe.playback.Puppet
import org.polyfrost.keyframe.playback.ScreenReplay
import org.polyfrost.keyframe.playback.WorldRecord
import org.polyfrost.keyframe.playback.encodeTransition
import org.polyfrost.keyframe.playback.packetId
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.zip.Deflater

internal const val WORLD_TICKS = 6000

internal fun worldSnapshotDue(
	connectionAttached: Boolean,
	capturePending: Boolean,
	hasWorldSnapshot: Boolean,
	tick: Int,
	lastWorldTick: Int,
): Boolean = connectionAttached && !capturePending && (!hasWorldSnapshot || tick - lastWorldTick >= WORLD_TICKS)

object Recorder {
	private val LOGGER = LoggerFactory.getLogger(KeyframeMod.MOD_ID)

	val directory: Path
		get() = Minecraft.getInstance().gameDirectory.toPath().resolve("keyframe/recordings")

	val clipsDirectory: Path
		get() = Minecraft.getInstance().gameDirectory.toPath().resolve(KeyframeConfig.clipsFolder.trim().ifEmpty { "keyframe/clips" })

	private const val CLIP_SUFFIX = ".clip.${ReplayFile.EXTENSION}"

	fun replayFile(name: String): Path =
		if (name.endsWith(CLIP_SUFFIX)) clipsDirectory.resolve(name) else directory.resolve(name)

	private val saver = Executors.newSingleThreadExecutor { Thread(it, "Keyframe Clip Saver").apply { isDaemon = true } }

	@Volatile
	private var writer: ReplayWriter? = null

	@Volatile
	private var worldGeneration = 0

	@Volatile
	var currentTick = 0
		private set

	@Volatile
	private var pendingClips = emptyList<Clip>()

	@Volatile
	private var connection: Connection? = null
	private var path: Path? = null
	private var protocol = 0
	private var hasRecording = false
	private var lastClipTick = -1
	private var savedClips = emptyList<Clip>()
	private var windowSize: Pair<Int, Int>? = null
	private val screenStates = ChangedPayload()
	private var lastWorldTick = 0
	@Volatile
	private var lastWorld: CapturedWorld? = null
	private var lastTransition: ByteArray? = null
	private val recordedLatest = LinkedHashMap<Int, ByteArray>()

	@Volatile
	private var worldDue = false

	// Updated only on the client thread; packet hooks may run on Netty threads.
	@Volatile
	private var worldLoadedForCapture = false

	private var inBundle = false

	@Volatile
	private var pendingWorld: CompletableFuture<ReplayRecord?>? = null

	//? if >=1.21.1 {
	@Volatile
	var playProtocol: ProtocolInfo<*>? = null
		private set
	//?}

	var recording = false
		private set

	var paused = false
		private set

	var takeStart = 0
		private set

	var recordedTicks = 0
		private set

	val writing: Boolean
		get() = writer != null

	internal val file: Path?
		get() = path.takeIf { writer != null }

	@Synchronized
	@JvmOverloads
	fun open(connection: Connection, profile: GameProfile, server: String? = null) {
		if (!KeyframeConfig.enabled) return
		this.connection?.let(::close)
		if (writer != null) {
			resetWorldSession()
			this.connection = connection
			Puppet.resetSampling()
			screenStates.reset()
			Channels.resetWritten()
			return
		}
		openNew(connection, profile, server)
	}

	/**
	 * Starts the Shadow Replay buffer on the title screen, before a server
	 * connection exists. A later login attaches its connection to this writer.
	 */
	@Synchronized
	fun ensureMenuRecording() {
		if (!KeyframeConfig.enabled || !KeyframeConfig.shadowReplay || writer != null || Editor.isOpen || Keyframe.active) return
		val user = Minecraft.getInstance().user
		openNew(null, GameProfile(user.profileId, user.name), "Main Menu")
		if (writer != null) writeScreen()
	}

	private fun openNew(connection: Connection?, profile: GameProfile, server: String?) {
		if (!KeyframeConfig.enabled || writer != null) return
		val version = SharedConstants.getCurrentVersion()
		val header = ReplayHeader(
			//? if >=1.21.11 {
			/*version.protocolVersion(),
			version.name(),
			profile.id(),
			profile.name(),
			*///?} else {
			version.protocolVersion,
			version.name,
			profile.id,
			profile.name,
			//?}
			connection?.isMemoryConnection ?: false,
			server ?: currentWorldName(),
		)
		try {
			Files.createDirectories(directory)
			val path = directory.resolve("${FILE_STAMP.format(LocalDateTime.now())}.${ReplayFile.EXTENSION}")
			val writer = ReplayWriter(path, header, compressionLevel = Deflater.BEST_SPEED)
			this.path = path
			worldGeneration++
			this.connection = connection
			protocol = header.protocol
			currentTick = 0
			ShadowReplay.resumedAt = 0
			hasRecording = false
			lastClipTick = -1
			savedClips = emptyList()
			windowSize = null
			lastWorldTick = 0
			lastWorld = null
			lastTransition = null
			worldDue = false
			worldLoadedForCapture = false
			synchronized(recordedLatest) { recordedLatest.clear() }
			Channels.resetWritten()
			OpusFrames.reset()
			this.writer = writer
			ExternalAudio.start()
			runCatching { Keyframe.sampleChatHistory() }.getOrNull()?.let { writer.write(ReplayFile.CHAT_HISTORY, currentTick, it) }
		} catch (e: IOException) {
			LOGGER.error("Could not open recording", e)
		}
	}

	//? if >=1.21.1 {
	fun tap(protocol: ProtocolInfo<*>, frame: ByteBuf) {
		val writer = writer ?: return
		if (protocol.flow() != PacketFlow.CLIENTBOUND) return
		when (protocol.id()) {
			ConnectionProtocol.CONFIGURATION -> {
				inBundle = false
				writer.write(ReplayFile.CONFIG_FRAME, currentTick, ByteBufUtil.getBytes(frame))
			}
			ConnectionProtocol.PLAY -> {
				playProtocol = protocol
				tapPlay(writer, ByteBufUtil.getBytes(frame))
			}
			else -> {}
		}
	}
	//?} else {
	/*fun tap(frame: ByteArray) {
		writer?.let { tapPlay(it, frame) }
	}
	*///?}

	private fun tapPlay(writer: ReplayWriter, frame: ByteArray) {
		// The game applies a bundle as one packet, so a snapshot inside it would miss the part already written.
		if (worldDue && !inBundle && worldLoadedForCapture) {
			reserveWorld(writer)
			// Cleared only once the slot is pending, so tick() cannot ask for a second one in between.
			worldDue = false
		}
		val id = packetId(frame)
		if (id >= 0) {
			if (Keyframe.latestPlay[id]) synchronized(recordedLatest) {
				recordedLatest.remove(id)
				recordedLatest[id] = frame
			}
			if (Keyframe.bundlePlay[id]) inBundle = !inBundle
			Keyframe.observeRecorded(frame, id)
		}
		writer.write(ReplayFile.PLAY_FRAME, currentTick, frame)
	}

	private fun reserveWorld(writer: ReplayWriter) {
		val generation = worldGeneration
		val latest = synchronized(recordedLatest) { LinkedHashMap(recordedLatest) }
		// The tick of the slot, not of the later capture, which would push the records behind the slot to a later tick.
		val tick = currentTick
		val slot = writer.reserve()
		pendingWorld = slot
		slot.whenComplete { _, _ -> if (pendingWorld === slot) pendingWorld = null }
		// finish() may have looked for a pending slot before this one was set, and would then wait for a capture it blocks.
		if (this.writer !== writer) slot.complete(null)
		val capture = Runnable {
			if (this.writer !== writer || generation != worldGeneration) {
				slot.complete(null)
			} else {
				val pack = try {
					captureWorld(latest, tick, writer, generation)
				} catch (e: Exception) {
				LOGGER.warn("Could not record a world snapshot", e)
				null
			}
				if (pack == null) slot.complete(null)
				else CompletableFuture.supplyAsync { pack() }.whenComplete { record, e ->
					e?.let { LOGGER.warn("Could not record a world snapshot", it) }
					slot.complete(record)
				}
			}
		}
		//? if >=1.21.11 {
		/*Minecraft.getInstance().packetProcessor().runInOrder(capture)
		*///?} else
		Minecraft.getInstance().execute(capture)
	}

	private fun captureWorld(
		latest: Map<Int, ByteArray>,
		tick: Int,
		writer: ReplayWriter,
		generation: Int,
	): (() -> ReplayRecord?)? {
		// The game drops queued packets once the connection closes, so the world may lack some that are already written.
		if (this.writer !== writer || generation != worldGeneration || connection?.isConnected != true) return null
		val key = Keyframe.worldKey() ?: return null
		val pack = Keyframe.captureLive(lastWorld) ?: return null
		val transition = lastTransition
		val chat = runCatching { Keyframe.sampleChatHistory() }.getOrNull()
		Puppet.resetSampling()
		screenStates.reset()
		Channels.resetWritten()
		writeSnapshot()
		return {
			val world = pack()
			if (this.writer !== writer || generation != worldGeneration) null
			else {
				lastWorld = world
				Keyframe.encodeWorld(world)?.let { ReplayRecord(ReplayFile.WORLD, tick, WorldRecord(key, latest, transition, chat, it).encode()) }
			}
		}
	}

	fun tick() {
		if (writer == null) return
		val level = Minecraft.getInstance().level
		// captureLive() settles light by draining the entire queue in one client task.
		// Let Minecraft process queued chunk lighting over normal frames first.
		worldLoadedForCapture = connection != null && Keyframe.loaded &&
			level != null && level.lightUpdateQueue.isEmpty() && !level.lightEngine.hasLightWork()
		LocalEvents.pollLoops()
		currentTick++
		if (recording && !paused) recordedTicks++
		if (pendingClips.isNotEmpty()) writeDueClips()
		if (worldSnapshotDue(connection != null, pendingWorld != null, lastWorld != null, currentTick, lastWorldTick)) {
			lastWorldTick = currentTick
			worldDue = true
		}
		// The first snapshot walks every loaded chunk and drains pending lighting work.
		// Do not run it while the join/loading screen is still active: that stalls the
		// client at the end of the loading bar. Keyframe.loaded also waits for nearby chunks.
		if (worldDue && !inBundle && connection != null && worldLoadedForCapture) {
			writer?.let {
				worldDue = false
				reserveWorld(it)
			}
		}
		writer?.let(::writeWindowSize)
	}

	private fun writeWindowSize(writer: ReplayWriter) {
		val window = Minecraft.getInstance().window
		val size = window.width to window.height
		if (size == windowSize || Export.active || size.first <= 0 || size.second <= 0) return
		windowSize = size
		writer.write(ReplayFile.WINDOW_SIZE, currentTick, ByteBuffer.allocate(2 * Int.SIZE_BYTES).putInt(size.first).putInt(size.second).array())
	}

	fun writeSnapshot() {
		val writer = writer ?: return
		Puppet.sampleSnapshot(writer)?.let { writer.write(ReplayFile.SNAPSHOT, currentTick, it) }
		val state = ScreenReplay.sampleState()
		if (screenStates.changed(state)) writer.write(ReplayFile.SCREEN_STATE, currentTick, state)
		Channels.sample { writer.write(ReplayFile.CHANNEL, currentTick, it) }
	}

	fun writeEvent(payload: ByteArray) {
		writer?.write(ReplayFile.EVENT, currentTick, payload)
	}

	fun writeCamera(deltaTracker: DeltaTracker) {
		val writer = writer ?: return
		Puppet.sampleCamera(deltaTracker)?.let { writer.write(ReplayFile.CAMERA, currentTick, it) }
	}

	fun writeCursor(deltaTracker: DeltaTracker) {
		writer?.write(ReplayFile.INPUT, currentTick, ScreenReplay.sampleCursor(deltaTracker))
	}

	fun writeScreen() {
		val writer = writer ?: return
		val screen = Minecraft.getInstance().gui.screen()
		val transition = //? if >=1.21.1 {
			ScreenReplay.encodeScreenTransition(screen, PolyPlusCompat.styleOf(screen))
			//?} else {
			/*encodeTransition(screen?.javaClass?.name.orEmpty(), PolyPlusCompat.styleOf(screen))
			*///?}
		lastTransition = transition
		writer.write(ReplayFile.SCREEN_TRANSITION, currentTick, transition)
	}

	@JvmStatic
	@JvmOverloads
	fun writeVoice(stream: Int, pcm: ShortArray?, stereo: Boolean, position: VoicePosition? = null, track: String = VOICE_CHAT_TRACK) {
		val writer = writer ?: return
		if (pcm == null || pcm.all { it == 0.toShort() }) return
		if ((track == VOICE_CHAT_TRACK || track == OWN_VOICE_TRACK) && !KeyframeConfig.recordVoice) return
		val tick = currentTick
		val opus = OpusFrames.encode(stream, pcm, stereo) ?: return
		writer.write(ReplayFile.VOICE, tick, encodeVoice(VoiceFrame(stream, track, stereo, position, opus)))
	}

	fun writeChatLine(payload: ByteArray) {
		writer?.write(ReplayFile.CHAT_LINE, currentTick, payload)
	}

	fun writeConfigChange(payload: ByteArray) {
		writer?.write(ReplayFile.CONFIG_CHANGE, currentTick, payload)
	}

	fun writeResourcePacks(payload: ByteArray) {
		writer?.write(ReplayFile.RESOURCE_PACKS, currentTick, payload)
	}

	fun writeHighlight(colour: Int, description: String): Boolean {
		val writer = writer ?: return false
		writer.write(ReplayFile.HIGHLIGHT, currentTick, encodeHighlight(colour, description))
		return true
	}

	@Synchronized
	fun marker(kind: Byte) {
		val writer = writer ?: return
		writer.write(ReplayFile.MARKER, currentTick, byteArrayOf(kind))
	}

	@Synchronized
	fun toggle() {
		if (writer == null) return
		recording = !recording
		paused = false
		if (recording) recordedTicks = 0
		if (recording) takeStart = currentTick else hasRecording = true
		marker(if (recording) ReplayFile.MARKER_START else ReplayFile.MARKER_STOP)
		if (!recording && connection == null && !KeyframeConfig.shadowReplay) finish()
	}

	@Synchronized
	fun togglePause() {
		if (writer == null || !recording) return
		paused = !paused
		marker(if (paused) ReplayFile.MARKER_PAUSE else ReplayFile.MARKER_RESUME)
	}

	@Synchronized
	fun cancel() {
		if (writer == null || !recording) return
		recording = false
		paused = false
		marker(ReplayFile.MARKER_CANCEL)
		if (connection == null) finish()
	}

	@Synchronized
	fun requestClip(start: Int, end: Int): Boolean {
		if (writer == null || end <= start) return false
		pendingClips = pendingClips + Clip(start, end)
		writeDueClips()
		return true
	}

	@Synchronized
	private fun writeDueClips() {
		val (due, held) = pendingClips.partition { it.end <= currentTick }
		pendingClips = held
		due.forEach(::writeClip)
	}

	private fun writeClip(clip: Clip) {
		val writer = writer ?: return
		val path = path ?: return
		val tick = currentTick
		val protocol = protocol
		lastClipTick = tick
		savedClips = savedClips + clip
		writer.write(ReplayFile.CLIP, tick, encodeClip(clip))
		writer.afterFlush { saver.execute { saveClip(path, protocol, clip, tick) } }
	}

	private fun uniqueClipFile(): Path {
		Files.createDirectories(clipsDirectory)
		var stamp = LocalDateTime.now()
		while (true) {
			val candidate = clipsDirectory.resolve("${FILE_STAMP.format(stamp)}$CLIP_SUFFIX")
			if (!Files.exists(candidate)) return candidate
			stamp = stamp.plusNanos(1_000_000)
		}
	}

	private fun saveClip(path: Path, protocol: Int, clip: Clip, tick: Int) {
		var target: Path? = null
		try {
			target = uniqueClipFile()
			firstThumbnail(readThumbnails(thumbnailFile(path)), clip.start, clip.end)?.let {
				appendThumbnail(thumbnailFile(target), it)
			}
			synchronized(ReplayFileLock.monitor) { trimClips(path, target, protocol, listOf(clip), tick, Keyframe.clipBoot) }
			target?.let { savedTarget ->
				Minecraft.getInstance().execute { Editor.refreshLibraryAfterClipSaved(savedTarget, clip) }
			}
			ShadowReplay.announceSaved()
		} catch (e: IOException) {
			target?.let { runCatching { Files.deleteIfExists(it) } }
			target?.let { runCatching { Files.deleteIfExists(it.resolveSibling("${it.fileName}.tmp")) } }
			LOGGER.warn("Could not save clip from {}", path, e)
		}
	}

	private fun writeHeldClips() {
		clipsAtClose(pendingClips, currentTick).forEach(::writeClip)
		pendingClips = emptyList()
	}

	@Synchronized
	fun stopShadowReplay() {
		if (!recording) finish(wait = false)
	}

	@Synchronized
	fun close(connection: Connection) {
		if (connection !== this.connection) return
		if (recording && !KeyframeConfig.recordMainMenu && KeyframeConfig.shadowReplay) {
			marker(ReplayFile.MARKER_STOP)
			hasRecording = true
			recording = false
			ExternalAudio.stop()
			detach()
		} else if ((recording && KeyframeConfig.recordMainMenu) || KeyframeConfig.shadowReplay) {
			detach()
		} else {
			finish(wait = false)
		}
	}

	private fun resetWorldSession() {
		worldGeneration++
		pendingWorld?.complete(null)
		pendingWorld = null
		worldDue = false
		worldLoadedForCapture = false
		lastWorld = null
		lastWorldTick = currentTick
		lastTransition = null
		inBundle = false
		synchronized(recordedLatest) { recordedLatest.clear() }
	}

	private fun detach() {
		writeHeldClips()
		connection = null
		resetWorldSession()
		Puppet.resetSampling()
		screenStates.reset()
		Channels.resetWritten()
		writer?.write(ReplayFile.SESSION_BREAK, currentTick, ByteArray(0))
	}

	@Synchronized
	@JvmOverloads
	fun finish(wait: Boolean = true) {
		val writer = writer ?: return
		if (recording) {
			marker(ReplayFile.MARKER_STOP)
			hasRecording = true
		}
		recording = false
		paused = false
		writeHeldClips()
		ExternalAudio.stop()
		resetWorldSession()
		this.writer = null
		this.connection = null
		screenStates.reset()
		Channels.resetWritten()
		LocalEvents.forgetLoops()
		worldDue = false
		pendingWorld?.complete(null)
		writer.close()
		writer.failure?.let { LOGGER.error("Recording stopped early", it) }
		val path = path!!
		val lastClipTick = lastClipTick
		val hasRecording = hasRecording
		val protocol = protocol
		val saving = saver.submit {
			try {
				synchronized(ReplayFileLock.monitor) { split(path, lastClipTick, hasRecording, protocol) }
			} catch (e: IOException) {
				LOGGER.warn("Could not sort {} into clips and recordings", path, e)
			} finally {
				Minecraft.getInstance().execute { Editor.refreshLibraryAfterClipSaved() }
			}
		}
		if (wait) saving.get()
	}

	private fun split(path: Path, lastClipTick: Int, hasRecording: Boolean, protocol: Int) {
		when {
			lastClipTick < 0 && !hasRecording -> {
				Files.deleteIfExists(path)
				Files.deleteIfExists(thumbnailFile(path))
			}
			lastClipTick < 0 -> {}
			!hasRecording -> {
				// Every manual clip has already been written to its own uniquely named file.
				Files.deleteIfExists(path)
				Files.deleteIfExists(thumbnailFile(path))
			}
			else -> copyRecords(path, path, protocol) { it.type != ReplayFile.CLIP }
		}
	}
}
