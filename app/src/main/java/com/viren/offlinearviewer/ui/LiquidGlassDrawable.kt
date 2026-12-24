package com.viren.offlinearviewer.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils

/**
 * Rounded-rect panel drawable with gradient fill, sheen, and border.
 */
class LiquidGlassDrawable(
    private val style: Style,
    private val cornerRadiusPx: Float,
    private val strokeWidthPx: Float,
    private val density: Float
) : Drawable() {

    enum class Style {
        SURFACE,
        ACTIVE_LENS_ALL,
        ACTIVE_LENS_QR,
        PRIMARY_CTA,
        CHIP_ACCENT,
        BADGE_CIRCLE,
        ICON_ACTIVE_AMBER,
        ICON_ACTIVE_MUTED
    }

    private val outerRect = RectF()
    private val innerBevelRect = RectF()
    private val clipPath = Path()
    private val sheenRect = RectF()
    private val causticRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val innerBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    private var hasLiveBackdrop = false
    private var drawableAlpha = 255
    private var hasBounds = false

    @ColorInt
    private var accentColor: Int = DEFAULT_ACCENT_SKY
    private var accentStrength: Float = 0f

    fun setHasLiveBackdrop(enabled: Boolean) {
        if (hasLiveBackdrop == enabled) return
        hasLiveBackdrop = enabled
        if (hasBounds) {
            rebuildShaders()
        }
        invalidateSelf()
    }

    fun setAccentGlow(@ColorInt color: Int, strength: Float) {
        val clamped = strength.coerceIn(0f, 1f)
        if (accentColor == color && accentStrength == clamped) return
        accentColor = color
        accentStrength = clamped
        if (hasBounds) {
            rebuildShaders()
        }
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = strokeWidthPx * 0.5f
        outerRect.set(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.bottom - inset
        )

        val bevelInset = strokeWidthPx + 0.6f * density
        innerBevelRect.set(
            bounds.left + bevelInset,
            bounds.top + bevelInset,
            bounds.right - bevelInset,
            bounds.bottom - bevelInset
        )

        val r = effectiveRadius(outerRect)
        clipPath.reset()
        clipPath.addRoundRect(outerRect, r, r, Path.Direction.CW)

        sheenRect.set(
            outerRect.left,
            outerRect.top,
            outerRect.right,
            outerRect.top + outerRect.height() * 0.44f
        )
        causticRect.set(
            outerRect.left,
            outerRect.bottom - outerRect.height() * 0.36f,
            outerRect.right,
            outerRect.bottom
        )

        hasBounds = true
        rebuildShaders()
    }

    private fun effectiveRadius(rect: RectF): Float {
        val maxR = minOf(rect.width(), rect.height()) * 0.5f
        return if (style == Style.BADGE_CIRCLE) maxR else cornerRadiusPx.coerceAtMost(maxR)
    }

    private fun rebuildShaders() {
        val top = outerRect.top
        val bottom = outerRect.bottom
        val left = outerRect.left
        val right = outerRect.right

        when (style) {
            Style.SURFACE -> {
                val c0: Int
                val c1: Int
                val c2: Int
                if (hasLiveBackdrop) {
                    c0 = 0x3A1D2F4C
                    c1 = 0x4A080E1B
                    c2 = 0x330E1F38
                } else {
                    c0 = 0xC413223A.toInt()
                    c1 = 0xD4060C18.toInt()
                    c2 = 0xC20D1E36.toInt()
                }
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(c0, c1, c2),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x2AE0F2FE, 0x0ABAE6FD, 0x00FFFFFF),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                val causticCol = if (accentStrength > 0.01f) {
                    ColorUtils.setAlphaComponent(accentColor, (accentStrength * 46f).toInt())
                } else {
                    0x1638BDF8
                }
                causticPaint.shader = LinearGradient(
                    0f, causticRect.top, 0f, bottom,
                    intArrayOf(0x0038BDF8, causticCol),
                    null,
                    Shader.TileMode.CLAMP
                )
                val rimBottom = if (accentStrength > 0.01f) {
                    ColorUtils.blendARGB(
                        0x4D7DD3FC,
                        ColorUtils.setAlphaComponent(accentColor, 0xAA),
                        accentStrength * 0.72f
                    )
                } else {
                    0x477DD3FC
                }
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x88E0F2FE.toInt(), 0x38FFFFFF, 0x2438BDF8, rimBottom),
                    floatArrayOf(0f, 0.36f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x14FFFFFF
            }

            Style.ACTIVE_LENS_ALL -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xEE1D4ED8.toInt(), 0xEE0B63CE.toInt(), 0xE60284C7.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x5CE0F2FE, 0x1CFFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = LinearGradient(
                    0f, causticRect.top, 0f, bottom,
                    intArrayOf(0x0038BDF8, 0x387DD3FC),
                    null,
                    Shader.TileMode.CLAMP
                )
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xBFE0F2FE.toInt(), 0x667DD3FC, 0x4038BDF8, 0x80BAE6FD.toInt()),
                    floatArrayOf(0f, 0.4f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x22FFFFFF
            }

            Style.ACTIVE_LENS_QR -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xEE0369A1.toInt(), 0xEE0E7490.toInt(), 0xE60284C7.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x61E0F2FE, 0x1EBAE6FD, 0x00FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = LinearGradient(
                    0f, causticRect.top, 0f, bottom,
                    intArrayOf(0x0067E8F9, 0x3D67E8F9),
                    null,
                    Shader.TileMode.CLAMP
                )
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xCCF0F9FF.toInt(), 0x7067E8F9, 0x4538BDF8, 0x8C7DD3FC.toInt()),
                    floatArrayOf(0f, 0.42f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x24FFFFFF
            }

            Style.PRIMARY_CTA -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xF51D4ED8.toInt(), 0xF21356C9.toInt(), 0xEE0284C7.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x66FFFFFF, 0x20BAE6FD, 0x00FFFFFF),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = LinearGradient(
                    0f, causticRect.top, 0f, bottom,
                    intArrayOf(0x0038BDF8, 0x3BBAE6FD),
                    null,
                    Shader.TileMode.CLAMP
                )
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xCCF0F9FF.toInt(), 0x787DD3FC, 0x4A38BDF8, 0x99BAE6FD.toInt()),
                    floatArrayOf(0f, 0.35f, 0.7f, 1f),
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x26FFFFFF
            }

            Style.CHIP_ACCENT -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x4538BDF8, 0x330284C7, 0x40BAE6FD),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x45E0F2FE, 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = null
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x99BAE6FD.toInt(), 0x5538BDF8),
                    null,
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x00000000
            }

            Style.BADGE_CIRCLE -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x521356C9, 0x3838BDF8, 0x26080E1A),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x59E0F2FE, 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = LinearGradient(
                    0f, causticRect.top, 0f, bottom,
                    intArrayOf(0x0038BDF8, 0x307DD3FC),
                    null,
                    Shader.TileMode.CLAMP
                )
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0xA6E0F2FE.toInt(), 0x4D38BDF8, 0x73BAE6FD),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x1AFFFFFF
            }

            Style.ICON_ACTIVE_AMBER -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x40F59E0B, 0x28D97706),
                    null,
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x38FEF3C7, 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = null
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x99FDE68A.toInt(), 0x52F59E0B),
                    null,
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x00000000
            }

            Style.ICON_ACTIVE_MUTED -> {
                fillPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x3EF43F5E, 0x28BE123C),
                    null,
                    Shader.TileMode.CLAMP
                )
                sheenPaint.shader = LinearGradient(
                    0f, top, 0f, sheenRect.bottom,
                    intArrayOf(0x35FFE4E6, 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP
                )
                causticPaint.shader = null
                borderPaint.shader = LinearGradient(
                    left, top, right, bottom,
                    intArrayOf(0x99FECDD3.toInt(), 0x55FB7185),
                    null,
                    Shader.TileMode.CLAMP
                )
                innerBevelPaint.color = 0x00000000
            }
        }
    }

    override fun draw(canvas: Canvas) {
        if (outerRect.isEmpty) return
        val r = effectiveRadius(outerRect)

        fillPaint.alpha = drawableAlpha
        canvas.drawRoundRect(outerRect, r, r, fillPaint)

        // Clip highlight gradients to rounded bounds
        val save = canvas.save()
        canvas.clipPath(clipPath)
        if (sheenPaint.shader != null) {
            sheenPaint.alpha = drawableAlpha
            canvas.drawRect(sheenRect, sheenPaint)
        }
        if (causticPaint.shader != null) {
            causticPaint.alpha = drawableAlpha
            canvas.drawRect(causticRect, causticPaint)
        }
        canvas.restoreToCount(save)

        if (Color.alpha(innerBevelPaint.color) > 0 && !innerBevelRect.isEmpty) {
            val savedAlpha = Color.alpha(innerBevelPaint.color)
            innerBevelPaint.alpha = (savedAlpha * drawableAlpha / 255)
            val innerR = (r - strokeWidthPx).coerceAtLeast(0f)
            canvas.drawRoundRect(innerBevelRect, innerR, innerR, innerBevelPaint)
            innerBevelPaint.alpha = savedAlpha
        }

        borderPaint.alpha = drawableAlpha
        canvas.drawRoundRect(outerRect, r, r, borderPaint)
    }

    override fun getOutline(outline: Outline) {
        if (bounds.isEmpty) {
            super.getOutline(outline)
            return
        }
        val maxR = minOf(bounds.width(), bounds.height()) * 0.5f
        val r = if (style == Style.BADGE_CIRCLE) maxR else cornerRadiusPx.coerceAtMost(maxR)
        outline.setRoundRect(bounds, r)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val DEFAULT_ACCENT_SKY = 0xFF38BDF8.toInt()
    }
}
