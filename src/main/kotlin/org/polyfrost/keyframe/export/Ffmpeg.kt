package org.polyfrost.keyframe.export

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.math.roundToInt

enum class Container(val extension: String, val muxer: String, val audioCodec: String) {
	MP4("mp4", "mp4", "aac"),
	MKV("mkv", "matroska", "aac"),
	MOV("mov", "mov", "aac"),
	WEBM("webm", "webm", "libopus"),
}

enum class ColorFormat(val pixelFormat: String) {
	YUV420("yuv420p"),
	YUV422("yuv422p"),
	YUV444("yuv444p"),
	YUV420_10("yuv420p10le"),
	YUV422_10("yuv422p10le"),
	YUV444_10("yuv444p10le"),
}

enum class Codec(vararg containers: Container) {
	H264(Container.MP4, Container.MKV, Container.MOV),
	HEVC(Container.MP4, Container.MKV, Container.MOV),
	AV1(Container.MP4, Container.MKV, Container.WEBM),
	VP9(Container.MP4, Container.MKV, Container.WEBM),
	PRORES(Container.MKV, Container.MOV),
	FFV1(Container.MKV),
	;

	val containers = containers.toSet()
}

private val ALL_FORMATS = ColorFormat.entries.toSet()
private val YUV420_ONLY = setOf(ColorFormat.YUV420)
private val YUV420_8_10 = setOf(ColorFormat.YUV420, ColorFormat.YUV420_10)

private const val PLAIN_BITRATE = "-b:v {b} -maxrate {b} -bufsize {b2}"

enum class VideoEncoder(
	val ffmpegName: String,
	val codec: Codec,
	val qualityArgs: String,
	val formats: Set<ColorFormat>,
	val vaapi: Boolean = false,
	val bitrateArgs: String = PLAIN_BITRATE,
) {
	X264("libx264", Codec.H264, "-crf {q}", ALL_FORMATS),
	X265("libx265", Codec.HEVC, "-crf {q}", ALL_FORMATS),
	SVT_AV1("libsvtav1", Codec.AV1, "-crf {q}", YUV420_8_10),
	VP9("libvpx-vp9", Codec.VP9, "-crf {q} -b:v 0", ALL_FORMATS),
	NVENC_H264("h264_nvenc", Codec.H264, "-cq {q} -rc vbr", setOf(ColorFormat.YUV420, ColorFormat.YUV444), bitrateArgs = ""),
	NVENC_HEVC("hevc_nvenc", Codec.HEVC, "-cq {q} -rc vbr", YUV420_8_10 + ColorFormat.YUV444, bitrateArgs = ""),
	NVENC_AV1("av1_nvenc", Codec.AV1, "-cq {q} -rc vbr", YUV420_8_10, bitrateArgs = ""),
	AMF_H264("h264_amf", Codec.H264, "-qp_i {q} -qp_p {q}", YUV420_ONLY, bitrateArgs = ""),
	AMF_HEVC("hevc_amf", Codec.HEVC, "-qp_i {q} -qp_p {q}", YUV420_8_10, bitrateArgs = ""),
	QSV_H264("h264_qsv", Codec.H264, "-global_quality {q}", YUV420_ONLY),
	QSV_HEVC("hevc_qsv", Codec.HEVC, "-global_quality {q}", YUV420_8_10),
	VAAPI_H264("h264_vaapi", Codec.H264, "-rc_mode CQP -qp {q}", YUV420_ONLY, vaapi = true, bitrateArgs = "-rc_mode VBR $PLAIN_BITRATE"),
	VAAPI_HEVC("hevc_vaapi", Codec.HEVC, "-rc_mode CQP -qp {q}", YUV420_8_10, vaapi = true, bitrateArgs = "-rc_mode VBR $PLAIN_BITRATE"),
	VIDEOTOOLBOX_H264("h264_videotoolbox", Codec.H264, "-q:v {vtq}", YUV420_ONLY),
	VIDEOTOOLBOX_HEVC("hevc_videotoolbox", Codec.HEVC, "-q:v {vtq} -tag:v hvc1", YUV420_ONLY, bitrateArgs = "$PLAIN_BITRATE -tag:v hvc1"),
	VAAPI_AV1("av1_vaapi", Codec.AV1, "-rc_mode CQP -qp {qindex}", YUV420_8_10, vaapi = true, bitrateArgs = "-rc_mode VBR $PLAIN_BITRATE"),
	PRORES("prores_ks", Codec.PRORES, "", setOf(ColorFormat.YUV422_10, ColorFormat.YUV444_10), bitrateArgs = ""),
	FFV1("ffv1", Codec.FFV1, "", ALL_FORMATS, bitrateArgs = ""),
}

object Ffmpeg {
	internal data class Pin(val url: String, val sha256: String, val entry: String)

	private const val BTBN = "https://github.com/BtbN/FFmpeg-Builds/releases/download/autobuild-2026-10-31-12-59"
	private const val RIEDL = "https://ffmpeg.martin-riedl.de/download"
	private const val MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024
	private val HASH_DIRECTORY = Regex("[0-9a-f]{64}")

