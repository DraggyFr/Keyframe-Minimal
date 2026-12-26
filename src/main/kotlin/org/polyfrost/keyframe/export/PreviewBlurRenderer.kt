package org.polyfrost.keyframe.export

import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import org.polyfrost.keyframe.compat.glTextureId
import org.polyfrost.keyframe.compat.GpuTexture
import org.slf4j.LoggerFactory

/**
 * Small render-thread-only preview filter. It draws the source texture into a separate
 * preview texture and applies a box blur only within the currently selected overlay.
 * The captured replay framebuffer and export renderer are never modified.
 */
internal object PreviewBlurRenderer {
	private val logger = LoggerFactory.getLogger("Keyframe")
	private var program = 0
	private var vertexArray = 0
	private var vertexBuffer = 0
	private var framebuffer = 0
	private var failed = false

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

	private const val FRAGMENT_SHADER = """
#version 150
uniform sampler2D Sampler0;
uniform vec2 TexelRadius;
uniform vec4 Region;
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
    float samples = 0.0;
    for (int y = -3; y <= 3; y++) {
        for (int x = -3; x <= 3; x++) {
            vec2 offset = vec2(float(x) / 3.0 * TexelRadius.x, float(y) / 3.0 * TexelRadius.y);
            vec2 sampleUv = clamp(texCoord + offset, Region.xy, Region.zw);
            sum += texture(Sampler0, sampleUv);
            samples += 1.0;
        }
    }
    fragColor = sum / samples;
}
"""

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
		return try {
			ensureProgram()
			ensureGeometry()
			if (framebuffer == 0) framebuffer = GL30.glGenFramebuffers()

			val oldDrawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)
			val oldReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
			val oldViewport = BufferUtils.createIntBuffer(4).also { GL11.glGetIntegerv(GL11.GL_VIEWPORT, it) }
			val oldProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
			val oldActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
			GL13.glActiveTexture(GL13.GL_TEXTURE0)
			val oldTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)
			val wasBlend = GL11.glIsEnabled(GL11.GL_BLEND)
			val wasDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
			val wasScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)

			try {
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer)
				GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, destinationId, 0)
				if (GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
					return false
				}
				GL11.glViewport(0, 0, width, height)
				GL11.glDisable(GL11.GL_BLEND)
				GL11.glDisable(GL11.GL_DEPTH_TEST)
				GL11.glDisable(GL11.GL_SCISSOR_TEST)
				GL20.glUseProgram(program)
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, sourceId)
				GL20.glUniform1i(GL20.glGetUniformLocation(program, "Sampler0"), 0)
				GL20.glUniform2f(
					GL20.glGetUniformLocation(program, "TexelRadius"),
					radius.coerceAtLeast(1f) / (width * (regionRight - regionLeft).coerceAtLeast(0.001f)),
					radius.coerceAtLeast(1f) / height,
				)
				GL20.glUniform4f(
					GL20.glGetUniformLocation(program, "Region"),
					regionLeft.coerceIn(0f, 1f),
					regionTop.coerceIn(0f, 1f),
					regionRight.coerceIn(0f, 1f),
					regionBottom.coerceIn(0f, 1f),
				)
				GL30.glBindVertexArray(vertexArray)
				GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer)
				GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4)
			} finally {
				GL30.glBindVertexArray(previousVertexArray)
				GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousArrayBuffer)
				GL20.glUseProgram(oldProgram)
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture)
				GL13.glActiveTexture(oldActiveTexture)
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDrawFramebuffer)
				GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldReadFramebuffer)
				GL11.glViewport(oldViewport.get(0), oldViewport.get(1), oldViewport.get(2), oldViewport.get(3))
				if (wasBlend) GL11.glEnable(GL11.GL_BLEND) else GL11.glDisable(GL11.GL_BLEND)
				if (wasDepth) GL11.glEnable(GL11.GL_DEPTH_TEST) else GL11.glDisable(GL11.GL_DEPTH_TEST)
				if (wasScissor) GL11.glEnable(GL11.GL_SCISSOR_TEST) else GL11.glDisable(GL11.GL_SCISSOR_TEST)
			}
			true
		} catch (e: Exception) {
			failed = true
			logger.warn("Could not apply live preview blur; it will be disabled until the preview texture is recreated", e)
			false
		}
	}

	private fun ensureProgram() {
		if (program != 0) return
		val vertex = compile(GL20.GL_VERTEX_SHADER, VERTEX_SHADER)
		val fragment = compile(GL20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
		val created = GL20.glCreateProgram()
		GL20.glAttachShader(created, vertex)
		GL20.glAttachShader(created, fragment)
		GL20.glBindAttribLocation(created, 0, "Position")
		GL20.glBindAttribLocation(created, 1, "TexCoord")
		GL20.glLinkProgram(created)
		if (GL20.glGetProgrami(created, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
			val message = GL20.glGetProgramInfoLog(created)
			GL20.glDeleteProgram(created)
			throw IllegalStateException("Preview blur shader link failed: $message")
		}
		GL20.glDeleteShader(vertex)
		GL20.glDeleteShader(fragment)
		program = created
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
				-1f,  1f, 0f, 1f,
			 1f,  1f, 1f, 1f,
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

	fun close() {
		if (program != 0) GL20.glDeleteProgram(program)
		if (vertexBuffer != 0) GL15.glDeleteBuffers(vertexBuffer)
		if (vertexArray != 0) GL30.glDeleteVertexArrays(vertexArray)
		if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer)
		program = 0
		vertexBuffer = 0
		vertexArray = 0
		framebuffer = 0
		failed = false
	}
}
