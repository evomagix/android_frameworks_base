/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.custom

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * CustomOS #4: Liquid Glass / Energy Pulse Charging Animation
 * Reads `Settings.Secure`: `custom_charging_anim_style` (0=Classic, 1=Liquid Glass, 2=Energy Pulse).
 * Drawn directly inside NotificationShadeWindowView.dispatchDraw() so it requires no overlay
 * permission and works seamlessly on both Lockscreen and Home, auto-clearing after 2.4s.
 */
class CustomChargingAnimOverlay(
    private val context: Context,
    private val onInvalidate: Runnable,
) {
    companion object {
        const val KEY_CHARGING_ANIM_STYLE = "custom_charging_anim_style"
        const val STYLE_CLASSIC = 0
        const val STYLE_LIQUID_GLASS = 1
        const val STYLE_ENERGY_PULSE = 2

        private const val DURATION_MS = 2400L
    }

    private val density = context.resources.displayMetrics.density

    private var activeStyle = STYLE_CLASSIC
    private var startMs = 0L
    private var accentColor = 0xFF38BDF8.toInt()
    private var wattsLabel = "Charging"
    private var levelLabel = ""

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val primaryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 24f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD8FFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 14f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val pillRect = RectF()

    fun readStyle(): Int {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_CHARGING_ANIM_STYLE,
                STYLE_CLASSIC,
                UserHandle.USER_CURRENT,
            ).coerceIn(STYLE_CLASSIC, STYLE_ENERGY_PULSE)
        }.getOrDefault(STYLE_CLASSIC)
    }

    fun trigger(resolvedAccentColor: Int) {
        val style = readStyle()
        if (style == STYLE_CLASSIC) {
            cancel()
            return
        }
        activeStyle = style
        accentColor = resolvedAccentColor
        sampleChargingStats()
        startMs = SystemClock.uptimeMillis()
        onInvalidate.run()
    }

    fun cancel() {
        startMs = 0L
        activeStyle = STYLE_CLASSIC
        fillPaint.shader = null
    }

    fun isActive(): Boolean {
        if (startMs <= 0L || activeStyle == STYLE_CLASSIC) return false
        val elapsed = SystemClock.uptimeMillis() - startMs
        if (elapsed >= DURATION_MS) {
            cancel()
            return false
        }
        return true
    }

    /**
     * Draws the active charging animation onto [canvas]. Returns true while animation is still
     * running, false once finished.
     */
    fun draw(canvas: Canvas, width: Int, height: Int): Boolean {
        if (startMs <= 0L || activeStyle == STYLE_CLASSIC || width <= 0 || height <= 0) {
            cancel()
            return false
        }
        val elapsed = SystemClock.uptimeMillis() - startMs
        if (elapsed >= DURATION_MS) {
            cancel()
            return false
        }
        val t = (elapsed / DURATION_MS.toFloat()).coerceIn(0f, 1f)
        val envAlpha = when {
            t < 0.12f -> t / 0.12f
            t > 0.78f -> ((1f - t) / 0.22f).let { it * it }
            else -> 1f
        }

        when (activeStyle) {
            STYLE_LIQUID_GLASS -> drawLiquidGlass(canvas, width, height, t, envAlpha)
            STYLE_ENERGY_PULSE -> drawEnergyPulse(canvas, width, height, t, envAlpha)
        }
        return true
    }

    private fun drawLiquidGlass(
        canvas: Canvas,
        width: Int,
        height: Int,
        t: Float,
        envAlpha: Float,
    ) {
        val cx = width * 0.5f
        val cy = height * 0.50f
        val baseRadius = min(width, height) * 0.23f
        val scaleIn = 0.84f + 0.16f * (1f - (1f - min(1f, t / 0.25f)).let { it * it * it })
        val coreR = baseRadius * scaleIn
        val rgb = accentColor and 0x00FFFFFF

        // Soft outer Monet liquid glow halo
        val glowR = coreR * 1.65f
        val outerCenterA = (envAlpha * 115f).toInt().coerceIn(0, 255)
        val outerMidA = (envAlpha * 46f).toInt().coerceIn(0, 255)
        fillPaint.shader = RadialGradient(
            cx,
            cy,
            max(1f, glowR),
            intArrayOf(
                (outerCenterA shl 24) or rgb,
                (outerMidA shl 24) or rgb,
                rgb,
            ),
            floatArrayOf(0.25f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, glowR, fillPaint)
        fillPaint.shader = null

        // Translucent frosted glass core orb
        val coreAlpha = (envAlpha * 165f).toInt().coerceIn(0, 255)
        fillPaint.color = (coreAlpha shl 24) or 0x0010141C
        canvas.drawCircle(cx, cy, coreR, fillPaint)

        // Three organic metaball / wave rings orbiting around the liquid glass core
        val phase = t * (2.0 * PI).toFloat() * 1.8f
        for (ring in 0 until 3) {
            val offsetAngle = phase + ring * 2.094f
            val ox = cos(offsetAngle) * (5f * density)
            val oy = sin(offsetAngle * 1.2f) * (5f * density)
            val waveR = coreR * (0.98f + 0.08f * sin(phase * 1.5f + ring))
            val ringAlpha = (envAlpha * (190f - ring * 40f)).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = (2.8f - ring * 0.6f) * density
            strokePaint.color = (ringAlpha shl 24) or (if (ring == 0) 0x00FFFFFF else rgb)
            canvas.drawCircle(cx + ox, cy + oy, waveR, strokePaint)
        }

        // Crisp specular rim
        val rimAlpha = (envAlpha * 175f).toInt().coerceIn(0, 255)
        strokePaint.strokeWidth = 1.4f * density
        strokePaint.color = (rimAlpha shl 24) or 0x00FFFFFF
        canvas.drawCircle(cx, cy, coreR, strokePaint)

        // Centered live watts + battery percentage
        val textAlpha = (envAlpha * 255f).toInt().coerceIn(0, 255)
        primaryTextPaint.alpha = textAlpha
        subTextPaint.alpha = (envAlpha * 215f).toInt().coerceIn(0, 255)
        canvas.drawText(wattsLabel, cx, cy + (4f * density), primaryTextPaint)
        if (levelLabel.isNotEmpty()) {
            canvas.drawText(levelLabel, cx, cy + (26f * density), subTextPaint)
        }
    }

    private fun drawEnergyPulse(
        canvas: Canvas,
        width: Int,
        height: Int,
        t: Float,
        envAlpha: Float,
    ) {
        val cx = width * 0.5f
        val cy = height.toFloat()
        val maxR = max(width, height) * 0.68f
        val rgb = accentColor and 0x00FFFFFF

        // Four staggered concentric neon-Monet pulse rings expanding from the USB-C port
        val ringCount = 4
        for (i in 0 until ringCount) {
            val delay = i * 0.14f
            if (t <= delay) continue
            val localT = ((t - delay) / (1f - delay)).coerceIn(0f, 1f)
            val eased = 1f - (1f - localT) * (1f - localT) * (1f - localT)
            val r = maxR * (0.10f + 0.90f * eased)
            val ringFade = (1f - localT) * (1f - localT) * envAlpha

            // Soft outer neon halo
            val haloAlpha = (ringFade * 85f).toInt().coerceIn(0, 255)
            glowPaint.strokeWidth = 14f * density
            glowPaint.color = (haloAlpha shl 24) or rgb
            canvas.drawCircle(cx, cy, r, glowPaint)

            // Crisp inner neon core ring
            val coreAlpha = (ringFade * 235f).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = 3.2f * density
            strokePaint.color = (coreAlpha shl 24) or rgb
            canvas.drawCircle(cx, cy, r, strokePaint)
        }

        // Sleek floating live-watts pill above the USB-C port
        val label = if (levelLabel.isNotEmpty()) "⚡ $wattsLabel  •  $levelLabel" else "⚡ $wattsLabel"
        val textW = pillTextPaint.measureText(label)
        val padH = 20f * density
        val pillW = textW + padH * 2f
        val pillH = 38f * density
        val floatLift = 22f * density * min(1f, t / 0.25f)
        val centerY = height - (108f * density) - floatLift
        pillRect.set(
            cx - pillW * 0.5f,
            centerY - pillH * 0.5f,
            cx + pillW * 0.5f,
            centerY + pillH * 0.5f,
        )
        val cornerR = pillH * 0.5f
        pillPaint.color = ((envAlpha * 195f).toInt().coerceIn(0, 255) shl 24) or 0x0010141C
        pillBorderPaint.color = ((envAlpha * 210f).toInt().coerceIn(0, 255) shl 24) or rgb
        canvas.drawRoundRect(pillRect, cornerR, cornerR, pillPaint)
        canvas.drawRoundRect(pillRect, cornerR, cornerR, pillBorderPaint)

        val fm = pillTextPaint.fontMetrics
        val textY = centerY - (fm.ascent + fm.descent) * 0.5f
        pillTextPaint.alpha = (envAlpha * 255f).toInt().coerceIn(0, 255)
        canvas.drawText(label, cx, textY, pillTextPaint)
    }

    private fun sampleChargingStats() {
        var watts = 0f
        var levelPct = -1
        try {
            val bm = context.getSystemService(BatteryManager::class.java)
            val batteryIntent =
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
            val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) {
                levelPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            }
            if (bm != null && voltageMv > 0) {
                val currentUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                val absUa = abs(currentUa.toLong())
                if (absUa in 1000L..25_000_000L) {
                    watts = (absUa * voltageMv) / 1_000_000_000f
                }
            }
            if (watts <= 0.1f && batteryIntent != null) {
                val maxCurrentUa = batteryIntent.getIntExtra("max_charging_current", 0)
                val maxVoltageUv = batteryIntent.getIntExtra("max_charging_voltage", 0)
                if (maxCurrentUa > 0 && maxVoltageUv > 0) {
                    watts = (maxCurrentUa.toLong() * maxVoltageUv.toLong()) / 1_000_000_000_000f
                }
            }
        } catch (_: Throwable) {
        }

        wattsLabel = if (watts >= 0.5f) {
            String.format(Locale.US, "%.1f W", watts)
        } else {
            "Charging"
        }
        levelLabel = if (levelPct >= 0) "$levelPct%" else ""
    }
}