	internal val PINS = mapOf(
		"windows-x64" to Pin(
			"$BTBN/ffmpeg-n9.0.2-39-g7adfbe40dc-win64-gpl-9.0.zip",
			"693f3e224bc184b40524a62ca47526cfebaf2504414021b92fe75f677ad868b9",
			"ffmpeg-n9.0.2-39-g7adfbe40dc-win64-gpl-9.0/bin/ffmpeg.exe",
		),
		"windows-arm64" to Pin(
			"$BTBN/ffmpeg-n9.0.2-39-g7adfbe40dc-winarm64-gpl-9.0.zip",
			"8b3c394762f26716ccef03ac1b7ac76430759080e1255aa9bc01d74db590bcb5",
			"ffmpeg-n9.0.2-39-g7adfbe40dc-winarm64-gpl-9.0/bin/ffmpeg.exe",
		),
		"linux-x64" to Pin(
			"$RIEDL/linux/amd64/1789931100_9.0.2/ffmpeg.zip",
			"fa8ecf4abbd290d98f7d188b8649cc6b391ae209a98452be955a15aab1909d7f",
			"ffmpeg",
		),
		"linux-arm64" to Pin(
			"$RIEDL/linux/arm64/1789931697_9.0.2/ffmpeg.zip",
			"93a76ae90db5474eecdf951a729857c64f3de23567228d6a7d5e6e8e3cd1021b",
			"ffmpeg",
		),
		"macos-x64" to Pin(
			"$RIEDL/macos/amd64/1789931006_9.0.2/ffmpeg.zip",
			"7c6b4125b191cbf773832dc51f424cf2b6bb7da43007d1e066f95909e47cacd4",
			"ffmpeg",
		),
		"macos-arm64" to Pin(
			"$RIEDL/macos/arm64/1789931890_9.0.2/ffmpeg.zip",
			"c8ed4c4e6978a03c485edbfe4e0a5dc2380f8a30bba5150531b31b094492d924",
			"ffmpeg",
		),
	)

	private val HARDWARE = VideoEncoder.entries.filter { it.ffmpegName.substringAfter('_') in setOf("nvenc", "amf", "qsv", "vaapi", "videotoolbox") }

	private val systemWithHardware: Path? by lazy {
		onPath(System.getenv("PATH").orEmpty(), if (File.separatorChar == '\\') "ffmpeg.exe" else "ffmpeg")
			?.takeIf { ffmpeg -> runs(ffmpeg) && HARDWARE.any { succeeds(probeCommand(ffmpeg, it)) } }
	}

	fun resolve(ffmpegPath: String, installRoot: Path, progress: (Float) -> Unit = {}): Path {
		if (ffmpegPath.isNotBlank()) return system(ffmpegPath.trim())
		systemWithHardware?.let { return it }

		val pin = pinFor(System.getProperty("os.name"), System.getProperty("os.arch"))
			?: throw IOException("No ffmpeg build is available for this platform. Set ffmpegPath to your own ffmpeg install.")
		try {
			return install(pin, installRoot) { download(pin.url, it, progress) }
		} catch (e: IOException) {
			throw IOException("Could not install ffmpeg (${e.message ?: e.javaClass.simpleName}). Set ffmpegPath to your own ffmpeg install.", e)
		}
	}

	private val supported = ConcurrentHashMap<Path, List<VideoEncoder>>()

	fun supportedEncoders(ffmpeg: Path): List<VideoEncoder> =
		supported.computeIfAbsent(ffmpeg) { VideoEncoder.entries.filter { encoder -> succeeds(probeCommand(ffmpeg, encoder)) } }

	fun encodes(ffmpeg: Path, encoder: VideoEncoder, settings: ExportSettings): Boolean =
		succeeds(probeCommand(ffmpeg, encoder, settings.width, settings.height, settings.fps, settings.colorFormat))

	internal fun probeCommand(ffmpeg: Path, encoder: VideoEncoder, width: Int = 640, height: Int = 360, fps: Int = 30, format: ColorFormat = encoder.formats.first()): List<String> = buildList {
		addAll(listOf(ffmpeg.toString(), "-nostdin", "-hide_banner", "-loglevel", "error"))
		if (encoder.vaapi) addAll(VAAPI_DEVICE)
		addAll(listOf("-f", "lavfi", "-i", "color=black:s=${width}x$height:r=$fps", "-frames:v", "1"))
		val pixelFormat = pixelFormat(encoder, format)
		if (encoder.vaapi) addAll(listOf("-vf", "format=$pixelFormat,hwupload")) else addAll(listOf("-pix_fmt", pixelFormat))
		if (encoder == VideoEncoder.QSV_H264) {
			addAll(listOf("-qscale:v", "23", "-preset", "faster", "-async_depth", "1", "-bf", "0", "-profile:v", "high"))
		} else if (encoder == VideoEncoder.QSV_HEVC) {
			addAll(listOf("-global_quality", "23", "-look_ahead", "0", "-preset", "faster", "-async_depth", "1", "-bf", "0", "-profile:v", "main"))
		}
		addAll(listOf("-c:v", encoder.ffmpegName, "-f", "null", "-"))
	}

