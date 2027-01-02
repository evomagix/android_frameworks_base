/*
 * SPDX-FileCopyrightText: 2026 GDmio (BlueOS)
 * SPDX-FileCopyrightText: 2026 m89wppy (BlueOS)
 * SPDX-License-Identifier: Apache-2.0
 *
 * Part of BlueOS by m89wppy: https://github.com/m89wppy/BlueOS
 * Reusing this code (as it is, changed or renamed)? Keep this notice, copy NOTICE and say
 * "based on BlueOS by m89wppy" with the link in your project's description. See LICENSE.
 */

package com.android.systemui.custom

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.SizeF
import android.view.Choreographer
import android.view.Display
import com.android.wallpaper.weathereffects.graphics.WeatherEffect
import com.android.wallpaper.weathereffects.graphics.clouds.CloudsEffect
import com.android.wallpaper.weathereffects.graphics.clouds.CloudsEffectConfig
import com.android.wallpaper.weathereffects.graphics.fog.FogEffect
import com.android.wallpaper.weathereffects.graphics.fog.FogEffectConfig
import com.android.wallpaper.weathereffects.graphics.rain.RainEffect
import com.android.wallpaper.weathereffects.graphics.rain.RainEffectConfig
import com.android.wallpaper.weathereffects.graphics.snow.SnowEffect
import com.android.wallpaper.weathereffects.graphics.snow.SnowEffectConfig
import com.android.wallpaper.weathereffects.graphics.sun.SunEffect
import com.android.wallpaper.weathereffects.graphics.sun.SunEffectConfig
import java.util.Calendar
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import org.omnirom.omnijaws.client.OmniJawsClient

/**
 * Live weather effects drawn directly over the static ImageWallpaper using AOSP's Pixel
 * WeatherEffectsGraphicsLib shaders + BlueOS's AGSL sun light shafts & storm lightning flash,
 * driven automatically by OmniJaws (or manual preview mode).
 *
 * Battery-friendly: zero work when disabled, hidden, or screen off (AOD); 30 fps for rain/snow
 * and 15 fps for slow clouds/fog/sun.
 */
