/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.custom

import android.app.KeyguardManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.ColorDisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * CustomOS #10:
 * 1) Lockscreen Focus Ring (custom_ls_focus_ring, default 0): minimalist circular usage ring
 *    showing today's screen-on usage vs daily goal (green < 60%, amber 60-90%, red > 90%).
 *    Queries UsageStatsManager strictly off the main thread.
 * 2) Gradual Night Grayscale (custom_night_zen_grayscale, default 0): gently ramps down display
 *    saturation starting at 22:30 (75% -> 50% -> 25% -> 0% grayscale) via ColorDisplayManager.
 */
class CustomFocusRingController(
    private val context: Context,
    private val onRedrawRequested: Runnable,
) {
    companion object {
        private const val TAG = "CustomFocusRing"
        const val KEY_FOCUS_RING = "custom_ls_focus_ring"
        const val KEY_FOCUS_RING_GOAL_MIN = "custom_ls_focus_ring_goal_min"
        const val KEY_NIGHT_GRAYSCALE = "custom_night_zen_grayscale"

        private const val DEFAULT_GOAL_MINUTES = 240 // 4 hours
        private const val USAGE_REFRESH_MIN_INTERVAL_MS = 120_000L // 2 minutes
        private const val GRAYSCALE_CHECK_INTERVAL_MS = 300_000L // 5 minutes

        private const val COLOR_GREEN = 0xFF66BB6A.toInt()
        private const val COLOR_AMBER = 0xFFFFB74D.toInt()
        private const val COLOR_RED = 0xFFEF5350.toInt()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var focusRingEnabled = false
    private var focusGoalMinutes = DEFAULT_GOAL_MINUTES
    private var nightGrayscaleEnabled = false

    @Volatile
    private var todayUsageMs: Long = 0L
    private var lastUsageQueryUptimeMs: Long = 0L
    private var appliedGrayscaleLevel: Int = 100
    private var weModifiedSaturation = false
    private var attached = false

    private val density = context.resources.displayMetrics.density
    private val ringRect = RectF()

    private val backingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x66000000
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        color = 0x38FFFFFF
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        color = COLOR_GREEN
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF5FFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 10.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val nightCheckRunnable = object : Runnable {
        override fun run() {
            if (!attached) return
            evaluateNightGrayscale()
            if (nightGrayscaleEnabled) {
                mainHandler.postDelayed(this, GRAYSCALE_CHECK_INTERVAL_MS)
            }
        }
    }

    fun attach() {
        attached = true
        reloadSettings()
    }

    fun detach() {
        attached = false
        mainHandler.removeCallbacks(nightCheckRunnable)
        if (weModifiedSaturation && !nightGrayscaleEnabled) {
            applySaturation(100)
            weModifiedSaturation = false
        }
    }

    fun reloadSettings() {
        val cr = context.contentResolver
        focusRingEnabled = runCatching {
            Settings.Secure.getIntForUser(cr, KEY_FOCUS_RING, 0, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(false)
        focusGoalMinutes = runCatching {
            Settings.Secure.getIntForUser(
                cr, KEY_FOCUS_RING_GOAL_MIN, DEFAULT_GOAL_MINUTES, UserHandle.USER_CURRENT
            ).coerceIn(30, 720)
        }.getOrDefault(DEFAULT_GOAL_MINUTES)
        nightGrayscaleEnabled = runCatching {
            Settings.Secure.getIntForUser(cr, KEY_NIGHT_GRAYSCALE, 0, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(false)

        if (focusRingEnabled) {
            refreshUsageAsync(force = true)
        }

        mainHandler.removeCallbacks(nightCheckRunnable)
        if (nightGrayscaleEnabled) {
            evaluateNightGrayscale()
            if (attached) {
                mainHandler.postDelayed(nightCheckRunnable, GRAYSCALE_CHECK_INTERVAL_MS)
            }
        } else if (weModifiedSaturation) {
            applySaturation(100)
            weModifiedSaturation = false
        }
    }

    fun onScreenOn() {
        if (focusRingEnabled) {
            refreshUsageAsync(force = false)
        }
        if (nightGrayscaleEnabled) {
            evaluateNightGrayscale()
        }
    }

    fun shouldDrawFocusRing(): Boolean {
        if (!focusRingEnabled) return false
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) return false
        val km = context.getSystemService(KeyguardManager::class.java)
        return km != null && km.isKeyguardLocked
    }

    fun drawFocusRing(canvas: Canvas, viewWidth: Int, topInsetPx: Int) {
        if (!shouldDrawFocusRing() || viewWidth <= 0) return

        val diameter = 46f * density
        val radius = diameter * 0.5f
        val marginRight = 16f * density
        val cx = viewWidth - marginRight - radius
        val cy = topInsetPx + (14f * density) + radius

        val goalMs = focusGoalMinutes.toLong() * 60_000L
        val ratio = if (goalMs > 0L) (todayUsageMs.toFloat() / goalMs.toFloat()) else 0f
        val clampedSweep = min(360f, ratio.coerceAtLeast(0f) * 360f)

        progressPaint.color = when {
            ratio < 0.60f -> COLOR_GREEN
            ratio <= 0.90f -> COLOR_AMBER
            else -> COLOR_RED
        }

        canvas.drawCircle(cx, cy, radius, backingPaint)

        val ringInset = 4f * density
        ringRect.set(
            cx - radius + ringInset,
            cy - radius + ringInset,
            cx + radius - ringInset,
            cy + radius - ringInset,
        )
        canvas.drawArc(ringRect, 0f, 360f, false, trackPaint)
        if (clampedSweep > 1f) {
            canvas.drawArc(ringRect, -90f, clampedSweep, false, progressPaint)
        }

        val label = formatUsageShort(todayUsageMs)
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, cx, textY, textPaint)
    }

    private fun formatUsageShort(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(0L)
        return if (totalMin >= 60L) {
            val hours = totalMin / 60.0
            String.format(Locale.US, "%.1fh", hours)
        } else {
            "${totalMin}m"
        }
    }

    private fun refreshUsageAsync(force: Boolean) {
        val nowUptime = SystemClock.uptimeMillis()
        if (!force && (nowUptime - lastUsageQueryUptimeMs) < USAGE_REFRESH_MIN_INTERVAL_MS) {
            return
        }
        lastUsageQueryUptimeMs = nowUptime

        bgExecutor.execute {
            val totalMs = queryTodayForegroundUsageMs()
            todayUsageMs = totalMs
            mainHandler.post {
                if (attached) {
                    onRedrawRequested.run()
                }
            }
        }
    }

    private fun queryTodayForegroundUsageMs(): Long {
        return runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return 0L
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val start = cal.timeInMillis
            val end = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end)
            if (stats.isNullOrEmpty()) return 0L
            var sum = 0L
            for (stat in stats) {
                val fg = stat.totalTimeInForeground
                if (fg > 0L) {
                    sum += fg
                }
            }
            sum
        }.getOrElse {
            Log.w(TAG, "Failed to query UsageStatsManager", it)
            todayUsageMs
        }
    }

    private fun evaluateNightGrayscale() {
        if (!nightGrayscaleEnabled) {
            if (weModifiedSaturation) {
                applySaturation(100)
                weModifiedSaturation = false
            }
            return
        }

        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val minuteOfDay = hour * 60 + minute

        // Gradual ramp starting at 22:30 (1350) until 06:00 (360)
        val targetLevel = when {
            minuteOfDay in 1350..1364 -> 75 // 22:30 - 22:44
            minuteOfDay in 1365..1379 -> 50 // 22:45 - 22:59
            minuteOfDay in 1380..1394 -> 25 // 23:00 - 23:14
            minuteOfDay >= 1395 || minuteOfDay < 360 -> 0 // 23:15 - 05:59
            else -> 100
        }

        if (targetLevel < 100) {
            if (!weModifiedSaturation || appliedGrayscaleLevel != targetLevel) {
                applySaturation(targetLevel)
                weModifiedSaturation = true
            }
        } else if (weModifiedSaturation) {
            applySaturation(100)
            weModifiedSaturation = false
        }
    }

    private fun applySaturation(level: Int) {
        val clamped = level.coerceIn(0, 100)
        appliedGrayscaleLevel = clamped
        val cdmApplied = runCatching {
            val cdm = context.getSystemService(ColorDisplayManager::class.java)
            if (cdm != null) {
                cdm.setSaturationLevel(clamped)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        if (!cdmApplied) {
            runCatching {
                val cr = context.contentResolver
                val enableMono = clamped == 0
                Settings.Secure.putIntForUser(
                    cr,
                    Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED,
                    if (enableMono) 1 else 0,
                    UserHandle.USER_CURRENT,
                )
                if (enableMono) {
                    Settings.Secure.putIntForUser(
                        cr,
                        Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER,
                        0, // DALTONIZER_SIMULATE_MONOCHROMACY
                        UserHandle.USER_CURRENT,
                    )
                }
            }.onFailure {
                Log.w(TAG, "Failed to apply night grayscale fallback", it)
            }
        }
    }
}
