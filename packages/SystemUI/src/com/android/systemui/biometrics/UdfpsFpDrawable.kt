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

/**
 * Draws udfps fingerprint if sensor isn't illuminating.
 */
class UdfpsFpDrawable(context: Context) : UdfpsDrawable(context) {
    override fun draw(canvas: Canvas) {
        if (isDisplayConfigured) {
            return
        }
        val ringMode = android.provider.Settings.Secure.getIntForUser(
            context.contentResolver, "custom_udfps_ring", 0, android.os.UserHandle.USER_CURRENT
        )
        if (ringMode != 0) {
            val b = fingerprintDrawable.bounds
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 6f
                color = if (ringMode == 2) 0xFF00E5FF.toInt() else 0xFFFFFFFF.toInt()
            }
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), b.width() * 0.52f, paint)
        }
        fingerprintDrawable.draw(canvas)
    }
}