	private val VAAPI_DEVICE = listOf("-init_hw_device", "vaapi=va", "-filter_hw_device", "va")

	private fun pixelFormat(encoder: VideoEncoder, format: ColorFormat): String = when {
		!encoder.vaapi -> format.pixelFormat
		format == ColorFormat.YUV420_10 -> "p010le"
		else -> "nv12"
	}

	fun videoCommand(ffmpeg: Path, settings: ExportSettings, output: Path, nv12: Boolean = false, totalFrames: Int = 0): List<String> = buildList {
		addAll(listOf(ffmpeg.toString(), "-nostdin", "-hide_banner", "-loglevel", "warning", "-y"))
		if (settings.encoder.vaapi) addAll(VAAPI_DEVICE)
		addAll(listOf("-f", "rawvideo", "-s", "${settings.width}x${settings.height}", "-r", "${settings.renderFps}"))
		val fades = videoFades(settings, totalFrames)
		val motionBlur = blurFilters(settings)
		val postFilters = (if (nv12) emptyList() else listOf("vflip")) +
			fades + listOf("settb=1/${settings.fps}", "setpts=N")
		val inputPixelFormat = if (nv12) "nv12" else "rgb0"
		addAll(if (nv12) listOf("-pix_fmt", inputPixelFormat, "-color_range", "tv", "-colorspace", "bt709", "-i", "pipe:0") else listOf("-pix_fmt", inputPixelFormat, "-i", "pipe:0"))
		addAll(listOf("-sws_flags", "neighbor+accurate_rnd+full_chroma_inp+full_chroma_int"))
		addAll(listOf("-an"))
		when {
			motionBlur.isNotEmpty() -> {
				val motionGraph = motionBlurGraph(settings, postFilters)
				val graph = if (settings.blurs.isNotEmpty()) {
					motionGraph + ";" + regionBlurGraph(settings, emptyList(), "motion")
				} else {
					motionGraph + ";[motion]" + outputFormat(settings).joinToString(",") + "[vout]"
				}
				addAll(listOf("-filter_complex", graph, "-map", "[vout]"))
			}
			settings.blurs.isNotEmpty() -> {
				addAll(listOf("-filter_complex", regionBlurGraph(settings, postFilters), "-map", "[vout]"))
			}
			else -> addAll(listOf("-vf", (postFilters + outputFormat(settings)).joinToString(",")))
		}
		if (motionBlur.isNotEmpty()) addAll(listOf("-r", "${settings.fps}"))
		addAll(encodeArgs(settings, if (totalFrames > 0) totalFrames.toDouble() / settings.fps else 0.0))
		addAll(listOf("-fps_mode", "cfr", "-r", "${settings.fps}", "-flush_packets", "1"))
		if (totalFrames > 0) addAll(listOf("-frames:v", "$totalFrames"))
		addAll(listOf("-f", "matroska", output.toString()))
	}

	internal fun motionBlurGraph(settings: ExportSettings, postFilters: List<String> = emptyList()): String {
	val samples = settings.blurSamples.coerceAtLeast(1)
	val blended = motionBlurSampleCount(samples, settings.shutter)
	val selection = "select=not(mod(n+1\\,$samples))"
	val finish = postFilters.joinToString(",")
	return buildString {
		append("[0:v]split=2[motionSamples][lastSample];")
		append("[motionSamples]tmix=frames=").append(blended).append(",").append(selection)
		if (finish.isNotEmpty()) append(",").append(finish)
		append("[blurred];")
		append("[lastSample]").append(selection)
		if (finish.isNotEmpty()) append(",").append(finish)
		append("[sharp];")
		// Static HUD pixels, including the crosshair, stay from the final sample.
		append("[sharp][blurred]maskedthreshold=threshold=12[motion]")
	}
}

internal fun regionBlurGraph(settings: ExportSettings, frameFilters: List<String>, source: String = "0:v"): String {
		val graph = StringBuilder()
		val baseFilters = (frameFilters + "format=rgba").joinToString(",")
		graph.append('[').append(source).append(']').append(baseFilters).append("[base0];")
		var current = "base0"
		settings.blurs.forEachIndexed { index, blur ->
			val clean = "clean$index"
			val roi = "roi$index"
			val softened = "soft$index"
			val next = "base${index + 1}"
			val width = blur.width.coerceIn(0.01f, 1f)
			val height = blur.height.coerceIn(0.01f, 1f)
			// Timeline blur coordinates are the region centre; FFmpeg crop/overlay
			// coordinates are its top-left, matching PreviewBlurRenderer.
			val x = (blur.x - width / 2f).coerceIn(0f, 1f - width)
			val y = (blur.y - height / 2f).coerceIn(0f, 1f - height)
			val radius = blur.radius.coerceIn(1f, 64f)
			val sigma = (radius / 3f).coerceIn(2f, 10f)
			// Crop on 8-pixel boundaries so the downscaled intermediate can be
			// enlarged back to the exact same dimensions without leaving seams.
			val cropWidth = """max(8\,trunc(iw*$width/8)*8)"""
			val cropHeight = """max(8\,trunc(ih*$height/8)*8)"""
			val cropX = "trunc(iw*$x/8)*8"
			val cropY = "trunc(ih*$y/8)*8"
			graph.append('[').append(current).append("]split[").append(clean).append("][").append(roi).append("];")
			graph.append('[').append(roi).append("]crop=w=").append(cropWidth).append(":h=").append(cropHeight)
				.append(":x=").append(cropX).append(":y=").append(cropY)
				.append(",scale=iw/8:ih/8:flags=area")
				.append(",gblur=sigma=").append(sigma).append(":steps=2")
				.append(",scale=iw*8:ih*8:flags=bilinear[").append(softened).append("];")
			graph.append('[').append(clean).append("][").append(softened).append("]overlay=x=trunc(main_w*").append(x).append("/8)*8")
				.append(":y=trunc(main_h*").append(y).append("/8)*8")
				.append(":enable='between(t,").append(blur.from.coerceAtLeast(0f)).append(",").append(blur.to.coerceAtLeast(0f)).append(")'[")
				.append(next).append("];")
			current = next
		}
		graph.append('[').append(current).append(']').append(outputFormat(settings).joinToString(",")).append("[vout]")
		return graph.toString()
	}

