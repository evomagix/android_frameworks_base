/*
 * Copyright (C) 2026 CustomOS / crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.brightness.ui.compose

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.systemui.res.R
import kotlin.math.roundToInt

/**
 * QS Volume slider mode (Settings.System "qs_show_volume_slider"):
 * 0 = Brightness only (default)
 * 1 = Volume beside brightness
 * 2 = Volume only
 * 3 = Volume below brightness
 */
@Composable
internal fun rememberQsVolumeSliderMode(context: Context): Int {
    val cr = context.contentResolver
    var mode by remember(cr) { mutableIntStateOf(readQsVolumeSliderMode(cr)) }
    DisposableEffect(cr) {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                context.mainExecutor.execute {
                    mode = readQsVolumeSliderMode(cr)
                }
            }
        }
        cr.registerContentObserver(
            Settings.System.getUriFor("qs_show_volume_slider"),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { cr.unregisterContentObserver(observer) }
    }
    return mode
}

@Composable
internal fun rememberQsShowRingerMode(context: Context): Boolean {
    val cr = context.contentResolver
    var show by remember(cr) { mutableStateOf(readQsShowRingerMode(cr)) }
    DisposableEffect(cr) {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                context.mainExecutor.execute {
                    show = readQsShowRingerMode(cr)
                }
            }
        }
        cr.registerContentObserver(
            Settings.System.getUriFor("qs_show_ringer_mode"),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { cr.unregisterContentObserver(observer) }
    }
    return show
}

private fun readQsVolumeSliderMode(cr: ContentResolver): Int =
    runCatching {
        Settings.System.getIntForUser(cr, "qs_show_volume_slider", 0, UserHandle.USER_CURRENT)
            .coerceIn(0, 3)
    }.getOrDefault(0)

private fun readQsShowRingerMode(cr: ContentResolver): Boolean =
    runCatching {
        Settings.System.getIntForUser(cr, "qs_show_ringer_mode", 0, UserHandle.USER_CURRENT) != 0
    }.getOrDefault(false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QsVolumeSliderRow(
    showRingerMode: Boolean,
    pillStyle: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val streamType = AudioManager.STREAM_MUSIC
    val minVol = remember(audioManager) {
        runCatching { audioManager?.getStreamMinVolume(streamType) }.getOrNull() ?: 0
    }
    val maxVol = remember(audioManager) {
        val m = runCatching { audioManager?.getStreamMaxVolume(streamType) }.getOrNull() ?: 15
        if (m > minVol) m else minVol + 1
    }

    var volume by remember(audioManager) {
        mutableIntStateOf(
            runCatching { audioManager?.getStreamVolume(streamType) }.getOrNull() ?: minVol
        )
    }
    var ringerMode by remember(audioManager) {
        mutableIntStateOf(
            runCatching { audioManager?.ringerModeInternal }.getOrNull()
                ?: AudioManager.RINGER_MODE_NORMAL
        )
    }

    DisposableEffect(context, audioManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (audioManager == null) return
                when (intent?.action) {
                    AudioManager.VOLUME_CHANGED_ACTION -> {
                        val changed = intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1)
                        if (changed == streamType) {
                            volume = runCatching { audioManager.getStreamVolume(streamType) }
                                .getOrDefault(volume)
                        }
                    }
                    AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION,
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                        ringerMode = runCatching { audioManager.ringerModeInternal }
                            .getOrDefault(ringerMode)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.VOLUME_CHANGED_ACTION)
            addAction(AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
        }
        runCatching {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val trackCorner = if (pillStyle) 24.dp else 14.dp
    val barHeight = if (pillStyle) 44.dp else 48.dp

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(barHeight)
                .clip(RoundedCornerShape(trackCorner))
                .background(LocalAndroidColorScheme.current.surfaceEffect1)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(
                    if (volume <= minVol) R.drawable.ic_volume_media_mute
                    else R.drawable.ic_volume_media
                ),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Slider(
                value = volume.toFloat(),
                onValueChange = { newVal ->
                    val target = newVal.roundToInt().coerceIn(minVol, maxVol)
                    if (target != volume) {
                        volume = target
                        runCatching {
                            audioManager?.setStreamVolume(streamType, target, 0)
                        }
                    }
                },
                valueRange = minVol.toFloat()..maxVol.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                modifier = Modifier.weight(1f),
            )
        }

        if (showRingerMode) {
            val isNormal = ringerMode == AudioManager.RINGER_MODE_NORMAL
            val bgColor by animateColorAsState(
                if (isNormal) MaterialTheme.colorScheme.primary
                else LocalAndroidColorScheme.current.surfaceEffect1
            )
            val iconTint by animateColorAsState(
                if (isNormal) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurface
            )
            val ringerIcon = when (ringerMode) {
                AudioManager.RINGER_MODE_VIBRATE -> R.drawable.ic_volume_ringer_vibrate
                AudioManager.RINGER_MODE_SILENT -> R.drawable.ic_volume_ringer_mute
                else -> R.drawable.ic_volume_ringer
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(barHeight)
                    .clip(CircleShape)
                    .background(bgColor)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val next = when (ringerMode) {
                            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                            AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                            else -> AudioManager.RINGER_MODE_NORMAL
                        }
                        ringerMode = next
                        runCatching { audioManager?.ringerModeInternal = next }
                    },
            ) {
                Icon(
                    painter = painterResource(ringerIcon),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
