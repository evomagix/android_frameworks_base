/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.UserHandle
import android.provider.Settings
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import java.util.Locale
import kotlin.math.roundToInt

/**
 * CustomOS #18: Live Wattage & Temp Pill on Lockscreen/AOD (custom_ls_wattage_pill, default 1).
 * Renders a crisp color-coded pill ("27W · 36°C" or "Bypass · 34°C") inline in
 * KeyguardIndicationTextView so it works seamlessly on both Lockscreen and AOD.
 */
object CustomWattagePillHelper {
    const val KEY_WATTAGE_PILL = "custom_ls_wattage_pill"
    const val KEY_BYPASS_MANUAL = "custom_bypass_charging"
    const val KEY_BYPASS_GAME = "custom_bypass_charging_game_active"

    private const val COLOR_NORMAL_BLUE = 0xFF4FC3F7.toInt()
    private const val COLOR_FAST_GREEN = 0xFF66BB6A.toInt()
    private const val COLOR_TURBO_GOLD = 0xFFFFD54F.toInt()
    private const val COLOR_BYPASS_PURPLE = 0xFFCE93D8.toInt()

    @JvmStatic
    fun isPillEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_WATTAGE_PILL,
                1,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(true)
    }

    @JvmStatic
    fun isBypassChargingActive(context: Context): Boolean {
        val cr = context.contentResolver
        val manual = runCatching {
            Settings.Secure.getIntForUser(cr, KEY_BYPASS_MANUAL, 0, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(false)
        if (manual) return true
        return runCatching {
            Settings.Secure.getIntForUser(cr, KEY_BYPASS_GAME, 0, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(false)
    }

    @JvmStatic
    fun appendPillToIndication(
        context: Context,
        base: CharSequence?,
        watts: Double,
        tempTenths: Int,
        bypassActive: Boolean,
        isDozing: Boolean,
    ): CharSequence {
        val pill = buildPillSpan(context, watts, tempTenths, bypassActive, isDozing)
            ?: return base ?: ""
        if (base.isNullOrEmpty()) return pill
        return SpannableStringBuilder(base)
            .append("\n")
            .append(pill)
    }

    @JvmStatic
    fun buildPillSpan(
        context: Context,
        watts: Double,
        tempTenths: Int,
        bypassActive: Boolean,
        isDozing: Boolean,
    ): CharSequence? {
        val hasTemp = tempTenths in 1..899
        val tempStr = if (hasTemp) {
            val tempC = (tempTenths / 10.0).roundToInt()
            "${tempC}°C"
        } else {
            null
        }

        val accentColor: Int
        val label: String
        if (bypassActive) {
            accentColor = COLOR_BYPASS_PURPLE
            label = if (tempStr != null) "Bypass · $tempStr" else "Bypass"
        } else {
            val validWatts = watts >= 0.3 && watts < 200.0
            if (!validWatts && tempStr == null) return null
            accentColor = when {
                watts > 22.0 -> COLOR_TURBO_GOLD
                watts >= 12.0 -> COLOR_FAST_GREEN
                else -> COLOR_NORMAL_BLUE
            }
            val wattStr = when {
                !validWatts -> null
                watts >= 1.0 -> "${watts.roundToInt()}W"
                else -> String.format(Locale.US, "%.1fW", watts)
            }
            label = when {
                wattStr != null && tempStr != null -> "$wattStr · $tempStr"
                wattStr != null -> wattStr
                else -> tempStr!!
            }
        }

        val density = context.resources.displayMetrics.density
        val spannable = SpannableString(label)
        spannable.setSpan(
            WattagePillSpan(accentColor, density, isDozing),
            0,
            label.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return spannable
    }

    private class WattagePillSpan(
        private val accentColor: Int,
        density: Float,
        isDozing: Boolean,
    ) : ReplacementSpan() {
        private val hPad = 9f * density
        private val vPad = 2.5f * density
        private val borderWidth = 1f * density
        private val rect = RectF()

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (isDozing) 0x55000000 else 0x99121418.toInt()
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = borderWidth
            color = (0x88 shl 24) or (accentColor and 0x00FFFFFF)
        }
        private val textTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        override fun getSize(
            paint: Paint,
            text: CharSequence,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?,
        ): Int {
            val savedTf = paint.typeface
            paint.typeface = textTypeface
            val width = (paint.measureText(text, start, end) + hPad * 2f).roundToInt()
            if (fm != null) {
                val pfm = paint.fontMetricsInt
                val extra = (vPad + borderWidth).roundToInt()
                fm.ascent = pfm.ascent - extra
                fm.descent = pfm.descent + extra
                fm.top = pfm.top - extra
                fm.bottom = pfm.bottom + extra
            }
            paint.typeface = savedTf
            return width
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint,
        ) {
            val savedColor = paint.color
            val savedTf = paint.typeface
            paint.typeface = textTypeface
            val textW = paint.measureText(text, start, end)
            val fm = paint.fontMetrics
            val pillTop = y + fm.ascent - vPad
            val pillBottom = y + fm.descent + vPad
            rect.set(x, pillTop, x + textW + hPad * 2f, pillBottom)
            val radius = (pillBottom - pillTop) * 0.5f

            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            canvas.drawRoundRect(rect, radius, radius, borderPaint)

            paint.color = accentColor
            canvas.drawText(text, start, end, x + hPad, y.toFloat(), paint)

            paint.color = savedColor
            paint.typeface = savedTf
        }
    }
}
