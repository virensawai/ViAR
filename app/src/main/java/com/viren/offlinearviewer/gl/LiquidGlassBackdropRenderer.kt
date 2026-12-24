package com.viren.offlinearviewer.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Offscreen camera blur and rounded-rect backdrop pass drawn behind HUD controls.
 */
class LiquidGlassBackdropRenderer {

    data class GlassPanel(
        val leftPx: Float,
        val topPx: Float,
        val rightPx: Float,
        val bottomPx: Float,
        val cornerRadiusPx: Float,
        val alpha: Float,
        val accentR: Float = 0.22f,
        val accentG: Float = 0.74f,
        val accentB: Float = 0.97f,
        val accentStrength: Float = 0.0f
    )

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    private var activePanels: Array<GlassPanel> = emptyArray()

    private var viewWidth = 0
    private var viewHeight = 0
    private var blurWidth = 0
    private var blurHeight = 0

    // Programs
    private var downsampleProgram = 0
    private var blurProgram = 0
    private var glassProgram = 0

    // Downsample locations
    private var dsPosLoc = 0
    private var dsTexLoc = 0
    private var dsSamplerLoc = 0

    // Blur locations
    private var blPosLoc = 0
    private var blSamplerLoc = 0
    private var blTexelSizeLoc = 0
    private var blOffsetLoc = 0

    // Panel shader locations
    private var glPosLoc = 0
    private var glResolutionLoc = 0
    private var glSamplerLoc = 0
    private var glRectLoc = 0 // center.x, center.y, halfW, halfH (GL px, bottom-up)
    private var glRadiusLoc = 0
    private var glAlphaLoc = 0
    private var glAccentColorLoc = 0
    private var glAccentStrengthLoc = 0
    private var glDprLoc = 0

    private var density = 2.75f

    // Ping-pong FBOs & textures (RGBA8, linear clamp)
    private val fbos = IntArray(2)
    private val blurTexs = IntArray(2)

    private val quadCoords: FloatBuffer = createFloatBuffer(FULLSCREEN_QUAD)
    private val panelQuadCoords: FloatBuffer = createFloatBuffer(FloatArray(8))
    private val dynamicTexCoords: FloatBuffer = createFloatBuffer(FloatArray(8))
    private val texCoordScratch = FloatArray(8)

    fun setDensity(displayDensity: Float) {
        density = displayDensity.coerceAtLeast(1f)
    }

    fun updatePanels(panels: Array<GlassPanel>) {
        activePanels = panels
    }

    fun createOnGlThread() {
        releaseInternal()
        try {
            downsampleProgram = ShaderUtil.createProgram(
                DOWNSAMPLE_VERTEX_SHADER,
                DOWNSAMPLE_FRAGMENT_SHADER,
                TAG
            )
            dsPosLoc = GLES30.glGetAttribLocation(downsampleProgram, "a_Position")
            dsTexLoc = GLES30.glGetAttribLocation(downsampleProgram, "a_TexCoord")
            dsSamplerLoc = GLES30.glGetUniformLocation(downsampleProgram, "u_CameraTex")

            blurProgram = ShaderUtil.createProgram(
                FULLSCREEN_VERTEX_SHADER,
                KAWASE_FRAGMENT_SHADER,
                TAG
            )
            blPosLoc = GLES30.glGetAttribLocation(blurProgram, "a_Position")
            blSamplerLoc = GLES30.glGetUniformLocation(blurProgram, "u_SourceTex")
            blTexelSizeLoc = GLES30.glGetUniformLocation(blurProgram, "u_TexelSize")
            blOffsetLoc = GLES30.glGetUniformLocation(blurProgram, "u_Offset")

            glassProgram = ShaderUtil.createProgram(
                GLASS_VERTEX_SHADER,
                GLASS_FRAGMENT_SHADER,
                TAG
            )
            glPosLoc = GLES30.glGetAttribLocation(glassProgram, "a_Position")
            glResolutionLoc = GLES30.glGetUniformLocation(glassProgram, "u_Resolution")
            glSamplerLoc = GLES30.glGetUniformLocation(glassProgram, "u_BlurTex")
            glRectLoc = GLES30.glGetUniformLocation(glassProgram, "u_Rect")
            glRadiusLoc = GLES30.glGetUniformLocation(glassProgram, "u_Radius")
            glAlphaLoc = GLES30.glGetUniformLocation(glassProgram, "u_Alpha")
            glAccentColorLoc = GLES30.glGetUniformLocation(glassProgram, "u_AccentColor")
            glAccentStrengthLoc = GLES30.glGetUniformLocation(glassProgram, "u_AccentStrength")
            glDprLoc = GLES30.glGetUniformLocation(glassProgram, "u_Dpr")

            if (viewWidth > 0 && viewHeight > 0) {
                allocateTargets(viewWidth, viewHeight)
            }
            ShaderUtil.checkGLError(TAG, "createOnGlThread")
        } catch (e: Exception) {
            Log.w(TAG, "Backdrop blur unavailable; using fallback drawables", e)
            releaseInternal()
        }
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        if (downsampleProgram != 0 && blurProgram != 0 && glassProgram != 0) {
            allocateTargets(width, height)
        }
    }