class BlueOSWallpaperWeather(
    private val context: Context,
    private val handler: Handler,
    private val render: (draw: (Canvas) -> Unit) -> Boolean,
    private val needBitmap: () -> Unit,
) : Choreographer.FrameCallback, OmniJawsClient.OmniJawsObserver {

    private val cr = context.contentResolver
    private val lock = Any()
    private val executor = Executor { handler.post(it) }
    private var choreographer: Choreographer? = null

    private var sharp: Bitmap? = null
    private var foreground: Bitmap? = null
    private var size = SizeF(0f, 0f)
    private var effect: WeatherEffect? = null
    private var plan: Plan? = null
    private var effectKind = NONE
    private var visible = false
    private var screenOn = true
    private var keyguardLocked = false
    private var running = false
    private var lastFrame = 0L
    private var t = 0f
    private var nextStrike = 4f
    private var strikeAt = -10f
    @Volatile private var calmAt = 0L

    private data class Plan(
        val kind: Int,
        val intensity: Float,
        val storm: Boolean = false,
        val shafts: Boolean = false,
    )

    val wanted: Boolean
        get() = Settings.Secure.getInt(cr, KEY_ENABLED, 0) != 0

    private val settingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            handler.post {
                if (wanted) {
                    OmniJawsClient.get().queryWeather(context)
                }
                update()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            val d = context.display ?: return
            if (id != d.displayId) return
            val on = d.state == Display.STATE_ON
            val locked = queryKeyguardLocked()
            val changed = (on != screenOn) || (locked != keyguardLocked)
            if (!changed) return
            screenOn = on
            val unlockedNow = keyguardLocked && !locked
            keyguardLocked = locked
            updateRunning()
            val hasSharp = synchronized(lock) { sharp != null }
            if (wanted && hasSharp && (unlockedNow || (!running && visible))) {
                render(::drawFrame)
            }
        }
    }

    private val keyguardReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            handler.post {
                val locked = when (action) {
                    Intent.ACTION_USER_PRESENT -> false
                    else -> queryKeyguardLocked()
                }
                if (locked == keyguardLocked) return@post
                keyguardLocked = locked
                updateRunning()
                val hasSharp = synchronized(lock) { sharp != null }
                if (wanted && hasSharp && !keyguardLocked && visible) {
                    render(::drawFrame)
                }
            }
        }
    }

    private fun queryKeyguardLocked(): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    override fun weatherUpdated() {
        handler.post {
            OmniJawsClient.get().queryWeather(context)
            update()
        }
    }

    override fun weatherError(errorReason: Int) {
        handler.post { update() }
    }

    fun attach() {
        for (key in listOf(KEY_ENABLED, KEY_MODE, KEY_STRENGTH)) {
            cr.registerContentObserver(Settings.Secure.getUriFor(key), false, settingsObserver)
        }
        OmniJawsClient.get().addObserver(context, this)
        context.getSystemService(DisplayManager::class.java)
            ?.registerDisplayListener(displayListener, handler)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        context.registerReceiver(keyguardReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        handler.post {
            keyguardLocked = queryKeyguardLocked()
            if (wanted) {
                OmniJawsClient.get().queryWeather(context)
            }
            update()
        }
    }

    fun detach() {
        runCatching { cr.unregisterContentObserver(settingsObserver) }
        runCatching { OmniJawsClient.get().removeObserver(context, this) }
        runCatching { context.unregisterReceiver(keyguardReceiver) }
        context.getSystemService(DisplayManager::class.java)
            ?.unregisterDisplayListener(displayListener)
        handler.post {
            visible = false
            setRunning(false)
            synchronized(lock) {
                releaseEffect()
                sharp = null
                foreground = null
            }
        }
    }

    fun setBitmap(picture: Bitmap, surfaceWidth: Int, surfaceHeight: Int) {
        val copy = try {
            picture.copy(Bitmap.Config.HARDWARE, false)
        } catch (_: Throwable) {
            null
        } ?: try {
            picture.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            null
        } ?: return
        synchronized(lock) {
            sharp = copy
            foreground = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8)
            size = SizeF(surfaceWidth.coerceAtLeast(1).toFloat(), surfaceHeight.coerceAtLeast(1).toFloat())
            releaseEffect()
        }
        handler.post { update() }
    }

    fun setSurfaceSize(surfaceWidth: Int, surfaceHeight: Int) {
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        synchronized(lock) {
            if (size.width.toInt() == surfaceWidth && size.height.toInt() == surfaceHeight) return
            size = SizeF(surfaceWidth.toFloat(), surfaceHeight.toFloat())
            releaseEffect()
        }
        handler.post { update() }
    }

    fun setVisible(v: Boolean) {
        handler.post {
            visible = v
            val locked = queryKeyguardLocked()
            val lockChanged = locked != keyguardLocked
            keyguardLocked = locked
            updateRunning()
            val hasSharp = synchronized(lock) { sharp != null }
            if (wanted && hasSharp && visible && !keyguardLocked && lockChanged) {
                render(::drawFrame)
            }
        }
    }

    fun busy() {
        calmAt = SystemClock.uptimeMillis() + CALM_MS
    }

    fun drawInto(canvas: Canvas): Boolean {
        synchronized(lock) {
            if (sharp == null || effect == null || !keyguardLocked) return false
            drawFrame(canvas)
            return true
        }
    }

    private fun isDaytime(info: OmniJawsClient.WeatherInfo): Boolean {
        val now = System.currentTimeMillis()
        if (info.sunrise > 0L && info.sunset > info.sunrise) {
            return now in info.sunrise..info.sunset
        }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour in 6..19
    }

    private fun currentPlan(): Plan? {
        if (!wanted) return null
        val strength = Settings.Secure.getInt(cr, KEY_STRENGTH, 75).coerceIn(10, 100) / 100f
        val mode = Settings.Secure.getInt(cr, KEY_MODE, MODE_AUTO)
        when (mode) {
            MODE_RAIN -> return Plan(RAIN, strength)
            MODE_STORM -> return Plan(RAIN, strength, storm = true)
            MODE_SNOW -> return Plan(SNOW, strength)
            MODE_FOG -> return Plan(FOG, strength)
            MODE_CLOUDS -> return Plan(CLOUDS, strength * 0.85f, shafts = true)
            MODE_SUN -> return Plan(SUN, strength)
        }
        val info = OmniJawsClient.get().weatherInfo ?: return null
        val day = isDaytime(info)
        return when (info.conditionCode) {
            // Thunderstorms / severe storms
            0, 1, 2, 3, 4, 37, 38, 39, 45, 47 -> Plan(RAIN, strength, storm = true)
            // Drizzle / rain / showers
            8, 9, 10, 35 -> Plan(RAIN, strength * 0.6f)
            11, 12, 40 -> Plan(RAIN, strength)
            // Snow / sleet / flurries / blizzard
            5, 6, 7, 13, 14, 17, 18, 42, 46 -> Plan(SNOW, strength * 0.7f)
            15, 16, 41, 43 -> Plan(SNOW, strength)
            // Fog / haze / smoke / dust
            19, 20, 21, 22 -> Plan(FOG, strength)
            // Cloudy / partly cloudy
            26, 27, 28 -> Plan(CLOUDS, strength)
            29, 30, 44 -> Plan(CLOUDS, strength * 0.55f, shafts = day)
            // Sunny / clear day
            32, 34, 36 -> if (day) Plan(SUN, strength) else null
            else -> null
        }
    }

    private fun update() {
        if (!wanted) {
            val had = synchronized(lock) {
                if (sharp == null) return@synchronized false
                releaseEffect()
                plan = null
                true
            }
            if (!had) return
            setRunning(false)
            render(::drawFrame)
            synchronized(lock) {
                sharp = null
                foreground = null
            }
            return
        }
        val src = synchronized(lock) { sharp }
        if (src == null) {
            needBitmap()
            return
        }
        val p = currentPlan()
        synchronized(lock) {
            plan = p
            if (p == null) {
                releaseEffect()
            } else {
                if (effect == null || effectKind != p.kind) {
                    releaseEffect()
                    val fg = foreground ?: return@synchronized
                    effect = create(p.kind, src, fg)
                    effectKind = p.kind
                }
                effect?.setIntensity(p.intensity)
            }
        }
        updateRunning()
        if (!running) render(::drawFrame)
    }

    private fun create(kind: Int, bg: Bitmap, fg: Bitmap): WeatherEffect? = try {
        val a = context.assets
        val d = context.resources.displayMetrics.density
        when (kind) {
            RAIN -> RainEffect(
                rainConfig = RainEffectConfig(a, d),
                foreground = fg,
                background = bg,
                intensity = 0f,
                initialSurfaceSize = size,
                mainExecutor = executor,
                isPanAndZoomInExtendedWallpaperEffectsEnabled = false,
            )
            SNOW -> SnowEffect(
                snowConfig = SnowEffectConfig(a, d),
                foreground = fg,
                background = bg,
                intensity = 0f,
                initialSurfaceSize = size,
                mainExecutor = executor,
                isPanAndZoomInExtendedWallpaperEffectsEnabled = false,
            )
            FOG -> FogEffect(
                fogConfig = FogEffectConfig(a, d),
                foreground = fg,
                background = bg,
                intensity = 0f,
                initialSurfaceSize = size,
                isPanAndZoomInExtendedWallpaperEffectsEnabled = false,
            )
            CLOUDS -> CloudsEffect(
                cloudsConfig = CloudsEffectConfig(a, d),
                foreground = fg,
                background = bg,
                intensity = 0f,
                initialSurfaceSize = size,
                isPanAndZoomInExtendedWallpaperEffectsEnabled = false,
            )
            SUN -> SunEffect(
                sunConfig = SunEffectConfig(a, d),
                foreground = fg,
                background = bg,
                intensity = 0f,
                initialSurfaceSize = size,
                isPanAndZoomInExtendedWallpaperEffectsEnabled = false,
            )
            else -> null
        }
    } catch (e: Throwable) {
        Log.w(TAG, "weather effect $kind failed", e)
        null
    }

    private fun releaseEffect() {
        effect?.release()
        effect = null
        effectKind = NONE
    }

    private fun updateRunning() {
        val busy = synchronized(lock) { effect != null }
        setRunning(visible && screenOn && keyguardLocked && busy)
    }

    private fun setRunning(want: Boolean) {
        if (want == running) return
        running = want
        val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
        if (want) {
            lastFrame = 0L
            c.postFrameCallback(this)
        } else {
            c.removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val c = choreographer ?: return
        val paceMs = synchronized(lock) {
            when (effectKind) {
                RAIN, SNOW -> FRAME_MS_FAST
                else -> FRAME_MS_SLOW
            }
        }
        val dtMs = if (lastFrame == 0L) 0L else (frameTimeNanos - lastFrame) / 1_000_000L
        if (lastFrame != 0L && dtMs < paceMs) {
            c.postFrameCallback(this)
            return
        }
        lastFrame = frameTimeNanos
        val stepMs = dtMs.coerceIn(1L, 100L)
        t += stepMs / 1000f
        synchronized(lock) {
            effect?.update(stepMs, frameTimeNanos)
        }
        if (!render(::drawFrame)) {
            running = false
            return
        }
        c.postFrameCallback(this)
    }

    private val dst = Rect()
    private val paint = Paint()
    private val picPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun drawFrame(canvas: Canvas) = synchronized(lock) {
        val cur = sharp ?: return@synchronized
        val w = canvas.width
        val h = canvas.height
        dst.set(0, 0, w, h)
        val e = effect
        if (e == null || !keyguardLocked) {
            canvas.drawBitmap(cur, null, dst, picPaint)
            return@synchronized
        }
        e.draw(canvas)
        plan?.let { p ->
            if (p.shafts) shafts(canvas, w.toFloat(), h.toFloat(), p.intensity / 0.55f)
            if (p.storm) flash(canvas, w.toFloat(), h.toFloat(), p.intensity)
        }
    }

    private val shaftShader by lazy { RuntimeShader(SHAFTS) }
    private val shaftPaint by lazy { Paint().apply { shader = shaftShader; blendMode = BlendMode.SCREEN } }

    private fun shafts(canvas: Canvas, w: Float, h: Float, amt: Float) {
        val occ = smooth(0.25f, 0.85f, 0.5f + 0.5f * sin(t * 2f * PI.toFloat() / 21f)) *
            (0.75f + 0.25f * sin(t * 0.37f))
        paint.color = Color.argb((occ * 0.14f * amt * 255).toInt().coerceIn(0, 255), 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, paint)
        shaftShader.setFloatUniform("uRes", w, h)
        shaftShader.setFloatUniform("uSun", w * 0.82f, h * 0.07f)
        shaftShader.setFloatUniform("uT", t)
        shaftShader.setFloatUniform("uOcc", occ)
        shaftShader.setFloatUniform("uAmt", amt.coerceIn(0f, 1.2f))
        shaftShader.setFloatUniform("uColor", 1.0f, 0.92f, 0.75f)
        canvas.drawRect(0f, 0f, w, h, shaftPaint)
    }

    private fun flash(canvas: Canvas, w: Float, h: Float, amt: Float) {
        if (t > nextStrike) {
            strikeAt = t
            nextStrike = t + 5f + (Math.random() * 7).toFloat()
        }
        val d = t - strikeAt
        val f = exp(-((d - 0.05f) * (d - 0.05f)) / 0.0012f) * 0.9f +
            exp(-((d - 0.3f) * (d - 0.3f)) / 0.004f) * 0.6f +
            if (d > 0f && d < 1.2f) exp(-d * 3.5f) * 0.15f else 0f
        val a = (f * 0.55f * amt).coerceIn(0f, 0.8f)
        if (a < 0.01f) return
        paint.color = Color.argb((a * 255).toInt(), 214, 222, 255)
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val k = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return k * k * (3 - 2 * k)
    }

    companion object {
        private const val TAG = "BlueOSWallWeather"
        const val KEY_ENABLED = "custom_wallpaper_weather_enabled"
        const val KEY_MODE = "custom_wallpaper_weather_mode"
        const val KEY_STRENGTH = "custom_wallpaper_weather_strength"

        const val MODE_AUTO = 0
        const val MODE_RAIN = 1
        const val MODE_STORM = 2
        const val MODE_SNOW = 3
        const val MODE_FOG = 4
        const val MODE_CLOUDS = 5
        const val MODE_SUN = 6

        private const val NONE = 0
        private const val RAIN = 1
        private const val SNOW = 2
        private const val FOG = 3
        private const val CLOUDS = 4
        private const val SUN = 5

        private const val FRAME_MS_FAST = 32L
        private const val FRAME_MS_SLOW = 64L
        private const val CALM_MS = 600L

        private const val SHAFTS = """
            uniform float2 uRes; uniform float2 uSun; uniform float uT; uniform float uOcc; uniform float uAmt; uniform float3 uColor;
            float h1(float x) { return fract(sin(x * 127.1) * 43758.5453); }
            float n1(float x) { float i = floor(x); float f = fract(x); f = f * f * (3.0 - 2.0 * f); return mix(h1(i), h1(i + 1.0), f); }
            half4 main(float2 p) {
                float2 d = p - uSun;
                float r = length(d) / uRes.y;
                float a = atan(d.y, d.x);
                float rays = n1(a * 14.0 + uT * 0.15) * 0.6 + n1(a * 31.0 - uT * 0.1) * 0.4;
                rays = smoothstep(0.35, 1.0, rays);
                float s = rays * exp(-r * 2.8) * (0.12 + 1.0 * uOcc) * 0.5 + exp(-r * 9.0) * (1.0 - uOcc * 0.85) * 0.4;
                s = clamp(s * uAmt, 0.0, 1.0);
                return half4(half3(uColor) * s, s);
            }
        """
    }
}