	internal fun blurFilters(settings: ExportSettings): List<String> {
		val samples = settings.blurSamples
		if (samples <= 1 || settings.shutter <= 0f) return emptyList()
		val blended = motionBlurSampleCount(samples, settings.shutter)
		return listOf("tmix=frames=$blended", "select=not(mod(n+1\\,$samples))", "setpts=N/${settings.fps}/TB")
	}

	private fun outputFormat(settings: ExportSettings): List<String> =
		listOfNotNull("format=${pixelFormat(settings.encoder, settings.colorFormat)}", "hwupload".takeIf { settings.encoder.vaapi })

	internal fun sizeLimitedVideoBitrate(settings: ExportSettings, durationSeconds: Double): Long? {
		if (settings.maxFileSizeMb <= 0 || !durationSeconds.isFinite() || durationSeconds <= 0.0) return null

		// Reserve five percent for container/mux overhead, then budget the
		// remaining audio and video bits across the actual clip duration.
		// The final muxed file is verified; only an overshoot needs a fit pass.
		val maximumFileSizeBytes = settings.maxFileSizeMb.toLong() * 1_000_000L
		val audioBitrateBps = if (settings.audio) settings.audioKbps.toLong() * 1_000L * settings.audioStreams else 0L
		val videoBudgetBits = maximumFileSizeBytes.toDouble() * 8.0 * 0.95 - audioBitrateBps.toDouble() * durationSeconds
		val targetVideoBitrate = (videoBudgetBits / durationSeconds).toLong()
		return targetVideoBitrate.coerceAtLeast(2L)
	}

	internal fun qualityBitrateCeiling(settings: ExportSettings): Long? {
		if (settings.encoder != VideoEncoder.X264 && settings.encoder != VideoEncoder.QSV_H264) return null
		val pixelRate = settings.width.toDouble() * settings.height * settings.fps
		if (!pixelRate.isFinite() || pixelRate <= 0.0) return null
		// Bound quality-mode H.264 to a practical per-pixel rate. The selected
		// CRF/QP remains active below the ceiling; explicit size/bitrate wins.
		return (pixelRate * 0.08).toLong().coerceAtLeast(1_000_000L)
	}

	internal fun estimatedFileSizeBytes(
		width: Int,
		height: Int,
		fps: Int,
		quality: Int,
		durationSeconds: Double,
		audioKbps: Int = 192,
		audioStreams: Int = 1,
	): Long {
		if (width <= 0 || height <= 0 || fps <= 0 || !durationSeconds.isFinite() || durationSeconds <= 0.0) return 0L
		val pixelRate = width.toDouble() * height * fps
		val qualityScale = Math.pow(2.0, (23 - quality.coerceIn(1, 51)) / 6.0)
		val videoBitrate = pixelRate * 0.08 * qualityScale
		val audioBitrate = audioKbps.coerceAtLeast(0).toDouble() * 1_000.0 * audioStreams.coerceAtLeast(0)
		val bytes = (videoBitrate + audioBitrate) * durationSeconds / 8.0 * 1.05
		return bytes.coerceAtMost(Long.MAX_VALUE.toDouble()).toLong()
	}



