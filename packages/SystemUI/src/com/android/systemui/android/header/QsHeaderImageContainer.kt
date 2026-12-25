/*
 * Copyright (C) 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.android.header

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * Self-contained QS header image container that draws a smooth bottom fade-out gradient
 * using PorterDuff DST_OUT, avoiding external FadingEdgeLayout library dependencies.
 */
class QsHeaderImageContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val imageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private var fadeBottomPx: Int = 0
    private var shaderHeight: Int = -1
    private var shaderFadePx: Int = -1

    init {
        setWillNotDraw(false)
        addView(imageView)
    }

    fun setFadeBottomPx(px: Int) {
        val clamped = px.coerceAtLeast(0)
        if (fadeBottomPx != clamped) {
            fadeBottomPx = clamped
            shaderFadePx = -1
            invalidate()
        }
    }

    fun setHeaderDrawable(drawable: Drawable?) {
        stopAnimationIfRunning()
        imageView.setImageDrawable(drawable)
        imageView.visibility = if (drawable != null) VISIBLE else GONE
    }

    fun hasHeaderDrawable(): Boolean = imageView.drawable != null

    fun setHeaderAlpha(alpha: Int) {
        imageView.imageAlpha = alpha.coerceIn(0, 255)
    }

    fun startAnimationIfPossible() {
        val d = imageView.drawable
        if (d is Animatable && !d.isRunning) {
            d.start()
        }
    }

    fun stopAnimationIfRunning() {
        val d = imageView.drawable
        if (d is Animatable && d.isRunning) {
            d.stop()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || fadeBottomPx <= 0) {
            super.dispatchDraw(canvas)
            return
        }

        val effectiveFade = fadeBottomPx.coerceAtMost(h)
        if (shaderHeight != h || shaderFadePx != effectiveFade) {
            fadePaint.shader = LinearGradient(
                0f,
                (h - effectiveFade).toFloat(),
                0f,
                h.toFloat(),
                Color.TRANSPARENT,
                Color.BLACK,
                Shader.TileMode.CLAMP,
            )
            shaderHeight = h
            shaderFadePx = effectiveFade
        }

        val saveCount = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        super.dispatchDraw(canvas)
        canvas.drawRect(
            0f,
            (h - effectiveFade).toFloat(),
            w.toFloat(),
            h.toFloat(),
            fadePaint,
        )
        canvas.restoreToCount(saveCount)
    }
}
