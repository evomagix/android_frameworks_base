/*
 * SPDX-FileCopyrightText: 2026 m89wppy (BlueOS)
 * SPDX-License-Identifier: Apache-2.0
 *
 * Part of BlueOS by m89wppy: https://github.com/m89wppy/BlueOS
 * Reusing this code (as it is, changed or renamed)? Keep this notice, copy NOTICE and say
 * "based on BlueOS by m89wppy" with the link in your project's description. See LICENSE.
 */

package com.android.systemui.custom

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.app.KeyguardManager
import android.app.WindowConfiguration
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.android.internal.util.ScreenshotHelper
import com.android.systemui.res.R
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Hold-Back radial 3-slot fan menu ported from BlueOS.
 * Short edge-back swipes work normally; holding inward for 360ms blooms 3 quick-action bubbles.
 */
object BlueOSBackFan {
    private const val TAG = "BlueOSBackFan"
    const val KEY_ENABLED = "custom_back_fan_enabled"
    const val KEY_TOP = "custom_back_fan_top"
    const val KEY_MID = "custom_back_fan_mid"
    const val KEY_BOT = "custom_back_fan_bot"

    private const val HOLD_MS = 360L
    private const val MIN_INWARD_DP = 16f
    private const val RESET_MOVE_DP = 22f

    private val handler = Handler(Looper.getMainLooper())
    private var armed = false
    private var open = false
    private var leftEdge = false
    private var anchorX = 0f
    private var anchorY = 0f
    private var fanCenterY = 0f
    private var openPointerX = 0f
    private var openPointerY = 0f
    private var pointerMovedAfterOpen = false
    private var appCtx: Context? = null
    private var cancelCallback: Runnable? = null

    private var overlay: FanOverlayView? = null
    private var selectedIndex = -1
    private var torchRegistered = false
    private var torchOn = false

    private val holdRunnable = Runnable {
        val ctx = appCtx ?: return@Runnable
        if (!armed || open) return@Runnable
        open = true
        armed = false
        openPointerX = anchorX
        openPointerY = anchorY
        pointerMovedAfterOpen = false
        vibrate(ctx, VibrationEffect.EFFECT_HEAVY_CLICK)
        showFan(ctx)
        cancelCallback?.run()
    }

    @JvmStatic fun isOpen(): Boolean = open

    @JvmStatic
    fun reset() {
        armed = false
        handler.removeCallbacks(holdRunnable)
        cancelCallback = null
    }

    @JvmStatic
    fun onBackMove(
        context: Context,
        ev: MotionEvent,
        downX: Float,
        downY: Float,
        isOnLeftEdge: Boolean,
        cancelStockBack: Runnable,
    ) {
        if (open) return
        val cr = context.contentResolver
        if (Settings.Secure.getInt(cr, KEY_ENABLED, 0) == 0) return
        if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return

        val d = context.resources.displayMetrics.density
        val inward = if (isOnLeftEdge) ev.x - downX else downX - ev.x
        if (inward < MIN_INWARD_DP * d) {
            reset()
            return
        }
        appCtx = context.applicationContext
        leftEdge = isOnLeftEdge
        cancelCallback = cancelStockBack

        val res = context.resources
        val fingerOffset = runCatching {
            res.getDimensionPixelSize(R.dimen.navigation_edge_finger_offset).toFloat()
        }.getOrElse { 64f * d }
        val minArrowY = runCatching {
            res.getDimensionPixelSize(R.dimen.navigation_edge_arrow_min_y).toFloat()
        }.getOrElse { 64f * d }
        fanCenterY = max(downY - fingerOffset, minArrowY)

        if (!armed) {
            armed = true
            anchorX = ev.rawX
            anchorY = ev.rawY
            handler.removeCallbacks(holdRunnable)
            handler.postDelayed(holdRunnable, HOLD_MS)
        } else {
            val moved = hypot((ev.rawX - anchorX).toDouble(), (ev.rawY - anchorY).toDouble())
            if (moved > RESET_MOVE_DP * d) {
                anchorX = ev.rawX
                anchorY = ev.rawY
                handler.removeCallbacks(holdRunnable)
                handler.postDelayed(holdRunnable, HOLD_MS)
            }
        }
    }