	private fun encodeArgs(settings: ExportSettings, durationSeconds: Double = 0.0): List<String> = buildList {
		val qsv = settings.encoder == VideoEncoder.QSV_H264 || settings.encoder == VideoEncoder.QSV_HEVC
		val qsvH264 = settings.encoder == VideoEncoder.QSV_H264
		val h264QualityEncoder = settings.encoder == VideoEncoder.X264 || qsvH264
		val gop = if (qsvH264) keyframeGap(settings.keyframeInterval, settings.fps)
			else if (h264QualityEncoder) settings.fps else keyframeGap(settings.keyframeInterval, settings.fps)
		addAll(listOf("-c:v", settings.encoder.ffmpegName, "-g", "$gop"))
		if (settings.encoder == VideoEncoder.X264) addAll(listOf("-bf", "2"))
		val targetBitrate = settings.videoBitrate.takeIf { it > 0L } ?: sizeLimitedVideoBitrate(settings, durationSeconds) ?: qualityBitrateCeiling(settings)

		if (settings.encoder == VideoEncoder.X264) {
			// Keep the selected CRF; VBV only constrains rate peaks.
			val quality = settings.quality.coerceIn(0, 51)
			addAll(listOf("-crf", "$quality", "-preset", "veryfast"))
			if (targetBitrate != null) {
				val maximum = targetBitrate.toString()
				val buffer = (targetBitrate.coerceAtMost(Long.MAX_VALUE / 2) * 2).toString()
				addAll(listOf("-maxrate", maximum, "-bufsize", buffer))
			}
		} else if (qsvH264) {
			val quality = settings.qsvQuality()
			if (targetBitrate == null) {
				// -qscale sets AV_CODEC_FLAG_QSCALE, selecting true CQP rather than ICQ.
				addAll(listOf("-qscale:v", "$quality"))
			} else {
				// QVBR keeps the requested quality active until the size budget binds.
				// Avoid the estimated quality floor that made Q0/Q12/Q18 converge.
				addAll(listOf("-global_quality", "$quality", "-look_ahead", "0"))
				val averageTarget = (targetBitrate.toDouble() * 0.97).toLong().coerceIn(1L, targetBitrate - 1L)
				val maximum = targetBitrate.toString()
				val buffer = (targetBitrate.coerceAtMost(Long.MAX_VALUE / 2) * 2).toString()
				addAll(listOf("-b:v", averageTarget.toString(), "-maxrate", maximum, "-bufsize", buffer))
			}
			// Restore the sharper, supported Skylake settings used by the earlier build.
			addAll(listOf("-preset", "faster", "-async_depth", "1", "-bf", "0"))
		} else if (qsv && targetBitrate != null) {
			// Preserve the existing size-limited QVBR behaviour for QSV HEVC.
			addAll(listOf("-global_quality", "${settings.quality.coerceIn(1, 51)}"))
			val averageTarget = (targetBitrate.toDouble() * 0.90).toLong().coerceIn(1L, targetBitrate - 1L)
			val maximum = targetBitrate.toString()
			val buffer = (targetBitrate.coerceAtMost(Long.MAX_VALUE / 2) * 2).toString()
			addAll(listOf("-b:v", averageTarget.toString(), "-maxrate", maximum, "-bufsize", buffer))
		} else if (targetBitrate == null) {
			// Quality mode has no bitrate/VBV options that could override quality control.
			addAll(splitArgs(settings.encoder.qualityArgs
				.replace("{q}", "${settings.quality}")
				.replace("{qindex}", "${settings.quality * 4}")
				.replace("{vtq}", "${Math.clamp(100L - settings.quality * 2, 1, 100)}")))
		} else {
			// Retain the existing capped bitrate behaviour for other hardware encoders.
			val bitrate = targetBitrate.toString()
			addAll(listOf("-b:v", bitrate, "-maxrate", bitrate, "-bufsize", bitrate))
			when (settings.encoder) {
				VideoEncoder.NVENC_H264, VideoEncoder.NVENC_HEVC, VideoEncoder.NVENC_AV1 -> addAll(listOf("-rc", "vbr"))
				VideoEncoder.AMF_H264, VideoEncoder.AMF_HEVC -> addAll(listOf("-rc", "vbr_peak"))
				else -> Unit
			}
			if (settings.encoder.vaapi) addAll(listOf("-rc_mode", "VBR"))
		}
		// The non-H.264 QSV path retains its existing low-latency flags.
		if (qsv && !qsvH264) addAll(listOf("-preset", "faster", "-look_ahead", "0", "-async_depth", "1", "-bf", "0"))
		// H.264 uses High; HEVC's corresponding widely-supported profile is Main.
		val profile = when (settings.encoder) {
			VideoEncoder.X264, VideoEncoder.QSV_H264, VideoEncoder.NVENC_H264, VideoEncoder.AMF_H264, VideoEncoder.VAAPI_H264, VideoEncoder.VIDEOTOOLBOX_H264 -> "high"
			VideoEncoder.X265, VideoEncoder.QSV_HEVC, VideoEncoder.NVENC_HEVC, VideoEncoder.AMF_HEVC, VideoEncoder.VAAPI_HEVC, VideoEncoder.VIDEOTOOLBOX_HEVC -> "main"
			else -> null
		}
		if (profile != null) addAll(listOf("-profile:v", profile))
		addAll(listOf("-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv"))
		addAll(splitArgs(settings.extraArgs))
		if (profile != null) addAll(listOf("-profile:v", profile))
	}

