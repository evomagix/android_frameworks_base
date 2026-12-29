/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.wallpapers

import android.animation.ValueAnimator
import android.app.WallpaperColors
import android.app.WallpaperInfo
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder
import android.view.animation.DecelerateInterpolator
import androidx.annotation.DrawableRes
import com.android.compose.animation.scene.ObservableTransitionState
import com.android.systemui.biometrics.AuthController
import com.android.systemui.doze.util.getBurnInOffset
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.res.R
import com.android.systemui.scene.domain.interactor.SceneInteractor
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.statusbar.policy.BatteryController
import java.io.IOException
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Gold on the lock screen, green while charging and blue on the home screen. Unlocking sweeps from
 * the fingerprint sensor.
 */
class LightSweepWallpaper
@Inject
constructor(
    private val sceneInteractor: SceneInteractor,
    private val keyguardInteractor: KeyguardInteractor,
    private val authController: AuthController,
    private val batteryController: BatteryController,
) : WallpaperService() {

    // Unlocking keeps SystemUI's main thread busy, so the engine runs on its own.
    private val worker = HandlerThread(TAG, Process.THREAD_PRIORITY_DISPLAY)

    override fun onCreate() {
        super.onCreate()
        worker.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.quitSafely()
    }

    override fun onProvideEngineLooper(): Looper = worker.looper

    override fun onCreateEngine(): Engine = SweepEngine()

    private inner class SweepEngine : Engine() {
        private val handler = Handler(worker.looper)
        private val scope = CoroutineScope(SupervisorJob() + handler.asCoroutineDispatcher())
        private val shader = RuntimeShader(SHADER)
        private val paint = Paint().apply { shader = this@SweepEngine.shader }

        /** 0 on the lock screen, 1 on the home screen. */
        private val unlock = Sweep()
        private val charge = Sweep()
        /** 1 on the always-on display. */
        private val ambient = Sweep()

        private var home = false
        private var pictures = Pictures(0, 0)
        private var drawPending = false
        private val drawRunnable = Runnable { draw() }
        private val settleRunnable = Runnable { settle() }

        private val batteryCallback =
            object : BatteryController.BatteryStateChangeCallback {
                override fun onBatteryLevelChanged(
                    level: Int,
                    pluggedIn: Boolean,
                    charging: Boolean,
                ) {
                    handler.post {
                        setCharging(pluggedIn)
                        val target = if (pluggedIn) 1f else 0f
                        if (isVisible && unlock.value < 1f) charge.animateTo(target, CHARGE_MS)
                        else charge.snapTo(target)
                    }
                }
            }

        init {
            setShowForAllUsers(true)
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            if (isPreview) {
                scope.launch {
                    while (true) {
                        delay(PREVIEW_HOLD_MS)
                        if (isVisible) animateUnlock(toHome = unlock.target == 0f)
                    }
                }
                return
            }
            batteryController.addCallback(batteryCallback)
            scope.launch {
                var first = true
                sceneInteractor.transitionStateFlow
                    .map { it.headsHome() }
                    .distinctUntilChanged()
                    .collect {
                        home = it
                        retarget(animate = !first)
                        first = false
                    }
            }
            scope.launch {
                keyguardInteractor.dozeTimeTick.collect { if (ambient.value > 0f) draw() }
            }
        }

        override fun onDestroy() {
            batteryController.removeCallback(batteryCallback)
            scope.cancel()
            listOf(unlock, charge, ambient).forEach { it.cancel() }
            handler.removeCallbacksAndMessages(null)
            super.onDestroy()
        }

        override fun shouldZoomOutWallpaper() = true

        override fun onWallpaperFlagsChanged(which: Int) {
            retarget(animate = false)
            notifyColorsChanged()
        }

        override fun onComputeColors(): WallpaperColors {
            val color = if (wallpaperFlags == FLAG_LOCK) GOLD else BLUE
            return WallpaperColors(
                Color.valueOf(color),
                null,
                null,
                WallpaperColors.HINT_SUPPORTS_DARK_THEME,
            )
        }

        override fun onAmbientModeChanged(inAmbientMode: Boolean, animationDuration: Long) {
            ambient.animateTo(if (inAmbientMode) 1f else 0f, animationDuration)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            // Animators pause while an app covers the wallpaper.
            if (!visible) listOf(unlock, charge, ambient).forEach { it.finish() }
            invalidate()
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) = draw()

        private fun retarget(animate: Boolean) {
            if (isPreview) return
            val toHome =
                when (wallpaperFlags) {
                    FLAG_LOCK -> false
                    FLAG_SYSTEM -> true
                    else -> home
                }
            if (animate) animateUnlock(toHome)
            else unlock.snapTo(if (toHome) 1f else 0f)
        }

        private fun animateUnlock(toHome: Boolean) =
            if (toHome) unlock.animateTo(1f, UNLOCK_MS) else unlock.animateTo(0f, LOCK_MS)

        private fun invalidate() {
            if (drawPending) return
            drawPending = true
            handler.post(drawRunnable)
        }

        private fun draw() {
            drawPending = false
            handler.removeCallbacks(drawRunnable)
            val surface = surfaceHolder.surface
            val frame = surfaceHolder.surfaceFrame
            if (!surface.isValid || frame.isEmpty) return
            val width = frame.width()
            val height = frame.height()
            if (pictures.width != width || pictures.height != height) {
                pictures = Pictures(width, height)
            }

            val resources = (displayContext ?: this@LightSweepWallpaper).resources
            val gold =
                if (unlock.value < 1f && charge.value < 1f) {
                    pictures.get(resources, R.drawable.light_sweep_gold) ?: return
                } else null
            val green =
                if (unlock.value < 1f && charge.value > 0f) {
                    pictures.get(resources, R.drawable.light_sweep_green) ?: return
                } else null
            val blue =
                if (unlock.value > 0f) {
                    pictures.get(resources, R.drawable.light_sweep_blue) ?: return
                } else null
            // A picture the frame does not show still needs something bound.
            val any = gold ?: green ?: blue ?: return
            shader.setInputShader("rest", gold ?: any)
            shader.setInputShader("charging", green ?: any)
            shader.setInputShader("open", blue ?: any)

            val size = min(width, height).toFloat()
            val band = size * BAND
            val sensor = authController.udfpsLocation?.takeIf { height >= width }
            val x = sensor?.x?.toFloat() ?: (width / 2f)
            val y = sensor?.y?.toFloat() ?: (height * DEFAULT_ORIGIN_Y)
            setWave("unlockWave", "unlockGlow", unlock, x, y, width, height, band)
            setWave("chargeWave", "chargeGlow", charge, width / 2f, height.toFloat(), width, height, band)
            shader.setFloatUniform("band", band)
            shader.setFloatUniform("glowWidth", size * GLOW)
            shader.setFloatUniform("centre", width / 2f, height / 2f)
            shader.setFloatUniform("zoom", 1f + (1f - unlock.value) * LOCK_ZOOM)
            shader.setFloatUniform("ambient", ambient.value)
            val drift = (size * BURN_IN_DRIFT).toInt()
            shader.setFloatUniform(
                "drift",
                ambient.value * (getBurnInOffset(drift * 2, xAxis = true) - drift),
                ambient.value * (getBurnInOffset(drift * 2, xAxis = false) - drift),
            )

            try {
                val canvas = surface.lockHardwareCanvas()
                try {
                    canvas.drawPaint(paint)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Cannot draw", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Cannot draw", e)
            }
            handler.removeCallbacks(settleRunnable)
            handler.postDelayed(settleRunnable, SETTLE_MS)
        }

        private fun setWave(
            wave: String,
            glow: String,
            sweep: Sweep,
            x: Float,
            y: Float,
            width: Int,
            height: Int,
            band: Float,
        ) {
            val reach = hypot(max(x, width - x), max(y, height - y))
            shader.setFloatUniform(wave, x, y, sweep.value * (reach + 2 * band) - band)
            shader.setFloatUniform(glow, 4f * sweep.value * (1f - sweep.value))
        }

        private fun settle() {
            if (unlock.isRunning || charge.isRunning || isPreview) return
            if (unlock.value == 1f) {
                pictures = Pictures(0, 0)
            } else if (ambient.value == 0f && wallpaperFlags != FLAG_LOCK) {
                val resources = (displayContext ?: this@LightSweepWallpaper).resources
                pictures.get(resources, R.drawable.light_sweep_blue)
            }
        }

        private inner class Sweep {
            var value = 0f
                private set

            var target = 0f
                private set

            private var animator: ValueAnimator? = null
            val isRunning
                get() = animator?.isRunning == true

            fun snapTo(to: Float) {
                cancel()
                target = to
                if (value == to) return
                value = to
                invalidate()
            }

            fun animateTo(to: Float, fullDuration: Long) {
                if (target == to && (isRunning || value == to)) return
                if (fullDuration <= 0 || !isVisible) return snapTo(to)
                cancel()
                target = to
                animator =
                    ValueAnimator.ofFloat(value, to).apply {
                        duration = (fullDuration * abs(to - value)).toLong()
                        interpolator = DECELERATE
                        addUpdateListener {
                            value = it.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
            }

            fun finish() = snapTo(target)

            fun cancel() {
                animator?.cancel()
                animator = null
            }
        }
    }

    private class Pictures(val width: Int, val height: Int) {
        private val loaded = mutableMapOf<Int, Shader>()

        fun get(resources: Resources, @DrawableRes id: Int): Shader? =
            loaded[id] ?: load(resources, id)?.also { loaded[id] = it }

        private fun load(resources: Resources, @DrawableRes id: Int): Shader? {
            val bitmap =
                try {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resources, id)) {
                        decoder,
                        info,
                        _ ->
                        val scale = cover(info.size.width, info.size.height)
                        if (scale < 1f) {
                            decoder.setTargetSize(
                                ceil(info.size.width * scale).toInt(),
                                ceil(info.size.height * scale).toInt(),
                            )
                        }
                    }
                } catch (e: IOException) {
                    Log.e(TAG, "Cannot load the picture", e)
                    return null
                }
            val scale = cover(bitmap.width, bitmap.height)
            return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(
                            (width - bitmap.width * scale) / 2f,
                            (height - bitmap.height * scale) / 2f,
                        )
                    }
                )
            }
        }

        private fun cover(w: Int, h: Int) = max(width.toFloat() / w, height.toFloat() / h)
    }

    companion object {
        private const val TAG = "LightSweepWallpaper"

        private const val UNLOCK_MS = 600L
        private const val LOCK_MS = 400L
        private const val CHARGE_MS = 900L
        private const val PREVIEW_HOLD_MS = 2000L
        private const val SETTLE_MS = 1000L

        /** Fractions of the surface's short side. */
        private const val BAND = 0.32f
        private const val GLOW = 0.17f
        private const val BURN_IN_DRIFT = 0.01f

        private const val DEFAULT_ORIGIN_Y = 0.8f
        private const val LOCK_ZOOM = 0.1f

        private val DECELERATE = DecelerateInterpolator(1.5f)

        private const val BLUE = 0xFF86A2B7.toInt()
        private const val GOLD = 0xFFBEA881.toInt()
        private const val GREEN = 0xFF81BE8B.toInt()

        @Volatile private var charging = false

        private fun setCharging(value: Boolean) {
            if (charging == value) return
            charging = value
        }

        private fun ObservableTransitionState.headsHome(): Boolean =
            when (this) {
                is ObservableTransitionState.Idle -> currentScene == Scenes.Gone
                is ObservableTransitionState.Transition.ChangeScene -> toScene == Scenes.Gone
                is ObservableTransitionState.Transition.OverlayTransition ->
                    currentScene == Scenes.Gone
            }

        @JvmStatic
        fun isShownBy(info: WallpaperInfo?): Boolean =
            info?.serviceName == LightSweepWallpaper::class.java.name

        /** What the [lock] or home screen shows at rest, for glass that samples the wallpaper. */
        @JvmStatic
        fun picture(context: Context, lock: Boolean, width: Int, height: Int): Bitmap? {
            val id = if (lock) R.drawable.light_sweep_gold else R.drawable.light_sweep_blue
            val options = BitmapFactory.Options().apply { inScaled = false }
            val source = BitmapFactory.decodeResource(context.resources, id, options) ?: return null
            return cropToFill(source, width, height).also { if (it !== source) source.recycle() }
        }

        private fun cropToFill(source: Bitmap, width: Int, height: Int): Bitmap {
            if (width <= 0 || height <= 0) return source
            val scale = maxOf(width.toFloat() / source.width, height.toFloat() / source.height)
            val scaledW = (source.width * scale).toInt().coerceAtLeast(width)
            val scaledH = (source.height * scale).toInt().coerceAtLeast(height)
            val scaled = Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
            val x = ((scaledW - width) / 2).coerceAtLeast(0)
            val y = ((scaledH - height) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(scaled, x, y, width, height)
            if (scaled !== cropped && scaled !== source) scaled.recycle()
            return cropped
        }

        /** The clock's glass fill: the picture is black behind the clock, its light is not. */
        fun clockPicture(lock: Boolean, width: Int, height: Int): Bitmap {
            val color = if (!lock) BLUE else if (charging) GREEN else GOLD
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(color)
            }
        }

        private const val SHADER =
            """
            uniform shader rest;
            uniform shader charging;
            uniform shader open;
            uniform float3 unlockWave;
            uniform float unlockGlow;
            uniform float3 chargeWave;
            uniform float chargeGlow;
            uniform float band;
            uniform float glowWidth;
            uniform float2 centre;
            uniform float2 drift;
            uniform float zoom;
            uniform float ambient;

            float passed(float behind) {
                return smoothstep(-0.5 * band, 0.5 * band, behind);
            }

            float glow(float behind) {
                float d = behind / glowWidth;
                return exp(-d * d);
            }

            half4 main(float2 xy) {
                float2 p = (xy - centre - drift) / zoom + centre;
                float unlocked = unlockWave.z - distance(xy, unlockWave.xy);
                float charged = chargeWave.z - distance(xy, chargeWave.xy);
                float3 lock = mix(rest.eval(p).rgb, charging.eval(p).rgb, passed(charged));
                float3 color = mix(lock, open.eval(p).rgb, passed(unlocked));
                color *= 1.0 + 1.5 * (unlockGlow * glow(unlocked) + chargeGlow * glow(charged));
                float light = max(color.r, max(color.g, color.b));
                color *= mix(1.0, 0.45 * smoothstep(0.30, 0.65, light), ambient);
                return half4(half3(min(color, float3(1.0))), 1.0);
            }
            """
    }
}
