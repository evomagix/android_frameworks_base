package com.android.systemui.keyguard.ui.binder

import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import kotlinx.coroutines.DisposableHandle

/**
 * Live MistOS-inspired lockscreen clock styling & text effects (HyperOS / Graffiti styles,
 * frosted glass text shader, drop shadow and tilt angle) applied cleanly to Android 17
 * ClockController views without requiring SystemUI restart.
 */
object LockscreenClockTextEffects {

    const val KEY_STYLE = "custom_ls_clock_style"     // 0=Stock, 1=HyperOS, 2=Graffiti
    const val KEY_GLASS = "custom_ls_clock_glass"     // 0=off, 1=on
    const val KEY_SHADOW = "custom_ls_clock_shadow"   // 0=off, 1=on
    const val KEY_TILT = "custom_ls_clock_tilt"       // -12..12 degrees

    private const val STYLE_STOCK = 0
    private const val STYLE_HYPEROS = 1
    private const val STYLE_GRAFFITI = 2

    data class Config(
        val style: Int,
        val glass: Boolean,
        val shadow: Boolean,
        val tiltDeg: Int,
    )

    fun readConfig(context: Context): Config {
        val cr = context.contentResolver
        val style = Settings.System.getIntForUser(cr, KEY_STYLE, STYLE_STOCK, UserHandle.USER_CURRENT)
            .coerceIn(STYLE_STOCK, STYLE_GRAFFITI)
        val glass = Settings.System.getIntForUser(cr, KEY_GLASS, 0, UserHandle.USER_CURRENT) == 1
        val shadow = Settings.System.getIntForUser(cr, KEY_SHADOW, 0, UserHandle.USER_CURRENT) == 1
        val tilt = Settings.System.getIntForUser(cr, KEY_TILT, 0, UserHandle.USER_CURRENT)
            .coerceIn(-12, 12)
        return Config(style, glass, shadow, tilt)
    }

    fun observe(context: Context, onChanged: () -> Unit): DisposableHandle {
        val cr = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChanged()
            }
        }
        listOf(KEY_STYLE, KEY_GLASS, KEY_SHADOW, KEY_TILT).forEach { key ->
            try {
                cr.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
            } catch (_: Exception) {}
        }
        return DisposableHandle {
            try {
                cr.unregisterContentObserver(observer)
            } catch (_: Exception) {}
        }
    }

    fun apply(context: Context, clock: ClockController?) {
        if (clock == null) return
        val cfg = readConfig(context)
        val density = context.resources.displayMetrics.density
        clock.largeClock.layout.views.forEach { applyToView(it, cfg, density, isLarge = true) }
        clock.smallClock.layout.views.forEach { applyToView(it, cfg, density, isLarge = false) }
    }

    private fun applyToView(view: View, cfg: Config, density: Float, isLarge: Boolean) {
        val baseRotation = when {
            cfg.tiltDeg != 0 -> cfg.tiltDeg.toFloat()
            cfg.style == STYLE_GRAFFITI -> if (isLarge) -7f else -4f
            else -> 0f
        }
        val targetScaleX = when (cfg.style) {
            STYLE_HYPEROS -> if (isLarge) 0.90f else 0.96f
            STYLE_GRAFFITI -> if (isLarge) 1.06f else 1.02f
            else -> 1f
        }
        val targetScaleY = when (cfg.style) {
            STYLE_HYPEROS -> if (isLarge) 1.08f else 1.03f
            STYLE_GRAFFITI -> if (isLarge) 1.04f else 1.01f
            else -> 1f
        }
        view.rotation = baseRotation
        view.scaleX = targetScaleX
        view.scaleY = targetScaleY

        applyTextEffectsRecursive(view, cfg, density, isLarge)
    }

    private fun applyTextEffectsRecursive(view: View, cfg: Config, density: Float, isLarge: Boolean) {
        if (view is TextView) {
            val wantShadow = cfg.shadow || cfg.style != STYLE_STOCK
            if (wantShadow) {
                val radius = (if (cfg.style == STYLE_GRAFFITI) 14f else 10f) * density
                val dx = (if (cfg.style == STYLE_GRAFFITI) 3f else 0f) * density
                val dy = (if (cfg.style == STYLE_GRAFFITI) 6f else 4f) * density
                val shadowColor = if (cfg.style == STYLE_GRAFFITI) 0xCC000000.toInt() else 0x88000000.toInt()
                view.setShadowLayer(radius, dx, dy, shadowColor)
            } else {
                view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }

            if (cfg.glass) {
                val h = maxOf(view.height.toFloat(), view.textSize * 1.4f, 64f * density)
                val base = view.currentTextColor
                val top = Color.argb(245,
                    minOf(255, Color.red(base) + 45),
                    minOf(255, Color.green(base) + 45),
                    minOf(255, Color.blue(base) + 45))
                val mid = Color.argb(155, Color.red(base), Color.green(base), Color.blue(base))
                val bot = Color.argb(220, Color.red(base), Color.green(base), Color.blue(base))
                view.paint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(top, mid, bot),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
                view.invalidate()
            } else if (view.paint.shader != null) {
                view.paint.shader = null
                view.invalidate()
            }
            if (cfg.style == STYLE_HYPEROS && isLarge) {
                view.letterSpacing = -0.04f
            } else if (cfg.style == STYLE_GRAFFITI && isLarge) {
                view.letterSpacing = 0.03f
            } else {
                view.letterSpacing = 0f
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyTextEffectsRecursive(view.getChildAt(i), cfg, density, isLarge)
            }
        }
    }
}
