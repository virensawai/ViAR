package com.viren.offlinearviewer.gl

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

class VideoPlaneRenderer {

    private var program = 0
    private var positionAttrib = 0
    private var texCoordAttrib = 0
    private var mvpUniform = 0
    private var stMatrixUniform = 0
    private var textureUniform = 0
    private var transparentModeUniform = 0
    private var textureId = -1

    private var surfaceTexture: SurfaceTexture? = null
    var surface: Surface? = null
        private set

    private val frameAvailable = AtomicBoolean(false)
    @Volatile
    private var hasRenderedFrame = false

    private val stMatrix = FloatArray(16)
    private val scaleMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private val vertexBuffer: FloatBuffer = createFloatBuffer(PLANE_COORDS)
    private val texCoordBuffer: FloatBuffer = createFloatBuffer(TEX_COORDS)

    fun createOnGlThread(): Surface {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        textureId = textures[0]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR
        )

        Matrix.setIdentityM(stMatrix, 0)
        val st = SurfaceTexture(textureId).apply {
            setOnFrameAvailableListener { frameAvailable.set(true) }
        }
        surfaceTexture = st
        val s = Surface(st)
        surface = s

        program = ShaderUtil.createProgram(VERTEX_SHADER, FRAGMENT_SHADER, TAG)
        positionAttrib = GLES30.glGetAttribLocation(program, "a_Position")
        texCoordAttrib = GLES30.glGetAttribLocation(program, "a_TexCoord")
        mvpUniform = GLES30.glGetUniformLocation(program, "u_MvpMatrix")
        stMatrixUniform = GLES30.glGetUniformLocation(program, "u_StMatrix")
        textureUniform = GLES30.glGetUniformLocation(program, "u_Texture")
        transparentModeUniform = GLES30.glGetUniformLocation(program, "u_TransparentSideBySide")

        ShaderUtil.checkGLError(TAG, "createOnGlThread")
        return s
    }

    fun resetFrameState() {
        frameAvailable.set(false)
        hasRenderedFrame = false
    }

    fun updateTextureIfNeeded() {
        val st = surfaceTexture ?: return
        if (frameAvailable.compareAndSet(true, false)) {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            hasRenderedFrame = true
        }
    }

    fun draw(
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        poseMatrix: FloatArray,
        extentX: Float,
        extentZ: Float,
        videoAspect: Float,
        transparentSideBySide: Boolean
    ) {
        if (!hasRenderedFrame || extentX <= 0f || extentZ <= 0f) return

        // Fit video cleanly inside the tracked image bounds without distortion.
        val imageAspect = extentX / extentZ
        val drawWidth: Float
        val drawHeight: Float
        if (videoAspect > 0f && kotlin.math.abs(videoAspect - imageAspect) > 0.02f) {
            if (videoAspect > imageAspect) {
                drawWidth = extentX
                drawHeight = extentX / videoAspect
            } else {
                drawHeight = extentZ
                drawWidth = extentZ * videoAspect
            }
        } else {
            drawWidth = extentX
            drawHeight = extentZ
        }

        Matrix.setIdentityM(scaleMatrix, 0)
        // Slight +0.001m lift along +Y avoids any coplanar depth issues.
        Matrix.translateM(scaleMatrix, 0, 0f, 0.001f, 0f)
        Matrix.scaleM(scaleMatrix, 0, drawWidth, 1f, drawHeight)

        Matrix.multiplyMM(modelMatrix, 0, poseMatrix, 0, scaleMatrix, 0)
        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvMatrix, 0)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(mvpUniform, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(stMatrixUniform, 1, false, stMatrix, 0)
        GLES30.glUniform1i(transparentModeUniform, if (transparentSideBySide) 1 else 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glUniform1i(textureUniform, 0)

        vertexBuffer.position(0)
        GLES30.glVertexAttribPointer(positionAttrib, 3, GLES30.GL_FLOAT, false, 0, vertexBuffer)
        GLES30.glEnableVertexAttribArray(positionAttrib)

        texCoordBuffer.position(0)
        GLES30.glVertexAttribPointer(texCoordAttrib, 2, GLES30.GL_FLOAT, false, 0, texCoordBuffer)
        GLES30.glEnableVertexAttribArray(texCoordAttrib)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(positionAttrib)
        GLES30.glDisableVertexAttribArray(texCoordAttrib)
        GLES30.glDisable(GLES30.GL_BLEND)
        ShaderUtil.checkGLError(TAG, "draw")
    }

    fun release() {
        hasRenderedFrame = false
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (textureId != -1) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = -1
        }
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
    }

    private fun createFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    companion object {
        private const val TAG = "VideoPlaneRenderer"

        // ARCore AugmentedImage local frame: +X right, +Z bottom, +Y out of image.
        // Triangle strip order: TL, BL, TR, BR.
        private val PLANE_COORDS = floatArrayOf(
            -0.5f, 0.0f, -0.5f,
            -0.5f, 0.0f, +0.5f,
            +0.5f, 0.0f, -0.5f,
            +0.5f, 0.0f, +0.5f
        )

        // OpenGL SurfaceTexture UVs: (0,1) top-left -> (1,0) bottom-right.
        private val TEX_COORDS = floatArrayOf(
            0.0f, 1.0f,
            0.0f, 0.0f,
            1.0f, 1.0f,
            1.0f, 0.0f
        )

        private const val VERTEX_SHADER = """#version 300 es
            uniform mat4 u_MvpMatrix;
            uniform mat4 u_StMatrix;
            in vec4 a_Position;
            in vec2 a_TexCoord;
            out vec2 v_TexCoord;
            void main() {
                gl_Position = u_MvpMatrix * a_Position;
                v_TexCoord = (u_StMatrix * vec4(a_TexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            uniform samplerExternalOES u_Texture;
            uniform int u_TransparentSideBySide;
            in vec2 v_TexCoord;
            out vec4 fragColor;
            void main() {
                if (u_TransparentSideBySide == 1) {
                    vec2 colorUv = vec2(v_TexCoord.x * 0.5, v_TexCoord.y);
                    vec2 alphaUv = vec2(0.5 + v_TexCoord.x * 0.5, v_TexCoord.y);
                    vec3 rgb = texture(u_Texture, colorUv).rgb;
                    float alpha = texture(u_Texture, alphaUv).r;
                    fragColor = vec4(rgb, alpha);
                } else {
                    fragColor = texture(u_Texture, v_TexCoord);
                }
            }
        """
    }
}
