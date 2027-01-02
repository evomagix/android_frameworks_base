/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.screenrecord

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * CustomOS #15: ScreenRecord Tutorial Mode floating annotation brush overlay.
 * Lets the user draw Monet-colored strokes on screen during recording that automatically
 * fade out after 3 seconds.
 */
object ScreenRecordBrushOverlay {
    const val SETTING_KEY = "custom_screenrecord_tutorial_brush"
    private const val STROKE_HOLD_MS = 2200L
    private const val STROKE_FADE_MS = 800L
    private const val STROKE_TOTAL_MS = STROKE_HOLD_MS + STROKE_FADE_MS

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeRoot: View? = null

    @JvmStatic
    fun isEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                SETTING_KEY,
                1,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(true)
    }

    @JvmStatic
    fun isShowing(): Boolean = activeRoot != null

    @JvmStatic
    fun show(context: Context, onClosed: Runnable? = null) {
        val appCtx = context.applicationContext
        mainHandler.post { attachOverlay(appCtx, onClosed) }
    }

    @JvmStatic
    fun dismiss(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post { removeOverlay(appCtx) }
    }

    @JvmStatic
    fun toggle(context: Context, onClosed: Runnable? = null): Boolean {
        val appCtx = context.applicationContext
        return if (activeRoot != null) {
            mainHandler.post { removeOverlay(appCtx) }
            false
        } else {
            mainHandler.post { attachOverlay(appCtx, onClosed) }
            true
        }
    }

    private fun removeOverlay(context: Context) {
        val view = activeRoot ?: return
        val wm = context.getSystemService(WindowManager::class.java)
        runCatching { wm?.removeViewImmediate(view) }
        activeRoot = null
    }

    private fun resolveMonetAccent(context: Context): Int {
        val custom = runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                "custom_monet_accent_color",
                0,
                UserHandle.USER_CURRENT,
            )
        }.getOrDefault(0)
        return if (custom != 0) {
            custom
        } else {
            runCatching { context.getColor(android.R.color.system_accent1_400) }
                .getOrDefault(0xFF4FC3F7.toInt())
        }
    }

    private fun attachOverlay(context: Context, onClosed: Runnable?) {
        removeOverlay(context)
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        val density = context.resources.displayMetrics.density

        val monetAccent = resolveMonetAccent(context)
        val palette = intArrayOf(
            monetAccent,
            0xFFFF5252.toInt(),
            0xFFFFD54F.toInt(),
            0xFF66BB6A.toInt(),
            0xFFFFFFFF.toInt(),
        )
        var colorIndex = 0

        val root = FrameLayout(context)
        val canvasView = BrushCanvasView(context, density, palette[colorIndex])
        root.addView(
            canvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // Compact floating pill bar at top-center
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(0xD814161C.toInt())
            setStroke((1 * density).roundToInt().coerceAtLeast(1), 0x40FFFFFF)
        }
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg
            val hPad = (12 * density).roundToInt()
            val vPad = (6 * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
        }

        val swatchDot = View(context).apply {
            val size = (18 * density).roundToInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = (10 * density).roundToInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette[colorIndex])
                setStroke((1.5f * density).roundToInt(), Color.WHITE)
            }
            setOnClickListener {
                colorIndex = (colorIndex + 1) % palette.size
                val nextColor = palette[colorIndex]
                canvasView.strokeColor = nextColor
                (background as? GradientDrawable)?.setColor(nextColor)
            }
        }

        val clearBtn = TextView(context).apply {
            text = "Clear"
            textSize = 12f
            setTextColor(0xE6FFFFFF.toInt())
            setPadding((6 * density).roundToInt(), (2 * density).roundToInt(), (8 * density).roundToInt(), (2 * density).roundToInt())
            setOnClickListener { canvasView.clearStrokes() }
        }

        val closeBtn = TextView(context).apply {
            text = "✕"
            textSize = 14f
            setTextColor(0xFFFF6E6E.toInt())
            setPadding((8 * density).roundToInt(), (2 * density).roundToInt(), (4 * density).roundToInt(), (2 * density).roundToInt())
            setOnClickListener {
                removeOverlay(context)
                onClosed?.run()
            }
        }

        toolbar.addView(swatchDot)
        toolbar.addView(clearBtn)
        toolbar.addView(closeBtn)

        val toolbarLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = (44 * density).roundToInt()
        }
        root.addView(toolbar, toolbarLp)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "ScreenRecordBrushOverlay"
        }

        runCatching {
            wm.addView(root, lp)
            activeRoot = root
        }
    }

    private class BrushCanvasView(
        context: Context,
        density: Float,
        initialColor: Int,
    ) : View(context) {

        private data class TimedStroke(
            val path: Path,
            val color: Int,
            var endTimeMs: Long = 0L, // 0 while actively drawing
        )

        var strokeColor: Int = initialColor
        private val strokes = ArrayList<TimedStroke>()
        private var currentStroke: TimedStroke? = null
        private var lastX = 0f
        private var lastY = 0f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun clearStrokes() {
            strokes.clear()
            currentStroke = null
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val path = Path().apply { moveTo(x, y) }
                    val stroke = TimedStroke(path = path, color = strokeColor, endTimeMs = 0L)
                    strokes.add(stroke)
                    currentStroke = stroke
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val s = currentStroke ?: return true
                    val midX = (lastX + x) * 0.5f
                    val midY = (lastY + y) * 0.5f
                    s.path.quadTo(lastX, lastY, midX, midY)
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    currentStroke?.let {
                        it.path.lineTo(x, y)
                        it.endTimeMs = SystemClock.uptimeMillis()
                    }
                    currentStroke = null
                    postInvalidateOnAnimation()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            if (strokes.isEmpty()) return
            val now = SystemClock.uptimeMillis()
            var needsMoreFrames = false
            val iter = strokes.iterator()
            while (iter.hasNext()) {
                val stroke = iter.next()
                val alphaFactor = if (stroke.endTimeMs == 0L) {
                    1f
                } else {
                    val age = now - stroke.endTimeMs
                    if (age >= STROKE_TOTAL_MS) {
                        iter.remove()
                        continue
                    }
                    needsMoreFrames = true
                    if (age <= STROKE_HOLD_MS) {
                        1f
                    } else {
                        1f - ((age - STROKE_HOLD_MS).toFloat() / STROKE_FADE_MS.toFloat())
                    }
                }
                val alpha = (alphaFactor.coerceIn(0f, 1f) * 245f).roundToInt()
                paint.color = (alpha shl 24) or (stroke.color and 0x00FFFFFF)
                canvas.drawPath(stroke.path, paint)
            }
            if (needsMoreFrames) {
                postInvalidateOnAnimation()
            }
        }
    }
}
