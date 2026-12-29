/*
 * SPDX-FileCopyrightText: 2026 MistOS & CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.brightness.ui.compose

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.drawable.ColorDrawable
import android.hardware.display.ColorDisplayManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.CrossWindowBlurListeners
import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.drawable.toBitmap
import com.android.systemui.res.R
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_BLUR_RADIUS_PX = 96f
private const val SCRIM_ALPHA_DARK = 0.44f
private const val SCRIM_ALPHA_LIGHT = 0.36f
private const val SCRIM_ALPHA_NO_BLUR = 0.90f

@Composable
private fun rememberSafeDrawablePainter(@DrawableRes resId: Int, size: Dp = 24.dp): Painter {
    val context = LocalContext.current
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val px = with(density) { size.roundToPx().coerceAtLeast(1) }
    return remember(resId, px, config.uiMode, config.densityDpi) {
        runCatching {
            val drawable = context.getDrawable(resId)?.mutate()
            if (drawable != null) {
                BitmapPainter(drawable.toBitmap(width = px, height = px).asImageBitmap())
            } else {
                ColorPainter(Color.Transparent)
            }
        }.getOrElse { ColorPainter(Color.Transparent) }
    }
}

@Composable
private fun rememberExtendedBlurRadiusPx(context: Context): Int {
    fun read(): Int {
        val pct =
            try {
                Settings.System.getIntForUser(
                        context.contentResolver,
                        "custom_qs_blur_intensity",
                        100,
                        UserHandle.USER_CURRENT,
                    )
                    .coerceIn(0, 200)
            } catch (_: Throwable) {
                100
            }
        return (MAX_BLUR_RADIUS_PX * (pct / 100f)).roundToInt().coerceIn(0, 180)
    }
    var radius by remember { mutableIntStateOf(read()) }
    DisposableEffect(context) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    radius = read()
                }
            }
        context.contentResolver.registerContentObserver(
            Settings.System.getUriFor("custom_qs_blur_intensity"),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return radius
}

@Composable
fun CustomExtendedBrightnessPanel(
    gammaValue: Int,
    valueRange: IntRange,
    autoMode: Boolean,
    onBrightnessDrag: (Int) -> Unit,
    onBrightnessStop: (Int) -> Unit,
    onToggleAuto: suspend () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val isDark = isSystemInDarkTheme()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isEs = remember { Locale.getDefault().language.equals("es", ignoreCase = true) }

    val blurEnabled = remember {
        try {
            CrossWindowBlurListeners.CROSS_WINDOW_BLUR_SUPPORTED &&
                Settings.Global.getInt(
                    context.contentResolver,
                    Settings.Global.DISABLE_WINDOW_BLURS,
                    0,
                ) == 0
        } catch (_: Throwable) {
            false
        }
    }
    val blurRadiusPx = rememberExtendedBlurRadiusPx(context)
    val useBlur = blurEnabled && blurRadiusPx > 0

    val uiModeManager = remember { context.getSystemService(UiModeManager::class.java) }
    val colorDisplayManager = remember { context.getSystemService(ColorDisplayManager::class.java) }

    var darkOn by remember(isDark) { mutableStateOf(isDark) }
    var nightLightOn by remember {
        mutableStateOf(runCatching { colorDisplayManager?.isNightDisplayActivated ?: false }.getOrDefault(false))
    }
    var extraDimOn by remember {
        mutableStateOf(
            runCatching { colorDisplayManager?.isReduceBrightColorsActivated ?: false }.getOrDefault(false)
        )
    }

    val span = (valueRange.last - valueRange.first).coerceAtLeast(1).toFloat()
    var fraction by remember(gammaValue) {
        mutableFloatStateOf(((gammaValue - valueRange.first) / span).coerceIn(0f, 1f))
    }
    val percent = (fraction * 100f).roundToInt().coerceIn(0, 100)

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = true,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.let { w ->
                w.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                w.setDimAmount(0f)
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                if (useBlur) {
                    w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    w.attributes =
                        w.attributes.apply {
                            this.blurBehindRadius = blurRadiusPx
                        }
                } else {
                    w.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
            }
        }

        val scrimColor =
            if (useBlur) {
                Color.Black.copy(alpha = if (isDark) SCRIM_ALPHA_DARK else SCRIM_ALPHA_LIGHT)
            } else {
                MaterialTheme.colorScheme.surface.copy(alpha = SCRIM_ALPHA_NO_BLUR)
            }

        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier.fillMaxSize()
                    .background(scrimColor)
                    .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) }
                    .safeDrawingPadding()
                    .padding(24.dp),
        ) {
            val sliderHeight = if (isLandscape) 220.dp else 320.dp
            val sliderWidth = if (isLandscape) 104.dp else 124.dp

            val contentBlock: @Composable () -> Unit = {
                var trackHeightPx by remember { mutableFloatStateOf(1f) }
                val fillColor = MaterialTheme.colorScheme.primary
                val onFillColor = MaterialTheme.colorScheme.onPrimary
                val trackBg =
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                        alpha = if (useBlur) 0.55f else 0.92f
                    )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier =
                        Modifier.pointerInput(Unit) {
                            detectTapGestures(onTap = { /* consume inside */ })
                        },
                ) {
                    Text(
                        text = "$percent%",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    Box(
                        modifier =
                            Modifier.size(width = sliderWidth, height = sliderHeight)
                                .clip(RoundedCornerShape(36.dp))
                                .background(trackBg)
                                .onSizeChanged { trackHeightPx = it.height.toFloat().coerceAtLeast(1f) }
                                .pointerInput(valueRange) {
                                    detectVerticalDragGestures(
                                        onDragStart = { offset ->
                                            val f = (1f - offset.y / trackHeightPx).coerceIn(0f, 1f)
                                            fraction = f
                                            onBrightnessDrag(
                                                (valueRange.first + f * span)
                                                    .roundToInt()
                                                    .coerceIn(valueRange)
                                            )
                                        },
                                        onVerticalDrag = { change, _ ->
                                            change.consume()
                                            val f =
                                                (1f - change.position.y / trackHeightPx)
                                                    .coerceIn(0f, 1f)
                                            val prevEdge = fraction == 0f || fraction == 1f
                                            val nextEdge = f == 0f || f == 1f
                                            if (!prevEdge && nextEdge) {
                                                haptic.performHapticFeedback(
                                                    HapticFeedbackType.TextHandleMove
                                                )
                                            }
                                            fraction = f
                                            onBrightnessDrag(
                                                (valueRange.first + f * span)
                                                    .roundToInt()
                                                    .coerceIn(valueRange)
                                            )
                                        },
                                        onDragEnd = {
                                            onBrightnessStop(
                                                (valueRange.first + fraction * span)
                                                    .roundToInt()
                                                    .coerceIn(valueRange)
                                            )
                                        },
                                        onDragCancel = {
                                            onBrightnessStop(
                                                (valueRange.first + fraction * span)
                                                    .roundToInt()
                                                    .coerceIn(valueRange)
                                            )
                                        },
                                    )
                                },
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .fillMaxHeight(fraction.coerceAtLeast(0.02f))
                                    .background(fillColor)
                        )
                        Icon(
                            painter =
                                rememberSafeDrawablePainter(
                                    if (autoMode) R.drawable.ic_qs_brightness_auto_on
                                    else R.drawable.ic_qs_brightness_auto_off,
                                    size = 30.dp,
                                ),
                            contentDescription = null,
                            tint = if (fraction > 0.22f) onFillColor else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 24.dp).size(30.dp),
                        )
                    }
                }
            }

            val togglesBlock: @Composable () -> Unit = {
                val hasAuto = remember {
                    context.resources.getBoolean(
                        com.android.internal.R.bool.config_automatic_brightness_available
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier.pointerInput(Unit) {
                            detectTapGestures(onTap = { /* consume inside */ })
                        },
                ) {
                    if (hasAuto) {
                        FrostedBrightnessToggle(
                            iconRes =
                                if (autoMode) R.drawable.ic_qs_brightness_auto_on
                                else R.drawable.ic_qs_brightness_auto_off,
                            label = if (isEs) "Auto" else "Auto",
                            checked = autoMode,
                            useBlur = useBlur,
                            onToggle = { scope.launch { onToggleAuto() } },
                        )
                    }
                    FrostedBrightnessToggle(
                        iconRes = R.drawable.vd_theme,
                        label = if (isEs) "Oscuro" else "Dark",
                        checked = darkOn,
                        useBlur = useBlur,
                        onToggle = { next ->
                            darkOn = next
                            runCatching { uiModeManager?.setNightModeActivated(next) }
                        },
                    )
                    FrostedBrightnessToggle(
                        iconRes = R.drawable.vd_night_light,
                        label = if (isEs) "Nocturna" else "Night",
                        checked = nightLightOn,
                        useBlur = useBlur,
                        onToggle = { next ->
                            nightLightOn = next
                            runCatching { colorDisplayManager?.setNightDisplayActivated(next) }
                        },
                    )
                    FrostedBrightnessToggle(
                        iconRes = R.drawable.vd_dim,
                        label = if (isEs) "Extra Dim" else "Extra Dim",
                        checked = extraDimOn,
                        useBlur = useBlur,
                        onToggle = { next ->
                            extraDimOn = next
                            runCatching {
                                colorDisplayManager?.setReduceBrightColorsActivated(next)
                            }
                        },
                    )
                }
            }

            if (isLandscape) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    contentBlock()
                    togglesBlock()
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    contentBlock()
                    togglesBlock()
                }
            }
        }
    }
}

@Composable
private fun FrostedBrightnessToggle(
    @DrawableRes iconRes: Int,
    label: String,
    checked: Boolean,
    useBlur: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val corner by animateDpAsState(targetValue = if (checked) 32.dp else 20.dp, label = "ToggleCorner")
    val bg by
        animateColorAsState(
            targetValue =
                if (checked) MaterialTheme.colorScheme.primary
                else
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                        alpha = if (useBlur) 0.52f else 0.90f
                    ),
            label = "ToggleBg",
        )
    val fg by
        animateColorAsState(
            targetValue =
                if (checked) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurface,
            label = "ToggleFg",
        )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(72.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier.size(60.dp)
                    .clip(RoundedCornerShape(corner))
                    .background(bg)
                    .toggleable(
                        value = checked,
                        role = Role.Switch,
                        onValueChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggle(it)
                        },
                    ),
        ) {
            Icon(
                painter = rememberSafeDrawablePainter(iconRes, size = 24.dp),
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
