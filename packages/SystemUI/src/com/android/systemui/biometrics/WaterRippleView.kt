/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.biometrics

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.hypot

/**
 * Pure-AGSL RuntimeShader implementation of the water and watercolor fingerprint unlock effects.
 * Matches the MistOS/Lunaris unlock view contract without requiring external prebuilt JNI libs.
 */
class WaterRippleView(context: Context) : View(context) {

    private var shader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var animator: ValueAnimator? = null
    private var originX = 0f
    private var originY = 0f
    private var effectMode = EFFECT_WATER
    private var fullscreenMode = false
    private var highFrameRateMode = false
    private var progress = 0f

    fun playUnlock(
        x: Float,
        y: Float,
        durationMs: Long,
        animation: Int,
        highFrameRate: Boolean,
        fullscreen: Boolean,
        onFinished: () -> Unit,
        onFailed: () -> Unit,
    ) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onFinished()
            return
        }
        val runtimeShader =
            try {
                RuntimeShader(SHADER_SOURCE)
            } catch (_: Throwable) {
                onFailed()
                return
            }
        shader = runtimeShader
        originX = x
        originY = y
        effectMode = animation
        fullscreenMode = fullscreen
        highFrameRateMode = highFrameRate
        progress = 0f

        if (highFrameRate) {
            setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_HIGH)
        }
        updateShaderGeometry()
        paint.shader = runtimeShader

        var completed = false
        animator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs.coerceAtLeast(300L)
                interpolator = LinearInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    shader?.setFloatUniform("uProgress", progress)
                    invalidate()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (highFrameRateMode) {
                                setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
                            }
                            paint.shader = null
                            shader = null
                            if (!completed) {
                                completed = true
                                onFinished()
                            }
                        }

                        override fun onAnimationCancel(animation: Animator) {
                            completed = true
                        }
                    }
                )
                start()
            }
    }

    fun cancel() {
        animator?.cancel()
        animator = null
        if (highFrameRateMode) {
            setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
            highFrameRateMode = false
        }
        paint.shader = null
        shader = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShaderGeometry()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancel()
    }

    override fun onDraw(canvas: Canvas) {
        if (paint.shader != null) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    private fun updateShaderGeometry() {
        val s = shader ?: return
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val density = resources.displayMetrics.density.coerceAtLeast(0.001f)
        val farX = maxOf(originX, w - originX)
        val farY = maxOf(originY, h - originY)
        val maxR =
            if (fullscreenMode) {
                hypot(farX, farY) / density + 160f
            } else {
                minOf(hypot(farX, farY) / density, 380f)
            }
        s.setFloatUniform("uOrigin", originX, originY)
        s.setFloatUniform("uMaxRadius", maxR)
        s.setFloatUniform("uDensity", density)
        s.setFloatUniform("uProgress", progress)
        s.setFloatUniform("uWatercolor", if (effectMode == EFFECT_WATERCOLOR) 1f else 0f)
    }

    companion object {
        const val EFFECT_WATER = 1
        const val EFFECT_WATERCOLOR = 2

        private const val SHADER_SOURCE =
            """
            uniform float2 uOrigin;
            uniform float uMaxRadius;
            uniform float uDensity;
            uniform float uProgress;
            uniform float uWatercolor;

            float hash21(float2 p) {
                p = fract(p * float2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            half4 main(float2 fragCoord) {
                float2 delta = (fragCoord - uOrigin) / max(uDensity, 0.001);
                float dist = length(delta);
                float angle = atan(delta.y, delta.x);
                float eased = 1.0 - pow(1.0 - clamp(uProgress, 0.0, 1.0), 2.4);
                float waveRadius = eased * uMaxRadius;
                float fade = smoothstep(1.0, 0.25, uProgress) * smoothstep(0.0, 0.08, uProgress);

                // Multi-ring liquid wave profile with organic angular wobble
                float wobble = sin(angle * 5.0 + uProgress * 6.0) * 6.0
                             + cos(angle * 3.0 - uProgress * 4.0) * 4.0;
                float d1 = dist - (waveRadius + wobble * (0.35 + 0.65 * uWatercolor));
                float d2 = dist - (waveRadius * 0.78 - wobble * 0.4);
                float d3 = dist - (waveRadius * 0.56);

                float ring1 = exp(-pow(d1 / (26.0 + 18.0 * uWatercolor), 2.0));
                float ring2 = exp(-pow(d2 / 22.0, 2.0)) * 0.65;
                float ring3 = exp(-pow(d3 / 18.0, 2.0)) * 0.35;
                float shimmer = 0.85 + 0.15 * sin(angle * 12.0 + dist * 0.08 - uProgress * 10.0);

                float intensity = clamp((ring1 + ring2 + ring3) * shimmer * fade, 0.0, 1.0);

                // Water caustic specular (cool cyan/white) vs Watercolor soft chromatic bloom
                float3 waterCol = mix(float3(0.55, 0.84, 1.0), float3(0.95, 0.99, 1.0), ring1);
                float hue = fract(angle / 6.283185 + uProgress * 0.45);
                float3 chroma = clamp(abs(fract(hue + float3(0.0, 0.6667, 0.3333)) * 6.0 - 3.0) - 1.0, 0.0, 1.0);
                float3 watercolorCol = mix(float3(0.88, 0.92, 1.0), chroma, 0.72);
                float3 col = mix(waterCol, watercolorCol, uWatercolor);

                float alpha = intensity * (0.58 + 0.14 * uWatercolor);
                return half4(half3(col * alpha), half(alpha));
            }
            """
    }
}
