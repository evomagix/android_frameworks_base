/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.systemui.biometrics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings

/**
 * Draws udfps fingerprint if sensor isn't illuminating.
 */
class UdfpsFpDrawable(context: Context) : UdfpsDrawable(context) {
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * context.resources.displayMetrics.density
    }
    private var cachedRingMode: Int = 0
    private var lastRingCheckMs: Long = 0L

    private fun getRingMode(): Int {
        val now = SystemClock.uptimeMillis()
        if (now - lastRingCheckMs >= 2000L || lastRingCheckMs == 0L) {
            lastRingCheckMs = now
            cachedRingMode = runCatching {
                Settings.Secure.getIntForUser(
                    context.contentResolver,
                    "custom_udfps_ring",
                    0,
                    UserHandle.USER_CURRENT,
                )
            }.getOrDefault(0)
        }
        return cachedRingMode
    }

    override fun draw(canvas: Canvas) {
        if (isDisplayConfigured) {
            return
        }
        val ringMode = getRingMode()
        if (ringMode != 0) {
            val b = fingerprintDrawable.bounds
            ringPaint.color = if (ringMode == 2) {
                context.getColor(android.R.color.system_accent1_300)
            } else {
                0xFFFFFFFF.toInt()
            }
            ringPaint.alpha = alpha
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), b.width() * 0.52f, ringPaint)
        }
        fingerprintDrawable.draw(canvas)
    }
}
