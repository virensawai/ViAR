package com.viren.offlinearviewer.gl

import android.opengl.GLES30
import android.util.Log

object ShaderUtil {

    fun loadShader(type: Int, code: String, tag: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, code)
        GLES30.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("$tag shader compile failed: $info")
        }
        return shader
    }

    fun createProgram(vertexCode: String, fragmentCode: String, tag: String): Int {
        val vertexShader = loadShader(GLES30.GL_VERTEX_SHADER, vertexCode, "$tag-vert")
        val fragmentShader = loadShader(GLES30.GL_FRAGMENT_SHADER, fragmentCode, "$tag-frag")
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val info = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw RuntimeException("$tag program link failed: $info")
        }
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        return program
    }

    fun checkGLError(tag: String, label: String) {
        var lastError = GLES30.GL_NO_ERROR
        var error: Int
        while (GLES30.glGetError().also { error = it } != GLES30.GL_NO_ERROR) {
            Log.e(tag, "$label: glError $error")
            lastError = error
        }
        if (lastError != GLES30.GL_NO_ERROR) {
            throw RuntimeException("$label: glError $lastError")
        }
    }
}
