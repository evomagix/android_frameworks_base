/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal fun Context.readVolumePanelVerticalBias(): Float =
    Settings.Secure.getIntForUser(
        contentResolver, Settings.Secure.VOLUME_PANEL_VERTICAL_POSITION, 50, UserHandle.USER_CURRENT
    ).coerceIn(0, 100) / 100f

internal fun Context.volumePanelVerticalBias(): Flow<Float> =
    conflatedCallbackFlow<Unit> {
            val observer =
                object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        trySend(Unit)
                    }
                }
            val userSwitch =
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        trySend(Unit)
                    }
                }
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.VOLUME_PANEL_VERTICAL_POSITION),
                false, observer, UserHandle.USER_ALL,
            )
            try {
                registerReceiverAsUser(
                    userSwitch, UserHandle.ALL, IntentFilter(Intent.ACTION_USER_SWITCHED), null, null
                )
                trySend(Unit)
                awaitClose { unregisterReceiver(userSwitch) }
            } finally {
                contentResolver.unregisterContentObserver(observer)
            }
        }
        .map { readVolumePanelVerticalBias() }
        .flowOn(Dispatchers.IO)
        .distinctUntilChanged()
