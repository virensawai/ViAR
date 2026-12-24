package com.viren.offlinearviewer.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * Animated QR scanner reticle overlay. Runs only while attached and visible.
 */
class QrReticleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val frameRect = RectF()
    private val bracketPath = Path()
    private val clipPath = Path()
    private val beamTrailRect = RectF()

    private var scanProgress = 0.5f
    private var scanDirection = 1f
    private var scanAnimator: ValueAnimator? = null
    private val reducedMotion = isReducedMotionEnabled(context)

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x2EBAE6FD
    }

    private val innerTintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bracketGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0x2E38BDF8
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        strokeCap = Paint.Cap.ROUND
        color = 0x80BAE6FD.toInt()
    }

    private val beamTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val beamLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.75f * density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val pad = 8f * density
        frameRect.set(pad, pad, w - pad, h - pad)
        val r = 24f * density
        val arm = 30f * density

        clipPath.reset()
        clipPath.addRoundRect(frameRect, r, r, Path.Direction.CW)

        // Four corner brackets
        bracketPath.reset()
        // Top-left
        bracketPath.moveTo(frameRect.left, frameRect.top + arm)
        bracketPath.lineTo(frameRect.left, frameRect.top + r)
        bracketPath.quadTo(frameRect.left, frameRect.top, frameRect.left + r, frameRect.top)
        bracketPath.lineTo(frameRect.left + arm, frameRect.top)
        // Top-right
        bracketPath.moveTo(frameRect.right - arm, frameRect.top)
        bracketPath.lineTo(frameRect.right - r, frameRect.top)
        bracketPath.quadTo(frameRect.right, frameRect.top, frameRect.right, frameRect.top + r)
        bracketPath.lineTo(frameRect.right, frameRect.top + arm)
        // Bottom-right
        bracketPath.moveTo(frameRect.right, frameRect.bottom - arm)
        bracketPath.lineTo(frameRect.right, frameRect.bottom - r)
        bracketPath.quadTo(
            frameRect.right,
            frameRect.bottom,
            frameRect.right - r,
            frameRect.bottom
        )
        bracketPath.lineTo(frameRect.right - arm, frameRect.bottom)
        // Bottom-left
        bracketPath.moveTo(frameRect.left + arm, frameRect.bottom)
        bracketPath.lineTo(frameRect.left + r, frameRect.bottom)
        bracketPath.quadTo(frameRect.left, frameRect.bottom, frameRect.left, frameRect.bottom - r)
        bracketPath.lineTo(frameRect.left, frameRect.bottom - arm)

        bracketPaint.shader = LinearGradient(
            frameRect.left, frameRect.top, frameRect.right, frameRect.bottom,
            intArrayOf(0xFFE0F2FE.toInt(), 0xFF38BDF8.toInt(), 0xFFBAE6FD.toInt()),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )

        innerTintPaint.shader = LinearGradient(
            frameRect.left, frameRect.top, frameRect.right, frameRect.bottom,
            intArrayOf(0x1038BDF8, 0x050B1324, 0x101356C9),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        beamLinePaint.shader = LinearGradient(
            frameRect.left + 12f * density, 0f, frameRect.right - 12f * density, 0f,
            intArrayOf(0x0038BDF8, 0xD9BAE6FD.toInt(), 0xFFFFFFFF.toInt(), 0xD9BAE6FD.toInt(), 0x0038BDF8),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (frameRect.isEmpty) return
        val r = 24f * density

        // Frame tint and border
        canvas.drawRoundRect(frameRect, r, r, innerTintPaint)
        canvas.drawRoundRect(frameRect, r, r, guidePaint)

        // Midpoint ticks
        val cx = frameRect.centerX()
        val cy = frameRect.centerY()
        val tick = 4.5f * density
        canvas.drawLine(cx - tick, frameRect.top, cx + tick, frameRect.top, tickPaint)
        canvas.drawLine(cx - tick, frameRect.bottom, cx + tick, frameRect.bottom, tickPaint)
        canvas.drawLine(frameRect.left, cy - tick, frameRect.left, cy + tick, tickPaint)
        canvas.drawLine(frameRect.right, cy - tick, frameRect.right, cy + tick, tickPaint)

        // Animated scan line
        val padY = 18f * density
        val y = frameRect.top + padY + (frameRect.height() - padY * 2f) * scanProgress
        val trailH = 34f * density
        val save = canvas.save()
        canvas.clipPath(clipPath)
        if (!reducedMotion) {
            if (scanDirection >= 0f) {
                beamTrailRect.set(frameRect.left, y - trailH, frameRect.right, y)
                beamTrailPaint.shader = LinearGradient(
                    0f, y - trailH, 0f, y,
                    intArrayOf(0x0038BDF8, 0x3338BDF8),
                    null,
                    Shader.TileMode.CLAMP
                )
            } else {
                beamTrailRect.set(frameRect.left, y, frameRect.right, y + trailH)
                beamTrailPaint.shader = LinearGradient(
                    0f, y, 0f, y + trailH,
                    intArrayOf(0x3338BDF8, 0x0038BDF8),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(beamTrailRect, beamTrailPaint)
        }
        canvas.drawLine(
            frameRect.left + 12f * density,
            y,
            frameRect.right - 12f * density,
            y,
            beamLinePaint
        )
        canvas.restoreToCount(save)

        // Corner brackets and outer glow
        canvas.drawPath(bracketPath, bracketGlowPaint)
        canvas.drawPath(bracketPath, bracketPaint)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun syncAnimation() {
        val shouldRun = isAttachedToWindow && visibility == VISIBLE && !reducedMotion
        if (shouldRun) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    private fun startAnimation() {
        if (scanAnimator?.isRunning == true) return
        var prev = scanProgress
        scanAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2100L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                scanDirection = if (v >= prev) 1f else -1f
                prev = v
                scanProgress = v
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        scanAnimator?.cancel()
        scanAnimator = null
    }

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