    private fun allocateTargets(width: Int, height: Int) {
        deleteTargets()
        val bw = max(1, width / DOWNSAMPLE_DIVISOR)
        val bh = max(1, height / DOWNSAMPLE_DIVISOR)

        GLES30.glGenFramebuffers(2, fbos, 0)
        GLES30.glGenTextures(2, blurTexs, 0)

        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTexs[i])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                bw,
                bh,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER,
                GLES30.GL_LINEAR
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MAG_FILTER,
                GLES30.GL_LINEAR
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_S,
                GLES30.GL_CLAMP_TO_EDGE
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_T,
                GLES30.GL_CLAMP_TO_EDGE
            )

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                blurTexs[i],
                0
            )
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                Log.w(TAG, "Blur FBO[$i] incomplete: $status")
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                deleteTargets()
                isReady = false
                return
            }
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        blurWidth = bw
        blurHeight = bh
        isReady = true
    }

    fun draw(backgroundRenderer: BackgroundRenderer) {
        if (!isReady || viewWidth <= 0 || viewHeight <= 0) return
        val panels = activePanels
        if (panels.isEmpty()) return
        if (backgroundRenderer.textureId <= 0) return
        if (!backgroundRenderer.copyTexCoordsTo(texCoordScratch)) return

        dynamicTexCoords.position(0)
        dynamicTexCoords.put(texCoordScratch)
        dynamicTexCoords.position(0)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)

        // Pass 1: Downsample camera texture -> fbo[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
        GLES30.glViewport(0, 0, blurWidth, blurHeight)
        GLES30.glUseProgram(downsampleProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, backgroundRenderer.textureId)
        GLES30.glUniform1i(dsSamplerLoc, 0)

        quadCoords.position(0)
        GLES30.glVertexAttribPointer(dsPosLoc, 2, GLES30.GL_FLOAT, false, 0, quadCoords)
        GLES30.glEnableVertexAttribArray(dsPosLoc)
        GLES30.glVertexAttribPointer(dsTexLoc, 2, GLES30.GL_FLOAT, false, 0, dynamicTexCoords)
        GLES30.glEnableVertexAttribArray(dsTexLoc)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(dsPosLoc)
        GLES30.glDisableVertexAttribArray(dsTexLoc)

        // Passes 2-4: Kawase blur ping-pong
        val texelX = 1f / blurWidth.toFloat()
        val texelY = 1f / blurHeight.toFloat()
        GLES30.glUseProgram(blurProgram)
        GLES30.glUniform2f(blTexelSizeLoc, texelX, texelY)
        GLES30.glUniform1i(blSamplerLoc, 0)
        quadCoords.position(0)
        GLES30.glVertexAttribPointer(blPosLoc, 2, GLES30.GL_FLOAT, false, 0, quadCoords)
        GLES30.glEnableVertexAttribArray(blPosLoc)

        runBlurPass(srcTex = blurTexs[0], dstFbo = fbos[1], offset = 1.35f)
        runBlurPass(srcTex = blurTexs[1], dstFbo = fbos[0], offset = 2.65f)
        runBlurPass(srcTex = blurTexs[0], dstFbo = fbos[1], offset = 4.10f)
        GLES30.glDisableVertexAttribArray(blPosLoc)

        // Pass 5: Composite rounded panels onto framebuffer 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(glassProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTexs[1])
        GLES30.glUniform1i(glSamplerLoc, 0)
        GLES30.glUniform2f(glResolutionLoc, viewWidth.toFloat(), viewHeight.toFloat())
        GLES30.glUniform1f(glDprLoc, density)

        val pad = 3f // AA margin in pixels
        val invW = 2f / viewWidth.toFloat()
        val invH = 2f / viewHeight.toFloat()

        for (p in panels) {
            if (p.alpha <= 0.01f) continue
            val pw = p.rightPx - p.leftPx
            val ph = p.bottomPx - p.topPx
            if (pw <= 1f || ph <= 1f) continue

            val glLeft = p.leftPx
            val glRight = p.rightPx
            val glBottom = viewHeight - p.bottomPx
            val glTop = viewHeight - p.topPx
            val cx = (glLeft + glRight) * 0.5f
            val cy = (glBottom + glTop) * 0.5f
            val hw = pw * 0.5f
            val hh = ph * 0.5f

            val x0 = ((glLeft - pad) * invW) - 1f
            val x1 = ((glRight + pad) * invW) - 1f
            val y0 = ((glBottom - pad) * invH) - 1f
            val y1 = ((glTop + pad) * invH) - 1f

            panelQuadCoords.position(0)
            panelQuadCoords.put(x0).put(y0)
            panelQuadCoords.put(x1).put(y0)
            panelQuadCoords.put(x0).put(y1)
            panelQuadCoords.put(x1).put(y1)
            panelQuadCoords.position(0)

            GLES30.glUniform4f(glRectLoc, cx, cy, hw, hh)
            GLES30.glUniform1f(glRadiusLoc, p.cornerRadiusPx.coerceAtMost(minOf(hw, hh)))
            GLES30.glUniform1f(glAlphaLoc, p.alpha.coerceIn(0f, 1f))
            GLES30.glUniform3f(glAccentColorLoc, p.accentR, p.accentG, p.accentB)
            GLES30.glUniform1f(glAccentStrengthLoc, p.accentStrength.coerceIn(0f, 1f))

            GLES30.glVertexAttribPointer(glPosLoc, 2, GLES30.GL_FLOAT, false, 0, panelQuadCoords)
            GLES30.glEnableVertexAttribArray(glPosLoc)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        GLES30.glDisableVertexAttribArray(glPosLoc)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        ShaderUtil.checkGLError(TAG, "draw")
    }

    private fun runBlurPass(srcTex: Int, dstFbo: Int, offset: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1f(blOffsetLoc, offset)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        releaseInternal()
    }

    private fun releaseInternal() {
        isReady = false
        deleteTargets()
        if (downsampleProgram != 0) {
            GLES30.glDeleteProgram(downsampleProgram)
            downsampleProgram = 0
        }
        if (blurProgram != 0) {
            GLES30.glDeleteProgram(blurProgram)
            blurProgram = 0
        }
        if (glassProgram != 0) {
            GLES30.glDeleteProgram(glassProgram)
            glassProgram = 0
        }
    }

    private fun deleteTargets() {
        if (fbos[0] != 0 || fbos[1] != 0) {
            GLES30.glDeleteFramebuffers(2, fbos, 0)
            fbos[0] = 0
            fbos[1] = 0
        }
        if (blurTexs[0] != 0 || blurTexs[1] != 0) {
            GLES30.glDeleteTextures(2, blurTexs, 0)
            blurTexs[0] = 0
            blurTexs[1] = 0
        }
        blurWidth = 0
        blurHeight = 0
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
        private const val TAG = "LiquidGlassBackdrop"
        private const val DOWNSAMPLE_DIVISOR = 8

        private val FULLSCREEN_QUAD = floatArrayOf(
            -1f, -1f,
            +1f, -1f,
            -1f, +1f,
            +1f, +1f
        )

        private const val DOWNSAMPLE_VERTEX_SHADER = """#version 300 es
            in vec4 a_Position;
            in vec2 a_TexCoord;
            out vec2 v_TexCoord;
            void main() {
                gl_Position = a_Position;
                v_TexCoord = a_TexCoord;
            }
        """

        private const val DOWNSAMPLE_FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            uniform samplerExternalOES u_CameraTex;
            in vec2 v_TexCoord;
            out vec4 fragColor;
            void main() {
                fragColor = texture(u_CameraTex, v_TexCoord);
            }
        """

        private const val FULLSCREEN_VERTEX_SHADER = """#version 300 es
            in vec4 a_Position;
            out vec2 v_Uv;
            void main() {
                gl_Position = a_Position;
                v_Uv = a_Position.xy * 0.5 + 0.5;
            }
        """

        private const val KAWASE_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            uniform sampler2D u_SourceTex;
            uniform vec2 u_TexelSize;
            uniform float u_Offset;
            in vec2 v_Uv;
            out vec4 fragColor;
            void main() {
                vec2 d = u_TexelSize * u_Offset;
                vec3 sum = texture(u_SourceTex, v_Uv).rgb * 0.20;
                sum += texture(u_SourceTex, v_Uv + vec2( d.x,  d.y)).rgb * 0.20;
                sum += texture(u_SourceTex, v_Uv + vec2(-d.x,  d.y)).rgb * 0.20;
                sum += texture(u_SourceTex, v_Uv + vec2( d.x, -d.y)).rgb * 0.20;
                sum += texture(u_SourceTex, v_Uv + vec2(-d.x, -d.y)).rgb * 0.20;
                fragColor = vec4(sum, 1.0);
            }
        """

        private const val GLASS_VERTEX_SHADER = """#version 300 es
            in vec4 a_Position;
            void main() {
                gl_Position = a_Position;
            }
        """

        private const val GLASS_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D u_BlurTex;
            uniform vec2 u_Resolution;
            uniform vec4 u_Rect;       // cx, cy, halfW, halfH (GL px)
            uniform float u_Radius;
            uniform float u_Alpha;
            uniform vec3 u_AccentColor;
            uniform float u_AccentStrength;
            uniform float u_Dpr;
            out vec4 fragColor;

            float sdRoundedBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            vec2 sdRoundedNormal(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                vec2 s = sign(p);
                if (q.x > 0.0 && q.y > 0.0) {
                    return normalize(q) * s;
                }
                if (q.x > q.y) {
                    return vec2(s.x, 0.0);
                }
                return vec2(0.0, s.y);
            }

            void main() {
                vec2 p = gl_FragCoord.xy - u_Rect.xy;
                vec2 b = u_Rect.zw;
                float r = min(u_Radius, min(b.x, b.y));
                float d = sdRoundedBox(p, b, r);

                // Anti-aliased edge coverage
                float cov = smoothstep(0.9, -0.7, d);
                if (cov <= 0.002) discard;

                float inner = max(-d, 0.0);
                float bezelSpan = max(7.5 * u_Dpr, min(r * 0.55, 14.0 * u_Dpr));
                float bevel = clamp(1.0 - inner / bezelSpan, 0.0, 1.0);
                float lensCurve = bevel * bevel;

                vec2 normal = sdRoundedNormal(p, b, r);
                vec2 baseUv = gl_FragCoord.xy / u_Resolution;

                // Edge UV offset and RGB channel shift
                vec2 refractUv = baseUv - normal * (lensCurve * 9.0 * u_Dpr) / u_Resolution;
                vec2 chromaShift = normal * (lensCurve * 1.4 * u_Dpr) / u_Resolution;

                float cr = texture(u_BlurTex, clamp(refractUv + chromaShift, 0.002, 0.998)).r;
                float cg = texture(u_BlurTex, clamp(refractUv, 0.002, 0.998)).g;
                float cb = texture(u_BlurTex, clamp(refractUv - chromaShift, 0.002, 0.998)).b;
                vec3 blurred = vec3(cr, cg, cb);

                // Saturation boost
                float luma = dot(blurred, vec3(0.299, 0.587, 0.114));
                blurred = clamp(mix(vec3(luma), blurred, 1.24), 0.0, 1.0);

                // Dark tint for text contrast
                float ny = clamp((p.y / max(b.y, 1.0)) * 0.5 + 0.5, 0.0, 1.0);
                vec3 tintTop = vec3(0.055, 0.10, 0.185);
                vec3 tintBot = vec3(0.02, 0.038, 0.082);
                vec3 tint = mix(tintBot, tintTop, ny);
                float veilStrength = mix(0.50, 0.36, ny);
                vec3 col = mix(blurred, tint, veilStrength);

                // Rim highlight
                float rimLight = pow(bevel, 3.8);
                float topFactor = smoothstep(-0.25, 0.95, normal.y);
                float botFactor = smoothstep(-0.15, 0.95, -normal.y);
                vec3 iceGlow = vec3(0.76, 0.92, 1.0);
                col += iceGlow * (rimLight * (0.11 * topFactor + 0.032));
                col += u_AccentColor * (rimLight * (0.11 * botFactor + 0.04) * u_AccentStrength);

                fragColor = vec4(col, cov * u_Alpha);
            }
        """
    }
}