	internal fun videoFades(settings: ExportSettings, totalFrames: Int): List<String> {
		val fadeIn = fadeFrames(settings.fadeIn, settings.fps, totalFrames)
		val fadeOut = fadeFrames(settings.fadeOut, settings.fps, totalFrames)
		return listOfNotNull(
			"fade=t=in:s=0:n=$fadeIn".takeIf { fadeIn > 0 },
			"fade=t=out:s=${totalFrames - fadeOut}:n=$fadeOut".takeIf { fadeOut > 0 },
		)
	}

	internal fun audioFades(settings: ExportSettings, totalFrames: Int): List<String> {
		val fps = settings.fps.toDouble()
		val fadeIn = fadeFrames(settings.fadeIn, settings.fps, totalFrames) / fps
		val fadeOut = fadeFrames(settings.fadeOut, settings.fps, totalFrames) / fps
		return listOfNotNull(
			"afade=t=in:st=0:d=$fadeIn".takeIf { fadeIn > 0 },
			"afade=t=out:st=${totalFrames / fps - fadeOut}:d=$fadeOut".takeIf { fadeOut > 0 },
		)
	}

	internal fun sizeFitCommand(
		ffmpeg: Path,
		input: Path,
		output: Path,
		targetVideoBps: Long,
		settings: ExportSettings,
		quickSync: Boolean,
	): List<String> = buildList {
		addAll(listOf(ffmpeg.toString(), "-nostdin", "-hide_banner", "-loglevel", "warning", "-y", "-i", input.toString()))
		addAll(listOf("-map", "0", "-map_metadata", "0", "-map_chapters", "0"))
		val codec = if (quickSync) settings.encoder.ffmpegName else "libx264"
		addAll(listOf("-c:v", codec))
		val safeBitrate = targetVideoBps.coerceAtLeast(64_000L)
		val maximum = safeBitrate.toString()
		val buffer = (safeBitrate.coerceAtMost(Long.MAX_VALUE / 2) * 2).toString()
		if (quickSync) {
			// Quality plus a lower average target and a higher peak target selects
			// QVBR, preserving the user's quantizer instead of collapsing to CBR/ICQ.
			val quality = settings.qsvQuality()
			val average = (safeBitrate.toDouble() * 0.97).toLong().coerceIn(1L, safeBitrate - 1L)
			addAll(listOf("-global_quality", "$quality", "-look_ahead", "0", "-preset", "faster", "-async_depth", "1", "-bf", "0"))
			val profile = if (settings.encoder == VideoEncoder.QSV_H264) "high" else "main"
			addAll(listOf("-profile:v", profile, "-g", "${keyframeGap(settings.keyframeInterval, settings.fps)}"))
			addAll(listOf("-b:v", average.toString(), "-maxrate", maximum, "-bufsize", buffer))
		} else {
			// Keep the selected x264 CRF while using VBV only as a hard rate ceiling.
			addAll(listOf("-profile:v", "high", "-preset", "ultrafast", "-crf", "${settings.quality.coerceIn(0, 51)}"))
			addAll(listOf("-maxrate", maximum, "-bufsize", buffer))
		}
		addAll(listOf("-c:a", "copy"))
		addAll(listOf("-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv"))
		if (settings.container == Container.MP4 || settings.container == Container.MOV) addAll(listOf("-movflags", "+faststart"))
		addAll(listOf("-f", settings.container.muxer, output.toString()))
	}



	private fun finalAudioBitrateKbps(settings: ExportSettings): Int =
		if (settings.container.audioCodec == "aac") 128 else settings.audioKbps

	fun muxCommand(ffmpeg: Path, video: Path, pcm: Path?, settings: ExportSettings, output: Path, totalFrames: Int = 0, tracks: List<Path> = emptyList()): List<String> = buildList {
		addAll(listOf(ffmpeg.toString(), "-hide_banner", "-loglevel", "warning", "-y", "-i", video.toString()))
		val fades = audioFades(settings, totalFrames)
		if (pcm != null) {
			for (input in listOf(pcm) + tracks) addAll(listOf("-f", "f32le", "-ar", "$AUDIO_SAMPLE_RATE", "-ac", "2", "-i", input.toString()))
			if (tracks.isEmpty() && fades.isNotEmpty()) addAll(listOf("-af", fades.joinToString(",")))
		}
		if (pcm != null && tracks.isNotEmpty()) {
			addAll(listOf("-filter_complex", trackGraph(settings, tracks.size, fades), "-map", "0:v"))
			repeat(tracks.size + 2) { addAll(listOf("-map", "[a$it]")) }
		}
		addAll(listOf("-c:v", "copy"))
		if (pcm != null) addAll(listOf("-c:a", settings.container.audioCodec, "-b:a", "${finalAudioBitrateKbps(settings)}k"))
		if (pcm != null) addAll(audioTitleArgs(settings))
		addAll(containerArgs(settings, output))
	}

