package com.fhhmicam.app.gl

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class ShaderProgram(vertex: String, fragment: String) {
    private val id = GLES30.glCreateProgram()

    init {
        GLES30.glAttachShader(id, compile(GLES30.GL_VERTEX_SHADER, vertex))
        GLES30.glAttachShader(id, compile(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glBindAttribLocation(id, 0, "aPosition")
        GLES30.glBindAttribLocation(id, 1, "aUv")
        GLES30.glLinkProgram(id)
        val status = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Link failed: ${GLES30.glGetProgramInfoLog(id)}" }
    }

    fun use() = GLES30.glUseProgram(id)

    fun uniform(name: String) = GLES30.glGetUniformLocation(id, name)

    fun drawQuad() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, QUAD)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** [mesh] holds a triangle strip as x, y, u, v. */
    fun drawMesh(mesh: FloatBuffer) {
        for (attribute in 0..1) {
            GLES30.glEnableVertexAttribArray(attribute)
            mesh.position(attribute * 2)
            GLES30.glVertexAttribPointer(attribute, 2, GLES30.GL_FLOAT, false, 16, mesh)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, mesh.capacity() / 4)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Compile failed: ${GLES30.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private companion object {
        val QUAD = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }
    }
}
