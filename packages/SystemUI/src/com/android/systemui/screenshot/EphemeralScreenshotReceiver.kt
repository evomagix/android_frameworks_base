/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.screenshot

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

/**
 * CustomOS #11: Ephemeral Screenshots ("Delete in 24h").
 * Schedules an AlarmManager broadcast to delete a screenshot URI after 24 hours.
 */
class EphemeralScreenshotReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val pendingResult = goAsync()
        ioExecutor.execute {
            try {
                context.contentResolver.delete(uri, null, null)
                Log.d(TAG, "Deleted ephemeral screenshot: $uri")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to delete ephemeral screenshot: $uri", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "EphemeralScreenshot"
        const val SETTING_KEY = "custom_ephemeral_screenshot"
        private const val ACTION_DELETE_EPHEMERAL =
            "com.android.systemui.screenshot.ACTION_DELETE_EPHEMERAL"
        private const val DELAY_24H_MS = 24L * 60L * 60L * 1000L

        private val mainHandler = Handler(Looper.getMainLooper())
        private val ioExecutor = Executors.newSingleThreadExecutor()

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

        fun scheduleDeletion(context: Context, uri: Uri) {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(AlarmManager::class.java)
            if (alarmManager == null) {
                Log.w(TAG, "AlarmManager unavailable; cannot schedule 24h deletion")
                return
            }

            val deleteIntent = Intent(appCtx, EphemeralScreenshotReceiver::class.java).apply {
                action = ACTION_DELETE_EPHEMERAL
                data = uri
            }
            val requestCode = uri.toString().hashCode()
            val pendingIntent = PendingIntent.getBroadcast(
                appCtx,
                requestCode,
                deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val triggerAtMs = System.currentTimeMillis() + DELAY_24H_MS
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
            }.onFailure {
                Log.w(TAG, "Failed to schedule 24h screenshot deletion", it)
            }

            val isSpanish = Locale.getDefault().language.equals("es", ignoreCase = true)
            val msg = if (isSpanish) "Se borrará en 24h" else "Will delete in 24h"
            mainHandler.post {
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