	internal fun trackGraph(settings: ExportSettings, tracks: Int, fades: List<String>): String {
		val chains = mutableListOf("[1:a]asplit=2[mix0][solo0]")
		for (i in 0 until tracks) {
			val volume = settings.trackVolumes[settings.tracks[i]] ?: 1f
			chains += "[${i + 2}:a]volume=$volume,asplit=2[mix${i + 1}][solo${i + 1}]"
		}
		val tail = fades.joinToString(",").ifEmpty { "anull" }
		chains += (0..tracks).joinToString("") { "[mix$it]" } + "amix=inputs=${tracks + 1}:duration=first:normalize=0,$tail[a0]"
		for (i in 0..tracks) chains += "[solo$i]$tail[a${i + 1}]"
		return chains.joinToString(";")
	}

	private fun audioTitleArgs(settings: ExportSettings): List<String> =
		settings.audioTitles.withIndex().flatMap { (i, title) -> listOf("-metadata:s:a:$i", "title=$title", "-metadata:s:a:$i", "handler_name=$title") }

	private fun containerArgs(settings: ExportSettings, output: Path): List<String> = buildList {
		val container = settings.container
		val isoBased = container == Container.MP4 || container == Container.MOV
		if (isoBased && settings.encoder.codec == Codec.HEVC) addAll(listOf("-tag:v", "hvc1"))
		if (isoBased) addAll(listOf("-movflags", "+faststart"))
		addAll(listOf("-f", container.muxer, output.toString()))
	}

	internal fun transitionGraph(durations: List<Double>, crossfades: List<Double>, settings: ExportSettings): String {
		val chains = mutableListOf<String>()
		val streams = settings.audioStreams
		fun label(name: String, stream: Int) = if (stream == 0) name else "${name}_$stream"
		durations.indices.forEach { i ->
			chains += "[$i:v]settb=AVTB,setpts=PTS-STARTPTS,fps=${settings.fps},settb=AVTB[v$i]"
			for (s in 0 until streams) {
				val input = if (streams == 1) "[$i:a]" else "[$i:a:$s]"
				// Every part must contribute exactly its video duration to the
				// concat graph. Muted clips intentionally contain silent PCM; pad
				// short audio inputs and trim long ones so neither can stall EOF.
				val duration = durations[i].coerceAtLeast(0.0)
				chains += "${input}aresample=$AUDIO_SAMPLE_RATE,asetpts=PTS-STARTPTS,apad=whole_dur=$duration,atrim=duration=$duration[${label("a$i", s)}]"
			}
		}
		var video = "v0"
		var sound = "a0"
		var length = durations[0]
		for (i in 1 until durations.size) {
			val fade = crossfades[i - 1]
			if (fade > 0) {
				chains += "[$video][v$i]xfade=transition=fade:duration=$fade:offset=${length - fade}[x$i]"
				for (s in 0 until streams) chains += "[${label(sound, s)}][${label("a$i", s)}]acrossfade=d=$fade[${label("y$i", s)}]"
				length += durations[i] - fade
			} else {
				chains += "[$video][v$i]concat=n=2:v=1:a=0[x$i]"
				for (s in 0 until streams) chains += "[${label(sound, s)}][${label("a$i", s)}]concat=n=2:v=0:a=1[${label("y$i", s)}]"
				length += durations[i]
			}
			video = "x$i"
			sound = "y$i"
		}
		chains += "[$video]settb=1/${settings.fps},setpts=N,${outputFormat(settings).joinToString(",")}[video]"
		for (s in 0 until streams) chains += "[${label(sound, s)}]anull[${label("audio", s)}]"
		return chains.joinToString(";")
	}

	fun transitionCommand(ffmpeg: Path, parts: List<Path>, graph: String, settings: ExportSettings, output: Path, durationSeconds: Double = 0.0): List<String> = buildList {
		addAll(listOf(ffmpeg.toString(), "-nostdin", "-hide_banner", "-loglevel", "warning", "-y"))
		if (settings.encoder.vaapi) addAll(VAAPI_DEVICE)
		for (part in parts) addAll(listOf("-i", part.toString()))
		addAll(listOf("-filter_complex", graph, "-map", "[video]"))
		if (settings.audio) {
			repeat(settings.audioStreams) { addAll(listOf("-map", if (it == 0) "[audio]" else "[audio_$it]")) }
			addAll(listOf("-c:a", settings.container.audioCodec, "-b:a", "${finalAudioBitrateKbps(settings)}k"))
			addAll(audioTitleArgs(settings))
		}
		addAll(encodeArgs(settings, durationSeconds))
		addAll(listOf("-fps_mode", "cfr"))
		addAll(containerArgs(settings, output))
	}

