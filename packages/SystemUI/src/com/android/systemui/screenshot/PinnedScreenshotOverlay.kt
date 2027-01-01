/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.screenshot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight floating pinned screenshot overlay for CustomOS.
 * Supports dragging, cycling size (compact / medium / large), toggling translucency, and dismissing.
 */
object PinnedScreenshotOverlay {
    private const val TAG = "PinnedScreenshotOverlay"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var activeView: View? = null
    private var activeBitmap: Bitmap? = null

    fun show(context: Context, uri: Uri) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val bmp = decodeDownsampled(appCtx, uri, 1080)
            if (bmp == null) {
                Log.w(TAG, "Unable to decode pinned screenshot: $uri")
                return@execute
            }
            mainHandler.post { attachOverlay(appCtx, bmp) }
        }
    }

    fun dismiss(context: Context) {
        val view = activeView ?: return
        val wm = context.applicationContext.getSystemService(WindowManager::class.java)
        runCatching { wm?.removeViewImmediate(view) }
        activeView = null
        activeBitmap?.let { if (!it.isRecycled) it.recycle() }
        activeBitmap = null
    }

    private fun decodeDownsampled(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val longest = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / sample > maxDim * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "decodeDownsampled failed", e)
            null
        }
    }

    private fun attachOverlay(context: Context, bitmap: Bitmap) {
        dismiss(context)
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        val dm = context.resources.displayMetrics
        val density = dm.density
        val aspect = bitmap.width.toFloat().coerceAtLeast(1f) / bitmap.height.toFloat().coerceAtLeast(1f)

        val sizeFractions = floatArrayOf(0.42f, 0.62f, 0.82f)
        var sizeIndex = 0
        var translucent = false

        fun computeDims(idx: Int): Pair<Int, Int> {
            val maxW = (dm.widthPixels * sizeFractions[idx]).roundToInt()
            val maxH = (dm.heightPixels * 0.65f).roundToInt()
            var w = maxW
            var h = (w / aspect).roundToInt()
            if (h > maxH) {
                h = maxH
                w = (h * aspect).roundToInt()
            }
            return w.coerceAtLeast((120 * density).roundToInt()) to
                h.coerceAtLeast((120 * density).roundToInt())
        }

        val (initW, initH) = computeDims(sizeIndex)
        val radiusPx = 18f * density

        val lp = WindowManager.LayoutParams(
            initW,
            initH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - initW - (16 * density).roundToInt()).coerceAtLeast(0)
            y = (dm.heightPixels * 0.14f).roundToInt()
            title = "CustomPinnedScreenshot"
        }

        val root = FrameLayout(context).apply {
            elevation = 14f * density
            background = GradientDrawable().apply {
                setColor(0xEE141414.toInt())
                cornerRadius = radiusPx
                setStroke((1.5f * density).roundToInt(), 0x55FFFFFF)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            clipToOutline = true
        }

        val imageView = ImageView(context).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(imageView)

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            val pad = (6 * density).roundToInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            )
        }

        fun makeChipButton(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            val sizePx = (28 * density).roundToInt()
            val marginPx = (4 * density).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                marginStart = marginPx
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xAA000000.toInt())
            }
            setOnClickListener { onClick() }
        }

        controls.addView(
            makeChipButton("◐") {
                translucent = !translucent
                root.alpha = if (translucent) 0.55f else 1.0f
            }
        )
        controls.addView(
            makeChipButton("⤢") {
                sizeIndex = (sizeIndex + 1) % sizeFractions.size
                val (nw, nh) = computeDims(sizeIndex)
                lp.width = nw
                lp.height = nh
                lp.x = lp.x.coerceIn(0, (dm.widthPixels - nw).coerceAtLeast(0))
                lp.y = lp.y.coerceIn(0, (dm.heightPixels - nh).coerceAtLeast(0))
                runCatching { wm.updateViewLayout(root, lp) }
            }
        )
        controls.addView(
            makeChipButton("✕") {
                dismiss(context)
            }
        )
        root.addView(controls)

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        imageView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (startX + (ev.rawX - downRawX).roundToInt())
                        .coerceIn(0, (dm.widthPixels - lp.width).coerceAtLeast(0))
                    lp.y = (startY + (ev.rawY - downRawY).roundToInt())
                        .coerceIn(0, (dm.heightPixels - lp.height).coerceAtLeast(0))
                    runCatching { wm.updateViewLayout(root, lp) }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, lp)
            activeView = root
            activeBitmap = bitmap
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to attach pinned screenshot overlay", e)
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
