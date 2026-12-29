package org.polyfrost.keyframe.export

import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import org.polyfrost.keyframe.compat.GpuBuffer
import org.polyfrost.keyframe.compat.glTextureId
import org.polyfrost.keyframe.compat.glBufferId
import org.polyfrost.keyframe.compat.GpuTexture
import org.polyfrost.keyframe.compat.GlDevice
import org.slf4j.LoggerFactory
import java.nio.ByteBuffer

/**
 * Render-thread-only preview blur.
 *
 * The replay's source texture is downscaled into a small intermediate target,
 * blurred in separate horizontal and vertical Gaussian passes, then enlarged
 * and composited only inside the selected region. The original replay
 * framebuffer is never modified.
 */
internal object PreviewBlurRenderer {
	private val logger = LoggerFactory.getLogger("Keyframe")
	private var gaussianProgram = 0
	private var compositeProgram = 0
	private var accumulationProgram = 0
	private var vertexArray = 0
	private var vertexBuffer = 0

	private var sourceFramebuffer = 0
	private var destinationFramebuffer = 0
	private var lowFramebuffer = 0
	private var temporaryFramebuffer = 0
	private var lowTexture = 0
	private var temporaryTexture = 0
	private var lowWidth = 0
	private var lowHeight = 0
	private var sourceWidth = 0
	private var sourceHeight = 0
	private var accumulationFramebuffer = 0
	private var accumulationTexture = 0
	private var accumulationWidth = 0
	private var accumulationHeight = 0
	private var accumulatedSamples = 0
	private var failed = false
	private var timelineScratch: GpuTexture? = null
	private var timelineScratchWidth = 0
	private var timelineScratchHeight = 0

	private const val DOWNSCALE = 8
	private const val KERNEL_RADIUS = 20
	private const val GL_BLEND_COLOR_STATE = 0x8005

	private const val VERTEX_SHADER = """
#version 150
in vec2 Position;
in vec2 TexCoord;
out vec2 texCoord;
void main() {
    gl_Position = vec4(Position, 0.0, 1.0);
    texCoord = TexCoord;
}
"""

	private const val GAUSSIAN_FRAGMENT_SHADER = """
#version 150
uniform sampler2D Sampler0;
uniform vec2 TexelSize;
uniform vec2 Direction;
uniform vec4 Region;
uniform float Sigma;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 original = texture(Sampler0, texCoord);
    if (texCoord.x < Region.x || texCoord.x > Region.z ||
        texCoord.y < Region.y || texCoord.y > Region.w) {
        fragColor = original;
        return;
    }

    vec4 sum = vec4(0.0);
    float weightSum = 0.0;
    for (int i = -20; i <= 20; i++) {
        float offset = float(i);
        float weight = exp(-0.5 * offset * offset / (Sigma * Sigma));
        vec2 sampleUv = clamp(
            texCoord + Direction * TexelSize * offset,
            Region.xy,
            Region.zw
        );
        sum += texture(Sampler0, sampleUv) * weight;
        weightSum += weight;
    }
    fragColor = sum / max(weightSum, 0.0001);
}
"""

	private const val COMPOSITE_FRAGMENT_SHADER = """
#version 150
uniform sampler2D Sampler0;
uniform sampler2D Blurred;
uniform vec4 Region;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    if (texCoord.x < Region.x || texCoord.x > Region.z ||
        texCoord.y < Region.y || texCoord.y > Region.w) {
        fragColor = texture(Sampler0, texCoord);
    } else {
        fragColor = texture(Blurred, texCoord);
    }
}
"""

	private const val ACCUMULATION_FRAGMENT_SHADER = """
#version 150
uniform sampler2D Sampler0;
uniform float SampleWeight;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    fragColor = texture(Sampler0, texCoord) * SampleWeight;
}
"""