	internal fun onPath(path: String, name: String): Path? = path.split(File.pathSeparatorChar)
		.filter { it.isNotBlank() }
		.mapNotNull { runCatching { Path.of(it, name) }.getOrNull() }
		.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }

	internal fun keyframeGap(seconds: Float, fps: Int): Int = maxOf((seconds * fps).roundToInt(), 1)

	private fun splitArgs(args: String): List<String> = args.split(Regex("\\s+")).filter { it.isNotEmpty() }

	internal fun pinFor(osName: String, osArch: String): Pin? {
		val name = osName.lowercase(Locale.ROOT)
		val os = when {
			name.startsWith("windows") -> "windows"
			name.startsWith("linux") -> "linux"
			name.startsWith("mac") -> "macos"
			else -> return null
		}
		val arch = when (osArch.lowercase(Locale.ROOT)) {
			"amd64", "x86_64" -> "x64"
			"aarch64", "arm64" -> "arm64"
			else -> return null
		}
		return PINS["$os-$arch"]
	}

	internal fun install(pin: Pin, root: Path, fetch: (Path) -> Unit): Path {
		val target = root.resolve(pin.sha256)
		val binaryName = pin.entry.substringAfterLast('/')
		val binary = target.resolve(binaryName)

		if (!runs(binary)) {
			Files.createDirectories(root)
			val temp = Files.createTempDirectory(root, "install-")
			try {
				val archive = temp.resolve("ffmpeg.zip")
				fetch(archive)
				verify(archive, pin.sha256)

				val staged = Files.createDirectory(temp.resolve("staged"))
				val stagedBinary = staged.resolve(binaryName)
				extract(archive, pin.entry, stagedBinary)
				stagedBinary.toFile().setExecutable(true)
				if (!runs(stagedBinary)) throw IOException("the downloaded ffmpeg did not run")

				publish(staged, target, binary)
			} finally {
				temp.toFile().deleteRecursively()
			}
		}

		deleteOlderInstalls(root, pin.sha256)
		return binary
	}

	internal fun copyBounded(input: InputStream, file: Path, total: Long, limit: Long, progress: (Float) -> Unit) {
		Files.newOutputStream(file).use { output ->
			val buffer = ByteArray(1 shl 16)
			var written = 0L
			while (true) {
				val count = input.read(buffer)
				if (count < 0) break
				written += count
				if (written > limit) throw IOException("the download is larger than $limit bytes")
				output.write(buffer, 0, count)
				if (total > 0) progress(minOf(written.toFloat() / total, 1f))
			}
		}
	}

	private fun system(ffmpegPath: String): Path {
		val path = try {
			Path.of(ffmpegPath)
		} catch (e: InvalidPathException) {
			throw IOException("ffmpegPath \"$ffmpegPath\" is not a valid path. Fix it, or clear it to let Keyframe install ffmpeg.", e)
		}
		if (!runs(path)) throw IOException("ffmpegPath \"$ffmpegPath\" failed to run -version. Fix it, or clear it to let Keyframe install ffmpeg.")
		return path
	}

	private fun runs(ffmpeg: Path): Boolean = succeeds(listOf(ffmpeg.toString(), "-version"))

	private fun succeeds(command: List<String>): Boolean {
		val process = try {
			ProcessBuilder(command)
				.redirectErrorStream(true)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.start()
		} catch (_: IOException) {
			return false
		}
		if (process.waitFor(30, TimeUnit.SECONDS)) return process.exitValue() == 0
		process.destroyForcibly()
		return false
	}

	private fun download(url: String, file: Path, progress: (Float) -> Unit) {
		HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(30))
			.build()
			.use { client ->
				val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).build()
				val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
				response.body().use { body ->
					if (response.statusCode() != 200) throw IOException("the download returned HTTP ${response.statusCode()}")
					val total = response.headers().firstValueAsLong("content-length").orElse(-1)
					copyBounded(body, file, total, MAX_DOWNLOAD_BYTES, progress)
				}
			}
	}

	private fun verify(archive: Path, sha256: String) {
		val digest = MessageDigest.getInstance("SHA-256")
		DigestInputStream(Files.newInputStream(archive), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
		if (!MessageDigest.isEqual(digest.digest(), HexFormat.of().parseHex(sha256))) {
			throw IOException("the downloaded archive failed its SHA-256 check")
		}
	}

	private fun extract(archive: Path, entry: String, destination: Path) {
		ZipFile(archive.toFile()).use { zip ->
			val zipEntry = zip.getEntry(entry) ?: throw IOException("the archive has no entry named $entry")
			zip.getInputStream(zipEntry).use { Files.copy(it, destination) }
		}
	}

	private fun publish(staged: Path, target: Path, binary: Path) {
		try {
			Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE)
		} catch (_: IOException) {
			if (runs(binary)) return
			target.toFile().deleteRecursively()
			Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE)
		}
	}

	private fun deleteOlderInstalls(root: Path, current: String) {
		root.toFile().listFiles()
			?.filter { it.name != current && HASH_DIRECTORY.matches(it.name) }
			?.forEach { it.deleteRecursively() }
	}
}
