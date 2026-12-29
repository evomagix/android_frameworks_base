/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.wallpapers

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.android.compose.animation.scene.ObservableTransitionState
import com.android.systemui.biometrics.AuthController
import com.android.systemui.deviceentry.domain.interactor.DeviceEntrySourceInteractor
import com.android.systemui.keyguard.shared.model.BiometricUnlockSource
import com.android.systemui.scene.domain.interactor.SceneInteractor
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.shared.model.Scenes
import java.nio.ByteBuffer
import java.util.function.Consumer
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Reveals the home wallpaper from the fingerprint sensor when unlocking. The window manager swaps
 * the two windows at once, so while locked the home one holds the lock screen's picture.
 */
class WallpaperReveal
private constructor(
    private val sceneInteractor: SceneInteractor,
    private val deviceEntrySource: DeviceEntrySourceInteractor,
    private val authController: AuthController,
    private val host: Host,
    looper: Looper,
) {
    /** The wallpaper engine drawn on. Called on the looper given to [Factory.create]. */
    interface Host {
        val context: Context?
        val userId: Int
        /** The screens this engine shows on. */
        val which: Int
        /** Whether the engine has drawn its own picture. */
        val isDrawn: Boolean
        val screen: Rect

        /** [picture] with the user's wallpaper effects, which may be [picture] itself. */
        fun applyEffects(picture: Bitmap, lock: Boolean): Bitmap

        /** False if there is no surface. */
        fun draw(frame: Consumer<Canvas>): Boolean

        fun wantOffsets()

        fun trim()
    }

    class Factory
    @Inject
    constructor(
        private val sceneInteractor: SceneInteractor,
        private val deviceEntrySource: DeviceEntrySourceInteractor,
        private val authController: AuthController,
    ) {
        fun create(host: Host, looper: Looper) =
            WallpaperReveal(sceneInteractor, deviceEntrySource, authController, host, looper)
    }

    /** [crop] is in pixels of the stored picture, which [bitmap] is [scale] times as large as. */
    private class Picture(val bitmap: Bitmap, val crop: Rect, val scale: Float) {
        val shader =
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
    }

    private val handler = Handler(looper)
    private val scope = CoroutineScope(SupervisorJob() + handler.asCoroutineDispatcher())
    private val shader by lazy { RuntimeShader(SHADER) }
    private val paint = Paint()

    private var locked = false
    private var covered = false
    private var visible = false
    private var xOffset = -1f
    private var fingerprintTime = 0L

    private var lock: Picture? = null
    private var home: Picture? = null
    private var preparedFor = Rect()
    /** The pictures were prepared for another rotation. */
    private var stale = false
    /** The hidden home wallpaper holds the lock screen's picture. */
    private var armed = false
    private var startTime = 0L
    private var running = false
    private var origin = Point()
    private val prepareRunnable = Runnable { prepare() }
    private val restoreRunnable = Runnable { restore() }
    private val animateRunnable = Runnable { if (armed && visible) animate() }
    private val frameCallback = Choreographer.FrameCallback { onFrame(it) }

    private val isShared
        get() = host.which and (FLAG_LOCK or FLAG_SYSTEM) == (FLAG_LOCK or FLAG_SYSTEM)

    fun start() {
        scope.launch {
            sceneInteractor.transitionStateFlow
                .map { !it.headsHome() to it.isCovered() }
                .distinctUntilChanged()
                .collect { (nowLocked, nowCovered) ->
                    covered = nowCovered
                    if (locked != nowLocked) onLockedChanged(nowLocked)
                    animateWhenSeen()
                }
        }
        scope.launch {
            deviceEntrySource.deviceEntryFromBiometricSource.collect {
                if (it == BiometricUnlockSource.FINGERPRINT_SENSOR) {
                    fingerprintTime = SystemClock.uptimeMillis()
                }
            }
        }
    }

    fun stop() {
        handler.post {
            scope.cancel()
            running = false
            armed = false
            handler.removeCallbacksAndMessages(null)
            free()
        }
    }

    fun onVisibilityChanged(nowVisible: Boolean) {
        handler.post {
            visible = nowVisible
            if (!visible) {
                if (running || (armed && !locked)) restore()
                schedulePrepare()
            } else if (armed) {
                // Visible means unlocked: the locked device shows the other window.
                handler.removeCallbacks(restoreRunnable)
                handler.postDelayed(animateRunnable, SEEN_TIMEOUT_MS)
                animateWhenSeen()
            } else if (!isShared) {
                handler.removeCallbacks(prepareRunnable)
            }
        }
    }

    fun onOffsetsChanged(x: Float) {
        handler.post { xOffset = x }
    }

    fun onDisplayChanged() {
        handler.post {
            // Also called for refresh rate changes. The crops only depend on the rotation.
            if (home == null || running || visible || host.screen == preparedFor) return@post
            stale = true
            schedulePrepare()
        }
    }

    fun onFlagsChanged() {
        handler.post {
            restore()
            schedulePrepare()
        }
    }

    private fun onLockedChanged(nowLocked: Boolean) {
        locked = nowLocked
        if (locked) {
            schedulePrepare()
            return
        }
        handler.removeCallbacks(prepareRunnable)
        if (isShared) {
            if (!visible || home == null) free()
        } else if (!visible && armed) {
            // An app covers the home screen; it must find its own picture when it is uncovered.
            handler.postDelayed(restoreRunnable, RESTORE_DELAY_MS)
        }
    }

    private fun animateWhenSeen() {
        val ready = armed || (isShared && home != null)
        if (ready && visible && !locked && !covered && !running) animate()
    }

    private fun schedulePrepare() {
        handler.removeCallbacks(prepareRunnable)
        if (locked) handler.postDelayed(prepareRunnable, PREPARE_DELAY_MS)
    }

    private fun prepare() {
        if (!locked || running || !ValueAnimator.areAnimatorsEnabled()) return
        if (host.which and FLAG_SYSTEM == 0) return
        if (!host.isDrawn) return schedulePrepare()
        handler.removeCallbacks(restoreRunnable)
        try {
            if (isShared) {
                if (home == null) home = load(FLAG_SYSTEM)
                return
            }
            if (visible || (armed && !stale)) return
            free()
            preparedFor = Rect(host.screen)
            lock = load(FLAG_LOCK) ?: return restore()
            home = load(FLAG_SYSTEM) ?: return restore()
            if (render(progress = 0f, zoom = 0f)) armed = true else restore()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot prepare", e)
            restore()
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Cannot prepare", e)
            restore()
        }
    }

    /** Puts the engine's own picture back, if it is not there. */
    private fun restore() {
        handler.removeCallbacks(restoreRunnable)
        handler.removeCallbacks(animateRunnable)
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        val dirty = armed || running
        running = false
        armed = false
        if (dirty) drawHome()
        free()
        if (dirty) host.trim()
    }

    private fun drawHome() {
        val picture = home ?: runCatching { load(FLAG_SYSTEM) }.getOrNull() ?: return
        host.draw { it.drawBitmap(picture.bitmap, null, Rect(0, 0, it.width, it.height), null) }
    }

    private fun free() {
        lock = null
        home = null
        shaderInputs = null
        stale = false
    }

    private fun animate() {
        handler.removeCallbacks(animateRunnable)
        if (home == null || stale || !ValueAnimator.areAnimatorsEnabled()) return restore()
        val screen = host.screen
        val sensor =
            authController.fingerprintSensorLocation?.takeIf {
                SystemClock.uptimeMillis() - fingerprintTime < FINGERPRINT_MS &&
                    screen.contains(it.x, it.y)
            }
        origin = sensor ?: Point(screen.width() / 2, screen.height())
        armed = false
        running = true
        startTime = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame(timeNanos: Long) {
        if (!running) return
        if (startTime == 0L) startTime = timeNanos
        val time = (timeNanos - startTime) / 1_000_000f / DURATION_MS
        val progress = DECELERATE.getInterpolation(min(time / WAVE_PART, 1f))
        if (time >= 1f || !render(progress, ZOOM * (1f + cos(PI.toFloat() * time)) / 2f)) {
            return restore()
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    /** The screen and offset the pictures were last placed for. */
    private var shaderInputs: Pair<Rect, Float>? = null

    private fun render(progress: Float, zoom: Float): Boolean {
        val home = home ?: return false
        val lock = lock ?: home
        val screen = host.screen
        return host.draw { canvas ->
            // Where the screen is on the surface, which is as wide as the home picture.
            val toSurface = Matrix().apply {
                setScale(
                    canvas.width.toFloat() / home.bitmap.width,
                    canvas.height.toFloat() / home.bitmap.height,
                )
            }
            val shown = shownPart(home, screen, xOffset).also { toSurface.mapRect(it) }
            val inputs = Rect(screen) to xOffset
            if (shaderInputs != inputs) {
                shaderInputs = inputs
                home.shader.setLocalMatrix(toSurface)
                if (lock !== home) {
                    lock.shader.setLocalMatrix(
                        Matrix().apply {
                            setRectToRect(
                                shownPart(lock, screen, -1f),
                                shown,
                                Matrix.ScaleToFit.FILL,
                            )
                        }
                    )
                }
                shader.setInputShader("home", home.shader)
                shader.setInputShader("lock", lock.shader)
            }
            val size = min(shown.width(), shown.height())
            val band = size * BAND
            val x = shown.left + origin.x * shown.width() / screen.width()
            val y = shown.top + origin.y * shown.height() / screen.height()
            val reach =
                hypot(max(x - shown.left, shown.right - x), max(y - shown.top, shown.bottom - y))
            shader.setFloatUniform("wave", x, y, progress * (reach + 2 * band) - band)
            shader.setFloatUniform("band", band)
            shader.setFloatUniform("glowWidth", size * GLOW)
            shader.setFloatUniform("glow", 4f * progress * (1f - progress))
            // None ahead of the edge or at the end, where the picture is the final one.
            shader.setFloatUniform("zoom", zoom)
            shader.setFloatUniform("center", shown.centerX(), shown.centerY())
            paint.shader = shader
            canvas.drawPaint(paint)
        }
    }

    /** The part of [picture] on the screen, as WallpaperController places it. */
    private fun shownPart(picture: Picture, screen: Rect, xOffset: Float): RectF {
        val crop = picture.crop
        val ratio = screen.width().toFloat() / screen.height()
        val wide = crop.width() >= crop.height() * ratio
        val width = if (wide) crop.height() * ratio else crop.width().toFloat()
        val height = if (wide) crop.height().toFloat() else crop.width() / ratio
        val rtl =
            host.context?.resources?.configuration?.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = if (xOffset >= 0f) xOffset else if (rtl) 1f else 0f
        val left = crop.left + (crop.width() - width) * x
        val top = crop.top + (crop.height() - height) / 2f
        val scale = picture.scale
        return RectF(left * scale, top * scale, (left + width) * scale, (top + height) * scale)
    }

    /** The picture [which] screen shows; null if it is a live wallpaper or there is none. */
    private fun load(which: Int): Picture? {
        val context = host.context?.createContextAsUser(UserHandle.of(host.userId), 0) ?: return null
        val wm = context.getSystemService(WallpaperManager::class.java) ?: return null
        if (which == FLAG_LOCK && wm.getWallpaperId(FLAG_LOCK) < 0) return null
        if (wm.getWallpaperInfo(which) != null) return null
        val source =
            wm.getWallpaperFile(which)?.let { file ->
                ImageDecoder.createSource {
                    AssetFileDescriptor(file, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
                }
            }
                ?: WallpaperManager.openDefaultWallpaper(context, which)?.use {
                    ImageDecoder.createSource(ByteBuffer.wrap(it.readBytes()))
                }
                ?: return null
        val decoded =
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
        val screen = host.screen
        val crop =
            wm.getBitmapCrops(listOf(Point(screen.width(), screen.height())), which, false)
                .firstOrNull()
                ?.takeIf { !it.isEmpty } ?: Rect(0, 0, decoded.width, decoded.height)
        if (which == FLAG_SYSTEM &&
            crop.width() > crop.height().toFloat() * screen.width() / screen.height() + 1) {
            host.wantOffsets()
        }
        val width = decoded.width
        val finished = host.applyEffects(decoded, lock = which == FLAG_LOCK || isShared)
        val bitmap = finished.copy(Bitmap.Config.HARDWARE, false) ?: finished
        return Picture(bitmap, crop, bitmap.width.toFloat() / width)
    }

    private fun ObservableTransitionState.headsHome(): Boolean =
        when (this) {
            is ObservableTransitionState.Idle -> currentScene == Scenes.Gone
            is ObservableTransitionState.Transition.ChangeScene -> toScene == Scenes.Gone
            is ObservableTransitionState.Transition.OverlayTransition -> currentScene == Scenes.Gone
        }

    private fun ObservableTransitionState.isCovered(): Boolean =
        when (this) {
            is ObservableTransitionState.Idle -> Overlays.Bouncer in currentOverlays
            is ObservableTransitionState.Transition ->
                fromContent == Overlays.Bouncer || toContent == Overlays.Bouncer
        }

    companion object {
        private const val TAG = "WallpaperReveal"

        private const val DURATION_MS = 1000f
        /** The edge crosses the screen in this part of the time; the zoom settles over all of it. */
        private const val WAVE_PART = 0.65f
        private const val ZOOM = 0.12f
        /** Lets the screen go off, or the lock screen settle, first. */
        private const val PREPARE_DELAY_MS = 300L
        private const val RESTORE_DELAY_MS = 1000L
        private const val SEEN_TIMEOUT_MS = 1200L
        private const val FINGERPRINT_MS = 1500L

        /** Fractions of the screen's short side. */
        private const val BAND = 0.28f
        private const val GLOW = 0.09f

        private val DECELERATE = DecelerateInterpolator(1.5f)

        private const val SHADER =
            """
            uniform shader lock;
            uniform shader home;
            uniform float3 wave;
            uniform float band;
            uniform float glowWidth;
            uniform float glow;
            uniform float zoom;
            uniform float2 center;

            half4 main(float2 p) {
                float behind = wave.z - distance(p, wave.xy);
                float2 q = center + (p - center) / (1.0 + zoom * smoothstep(-band, band, behind));
                float3 color = mix(lock.eval(q).rgb, home.eval(q).rgb,
                        smoothstep(-0.5 * band, 0.5 * band, behind));
                float d = behind / glowWidth;
                float light = glow * exp(-d * d);
                color = color * (1.0 + 1.2 * light) + 0.10 * light;
                return half4(half3(min(color, float3(1.0))), 1.0);
            }
            """
    }
}
