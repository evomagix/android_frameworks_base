/*
 * Copyright (C) 2026 MistOS & CustomOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.settingslib.widget

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.util.Log
import com.android.settingslib.widget.theme.R
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Holds the user's custom "switch on" icon for the current process.
 *
 * Supports:
 * 1. Direct file read from /sdcard/CustomOS/SwitchThumbIcon (system apps)
 * 2. Base64 PNG stored in Settings.Secure (`mist_switch_thumb_icon_data`) so apps without
 *    external storage permissions (Launcher3, SystemUI, Updater, etc.) render custom icons too
 * 3. Built-in monochrome preset rendering when a preset path is set and neither file nor base64
 *    is accessible yet.
 */
internal object SwitchThumbIconStore {

    const val SETTING_ENABLED = "mist_switch_thumb_icon_enabled"
    const val SETTING_PATH = "mist_switch_thumb_icon_path"
    const val SETTING_DATA = "mist_switch_thumb_icon_data"

    private const val ICON_DIR = "CustomOS/SwitchThumbIcon"
    private const val LEGACY_ICON_DIR = "MistOS/SwitchThumbIcon"
    private const val MAX_ICON_SIZE_PX = 256
    private const val PRESET_SIZE_PX = 128
    private const val TAG = "SwitchThumbIconStore"

    /** The decoded icon, or null when the feature is off or unavailable. */
    @Volatile
    var icon: Bitmap? = null
        private set

    /** True when [icon] is a white monochrome preset glyph that should follow switch thumb tint. */
    @Volatile
    var isPreset: Boolean = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor by lazy { Executors.newSingleThreadExecutor() }
    private val drawables = ArrayList<WeakReference<SwitchThumbIconDrawable>>()

    private var appContext: Context? = null
    private var resolver: ContentResolver? = null
    private var observer: ContentObserver? = null

    fun register(drawable: SwitchThumbIconDrawable) {
        synchronized(drawables) { drawables.add(WeakReference(drawable)) }
    }

    /** Starts watching the settings. Safe to call repeatedly; retries until a context exists. */
    @Synchronized
    fun ensureStarted() {
        if (resolver != null) return
        val ctx = currentApplication() ?: return
        val cr = ctx.contentResolver ?: return
        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) = reload()
        }
        cr.registerContentObserver(Settings.Secure.getUriFor(SETTING_ENABLED), false, obs)
        cr.registerContentObserver(Settings.Secure.getUriFor(SETTING_PATH), false, obs)
        cr.registerContentObserver(Settings.Secure.getUriFor(SETTING_DATA), false, obs)
        appContext = ctx
        resolver = cr
        observer = obs
        reload()
    }

    private fun reload() {
        val cr = resolver ?: return
        val ctx = appContext
        executor.execute {
            val (bitmap, preset) = loadIcon(ctx, cr)
            mainHandler.post {
                icon = bitmap
                isPreset = preset
                notifyChanged()
            }
        }
    }

    private fun loadIcon(ctx: Context?, cr: ContentResolver): Pair<Bitmap?, Boolean> {
        try {
            if (Settings.Secure.getInt(cr, SETTING_ENABLED, 0) == 0) return null to false
            val path = Settings.Secure.getString(cr, SETTING_PATH)
            val fileName = path?.substringAfterLast('/') ?: ""
            val preset = fileName.startsWith("preset_")

            // 1) Try built-in preset renderer first for known presets: zero I/O, zero permission
            //    issues, and works immediately in Launcher3, LineageParts, Settings, and SystemUI.
            if (preset) {
                val presetId = fileName.removePrefix("preset_").removeSuffix(".png")
                renderBuiltinPreset(ctx, presetId)?.let { return it to true }
            }

            // 2) Try direct file read from allowed CustomOS/MistOS directory.
            if (!path.isNullOrBlank()) {
                decodeAllowedFile(path)?.let { return it to preset }
            }

            // 3) Fallback to base64-encoded PNG stored in Settings.Secure (no storage permission).
            val b64 = Settings.Secure.getString(cr, SETTING_DATA)
            if (!b64.isNullOrBlank()) {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                if (bytes != null && bytes.isNotEmpty()) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) return bmp to preset
                }
            }
            return null to false
        } catch (e: Exception) {
            Log.w(TAG, "Unable to load custom switch icon", e)
            return null to false
        }
    }

    private fun decodeAllowedFile(path: String): Bitmap? {
        return try {
            val file = File(path).canonicalFile
            val root = File(Environment.getExternalStorageDirectory(), ICON_DIR).canonicalFile
            val legacyRoot = File(Environment.getExternalStorageDirectory(), LEGACY_ICON_DIR).canonicalFile
            if ((file.parentFile != root && file.parentFile != legacyRoot) || !file.isFile || !file.canRead()) {
                return null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null

            var sample = 1
            while (longest / (sample * 2) >= MAX_ICON_SIZE_PX) sample *= 2
            BitmapFactory.decodeFile(
                file.path,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun renderBuiltinPreset(ctx: Context?, presetId: String): Bitmap? {
        val size = PRESET_SIZE_PX
        return try {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            when (presetId) {
                "customos" -> {
                    val d = ctx?.getDrawable(R.drawable.settingslib_custom_switch_logo)?.mutate()
                    if (d == null) {
                        bmp.recycle()
                        return null
                    }
                    d.setTint(Color.WHITE)
                    d.setBounds(14, 14, size - 14, size - 14)
                    d.draw(canvas)
                }
                "star" -> {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                    }
                    val path = Path()
                    val cx = size / 2f
                    val cy = size / 2f
                    for (i in 0 until 10) {
                        val r = if (i % 2 == 0) 48f else 22f
                        val a = Math.toRadians(i * 36.0 - 90.0)
                        val x = cx + (r * cos(a)).toFloat()
                        val y = cy + (r * sin(a)).toFloat()
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    canvas.drawPath(path, p)
                }
                "bolt" -> {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                    }
                    val path = Path().apply {
                        moveTo(74f, 14f)
                        lineTo(30f, 70f)
                        lineTo(60f, 70f)
                        lineTo(52f, 114f)
                        lineTo(98f, 56f)
                        lineTo(68f, 56f)
                        close()
                    }
                    canvas.drawPath(path, p)
                }
                "heart" -> {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                    }
                    val path = Path().apply {
                        moveTo(64f, 106f)
                        cubicTo(20f, 74f, 14f, 44f, 34f, 28f)
                        cubicTo(48f, 18f, 60f, 28f, 64f, 38f)
                        cubicTo(68f, 28f, 80f, 18f, 94f, 28f)
                        cubicTo(114f, 44f, 108f, 74f, 64f, 106f)
                        close()
                    }
                    canvas.drawPath(path, p)
                }
                else -> {
                    bmp.recycle()
                    return null
                }
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun notifyChanged() {
        synchronized(drawables) {
            val iterator = drawables.iterator()
            while (iterator.hasNext()) {
                val drawable = iterator.next().get()
                if (drawable == null) iterator.remove() else drawable.invalidateSelf()
            }
        }
    }

    // The drawable is inflated from XML and has no context, so use the process application.
    private fun currentApplication(): Context? =
        try {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication")
                .invoke(null) as? Context
        } catch (e: Exception) {
            null
        }
}
