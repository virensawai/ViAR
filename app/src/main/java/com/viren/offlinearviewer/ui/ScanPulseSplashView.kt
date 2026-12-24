package com.viren.offlinearviewer.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Startup splash overlay view with preallocated drawing primitives.
 */
class ScanPulseSplashView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val DESIGN_DURATION_MS = 1950f
        const val INTRO_DURATION_MS = 2650L
        const val INTRO_START_DELAY_MS = 200L
        const val EXIT_DURATION_MS = 560L
        const val REDUCED_HOLD_MS = 650L
        const val ENGINE_TIMEOUT_MS = 5500L

        // Palette
        const val COL_BG_OBSIDIAN = 0xFF04060B.toInt()
        const val COL_BG_SLATE = 0xFF080E1A.toInt()
        const val COL_BG_KEYLIGHT = 0xFF0F1B30.toInt()

        const val COL_ICE = 0xFFBAE6FD.toInt()
        const val COL_OPTICAL_SKY = 0xFF38BDF8.toInt()
        const val COL_COBALT = 0xFF1356C9.toInt()
        const val COL_COBALT_DEEP = 0xFF0A2563.toInt()

        const val COL_TITANIUM_WHITE = 0xFFF8FAFC.toInt()
        const val COL_SUBTITLE = 0xFF7B8FA8.toInt()
        const val COL_TELEMETRY = 0xFF64748B.toInt()
        const val COL_TELEMETRY_READY = 0xFFBAE6FD.toInt()
        const val COL_TRACK = 0x2494A3B8
    }

    // Lifecycle & animation state
    private var elapsedMs = 0f
    private var engineReady = false
    private var introCompleted = false
    private var visualProgress = 0f
    private var isExiting = false
    private var exitProgress = 0f
    private var finished = false
    private var released = false
    private var reducedMotion = false
    private var onFinished: (() -> Unit)? = null

    private var introAnimator: ValueAnimator? = null
    private var exitAnimator: ValueAnimator? = null
    private val timeoutRunnable = Runnable { notifyEngineReady() }
    private val startIntroRunnable = Runnable { launchIntroAnimator() }

    // Layout metrics
    private var cx = 0f
    private var cy = 0f
    private var unit = 1f
    private var loaderY = 0f
    private var bottomInsetPx = 0f
    private var frameTotalLen = 0f

    // Preallocated geometry and helpers
    private val framePath = Path()
    private val frameTracePath = Path()
    private val framePathMeasure = PathMeasure()
    private val framePos = FloatArray(2)
    private val frameLeftMaskPath = Path()
    private val leftArmPath = Path()
    private val leftRimPath = Path()
    private val rightArmPath = Path()
    private val foldShadowPath = Path()
    private val vClipPath = Path()
    private val reticlePath = Path()

    private val wordClipRect = RectF()
    private val loaderTrackRect = RectF()
    private val loaderFillRect = RectF()

    private val sheenMatrix = Matrix()
    private val textGradMatrix = Matrix()

    // Preallocated paints
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
    }
    private val frameFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val frameInnerBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = 0x26FFFFFF
    }
    private val frameStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val traceTipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COL_OPTICAL_SKY
    }
    private val traceTipCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COL_TITANIUM_WHITE
    }
    private val leftMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COL_BG_OBSIDIAN
    }
    private val leftArmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val leftRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xD9FFFFFF.toInt()
    }
    private val rightArmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val foldShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.MITER
        color = COL_ICE
    }
    private val reticleTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0x80BAE6FD.toInt()
    }

    private val wordViPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COL_TITANIUM_WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val wordArPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COL_SUBTITLE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.38f
    }

    private val loaderTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_TRACK }
    private val loaderFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val loaderTipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COL_OPTICAL_SKY
    }
    private val loaderLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COL_TELEMETRY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        letterSpacing = 0.16f
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        reducedMotion = isReducedMotionEnabled(context)
    }

    fun setBottomInset(insetPx: Int) {
        bottomInsetPx = insetPx.toFloat()
        if (height > 0) {
            loaderY = (height - bottomInsetPx - 72f * unit).coerceAtLeast(cy + 214f * unit)
            invalidate()
        }
    }

    fun start(onComplete: () -> Unit) {
        if (finished) {
            onComplete()
            return
        }
        onFinished = onComplete
        visibility = VISIBLE
        alpha = 1f
        scaleX = 1f
        scaleY = 1f

        if (reducedMotion) {
            elapsedMs = DESIGN_DURATION_MS
            visualProgress = 1f
            introCompleted = true
            invalidate()
            postDelayed({ beginExit() }, REDUCED_HOLD_MS)
            return
        }

        // Wait until first frame is laid out & ready so cold-start lag never eats the intro
        elapsedMs = 0f
        introCompleted = false
        postDelayed(timeoutRunnable, ENGINE_TIMEOUT_MS)
        postOnAnimation(startIntroRunnable)
    }

    private fun launchIntroAnimator() {
        if (released || finished || isExiting) return
        introAnimator?.cancel()
        introAnimator = ValueAnimator.ofFloat(0f, DESIGN_DURATION_MS).apply {
            startDelay = INTRO_START_DELAY_MS
            duration = INTRO_DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                elapsedMs = anim.animatedValue as Float
                val targetProgress = if (engineReady) 1f else 0.88f
                val timeProgress = easeInOutCubic(prog(elapsedMs, 860f, 1820f))
                visualProgress = timeProgress.coerceAtMost(targetProgress)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    introCompleted = true
                    maybeExit()
                }
            })
            start()
        }
    }

    /** Call when ARCore DB finishes, fails, or camera permission requires user action. */
    fun notifyEngineReady() {
        if (engineReady) return
        engineReady = true
        removeCallbacks(timeoutRunnable)
        visualProgress = 1f
        invalidate()
        maybeExit()
    }

    fun release() {
        released = true
        removeCallbacks(timeoutRunnable)
        removeCallbacks(startIntroRunnable)
        introAnimator?.cancel()
        exitAnimator?.cancel()
        introAnimator = null
        exitAnimator = null
        onFinished = null
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    private fun maybeExit() {
        if (finished || isExiting) return
        if (engineReady && introCompleted) {
            beginExit()
        }
    }

    private fun beginExit() {
        if (finished || isExiting) return
        isExiting = true
        exitAnimator?.cancel()
        exitAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = EXIT_DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                exitProgress = anim.animatedValue as Float
                val eased = easeInOutQuart(exitProgress)
                alpha = 1f - eased
                // Slight zoom-out transition
                val s = 1f + 0.065f * eased
                scaleX = s
                scaleY = s
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    finished = true
                    visibility = GONE
                    val cb = onFinished
                    onFinished = null
                    cb?.invoke()
                }
            })
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return

        cx = w * 0.5f
        cy = h * 0.44f
        unit = min(w.toFloat(), h.toFloat()) / 360f
        loaderY = (h - bottomInsetPx - 72f * unit).coerceAtLeast(cy + 214f * unit)

        // Background gradient
        bgPaint.shader = RadialGradient(
            cx - 32f * unit, cy - 48f * unit, maxOf(w, h) * 0.78f,
            intArrayOf(COL_BG_KEYLIGHT, COL_BG_SLATE, COL_BG_OBSIDIAN),
            floatArrayOf(0f, 0.38f, 1f),
            Shader.TileMode.CLAMP
        )

        // Radial center glow
        causticPaint.shader = RadialGradient(
            cx, cy, 165f * unit,
            intArrayOf(0x2B38BDF8, 0x120EA5E9, 0x0004060B),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP
        )

        hairlinePaint.strokeWidth = 0.85f * unit

        buildEmblemGeometry()
        buildEmblemShaders()
        buildTypographyMetrics()
    }

    // Emblem geometry centered at (0, 0) in 360-unit space
    private fun buildEmblemGeometry() {
        val u = unit

        // Tilted target frame
        framePath.reset()
        framePath.moveTo(-54f * u, -50f * u)
        framePath.lineTo(40f * u, -84f * u)
        framePath.quadTo(58f * u, -90f * u, 58f * u, -70f * u)
        framePath.lineTo(58f * u, 70f * u)
        framePath.quadTo(58f * u, 90f * u, 40f * u, 84f * u)
        framePath.lineTo(-54f * u, 50f * u)
        framePath.quadTo(-64f * u, 46f * u, -64f * u, 32f * u)
        framePath.lineTo(-64f * u, -32f * u)
        framePath.quadTo(-64f * u, -46f * u, -54f * u, -50f * u)
        framePath.close()

        framePathMeasure.setPath(framePath, true)
        frameTotalLen = framePathMeasure.length

        frameLeftMaskPath.reset()
        frameLeftMaskPath.addRect(-64f * u, -52f * u, -22f * u, 56f * u, Path.Direction.CW)

        // Right V arm
        rightArmPath.reset()
        rightArmPath.moveTo(90f * u, -46f * u)
        rightArmPath.lineTo(39f * u, -46f * u)
        rightArmPath.cubicTo(31f * u, -46f * u, 26f * u, -42f * u, 21f * u, -35f * u)
        rightArmPath.lineTo(-18f * u, 24f * u)
        rightArmPath.lineTo(5f * u, 49f * u)
        rightArmPath.cubicTo(15f * u, 49f * u, 21f * u, 44f * u, 27f * u, 36f * u)
        rightArmPath.lineTo(90f * u, -46f * u)
        rightArmPath.close()

        // Shadow under left arm overlap
        foldShadowPath.reset()
        foldShadowPath.moveTo(-18f * u, 24f * u)
        foldShadowPath.lineTo(5f * u, 49f * u)
        foldShadowPath.cubicTo(15f * u, 49f * u, 21f * u, 44f * u, 27f * u, 36f * u)
        foldShadowPath.lineTo(32f * u, 29f * u)
        foldShadowPath.lineTo(-2f * u, 2f * u)
        foldShadowPath.close()

        // Left V arm
        leftArmPath.reset()
        leftArmPath.moveTo(-90f * u, -46f * u)
        leftArmPath.lineTo(-39f * u, -46f * u)
        leftArmPath.cubicTo(-32f * u, -46f * u, -27f * u, -42f * u, -23f * u, -36f * u)
        leftArmPath.lineTo(16f * u, 25f * u)
        leftArmPath.cubicTo(23f * u, 36f * u, 19f * u, 49f * u, 6f * u, 49f * u)
        leftArmPath.lineTo(-17f * u, 49f * u)
        leftArmPath.cubicTo(-26f * u, 49f * u, -32f * u, 45f * u, -37f * u, 37f * u)
        leftArmPath.lineTo(-90f * u, -46f * u)
        leftArmPath.close()

        // Top-left edge highlight
        leftRimPath.reset()
        leftRimPath.moveTo(-87f * u, -44.6f * u)
        leftRimPath.lineTo(-40f * u, -44.6f * u)
        leftRimPath.cubicTo(-33f * u, -44.6f * u, -29f * u, -41f * u, -25f * u, -35.5f * u)

        // Union clip for diagonal highlight sweep
        vClipPath.reset()
        vClipPath.addPath(leftArmPath)
        vClipPath.addPath(rightArmPath)

        // Stroke widths
        frameStrokePaint.strokeWidth = 2.4f * u
        frameInnerBevelPaint.strokeWidth = 5.2f * u
        leftRimPaint.strokeWidth = 1.45f * u
        reticlePaint.strokeWidth = 1.6f * u
        reticleTickPaint.strokeWidth = 1.0f * u
    }

    private fun buildEmblemShaders() {
        val u = unit

        // Frame fill
        frameFillPaint.shader = LinearGradient(
            -56f * u, -62f * u, 56f * u, 66f * u,
            intArrayOf(0x220B1324, 0x4512233E, 0x2838BDF8),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        // Frame border gradient
        frameStrokePaint.shader = LinearGradient(
            -64f * u, -56f * u, 58f * u, 44f * u,
            intArrayOf(0x3864748B, 0xB838BDF8.toInt(), 0xF0E0F2FE.toInt(), 0x8038BDF8.toInt()),
            floatArrayOf(0f, 0.44f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )

        // Left arm gradient
        leftArmPaint.shader = LinearGradient(
            -90f * u, -46f * u, 16f * u, 49f * u,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFE2E8F0.toInt(), 0xFF94A3B8.toInt(), 0xFFCBD5E1.toInt()),
            floatArrayOf(0f, 0.42f, 0.84f, 1f),
            Shader.TileMode.CLAMP
        )

        // Right arm gradient
        rightArmPaint.shader = LinearGradient(
            -12f * u, 46f * u, 86f * u, -44f * u,
            intArrayOf(COL_COBALT_DEEP, COL_COBALT, COL_OPTICAL_SKY, COL_ICE),
            floatArrayOf(0f, 0.36f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )

        // Fold shadow gradient
        foldShadowPaint.shader = LinearGradient(
            -16f * u, 28f * u, 20f * u, 18f * u,
            intArrayOf(0xCC030917.toInt(), 0x00030917),
            null,
            Shader.TileMode.CLAMP
        )

        // Highlight sweep gradient
        sheenPaint.shader = LinearGradient(
            -34f * u, 0f, 34f * u, 0f,
            intArrayOf(0x00FFFFFF, 0x7AFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        // "AR" text gradient
        wordArPaint.shader = LinearGradient(
            0f, -34f * u, 0f, 4f * u,
            intArrayOf(0xFFE0F2FE.toInt(), COL_OPTICAL_SKY),
            null,
            Shader.TileMode.CLAMP
        )

        // Progress bar gradient
        loaderFillPaint.shader = LinearGradient(
            cx - 64f * u, 0f, cx + 64f * u, 0f,
            intArrayOf(COL_COBALT, COL_OPTICAL_SKY, COL_ICE),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun buildTypographyMetrics() {
        val u = unit
        wordViPaint.textSize = 44f * u
        wordArPaint.textSize = 44f * u
        tagPaint.textSize = 10.2f * u
        loaderLabelPaint.textSize = 9.5f * u
    }

    override fun onDraw(canvas: Canvas) {
        val t = elapsedMs
        val u = unit

        // 1. Background and axis lines
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val pAtmos = easeOutCubic(prog(t, 0f, 620f))
        if (pAtmos > 0f) {
            causticPaint.alpha = (pAtmos * 235f).toInt()
            canvas.drawCircle(cx, cy, 165f * u, causticPaint)

            // Axis ticks
            hairlinePaint.alpha = (pAtmos * 16f).toInt()
            canvas.drawLine(cx - 148f * u, cy, cx - 108f * u, cy, hairlinePaint)
            canvas.drawLine(cx + 108f * u, cy, cx + 148f * u, cy, hairlinePaint)
            canvas.drawLine(cx, cy - 146f * u, cx, cy - 108f * u, hairlinePaint)
            canvas.drawLine(cx, cy + 108f * u, cx, cy + 146f * u, hairlinePaint)
        }

        // 2. Frame perimeter trace and fill
        val pFrameTrace = easeInOutCubic(prog(t, 60f, 760f))
        val pFrameFill = easeOutCubic(prog(t, 420f, 920f))
        val pSettle = easeOutQuint(prog(t, 0f, 1100f))
        val emblemScale = 0.96f + 0.04f * pSettle

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(emblemScale, emblemScale)

        if (pFrameFill > 0f) {
            frameFillPaint.alpha = (pFrameFill * 255f).toInt()
            canvas.drawPath(framePath, frameFillPaint)
            frameInnerBevelPaint.alpha = (pFrameFill * 34f).toInt()
            canvas.drawPath(framePath, frameInnerBevelPaint)
        }

        if (pFrameTrace > 0f) {
            drawDualPerimeterTrace(canvas, pFrameTrace)
        }

        // Left-side shading
        if (pFrameFill > 0f) {
            leftMaskPaint.alpha = (pFrameFill * 68f).toInt()
            canvas.drawPath(frameLeftMaskPath, leftMaskPaint)
        }

        // 3. V emblem animation
        // 3a. Right arm
        val pRight = easeOutExpo(prog(t, 260f, 940f))
        if (pRight > 0f) {
            val invR = 1f - pRight
            canvas.save()
            canvas.translate(16f * invR * u, -18f * invR * u)
            rightArmPaint.alpha = (prog(t, 260f, 520f) * 255f).toInt()
            canvas.drawPath(rightArmPath, rightArmPaint)
            canvas.restore()
        }

        // 3b. Left arm and overlap shadow
        val pLeft = easeOutExpo(prog(t, 350f, 1040f))
        if (pLeft > 0f) {
            val invL = 1f - pLeft
            val leftAlpha = (prog(t, 350f, 610f) * 255f).toInt()

            // Overlap shadow
            foldShadowPaint.alpha = (pLeft * 240f).toInt()
            canvas.drawPath(foldShadowPath, foldShadowPaint)

            canvas.save()
            canvas.translate(-16f * invL * u, -18f * invL * u)
            leftArmPaint.alpha = leftAlpha
            canvas.drawPath(leftArmPath, leftArmPaint)
            leftRimPaint.alpha = (pLeft * 225f).toInt()
            canvas.drawPath(leftRimPath, leftRimPaint)
            canvas.restore()
        }

        // 3c. Highlight sweep
        val pSheen = prog(t, 980f, 1560f)
        if (pSheen > 0f && pSheen < 1f) {
            canvas.save()
            canvas.clipPath(vClipPath)
            val sheenX = (-135f + easeInOutCubic(pSheen) * 280f) * u
            sheenMatrix.reset()
            sheenMatrix.setSkew(-0.42f, 0f)
            sheenMatrix.postTranslate(sheenX, 0f)
            sheenPaint.shader?.setLocalMatrix(sheenMatrix)
            sheenPaint.alpha = (sin(pSheen * PI).toFloat() * 220f).toInt()
            canvas.drawRect(-135f * u, -85f * u, 135f * u, 85f * u, sheenPaint)
            canvas.restore()
        }

        canvas.restore() // release emblem transform

        // 4. Corner brackets
        val pRetIn = easeOutExpo(prog(t, 560f, 1180f))
        val retFadeIn = prog(t, 560f, 820f)
        val retSettleAlpha = 0.62f - 0.28f * easeInOutCubic(prog(t, 1280f, 1720f))
        val retExitFade = 1f - easeInOutQuart(exitProgress)
        val retAlpha = retFadeIn * retSettleAlpha * retExitFade
        if (retAlpha > 0f) {
            val spread = (22f * (1f - pRetIn) + 26f * easeInOutQuart(exitProgress)) * u
            reticlePaint.alpha = (retAlpha * 255f).toInt()
            reticleTickPaint.alpha = (retAlpha * 145f).toInt()
            drawReticleCorners(canvas, spread)
        }

        // 5. Wordmark ("ViAR" + "OFFLINE AR")
        val pWord = easeOutQuint(prog(t, 820f, 1440f))
        if (pWord > 0f) {
            val baseY = cy + 144f * u
            val ls = 0.14f * (1f - pWord)
            wordViPaint.letterSpacing = ls
            wordArPaint.letterSpacing = ls
            wordViPaint.alpha = (prog(t, 820f, 1120f) * 255f).toInt()
            wordArPaint.alpha = wordViPaint.alpha

            val viW = wordViPaint.measureText("Vi")
            val arW = wordArPaint.measureText("AR")
            val startX = cx - (viW + arW) * 0.5f
            val slideY = 26f * (1f - pWord) * u

            // Clip baseline for slide-in
            wordClipRect.set(cx - 140f * u, baseY - 46f * u, cx + 140f * u, baseY + 8f * u)
            canvas.save()
            canvas.clipRect(wordClipRect)
            canvas.drawText("Vi", startX, baseY + slideY, wordViPaint)
            textGradMatrix.reset()
            textGradMatrix.setTranslate(startX + viW, baseY + slideY)
            wordArPaint.shader?.setLocalMatrix(textGradMatrix)
            canvas.drawText("AR", startX + viW, baseY + slideY, wordArPaint)
            canvas.restore()

            val pTag = easeOutCubic(prog(t, 1080f, 1520f))
            if (pTag > 0f) {
                tagPaint.alpha = (pTag * 215f).toInt()
                canvas.drawText("OFFLINE AR", cx, cy + 169f * u + 6f * (1f - pTag) * u, tagPaint)
            }
        }

        // 6. Progress bar
        val pLoadIn = easeOutCubic(prog(t, 840f, 1140f))
        val loaderAlpha = pLoadIn * (1f - easeInOutQuart(exitProgress))
        if (loaderAlpha > 0f) {
            val trackHalfW = 64f * u
            val barH = 2f * u
            val r = barH * 0.5f

            loaderTrackRect.set(cx - trackHalfW, loaderY, cx + trackHalfW, loaderY + barH)
            loaderTrackPaint.alpha = (loaderAlpha * 60f).toInt()
            canvas.drawRoundRect(loaderTrackRect, r, r, loaderTrackPaint)

            val clampedProg = visualProgress.coerceIn(0f, 1f)
            val fillW = trackHalfW * 2f * clampedProg
            if (fillW > 0f) {
                val tipX = cx - trackHalfW + fillW
                loaderFillRect.set(cx - trackHalfW, loaderY, tipX, loaderY + barH)
                loaderFillPaint.alpha = (loaderAlpha * 255f).toInt()
                canvas.drawRoundRect(loaderFillRect, r, r, loaderFillPaint)

                // Progress tip dot
                if (clampedProg < 0.995f) {
                    loaderTipGlowPaint.alpha = (loaderAlpha * 140f).toInt()
                    canvas.drawCircle(tipX, loaderY + r, 3.6f * u, loaderTipGlowPaint)
                }
            }

            loaderLabelPaint.color = if (engineReady) COL_TELEMETRY_READY else COL_TELEMETRY
            loaderLabelPaint.alpha = (loaderAlpha * 215f).toInt()
            val label = if (engineReady) "TARGET ENGINE READY" else "LOADING SPATIAL DB"
            canvas.drawText(label, cx, loaderY + 22f * u, loaderLabelPaint)
        }
    }

    private fun drawDualPerimeterTrace(canvas: Canvas, progress: Float) {
        if (frameTotalLen <= 0f) return
        val halfLen = frameTotalLen * 0.5f
        val segLen = halfLen * progress

        // Arc 1: 0 -> halfLen
        frameTracePath.reset()
        framePathMeasure.getSegment(0f, segLen, frameTracePath, true)
        frameStrokePaint.alpha = 240
        canvas.drawPath(frameTracePath, frameStrokePaint)

        // Arc 2: halfLen -> frameTotalLen
        frameTracePath.reset()
        framePathMeasure.getSegment(halfLen, halfLen + segLen, frameTracePath, true)
        canvas.drawPath(frameTracePath, frameStrokePaint)

        // Animated trace endpoints
        if (progress > 0.02f && progress < 0.98f) {
            val tipAlpha = sin(progress * PI).toFloat()
            traceTipGlowPaint.alpha = (tipAlpha * 115f).toInt()
            traceTipCorePaint.alpha = (tipAlpha * 245f).toInt()

            if (framePathMeasure.getPosTan(segLen, framePos, null)) {
                canvas.drawCircle(framePos[0], framePos[1], 4.8f * unit, traceTipGlowPaint)
                canvas.drawCircle(framePos[0], framePos[1], 1.7f * unit, traceTipCorePaint)
            }
            if (framePathMeasure.getPosTan(halfLen + segLen, framePos, null)) {
                canvas.drawCircle(framePos[0], framePos[1], 4.8f * unit, traceTipGlowPaint)
                canvas.drawCircle(framePos[0], framePos[1], 1.7f * unit, traceTipCorePaint)
            }
        }
    }

    private fun drawReticleCorners(canvas: Canvas, spread: Float) {
        val u = unit
        val arm = 15f * u
        val left = cx - 98f * u - spread
        val right = cx + 98f * u + spread
        val top = cy - 96f * u - spread
        val bottom = cy + 96f * u + spread

        reticlePath.reset()
        // Top-left
        reticlePath.moveTo(left, top + arm)
        reticlePath.lineTo(left, top)
        reticlePath.lineTo(left + arm, top)
        // Top-right
        reticlePath.moveTo(right - arm, top)
        reticlePath.lineTo(right, top)
        reticlePath.lineTo(right, top + arm)
        // Bottom-left
        reticlePath.moveTo(left, bottom - arm)
        reticlePath.lineTo(left, bottom)
        reticlePath.lineTo(left + arm, bottom)
        // Bottom-right
        reticlePath.moveTo(right - arm, bottom)
        reticlePath.lineTo(right, bottom)
        reticlePath.lineTo(right, bottom - arm)
        canvas.drawPath(reticlePath, reticlePaint)

        // Midpoint ticks
        val tick = 4f * u
        canvas.drawLine(cx - tick, top, cx + tick, top, reticleTickPaint)
        canvas.drawLine(cx - tick, bottom, cx + tick, bottom, reticleTickPaint)
        canvas.drawLine(left, cy - tick, left, cy + tick, reticleTickPaint)
        canvas.drawLine(right, cy - tick, right, cy + tick, reticleTickPaint)
    }

    // Easing helpers
    private fun prog(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)
    private fun easeOutCubic(x: Float): Float = 1f - (1f - x).pow(3)
    private fun easeOutQuint(x: Float): Float = 1f - (1f - x).pow(5)
    private fun easeOutExpo(x: Float): Float =
        if (x >= 1f) 1f else 1f - 2f.pow(-10f * x)

    private fun easeInOutCubic(x: Float): Float =
        if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f

    private fun easeInOutQuart(x: Float): Float =
        if (x < 0.5f) 8f * x * x * x * x else 1f - (-2f * x + 2f).pow(4) / 2f

    private fun isReducedMotionEnabled(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            !ValueAnimator.areAnimatorsEnabled()
        } else {
            Settings.Global.getFloat(
                ctx.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }
}