/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.composable

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import com.android.systemui.biometrics.WaterRippleView

@Composable
fun WaterUnlockEffect(
    origin: Offset,
    animation: Int,
    isEnabled: Boolean,
    highFrameRate: Boolean,
    fullscreen: Boolean,
    durationMs: Long,
    onAnimationFinished: () -> Unit,
    onAnimationFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isEnabled) return
    val currentOnFinished by rememberUpdatedState(onAnimationFinished)
    val currentOnFailed by rememberUpdatedState(onAnimationFailed)
    key(origin, animation, fullscreen) {
        AndroidView(
            factory = { ctx ->
                WaterRippleView(ctx).apply {
                    doOnAttach {
                        playUnlock(
                            origin.x,
                            origin.y,
                            durationMs,
                            animation,
                            highFrameRate,
                            fullscreen,
                            { currentOnFinished() },
                            { currentOnFailed() },
                        )
                    }
                }
            },
            onRelease = { it.cancel() },
            modifier = modifier.fillMaxSize(),
        )
    }
}
