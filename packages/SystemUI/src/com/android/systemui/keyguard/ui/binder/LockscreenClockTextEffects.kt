/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.binder

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import kotlinx.coroutines.DisposableHandle

/**
 * Live lockscreen clock styling & text effects (HyperOS / Graffiti / Flux-inspired styles,
 * frosted glass text shader, custom/wallpaper gradient, drop shadow, tilt angle, horizontal
 * offset, wallpaper auto-accent and charging wobble animation) applied cleanly to Android 17
 * ClockController views without requiring SystemUI restart.
 */
object LockscreenClockTextEffects {

    const val KEY_STYLE = "custom_ls_clock_style"               // 0=Stock, 1=HyperOS, 2=Graffiti, 3=Flux
    const val KEY_GLASS = "custom_ls_clock_glass"               // 0=off, 1=on
    const val KEY_SHADOW = "custom_ls_clock_shadow"             // 0=off, 1=on
    const val KEY_TILT = "custom_ls_clock_tilt"                 // -12..12 degrees
    const val KEY_OFFSET_X = "custom_ls_clock_offset_x"         // -40..40 dp
    const val KEY_GRADIENT = "custom_ls_clock_gradient"         // 0=off, 1=wallpaper auto, 2=sunset, 3=ocean, 4=aurora
    const val KEY_AUTO_COLOR = "custom_ls_clock_auto_color"     // 0=off, 1=on
    const val KEY_CHARGING_WOBBLE = "custom_ls_clock_charging_wobble" // 0=off, 1=on
    const val KEY_DEPTH_CLOCK = "custom_ls_depth_clock"         // Settings.Secure: 0=off, 1=on
    const val KEY_AOD_MORPH = "custom_aod_morph_transition"     // Settings.Secure: 0=off, 1=on (default 1)

    private const val STYLE_STOCK = 0
    private const val STYLE_HYPEROS = 1
    private const val STYLE_GRAFFITI = 2
    private const val STYLE_FLUX = 3

    private const val GRADIENT_OFF = 0
    private const val GRADIENT_WALLPAPER = 1
    private const val GRADIENT_SUNSET = 2
    private const val GRADIENT_OCEAN = 3
    private const val GRADIENT_AURORA = 4

    private const val WOBBLE_TAG_KEY = 0x5C010C01
    private const val ORIG_COLOR_TAG_KEY = 0x5C010C02

    data class Config(
        val style: Int,
        val glass: Boolean,
        val shadow: Boolean,
        val tiltDeg: Int,
        val offsetXDp: Int,
        val gradientMode: Int,
        val autoWallpaperColor: Boolean,
        val chargingWobble: Boolean,
        val depthClock3d: Boolean,
    )

    fun readConfig(context: Context): Config {
        val cr = context.contentResolver
        val style = Settings.System.getIntForUser(cr, KEY_STYLE, STYLE_STOCK, UserHandle.USER_CURRENT)
            .coerceIn(STYLE_STOCK, STYLE_FLUX)
        val glass = Settings.System.getIntForUser(cr, KEY_GLASS, 0, UserHandle.USER_CURRENT) == 1
        val shadow = Settings.System.getIntForUser(cr, KEY_SHADOW, 0, UserHandle.USER_CURRENT) == 1
        val tilt = Settings.System.getIntForUser(cr, KEY_TILT, 0, UserHandle.USER_CURRENT)
            .coerceIn(-12, 12)
        val offsetX = Settings.System.getIntForUser(cr, KEY_OFFSET_X, 0, UserHandle.USER_CURRENT)
            .coerceIn(-40, 40)
        val gradient = Settings.System.getIntForUser(cr, KEY_GRADIENT, GRADIENT_OFF, UserHandle.USER_CURRENT)
            .coerceIn(GRADIENT_OFF, GRADIENT_AURORA)
        val autoColor = Settings.System.getIntForUser(cr, KEY_AUTO_COLOR, 0, UserHandle.USER_CURRENT) == 1
        val wobble = Settings.System.getIntForUser(cr, KEY_CHARGING_WOBBLE, 0, UserHandle.USER_CURRENT) == 1
        val depthClock3d = Settings.Secure.getIntForUser(cr, KEY_DEPTH_CLOCK, 0, UserHandle.USER_CURRENT) == 1
        return Config(style, glass, shadow, tilt, offsetX, gradient, autoColor, wobble, depthClock3d)
    }

