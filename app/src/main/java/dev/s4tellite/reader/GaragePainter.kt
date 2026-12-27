package dev.s4tellite.reader

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.opengl.GLES20.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Owns GPU data for one private EGL context. Called only on the Garage worker. */
internal class GaragePainter(program: Int, assets: AssetManager) {
    private val position = glGetAttribLocation(program, "aPosition")
    private val normal = glGetAttribLocation(program, "aNormal")
    private val tangent = glGetAttribLocation(program, "aTangent")
    private val uv = glGetAttribLocation(program, "aUV")
    private val floor = glGetUniformLocation(program, "uFloor")
    private val aspect = glGetUniformLocation(program, "uAspect")
    private val angle = glGetUniformLocation(program, "uYaw")
    private val offset = glGetUniformLocation(program, "uOffset")
    private val base = glGetUniformLocation(program, "uBase")
    private val emission = glGetUniformLocation(program, "uEmission")
    private val metal = glGetUniformLocation(program, "uMetal")
    private val rough = glGetUniformLocation(program, "uRough")
    private val maps = glGetUniformLocation(program, "uMaps")
    private val buffers = IntArray(2)
    private val textures: IntArray
    private val opaque: List<GarageModel.Part>
    private val glass: List<GarageModel.Part>

    init {
        val bytes = assets.open("s4_b85.glb").use { it.readBytes() }
        val model = GarageModel.parse(bytes)
        opaque = model.parts.filterNot { it.material.blend }
        glass = model.parts.filter { it.material.blend }
        glGenBuffers(2, buffers, 0)
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val corners = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        corners.put(quad).rewind()
        glBindBuffer(GL_ARRAY_BUFFER, buffers[0])
        glBufferData(GL_ARRAY_BUFFER, quad.size * 4, corners, GL_STATIC_DRAW)

        // The GLB is already aligned. Both index and vertex byte offsets address the same buffer.
        val mesh = ByteBuffer.allocateDirect(bytes.size)
        mesh.put(bytes).rewind()
        glBindBuffer(GL_ARRAY_BUFFER, buffers[1])
        glBufferData(GL_ARRAY_BUFFER, bytes.size, mesh, GL_STATIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1])

        textures = IntArray(model.images.size)
        glGenTextures(textures.size, textures, 0)
        model.images.forEachIndexed { index, image ->
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, image.offset, image.length))
            try {
                glBindTexture(GL_TEXTURE_2D, textures[index])
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
                glGenerateMipmap(GL_TEXTURE_2D)
            } finally {
                bitmap.recycle()
            }
        }
        glUniform1i(glGetUniformLocation(program, "uColorMap"), 0)
        glUniform1i(glGetUniformLocation(program, "uNormalMap"), 1)
        glDepthFunc(GL_LEQUAL)
        // The texture sits above a static fallback. Keep the rendered surface fully opaque.
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun attribute(location: Int, size: Int, start: Int) {
        if (start < 0) {
            glDisableVertexAttribArray(location)
        } else {
            glEnableVertexAttribArray(location)
            glVertexAttribPointer(location, size, GL_FLOAT, false, 0, start)
        }
    }

    private fun part(p: GarageModel.Part) {
        attribute(position, 3, p.position)
        attribute(normal, 3, p.normal)
        attribute(uv, 2, p.uv)
        attribute(tangent, 4, p.tangent)
        glUniform3fv(offset, 1, p.translation, 0)
        val m = p.material
        glUniform4fv(base, 1, m.color, 0)
        glUniform3fv(emission, 1, m.emissive, 0)
        glUniform1f(metal, m.metallic)
        glUniform1f(rough, m.roughness)
        glUniform2f(maps, if (m.colorMap >= 0) 1f else 0f, if (m.normalMap >= 0) 1f else 0f)
        if (m.colorMap >= 0) {
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, textures[m.colorMap])
        }
        if (m.normalMap >= 0) {
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, textures[m.normalMap])
        }
        glDrawElements(GL_TRIANGLES, p.count, GL_UNSIGNED_SHORT, p.indices)
    }

    fun draw(width: Int, height: Int, degrees: Float) {
        glViewport(0, 0, width, height)
        glUniform1f(aspect, width.toFloat() / height)
        glUniform1f(angle, Math.toRadians(degrees.toDouble()).toFloat())
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_CULL_FACE)
        glDisable(GL_BLEND)
        glUniform1f(floor, 1f)
        glBindBuffer(GL_ARRAY_BUFFER, buffers[0])
        attribute(position, 2, 0)
        glDisableVertexAttribArray(normal)
        glDisableVertexAttribArray(uv)
        glDisableVertexAttribArray(tangent)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        glUniform1f(floor, 0f)
        glBindBuffer(GL_ARRAY_BUFFER, buffers[1])
        glEnable(GL_DEPTH_TEST)
        glCullFace(GL_BACK)
        for (p in opaque) {
            if (p.material.doubleSided) glDisable(GL_CULL_FACE) else glEnable(GL_CULL_FACE)
            part(p)
        }
        // Draw the far glazing before the near side without hiding the interior.
        glEnable(GL_CULL_FACE)
        glEnable(GL_BLEND)
        glDepthMask(false)
        glCullFace(GL_FRONT)
        for (p in glass) if (p.material.doubleSided) part(p)
        glCullFace(GL_BACK)
        for (p in glass) part(p)
        glDepthMask(true)
    }
}