	fun accumulateMotionBlur(
		source: GpuTexture,
		width: Int,
		height: Int,
		sampleIndex: Int,
		samples: Int,
		shutter: Float,
	): Int? {
		val sourceId = glTextureId(source) ?: throw IllegalStateException("Motion blur source texture is unavailable")
		if (samples <= 1) return sourceId
		require(width > 0 && height > 0)
		require(sampleIndex in 0 until samples)
		if (sampleIndex == 0) accumulatedSamples = 0

		val includedSamples = motionBlurSampleCount(samples, shutter)
		if (sampleIndex < samples - includedSamples) return null

		val previousVertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
		val previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
		val previousDrawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
		val previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
		val previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
		val previousBlend = GL11.glIsEnabled(GL11.GL_BLEND)
		val previousBlendSourceRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB)
		val previousBlendDestinationRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB)
		val previousBlendSourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA)
		val previousBlendDestinationAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA)
		val previousBlendEquationRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB)
		val previousBlendEquationAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA)
		val previousBlendColor = BufferUtils.createFloatBuffer(4).also { GL11.glGetFloatv(GL_BLEND_COLOR_STATE, it) }
		val previousViewport = BufferUtils.createIntBuffer(4).also { GL11.glGetIntegerv(GL11.GL_VIEWPORT, it) }
		val previousColorMask = BufferUtils.createIntBuffer(4).also { GL11.glGetIntegerv(GL11.GL_COLOR_WRITEMASK, it) }
		val previousDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
		val previousScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)

		GL13.glActiveTexture(GL13.GL_TEXTURE0)
		val previousTexture0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)

		return try {
			ensureGeometry()
			ensureAccumulationProgram()
			ensureAccumulationTarget(width, height)

			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, accumulationFramebuffer)
			GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
			if (GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
				throw IllegalStateException("Motion blur accumulation framebuffer is incomplete")
			}
			GL11.glViewport(0, 0, width, height)
			GL11.glDisable(GL11.GL_DEPTH_TEST)
			GL11.glDisable(GL11.GL_SCISSOR_TEST)
			GL11.glColorMask(true, true, true, true)
			GL20.glUseProgram(accumulationProgram)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, sourceId)
			GL20.glUniform1i(GL20.glGetUniformLocation(accumulationProgram, "Sampler0"), 0)
			GL20.glUniform1f(GL20.glGetUniformLocation(accumulationProgram, "SampleWeight"), 1f / includedSamples)

			// The first sample writes its normalized contribution. Every later
			// sample adds the same weight, producing a true multi-sample average.
			if (accumulatedSamples == 0) {
				GL11.glDisable(GL11.GL_BLEND)
			} else {
				GL11.glEnable(GL11.GL_BLEND)
				GL14.glBlendEquation(GL14.GL_FUNC_ADD)
				GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE)
			}
			drawQuad()
			accumulatedSamples++
			if (sampleIndex == samples - 1) {
				check(accumulatedSamples == includedSamples) { "Motion blur accumulated $accumulatedSamples of $includedSamples samples" }
				accumulationTexture
			} else {
				null
			}
		} finally {
			GL30.glBindVertexArray(previousVertexArray)
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer)
			GL20.glUseProgram(previousProgram)
			GL13.glActiveTexture(GL13.GL_TEXTURE0)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture0)
			GL13.glActiveTexture(previousActiveTexture)
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDrawFramebuffer)
			GL11.glViewport(previousViewport.get(0), previousViewport.get(1), previousViewport.get(2), previousViewport.get(3))
			GL14.glBlendFuncSeparate(previousBlendSourceRgb, previousBlendDestinationRgb, previousBlendSourceAlpha, previousBlendDestinationAlpha)
			GL20.glBlendEquationSeparate(previousBlendEquationRgb, previousBlendEquationAlpha)
			GL14.glBlendColor(previousBlendColor.get(0), previousBlendColor.get(1), previousBlendColor.get(2), previousBlendColor.get(3))
			if (previousBlend) GL11.glEnable(GL11.GL_BLEND) else GL11.glDisable(GL11.GL_BLEND)
			if (previousDepth) GL11.glEnable(GL11.GL_DEPTH_TEST) else GL11.glDisable(GL11.GL_DEPTH_TEST)
			if (previousScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST) else GL11.glDisable(GL11.GL_SCISSOR_TEST)
			GL11.glColorMask(
				previousColorMask.get(0) != 0,
				previousColorMask.get(1) != 0,
				previousColorMask.get(2) != 0,
				previousColorMask.get(3) != 0,
			)
		}
	}

	fun readAccumulation(buffer: GpuBuffer, width: Int, height: Int) {
		check(accumulationTexture != 0 && accumulationWidth == width && accumulationHeight == height)
		val bufferId = glBufferId(buffer) ?: throw IllegalStateException("Motion blur readback buffer is unavailable")
		val previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
		val previousPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING)
		val previousPackAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT)
		val previousPackRowLength = GL11.glGetInteger(GL12.GL_PACK_ROW_LENGTH)
		val previousPackSkipRows = GL11.glGetInteger(GL12.GL_PACK_SKIP_ROWS)
		val previousPackSkipPixels = GL11.glGetInteger(GL12.GL_PACK_SKIP_PIXELS)
		try {
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, accumulationFramebuffer)
			GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0)
			GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, bufferId)
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1)
			GL11.glPixelStorei(GL12.GL_PACK_ROW_LENGTH, 0)
			GL11.glPixelStorei(GL12.GL_PACK_SKIP_ROWS, 0)
			GL11.glPixelStorei(GL12.GL_PACK_SKIP_PIXELS, 0)
			GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L)
		} finally {
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, previousPackAlignment)
			GL11.glPixelStorei(GL12.GL_PACK_ROW_LENGTH, previousPackRowLength)
			GL11.glPixelStorei(GL12.GL_PACK_SKIP_ROWS, previousPackSkipRows)
			GL11.glPixelStorei(GL12.GL_PACK_SKIP_PIXELS, previousPackSkipPixels)
			GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPackBuffer)
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer)
		}
	}

	fun applyTimelineBlurs(source: GpuTexture, width: Int, height: Int, seconds: Float, blurs: List<BlurSpan>): GpuTexture {
		val active = blurs.filter { seconds >= it.from && seconds < it.to && it.width > 0f && it.height > 0f }
		if (active.isEmpty() || failed) return source
		val scratch = timelineScratch?.takeIf {
			timelineScratchWidth == width && timelineScratchHeight == height && it.format == source.format
		} ?: run {
			timelineScratch?.close()
			val usage = GpuTexture.USAGE_COPY_SRC or GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING
			GlDevice.createTexture({ "Keyframe timeline blur scratch" }, usage, source.format, width, height, 1, 1).also {
				timelineScratch = it
				timelineScratchWidth = width
				timelineScratchHeight = height
			}
		}
		var current: GpuTexture = source
		var destination: GpuTexture = scratch
		for (blur in active) {
			val left = (blur.x - blur.width / 2f).coerceIn(0f, 1f)
			val right = (blur.x + blur.width / 2f).coerceIn(left, 1f)
			val top = (1f - (blur.y + blur.height / 2f)).coerceIn(0f, 1f)
			val bottom = (1f - (blur.y - blur.height / 2f)).coerceIn(top, 1f)
			if (render(current, destination, width, height, left, top, right, bottom, blur.radius)) {
				val previous = current
				current = destination
				destination = previous
			}
		}
		return current
	}
	fun render(
		source: GpuTexture,
		destination: GpuTexture,
		width: Int,
		height: Int,
		regionLeft: Float,
		regionTop: Float,
		regionRight: Float,
		regionBottom: Float,
		radius: Float,
	): Boolean {
		if (failed) return false
		val sourceId = glTextureId(source) ?: return false
		val destinationId = glTextureId(destination) ?: return false
		if (width <= 0 || height <= 0) return false

		val previousVertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)
		val previousArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING)
		val previousDrawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
		val previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
		val previousViewport = BufferUtils.createIntBuffer(4).also { GL11.glGetIntegerv(GL11.GL_VIEWPORT, it) }
		val previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
		val previousActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)

		GL13.glActiveTexture(GL13.GL_TEXTURE0)
		val previousTexture0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
		GL13.glActiveTexture(GL13.GL_TEXTURE1)
		val previousTexture1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)

		val wasBlend = GL11.glIsEnabled(GL11.GL_BLEND)
		val wasDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
		val wasScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)

		return try {
			ensurePrograms()
			ensureGeometry()
			ensureTargets(width, height)

			GL11.glDisable(GL11.GL_BLEND)
			GL11.glDisable(GL11.GL_DEPTH_TEST)
			GL11.glDisable(GL11.GL_SCISSOR_TEST)

			val left = regionLeft.coerceIn(0f, 1f)
			val top = regionTop.coerceIn(0f, 1f)
			val right = regionRight.coerceIn(left, 1f)
			val bottom = regionBottom.coerceIn(top, 1f)

			// First pass: area-filter downscale of the source to one eighth size.
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sourceFramebuffer)
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, sourceId, 0)
			GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0)
			if (GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
				return false
			}
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, lowFramebuffer)
			GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
			if (GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
				return false
			}
			GL30.glBlitFramebuffer(
				0, 0, width, height,
				0, 0, lowWidth, lowHeight,
				GL11.GL_COLOR_BUFFER_BIT,
				GL11.GL_LINEAR,
			)

			val sigma = (radius.coerceAtLeast(1f) / 3f).coerceIn(2f, 10f)
			gaussianPass(lowTexture, temporaryFramebuffer, GL13.GL_TEXTURE0, 1f, 0f, left, top, right, bottom, sigma)
			gaussianPass(temporaryTexture, lowFramebuffer, GL13.GL_TEXTURE0, 0f, 1f, left, top, right, bottom, sigma)

			// Final pass: enlarge the blurred low-resolution texture and retain
			// the untouched source outside the overlay rectangle.
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, destinationFramebuffer)
			GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, destinationId, 0)
			GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
			if (GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
				return false
			}
			GL11.glViewport(0, 0, width, height)
			GL20.glUseProgram(compositeProgram)

			GL13.glActiveTexture(GL13.GL_TEXTURE0)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, sourceId)
			GL20.glUniform1i(GL20.glGetUniformLocation(compositeProgram, "Sampler0"), 0)
			GL13.glActiveTexture(GL13.GL_TEXTURE1)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, lowTexture)
			GL20.glUniform1i(GL20.glGetUniformLocation(compositeProgram, "Blurred"), 1)
			GL20.glUniform4f(GL20.glGetUniformLocation(compositeProgram, "Region"), left, top, right, bottom)
			drawQuad()
			true
		} catch (e: Exception) {
			failed = true
			logger.warn("Could not apply Gaussian preview blur; it will be disabled until the preview texture is recreated", e)
			false
		} finally {
			GL30.glBindVertexArray(previousVertexArray)
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer)
			GL20.glUseProgram(previousProgram)

			GL13.glActiveTexture(GL13.GL_TEXTURE0)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture0)
			GL13.glActiveTexture(GL13.GL_TEXTURE1)
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture1)
			GL13.glActiveTexture(previousActiveTexture)

			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDrawFramebuffer)
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer)
			GL11.glViewport(previousViewport.get(0), previousViewport.get(1), previousViewport.get(2), previousViewport.get(3))
			if (wasBlend) GL11.glEnable(GL11.GL_BLEND) else GL11.glDisable(GL11.GL_BLEND)
			if (wasDepth) GL11.glEnable(GL11.GL_DEPTH_TEST) else GL11.glDisable(GL11.GL_DEPTH_TEST)
			if (wasScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST) else GL11.glDisable(GL11.GL_SCISSOR_TEST)
		}
	}

	private fun gaussianPass(
		inputTexture: Int,
		outputFramebuffer: Int,
		textureUnit: Int,
		directionX: Float,
		directionY: Float,
		left: Float,
		top: Float,
		right: Float,
		bottom: Float,
		sigma: Float,
	) {
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, outputFramebuffer)
		GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
		if (GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
			throw IllegalStateException("Gaussian intermediate framebuffer is incomplete")
		}
		GL11.glViewport(0, 0, lowWidth, lowHeight)
		GL20.glUseProgram(gaussianProgram)
		GL13.glActiveTexture(textureUnit)
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, inputTexture)
		GL20.glUniform1i(GL20.glGetUniformLocation(gaussianProgram, "Sampler0"), 0)
		GL20.glUniform2f(GL20.glGetUniformLocation(gaussianProgram, "TexelSize"), 1f / lowWidth, 1f / lowHeight)
		GL20.glUniform2f(GL20.glGetUniformLocation(gaussianProgram, "Direction"), directionX, directionY)
		GL20.glUniform4f(GL20.glGetUniformLocation(gaussianProgram, "Region"), left, top, right, bottom)
		GL20.glUniform1f(GL20.glGetUniformLocation(gaussianProgram, "Sigma"), sigma)
		drawQuad()
	}

	private fun ensurePrograms() {
		if (gaussianProgram == 0) gaussianProgram = linkProgram(GAUSSIAN_FRAGMENT_SHADER)
		if (compositeProgram == 0) compositeProgram = linkProgram(COMPOSITE_FRAGMENT_SHADER)
	}

	private fun ensureAccumulationProgram() {
		if (accumulationProgram == 0) accumulationProgram = linkProgram(ACCUMULATION_FRAGMENT_SHADER)
	}

	private fun ensureAccumulationTarget(width: Int, height: Int) {
		if (width == accumulationWidth && height == accumulationHeight && accumulationTexture != 0) return
		deleteAccumulationTarget()
		accumulationWidth = width
		accumulationHeight = height
		accumulationTexture = createTexture(width, height)
		accumulationFramebuffer = GL30.glGenFramebuffers()
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, accumulationFramebuffer)
		GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, accumulationTexture, 0)
		GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
	}

	private fun linkProgram(fragmentSource: String): Int {
		val vertex = compile(GL20.GL_VERTEX_SHADER, VERTEX_SHADER)
		val fragment = compile(GL20.GL_FRAGMENT_SHADER, fragmentSource)
		val created = GL20.glCreateProgram()
		GL20.glAttachShader(created, vertex)
		GL20.glAttachShader(created, fragment)
		GL20.glBindAttribLocation(created, 0, "Position")
		GL20.glBindAttribLocation(created, 1, "TexCoord")
		GL20.glLinkProgram(created)
		if (GL20.glGetProgrami(created, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
			val message = GL20.glGetProgramInfoLog(created)
			GL20.glDeleteProgram(created)
			GL20.glDeleteShader(vertex)
			GL20.glDeleteShader(fragment)
			throw IllegalStateException("Preview blur shader link failed: $message")
		}
		GL20.glDeleteShader(vertex)
		GL20.glDeleteShader(fragment)
		return created
	}

	private fun compile(type: Int, source: String): Int {
		val shader = GL20.glCreateShader(type)
		GL20.glShaderSource(shader, source)
		GL20.glCompileShader(shader)
		if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
			val message = GL20.glGetShaderInfoLog(shader)
			GL20.glDeleteShader(shader)
			throw IllegalStateException("Preview blur shader compile failed: $message")
		}
		return shader
	}

	private fun ensureGeometry() {
		if (vertexArray != 0) return
		vertexArray = GL30.glGenVertexArrays()
		vertexBuffer = GL15.glGenBuffers()
		val vertices = BufferUtils.createFloatBuffer(16).put(
			floatArrayOf(
				-1f, -1f, 0f, 0f,
				1f, -1f, 1f, 0f,
				-1f, 1f, 0f, 1f,
				1f, 1f, 1f, 1f,
			),
		).flip()
		GL30.glBindVertexArray(vertexArray)
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer)
		GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertices, GL15.GL_STATIC_DRAW)
		GL20.glEnableVertexAttribArray(0)
		GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 4 * Float.SIZE_BYTES, 0L)
		GL20.glEnableVertexAttribArray(1)
		GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 4 * Float.SIZE_BYTES, 2L * Float.SIZE_BYTES)
		GL30.glBindVertexArray(0)
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
	}

	private fun drawQuad() {
		GL30.glBindVertexArray(vertexArray)
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer)
		GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4)
	}

	private fun ensureTargets(width: Int, height: Int) {
		if (width == sourceWidth && height == sourceHeight && lowTexture != 0 && temporaryTexture != 0) return
		deleteTargets()
		sourceWidth = width
		sourceHeight = height
		lowWidth = maxOf(1, width / DOWNSCALE)
		lowHeight = maxOf(1, height / DOWNSCALE)

		lowTexture = createTexture(lowWidth, lowHeight)
		temporaryTexture = createTexture(lowWidth, lowHeight)
		sourceFramebuffer = GL30.glGenFramebuffers()
		destinationFramebuffer = GL30.glGenFramebuffers()
		lowFramebuffer = GL30.glGenFramebuffers()
		temporaryFramebuffer = GL30.glGenFramebuffers()

		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, lowFramebuffer)
		GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, lowTexture, 0)
		GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)

		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, temporaryFramebuffer)
		GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, temporaryTexture, 0)
		GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0)
	}

	private fun createTexture(width: Int, height: Int): Int {
		val texture = GL11.glGenTextures()
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
		GL11.glTexImage2D(
			GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
			GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, null as ByteBuffer?,
		)
		return texture
	}

	private fun deleteTargets() {
		if (lowTexture != 0) GL11.glDeleteTextures(lowTexture)
		if (temporaryTexture != 0) GL11.glDeleteTextures(temporaryTexture)
		if (sourceFramebuffer != 0) GL30.glDeleteFramebuffers(sourceFramebuffer)
		if (destinationFramebuffer != 0) GL30.glDeleteFramebuffers(destinationFramebuffer)
		if (lowFramebuffer != 0) GL30.glDeleteFramebuffers(lowFramebuffer)
		if (temporaryFramebuffer != 0) GL30.glDeleteFramebuffers(temporaryFramebuffer)
		lowTexture = 0
		temporaryTexture = 0
		sourceFramebuffer = 0
		destinationFramebuffer = 0
		lowFramebuffer = 0
		temporaryFramebuffer = 0
		lowWidth = 0
		lowHeight = 0
		sourceWidth = 0
		sourceHeight = 0
	}

	private fun deleteAccumulationTarget() {
		if (accumulationTexture != 0) GL11.glDeleteTextures(accumulationTexture)
		if (accumulationFramebuffer != 0) GL30.glDeleteFramebuffers(accumulationFramebuffer)
		accumulationTexture = 0
		accumulationFramebuffer = 0
		accumulationWidth = 0
		accumulationHeight = 0
		accumulatedSamples = 0
	}

	fun close() {
		if (gaussianProgram != 0) GL20.glDeleteProgram(gaussianProgram)
		if (compositeProgram != 0) GL20.glDeleteProgram(compositeProgram)
		if (accumulationProgram != 0) GL20.glDeleteProgram(accumulationProgram)
		if (vertexBuffer != 0) GL15.glDeleteBuffers(vertexBuffer)
		if (vertexArray != 0) GL30.glDeleteVertexArrays(vertexArray)
		timelineScratch?.close()
		timelineScratch = null
		timelineScratchWidth = 0
		timelineScratchHeight = 0
		deleteTargets()
		deleteAccumulationTarget()
		gaussianProgram = 0
		compositeProgram = 0
		accumulationProgram = 0
		vertexBuffer = 0
		vertexArray = 0
		failed = false
	}
}