    fun observe(context: Context, onChanged: () -> Unit): DisposableHandle {
        val cr = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChanged()
            }
        }
        listOf(
            KEY_STYLE,
            KEY_GLASS,
            KEY_SHADOW,
            KEY_TILT,
            KEY_OFFSET_X,
            KEY_GRADIENT,
            KEY_AUTO_COLOR,
            KEY_CHARGING_WOBBLE,
        ).forEach { key ->
            try {
                cr.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
            } catch (_: Exception) {}
        }
        try {
            cr.registerContentObserver(
                Settings.Secure.getUriFor(KEY_DEPTH_CLOCK),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        } catch (_: Exception) {}
        return DisposableHandle {
            try {
                cr.unregisterContentObserver(observer)
            } catch (_: Exception) {}
        }
    }

    /**
     * CustomOS #10: Observes screen wake transitions from AOD/Doze to Lockscreen and invokes
     * [onWakeToLockscreen] on the main thread when `custom_aod_morph_transition == 1`.
     */
    fun observeAodWakeMorph(context: Context, onWakeToLockscreen: () -> Unit): DisposableHandle {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent?) {
                if (Intent.ACTION_SCREEN_ON != intent?.action) return
                val enabled = runCatching {
                    Settings.Secure.getIntForUser(
                        ctx.contentResolver,
                        KEY_AOD_MORPH,
                        1,
                        UserHandle.USER_CURRENT,
                    ) == 1
                }.getOrDefault(true)
                if (!enabled) return
                val km = ctx.getSystemService(KeyguardManager::class.java)
                if (km != null && km.isKeyguardLocked) {
                    onWakeToLockscreen()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        try {
            context.registerReceiver(receiver, filter)
        } catch (_: Exception) {}
        return DisposableHandle {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {}
        }
    }

    /**
     * Applies a smooth elastic scale (0.92f -> 1.0f) and subtle vertical glide (18dp -> 0dp)
     * to the active lockscreen clock views as the device wakes from AOD/Doze to Lockscreen.
     */
    fun playAodToLockscreenMorph(context: Context, clock: ClockController?) {
        if (clock == null) return
        val cfg = readConfig(context)
        val density = context.resources.displayMetrics.density
        val glidePx = 18f * density
        val interpolator = OvershootInterpolator(1.05f)

        fun morphView(view: View, isLarge: Boolean) {
            if (view.visibility != View.VISIBLE) return
            val targetScaleX = when (cfg.style) {
                STYLE_HYPEROS -> if (isLarge) 0.90f else 0.96f
                STYLE_GRAFFITI -> if (isLarge) 1.06f else 1.02f
                STYLE_FLUX -> if (isLarge) 0.94f else 0.98f
                else -> 1f
            }
            val targetScaleY = when (cfg.style) {
                STYLE_HYPEROS -> if (isLarge) 1.08f else 1.03f
                STYLE_GRAFFITI -> if (isLarge) 1.04f else 1.01f
                STYLE_FLUX -> if (isLarge) 1.12f else 1.04f
                else -> 1f
            }
            view.animate().cancel()
            view.scaleX = targetScaleX * 0.92f
            view.scaleY = targetScaleY * 0.92f
            view.translationY = glidePx
            view.animate()
                .scaleX(targetScaleX)
                .scaleY(targetScaleY)
                .translationY(0f)
                .setDuration(420L)
                .setInterpolator(interpolator)
                .start()
        }

        clock.largeClock.layout.views.forEach { morphView(it, isLarge = true) }
        clock.smallClock.layout.views.forEach { morphView(it, isLarge = false) }
    }

    fun apply(context: Context, clock: ClockController?) {
        if (clock == null) return
        val cfg = readConfig(context)
        val density = context.resources.displayMetrics.density
        val isCharging = cfg.chargingWobble && isDeviceCharging(context)
        val wallpaperPalette = if (cfg.gradientMode == GRADIENT_WALLPAPER || cfg.autoWallpaperColor) {
            extractWallpaperColors(context)
        } else {
            null
        }
        clock.largeClock.layout.views.forEach {
            applyToView(it, cfg, density, isLarge = true, isCharging = isCharging, wallpaperPalette = wallpaperPalette)
        }
        clock.smallClock.layout.views.forEach {
            applyToView(it, cfg, density, isLarge = false, isCharging = false, wallpaperPalette = wallpaperPalette)
        }
    }

    private fun isDeviceCharging(context: Context): Boolean {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        } catch (_: Exception) {
            false
        }
    }

    private fun extractWallpaperColors(context: Context): Pair<Int, Int>? {
        return try {
            val wm = WallpaperManager.getInstance(context)
            val colors = wm.getWallpaperColors(WallpaperManager.FLAG_LOCK)
                ?: wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?: return null
            val primary = colors.primaryColor.toArgb()
            val secondary = (colors.secondaryColor ?: colors.tertiaryColor ?: colors.primaryColor).toArgb()
            val pBright = brightenColor(primary, 0.28f)
            val sBright = brightenColor(secondary, 0.18f)
            Pair(pBright, sBright)
        } catch (_: Exception) {
            null
        }
    }

    private fun brightenColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * factor).toInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }

    private fun applyToView(
        view: View,
        cfg: Config,
        density: Float,
        isLarge: Boolean,
        isCharging: Boolean,
        wallpaperPalette: Pair<Int, Int>?,
    ) {
        val baseRotation = when {
            cfg.tiltDeg != 0 -> cfg.tiltDeg.toFloat()
            cfg.style == STYLE_GRAFFITI -> if (isLarge) -7f else -4f
            else -> 0f
        }
        val targetScaleX = when (cfg.style) {
            STYLE_HYPEROS -> if (isLarge) 0.90f else 0.96f
            STYLE_GRAFFITI -> if (isLarge) 1.06f else 1.02f
            STYLE_FLUX -> if (isLarge) 0.94f else 0.98f
            else -> 1f
        }
        val targetScaleY = when (cfg.style) {
            STYLE_HYPEROS -> if (isLarge) 1.08f else 1.03f
            STYLE_GRAFFITI -> if (isLarge) 1.04f else 1.01f
            STYLE_FLUX -> if (isLarge) 1.12f else 1.04f
            else -> 1f
        }
        view.translationX = if (isLarge) cfg.offsetXDp * density else 0f
        view.scaleX = targetScaleX
        view.scaleY = targetScaleY
        if (cfg.depthClock3d) {
            view.translationZ = (if (isLarge) 12f else 6f) * density
            view.outlineAmbientShadowColor = 0xAA000000.toInt()
            view.outlineSpotShadowColor = 0xCC000000.toInt()
        } else {
            view.translationZ = 0f
        }

        val existingAnim = view.getTag(WOBBLE_TAG_KEY) as? ObjectAnimator
        if (isCharging && isLarge) {
            if (existingAnim == null || !existingAnim.isRunning) {
                val wobble = ObjectAnimator.ofFloat(
                    view,
                    View.ROTATION,
                    baseRotation - 1.8f,
                    baseRotation + 1.8f,
                ).apply {
                    duration = 2200L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
                view.setTag(WOBBLE_TAG_KEY, wobble)
            }
        } else {
            existingAnim?.cancel()
            view.setTag(WOBBLE_TAG_KEY, null)
            view.rotation = baseRotation
        }

        applyTextEffectsRecursive(view, cfg, density, isLarge, wallpaperPalette)
    }

    private fun applyTextEffectsRecursive(
        view: View,
        cfg: Config,
        density: Float,
        isLarge: Boolean,
        wallpaperPalette: Pair<Int, Int>?,
    ) {
        if (view is TextView) {
            if (cfg.depthClock3d) {
                val radius = (if (isLarge) 18f else 12f) * density
                val dx = (if (cfg.style == STYLE_GRAFFITI) 3f else 0f) * density
                val dy = (if (isLarge) 8f else 5f) * density
                view.setShadowLayer(radius, dx, dy, 0xCC000000.toInt())
            } else if (cfg.shadow) {
                val radius = (if (cfg.style == STYLE_GRAFFITI) 14f else 10f) * density
                val dx = (if (cfg.style == STYLE_GRAFFITI) 3f else 0f) * density
                val dy = (if (cfg.style == STYLE_GRAFFITI) 6f else 4f) * density
                val shadowColor = if (cfg.style == STYLE_GRAFFITI) 0xCC000000.toInt() else 0x88000000.toInt()
                view.setShadowLayer(radius, dx, dy, shadowColor)
            } else {
                view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }

            if (cfg.autoWallpaperColor && cfg.gradientMode == GRADIENT_OFF && wallpaperPalette != null) {
                if (view.getTag(ORIG_COLOR_TAG_KEY) == null) {
                    view.setTag(ORIG_COLOR_TAG_KEY, view.currentTextColor)
                }
                view.setTextColor(wallpaperPalette.first)
            } else {
                val origColor = view.getTag(ORIG_COLOR_TAG_KEY) as? Int
                if (origColor != null) {
                    view.setTextColor(origColor)
                    view.setTag(ORIG_COLOR_TAG_KEY, null)
                }
            }

            val h = maxOf(view.height.toFloat(), view.textSize * 1.4f, 64f * density)
            when {
                cfg.gradientMode != GRADIENT_OFF -> {
                    val (cStart, cEnd) = when (cfg.gradientMode) {
                        GRADIENT_WALLPAPER -> wallpaperPalette ?: Pair(0xFFFFFFFF.toInt(), 0xFFB0C4FF.toInt())
                        GRADIENT_SUNSET -> Pair(0xFFFFB86C.toInt(), 0xFFFF5577.toInt())
                        GRADIENT_OCEAN -> Pair(0xFF7CE8FF.toInt(), 0xFF4D80FF.toInt())
                        GRADIENT_AURORA -> Pair(0xFF69F0AE.toInt(), 0xFFAB7BFF.toInt())
                        else -> Pair(view.currentTextColor, view.currentTextColor)
                    }
                    view.paint.shader = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(cStart, cEnd),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    view.invalidate()
                }
                cfg.glass -> {
                    val base = view.currentTextColor
                    val top = Color.argb(
                        245,
                        minOf(255, Color.red(base) + 45),
                        minOf(255, Color.green(base) + 45),
                        minOf(255, Color.blue(base) + 45),
                    )
                    val mid = Color.argb(155, Color.red(base), Color.green(base), Color.blue(base))
                    val bot = Color.argb(220, Color.red(base), Color.green(base), Color.blue(base))
                    view.paint.shader = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(top, mid, bot),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    view.invalidate()
                }
                view.paint.shader != null -> {
                    view.paint.shader = null
                    view.invalidate()
                }
            }

            view.letterSpacing = when {
                cfg.style == STYLE_HYPEROS && isLarge -> -0.04f
                cfg.style == STYLE_FLUX && isLarge -> -0.06f
                cfg.style == STYLE_GRAFFITI && isLarge -> 0.03f
                else -> 0f
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyTextEffectsRecursive(view.getChildAt(i), cfg, density, isLarge, wallpaperPalette)
            }
        }
    }
}