    @JvmStatic
    fun onTouch(ev: MotionEvent) {
        if (!open) return
        val view = overlay ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> view.updatePointer(ev.rawX, ev.rawY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val chosen = if (ev.actionMasked == MotionEvent.ACTION_UP) selectedIndex else -1
                val ctx = appCtx
                dismiss()
                if (chosen in 0..2 && ctx != null) {
                    executeAction(ctx, chosen)
                }
            }
        }
    }

    private fun showFan(ctx: Context) {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        selectedIndex = -1
        val view = FanOverlayView(ctx)
        overlay = view
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            title = "BlueOSBackFan"
        }
        runCatching { wm.addView(view, lp) }
    }

    private fun dismiss() {
        open = false
        armed = false
        selectedIndex = -1
        handler.removeCallbacks(holdRunnable)
        val view = overlay ?: return
        overlay = null
        appCtx?.getSystemService(WindowManager::class.java)?.let {
            runCatching { it.removeViewImmediate(view) }
        }
    }

    private fun actions(ctx: Context): List<String> {
        val cr = ctx.contentResolver
        return listOf(
            Settings.Secure.getString(cr, KEY_TOP)?.takeIf { it.isNotBlank() } ?: "flash",
            Settings.Secure.getString(cr, KEY_MID)?.takeIf { it.isNotBlank() } ?: "window",
            Settings.Secure.getString(cr, KEY_BOT)?.takeIf { it.isNotBlank() } ?: "screen",
        )
    }

    private fun actionLabel(action: String): String {
        val es = Locale.getDefault().language == "es"
        return when (action) {
            "flash" -> if (es) "Linterna" else "Torch"
            "window" -> if (es) "Ventana flotante" else "Float"
            "screen" -> if (es) "Captura" else "Screenshot"
            "home" -> if (es) "Inicio" else "Home"
            "notes" -> if (es) "Notas" else "Notes"
            "volume" -> if (es) "Volumen" else "Volume"
            else -> action
        }
    }

    private fun vibrate(ctx: Context, effectId: Int) {
        val vib = ctx.getSystemService(Vibrator::class.java) ?: return
        runCatching { vib.vibrate(VibrationEffect.createPredefined(effectId)) }
    }

    private fun executeAction(ctx: Context, index: Int) {
        val action = actions(ctx).getOrElse(index) { return }
        when (action) {
            "flash" -> toggleTorch(ctx)
            "window" -> floatTopApp(ctx)
            "screen" -> ScreenshotHelper(ctx)
                .takeScreenshot(WindowManager.ScreenshotSource.SCREENSHOT_OTHER, handler, null)
            "home" -> ctx.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            "notes" -> openNotes(ctx)
            "volume" -> {
                val am = ctx.getSystemService(android.media.AudioManager::class.java)
                am?.adjustVolume(
                    android.media.AudioManager.ADJUST_SAME,
                    android.media.AudioManager.FLAG_SHOW_UI,
                )
            }
        }
    }

    private fun toggleTorch(ctx: Context) {
        val cm = ctx.getSystemService(CameraManager::class.java) ?: return
        if (!torchRegistered) {
            torchRegistered = true
            runCatching {
                cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchOn = enabled
                    }
                }, handler)
            }
        }
        try {
            val id = cm.cameraIdList.firstOrNull { cid ->
                val chars = cm.getCameraCharacteristics(cid)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (id != null) {
                torchOn = !torchOn
                cm.setTorchMode(id, torchOn)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Torch toggle failed", e)
        }
    }

    private fun computeFreeformBounds(ctx: Context): Rect {
        val wm = ctx.getSystemService(WindowManager::class.java)
        val b = wm?.maximumWindowMetrics?.bounds
        val sw = b?.width() ?: ctx.resources.displayMetrics.widthPixels
        val sh = b?.height() ?: ctx.resources.displayMetrics.heightPixels
        val w = (sw * 0.78f).toInt().coerceAtLeast(300)
        val h = (sh * 0.56f).toInt().coerceAtLeast(400)
        val l = (sw - w) / 2
        val t = (sh - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    private fun floatTopApp(ctx: Context) {
        try {
            val tasks = ActivityTaskManager.getService().getTasks(
                4, false, false, Display.DEFAULT_DISPLAY
            )
            val target = tasks.firstOrNull {
                val pkg = it.topActivity?.packageName
                pkg != null && pkg != "com.android.launcher3" && pkg != "com.android.systemui"
            } ?: return
            val opts = ActivityOptions.makeBasic().apply {
                setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FREEFORM)
                setLaunchBounds(computeFreeformBounds(ctx))
            }
            ActivityManager.getService().startActivityFromRecents(target.taskId, opts.toBundle())
        } catch (e: Throwable) {
            Log.w(TAG, "Float top app failed", e)
            val msg = if (Locale.getDefault().language == "es")
                "No se pudo abrir en ventana flotante" else "Cannot open floating window"
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openNotes(ctx: Context) {
        val pm = ctx.packageManager
        val candidates = listOf(
            "com.google.android.keep",
            "com.automattic.simplenote",
            "com.simplemobiletools.notes.pro",
            "com.simplemobiletools.notes",
        )
        for (pkg in candidates) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                return
            }
        }
        val noteIntent = Intent(Intent.ACTION_CREATE_NOTE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (noteIntent.resolveActivity(pm) != null) {
            ctx.startActivity(noteIntent)
        } else {
            val msg = if (Locale.getDefault().language == "es")
                "No hay app de notas instalada" else "No notes app installed"
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private class FanOverlayView(ctx: Context) : FrameLayout(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val btnSize = (54f * d).toInt().coerceAtLeast(1)
        private val actionKeys = actions(ctx)
        private val centers = Array(3) { PointF() }
        private val winLoc = IntArray(2)
        private val buttons = ArrayList<FrameLayout>(3)
        private val glyphs = ArrayList<FanActionGlyphView>(3)
        private val labelPill: TextView

        private val isNight = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        private val accent = runCatching {
            ctx.getColor(
                if (isNight) android.R.color.system_accent1_200
                else android.R.color.system_accent1_600
            )
        }.getOrDefault(0xFF1A73E8.toInt())
        private val onAccent = runCatching {
            ctx.getColor(
                if (isNight) android.R.color.system_accent1_800
                else android.R.color.system_accent1_0
            )
        }.getOrDefault(Color.WHITE)
        private val surfaceBg = runCatching {
            val base = ctx.getColor(
                if (isNight) android.R.color.system_neutral1_900
                else android.R.color.system_neutral1_50
            )
            (base and 0x00FFFFFF) or (0xE8 shl 24)
        }.getOrDefault(if (isNight) 0xE81C1E22.toInt() else 0xE8F6F7FA.toInt())
        private val onSurf = runCatching {
            ctx.getColor(
                if (isNight) android.R.color.system_neutral1_100
                else android.R.color.system_neutral1_900
            )
        }.getOrDefault(if (isNight) Color.WHITE else 0xFF1C1E22.toInt())
        private val strokeColor = if (isNight) 0x33FFFFFF else 0x22000000
        private var bloom = 0f

        init {
            clipChildren = false
            clipToPadding = false
            for (i in 0..2) {
                val glyph = FanActionGlyphView(ctx, actionKeys[i], onSurf)
                val btn = FrameLayout(ctx).apply {
                    elevation = 6f * d
                    addView(glyph, LayoutParams((22f * d).toInt(), (22f * d).toInt(), Gravity.CENTER))
                    scaleX = 0.5f
                    scaleY = 0.5f
                    alpha = 0f
                }
                buttons.add(btn)
                glyphs.add(glyph)
                applyButtonStyle(i, false)
                addView(btn, LayoutParams(btnSize, btnSize, Gravity.TOP or Gravity.LEFT))
            }

            labelPill = TextView(ctx).apply {
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(onAccent)
                elevation = 6f * d
                setPadding((14f * d).toInt(), (7f * d).toInt(), (14f * d).toInt(), (7f * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 18f * d
                    setColor(accent)
                }
                visibility = View.GONE
            }
            addView(labelPill, LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ))

            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 210L
                interpolator = PathInterpolator(0.18f, 0.88f, 0.22f, 1.0f)
                addUpdateListener {
                    bloom = it.animatedValue as Float
                    positionButtons()
                }
                start()
            }
        }

        private fun applyButtonStyle(i: Int, sel: Boolean) {
            val btn = buttons[i]
            val glyph = glyphs[i]
            if (sel) {
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                glyph.setColor(onAccent)
            } else {
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(surfaceBg)
                    setStroke((1f * d).toInt().coerceAtLeast(1), strokeColor)
                }
                glyph.setColor(onSurf)
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            positionButtons()
        }

        private fun positionButtons() {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            getLocationOnScreen(winLoc)
            val originX = if (leftEdge) 32f * d else w - 32f * d
            val localAnchorY = fanCenterY - winLoc[1]
            val minPad = 112f * d
            val baseY = localAnchorY.coerceIn(minPad, (h - minPad).coerceAtLeast(minPad))
            val radius = 84f * d * bloom
            val angles = floatArrayOf(-48f, 0f, 48f)
            val halfBtn = btnSize / 2f

            for (i in 0..2) {
                val rad = Math.toRadians(angles[i].toDouble())
                val dx = (cos(rad) * radius).toFloat() * (if (leftEdge) 1f else -1f)
                val dy = (sin(rad) * radius).toFloat()
                val cx = originX + dx
                val cy = baseY + dy
                centers[i].set(cx, cy)

                val btn = buttons[i]
                btn.translationX = cx - halfBtn
                btn.translationY = cy - halfBtn
                val sel = i == selectedIndex
                val s = (0.35f + 0.65f * bloom) * (if (sel) 1.15f else 1f)
                btn.scaleX = s
                btn.scaleY = s
                btn.alpha = bloom.coerceIn(0f, 1f)
            }

            if (selectedIndex in 0..2) {
                labelPill.text = actionLabel(actionKeys[selectedIndex])
                labelPill.visibility = View.VISIBLE
                val ly = (baseY - 128f * d).coerceAtLeast(56f * d)
                labelPill.translationY = ly
            } else {
                labelPill.visibility = View.GONE
            }
        }

        fun updatePointer(rx: Float, ry: Float) {
            if (!pointerMovedAfterOpen) {
                val moved = hypot((rx - openPointerX).toDouble(), (ry - openPointerY).toDouble())
                if (moved < 10f * d) return
                pointerMovedAfterOpen = true
            }
            getLocationOnScreen(winLoc)
            val lx = rx - winLoc[0]
            val ly = ry - winLoc[1]
            var best = -1
            var bestDist = 46f * d
            for (i in 0..2) {
                val dist = hypot((lx - centers[i].x).toDouble(), (ly - centers[i].y).toDouble()).toFloat()
                if (dist < bestDist) {
                    bestDist = dist
                    best = i
                }
            }
            if (best != selectedIndex) {
                val prev = selectedIndex
                selectedIndex = best
                if (prev in 0..2) applyButtonStyle(prev, false)
                if (best in 0..2) {
                    applyButtonStyle(best, true)
                    vibrate(context, VibrationEffect.EFFECT_TICK)
                }
                positionButtons()
            }
        }

        private class FanActionGlyphView(
            ctx: Context,
            private val action: String,
            color: Int,
        ) : View(ctx) {
            private val d = ctx.resources.displayMetrics.density
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.1f * d
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                this.color = color
            }

            fun setColor(c: Int) {
                if (paint.color != c) {
                    paint.color = c
                    invalidate()
                }
            }

            override fun onDraw(c: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val r = minOf(width, height) * 0.45f
                if (r <= 0f) return
                when (action) {
                    "flash" -> {
                        c.drawRoundRect(cx - r * 0.42f, cy - r * 0.85f, cx + r * 0.42f, cy + r * 0.85f, 3f * d, 3f * d, paint)
                        c.drawLine(cx - r * 0.42f, cy - r * 0.3f, cx + r * 0.42f, cy - r * 0.3f, paint)
                        c.drawCircle(cx, cy + r * 0.25f, 1.8f * d, paint)
                    }
                    "window" -> {
                        c.drawRoundRect(cx - r * 0.85f, cy - r * 0.72f, cx + r * 0.85f, cy + r * 0.72f, 3f * d, 3f * d, paint)
                        c.drawLine(cx - r * 0.85f, cy - r * 0.25f, cx + r * 0.85f, cy - r * 0.25f, paint)
                    }
                    "screen" -> {
                        c.drawRoundRect(cx - r * 0.8f, cy - r * 0.65f, cx + r * 0.8f, cy + r * 0.65f, 3f * d, 3f * d, paint)
                        c.drawCircle(cx, cy, r * 0.3f, paint)
                    }
                    "home" -> {
                        val p = Path().apply {
                            moveTo(cx - r * 0.85f, cy + r * 0.05f)
                            lineTo(cx, cy - r * 0.8f)
                            lineTo(cx + r * 0.85f, cy + r * 0.05f)
                            moveTo(cx - r * 0.55f, cy - r * 0.1f)
                            lineTo(cx - r * 0.55f, cy + r * 0.75f)
                            lineTo(cx + r * 0.55f, cy + r * 0.75f)
                            lineTo(cx + r * 0.55f, cy - r * 0.1f)
                        }
                        c.drawPath(p, paint)
                    }
                    "volume" -> {
                        val p = Path().apply {
                            moveTo(cx - r * 0.65f, cy - r * 0.3f)
                            lineTo(cx - r * 0.25f, cy - r * 0.3f)
                            lineTo(cx + r * 0.2f, cy - r * 0.7f)
                            lineTo(cx + r * 0.2f, cy + r * 0.7f)
                            lineTo(cx - r * 0.25f, cy + r * 0.3f)
                            lineTo(cx - r * 0.65f, cy + r * 0.3f)
                            close()
                        }
                        c.drawPath(p, paint)
                        c.drawArc(cx + r * 0.15f, cy - r * 0.45f, cx + r * 0.8f, cy + r * 0.45f, -50f, 100f, false, paint)
                    }
                    else -> {
                        c.drawRoundRect(cx - r * 0.65f, cy - r * 0.8f, cx + r * 0.65f, cy + r * 0.8f, 3f * d, 3f * d, paint)
                        c.drawLine(cx - r * 0.35f, cy - r * 0.25f, cx + r * 0.35f, cy - r * 0.25f, paint)
                        c.drawLine(cx - r * 0.35f, cy + r * 0.2f, cx + r * 0.25f, cy + r * 0.2f, paint)
                    }
                }
            }
        }
    }
}
