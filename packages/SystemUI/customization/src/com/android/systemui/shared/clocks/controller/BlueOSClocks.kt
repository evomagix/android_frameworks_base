/*
 * SPDX-FileCopyrightText: 2026 GDmio (BlueOS)
 * SPDX-FileCopyrightText: 2026 m89wppy (BlueOS)
 * SPDX-License-Identifier: Apache-2.0
 *
 * Part of BlueOS by m89wppy: https://github.com/m89wppy/BlueOS
 * Reusing this code (as it is, changed or renamed)? Keep this notice, copy NOTICE and say
 * "based on BlueOS by m89wppy" with the link in your project's description. See LICENSE.
 */

package com.android.systemui.shared.clocks.controller

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.icu.text.SimpleDateFormat
import android.icu.util.Calendar as IcuCalendar
import android.icu.util.TimeZone
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.text.TextPaint
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.customization.clocks.utils.ContextUtils.getSafeStatusBarHeight
import com.android.systemui.customization.clocks.view.DefaultClockFaceLayout
import com.android.systemui.plugins.keyguard.VPointF
import com.android.systemui.plugins.keyguard.VRect
import com.android.systemui.plugins.keyguard.VRectF
import com.android.systemui.plugins.keyguard.data.model.AlarmData
import com.android.systemui.plugins.keyguard.data.model.WeatherData
import com.android.systemui.plugins.keyguard.data.model.ZenData
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAnimations
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAxisStyle
import com.android.systemui.plugins.keyguard.ui.clocks.ClockConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEventListeners
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPositionAnimationArgs
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPreviewConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.plugins.keyguard.ui.clocks.ThemeConfig
import com.android.systemui.plugins.keyguard.ui.clocks.TimeFormatKind
import java.io.PrintWriter
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared drawing helpers, 7x9 LED Dot Matrix glyphs, and geometric spec icons ported from BlueOS.
 */
object BlueOSClockGraphics {
    const val KEY_MATRIX_SHAPE = "custom_matrix_clock_shape"     // 0=round, 1=square, 2=diamond
    const val KEY_MATRIX_GRID = "custom_matrix_clock_grid"       // 1=show unlit LED grid
    const val KEY_MATRIX_LAYOUT = "custom_matrix_clock_layout"   // 0=row, 1=stacked
    const val KEY_MATRIX_INFO = "custom_matrix_clock_info"       // 1=date/bat/weather row

    const val KEY_FF_THEME = "custom_fastfetch_theme"            // 0=Monet, 1..9=terminal themes
    const val KEY_FF_LAYOUT = "custom_fastfetch_layout"          // 0=Classic, 1=Banner, 2=Minimal
    const val KEY_FF_FRAME = "custom_fastfetch_frame"            // 0=Rounded, 1=Window, 2=Sharp, 3=Frameless
    const val KEY_FF_DIGITS = "custom_fastfetch_digits"          // 0=Clean, 1=DotMatrix, 2=ASCII

    val MATRIX_7X9 = arrayOf(
        intArrayOf(0b0011100, 0b0110110, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0110110, 0b0011100), // 0
        intArrayOf(0b0001100, 0b0011100, 0b0111100, 0b0001100, 0b0001100, 0b0001100, 0b0001100, 0b0001100, 0b0111111), // 1
        intArrayOf(0b0111110, 0b1100011, 0b0000011, 0b0000110, 0b0011100, 0b0110000, 0b1100000, 0b1100000, 0b1111111), // 2
        intArrayOf(0b0111110, 0b1100011, 0b0000011, 0b0011110, 0b0000011, 0b0000011, 0b0000011, 0b1100011, 0b0111110), // 3
        intArrayOf(0b0000110, 0b0001110, 0b0011110, 0b0110110, 0b1100110, 0b1111111, 0b0000110, 0b0000110, 0b0000110), // 4
        intArrayOf(0b1111111, 0b1100000, 0b1100000, 0b1111110, 0b0000011, 0b0000011, 0b0000011, 0b1100011, 0b0111110), // 5
        intArrayOf(0b0011110, 0b0110000, 0b1100000, 0b1111110, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111110), // 6
        intArrayOf(0b1111111, 0b0000011, 0b0000110, 0b0001100, 0b0011000, 0b0011000, 0b0011000, 0b0011000, 0b0011000), // 7
        intArrayOf(0b0111110, 0b1100011, 0b1100011, 0b0111110, 0b1100011, 0b1100011, 0b1100011, 0b1100011, 0b0111110), // 8
        intArrayOf(0b0111110, 0b1100011, 0b1100011, 0b1100011, 0b0111111, 0b0000011, 0b0000110, 0b0001100, 0b0111100), // 9
    )

    val ASCII_DIGITS = arrayOf(
        arrayOf("█████", "█   █", "█   █", "█   █", "█████"),
        arrayOf("  ██ ", " ███ ", "  ██ ", "  ██ ", "█████"),
        arrayOf("█████", "    █", "█████", "█    ", "█████"),
        arrayOf("█████", "    █", " ████", "    █", "█████"),
        arrayOf("█   █", "█   █", "█████", "    █", "    █"),
        arrayOf("█████", "█    ", "█████", "    █", "█████"),
        arrayOf("█████", "█    ", "█████", "█   █", "█████"),
        arrayOf("█████", "    █", "   █ ", "  █  ", "  █  "),
        arrayOf("█████", "█   █", "█████", "█   █", "█████"),
        arrayOf("█████", "█   █", "█████", "    █", "█████"),
    )

    const val ICON_BATTERY = 0
    const val ICON_WEATHER = 1

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tmpRect = RectF()

    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    fun blendArgb(a: Int, b: Int, f: Float): Int {
        val t = f.coerceIn(0f, 1f)
        val aa = Color.alpha(a); val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a)
        return Color.argb(
            (aa + (Color.alpha(b) - aa) * t).roundToInt().coerceIn(0, 255),
            (ar + (Color.red(b) - ar) * t).roundToInt().coerceIn(0, 255),
            (ag + (Color.green(b) - ag) * t).roundToInt().coerceIn(0, 255),
            (ab + (Color.blue(b) - ab) * t).roundToInt().coerceIn(0, 255),
        )
    }

    fun drawSpecIcon(canvas: Canvas, icon: Int, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = (r * 0.28f).coerceAtLeast(1.2f)
        iconFill.color = color
        when (icon) {
            ICON_BATTERY -> {
                tmpRect.set(cx - r * 0.95f, cy - r * 0.55f, cx + r * 0.72f, cy + r * 0.55f)
                canvas.drawRoundRect(tmpRect, r * 0.22f, r * 0.22f, iconPaint)
                canvas.drawRect(cx + r * 0.78f, cy - r * 0.25f, cx + r * 1.05f, cy + r * 0.25f, iconFill)
            }
            ICON_WEATHER -> {
                canvas.drawCircle(cx, cy, r * 0.48f, iconPaint)
                for (i in 0 until 8) {
                    val ang = i * (Math.PI / 4.0)
                    val dx = kotlin.math.cos(ang).toFloat()
                    val dy = kotlin.math.sin(ang).toFloat()
                    canvas.drawLine(cx + dx * r * 0.68f, cy + dy * r * 0.68f, cx + dx * r * 0.98f, cy + dy * r * 0.98f, iconPaint)
                }
            }
        }
    }
}

/** Common base view for BlueOS Canvas lock/AOD clocks (Dot Matrix & Fastfetch). */
abstract class BlueOSBaseClockView(
    context: Context,
    protected val compact: Boolean,
) : View(context) {
    protected val cr = context.contentResolver
    protected val dp = context.resources.displayMetrics.density

    private val displayDate = Date()
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    private var timeZone = TimeZone.getDefault()
    private var is24Hour = DateFormat.is24HourFormat(context)
    private var timeFormat = makeFormat(if (is24Hour) "HH:mm" else "h:mm")
    private var dateFormat = makeFormat(DateFormat.getBestDateTimePattern(locale, "EEE d MMM"))

    protected var hoursText = "12"
    protected var minutesText = "00"
    protected var timeText = "12:00"
    protected var dateText = ""
    protected var batteryPct = 100
    protected var batteryCharging = false
    protected var weatherText: String? = null

    protected var dozeProgress = 0f
        private set
    protected var clockAccent: Int? = null
        private set
    protected var regionDark = true
        private set

    protected var lockDigitCol = Color.WHITE
    protected var lockTextCol = Color.WHITE
    protected var lockMutedCol = 0xFFD0DCEB.toInt()
    protected var lockAccentCol = 0xFF5FB2FF.toInt()
    protected var aodDigitCol = 0xFFC2C2C2.toInt()
    protected var aodTextCol = 0xFFA2A2A2.toInt()
    protected var aodMutedCol = 0xFF7A7A7A.toInt()
    protected var aodAccentCol = 0xFFB0B0B0.toInt()

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            reloadClockSettings()
            resolvePalette()
            refreshTime()
            requestLayout()
            invalidate()
        }
    }
    private var observing = false

    init {
        setWillNotDraw(false)
    }

    protected abstract fun observedKeys(): List<String>
    protected abstract fun reloadClockSettings()

    protected fun initView() {
        reloadClockSettings()
        resolvePalette()
        refreshTime()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        reloadClockSettings()
        resolvePalette()
        refreshTime()
        if (!observing) {
            observing = true
            for (k in observedKeys()) {
                runCatching {
                    cr.registerContentObserver(Settings.Secure.getUriFor(k), false, observer)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        if (observing) {
            observing = false
            runCatching { cr.unregisterContentObserver(observer) }
        }
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        resolvePalette()
        refreshTime()
    }

    fun setClockColors(seedColor: Int?, isDarkTheme: Boolean) {
        clockAccent = seedColor
        regionDark = isDarkTheme
        resolvePalette()
        invalidate()
    }

    fun setDozeProgress(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        if (abs(dozeProgress - clamped) < 0.002f) return
        dozeProgress = clamped
        invalidate()
    }

    fun setTimeZone(tz: TimeZone) {
        timeZone = tz
        timeFormat.timeZone = timeZone
        dateFormat.timeZone = timeZone
        refreshTime()
    }

    fun onTimeFormatChanged(is24HourFormat: Boolean) {
        if (is24Hour == is24HourFormat) return
        is24Hour = is24HourFormat
        timeFormat = makeFormat(if (is24Hour) "HH:mm" else "h:mm")
        refreshTime()
    }

    fun refreshTime() {
        val nowLocale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        if (nowLocale != locale) {
            locale = nowLocale
            timeFormat = makeFormat(if (is24Hour) "HH:mm" else "h:mm")
            dateFormat = makeFormat(DateFormat.getBestDateTimePattern(locale, "EEE d MMM"))
        }
        displayDate.time = System.currentTimeMillis()
        timeText = timeFormat.format(displayDate)
        val colon = timeText.indexOf(':')
        if (colon > 0 && colon < timeText.length - 1) {
            hoursText = timeText.substring(0, colon)
            minutesText = timeText.substring(colon + 1)
        } else {
            hoursText = timeText
            minutesText = ""
        }
        dateText = dateFormat.format(displayDate).replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(locale) else it.toString()
        }
        readBattery()
        weatherText = readOmniJawsTemp()
        invalidate()
    }

    private fun resolvePalette() {
        val sysAccent = runCatching {
            context.getColor(
                if (regionDark) android.R.color.system_accent1_200
                else android.R.color.system_accent1_600
            )
        }.getOrDefault(0xFF5FB2FF.toInt())
        val accent = clockAccent ?: sysAccent
        lockDigitCol = if (regionDark) Color.WHITE else 0xFF141D2B.toInt()
        lockTextCol = lockDigitCol
        lockMutedCol = if (regionDark) {
            BlueOSClockGraphics.blendArgb(lockTextCol, 0xFF9DB0C9.toInt(), 0.34f)
        } else {
            0xFF3E4B5E.toInt()
        }
        lockAccentCol = accent
        aodDigitCol = 0xFFC2C2C2.toInt()
        aodTextCol = 0xFFA2A2A2.toInt()
        aodMutedCol = 0xFF7A7A7A.toInt()
        aodAccentCol = BlueOSClockGraphics.blendArgb(accent, 0xFFB0B0B0.toInt(), 0.55f)
    }

    private fun readBattery() {
        val sticky = try { context.registerReceiver(null, batteryFilter) } catch (_: Throwable) { null }
        if (sticky == null) return
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) {
            batteryPct = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
        }
        val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        batteryCharging =
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun readOmniJawsTemp(): String? {
        return try {
            val uri = Uri.parse("content://org.omnirom.omnijaws.provider/weather")
            cr.query(uri, arrayOf("temperature"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val temp = c.getString(0)
                    if (!temp.isNullOrBlank()) "${temp}°" else null
                } else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun makeFormat(pattern: String): SimpleDateFormat =
        SimpleDateFormat(pattern, locale).apply { timeZone = this@BlueOSBaseClockView.timeZone }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        val maxH = MeasureSpec.getSize(heightMeasureSpec)
        if (compact) {
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) (340f * dp).roundToInt() else maxW
            val desiredH = (88f * dp).roundToInt()
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) min(desiredH, maxH) else desiredH
            setMeasuredDimension(w, h)
        } else {
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) (380f * dp).roundToInt() else maxW
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) (400f * dp).roundToInt() else maxH
            setMeasuredDimension(w, h)
        }
    }
}

/** Shared ClockController for Fastfetch 2.0 and Dot Matrix lockscreen clocks. */
class BlueOSCustomClockController(
    private val appContext: Context,
    override val config: ClockConfig,
    seedColor: Int?,
    private val viewFactory: (Context, Boolean) -> BlueOSBaseClockView,
) : ClockController {
    override val eventListeners = ClockEventListeners()
    private val smallFace = Face(appContext, isLargeClock = false, seedColor = seedColor)
    private val largeFace = Face(appContext, isLargeClock = true, seedColor = seedColor)

    override val smallClock: ClockFaceController = smallFace
    override val largeClock: ClockFaceController = largeFace

    override val events =
        object : ClockEvents {
            override fun onTimeZoneChanged(timeZone: TimeZone) {
                smallFace.view.setTimeZone(timeZone)
                largeFace.view.setTimeZone(timeZone)
            }

            override fun onTimeFormatChanged(formatKind: TimeFormatKind) {
                val is24 = formatKind == TimeFormatKind.FULL_DAY
                smallFace.view.onTimeFormatChanged(is24)
                largeFace.view.onTimeFormatChanged(is24)
            }

            override fun onLocaleChanged(locale: Locale) {
                smallFace.view.refreshTime()
                largeFace.view.refreshTime()
            }

            override fun onWeatherDataChanged(data: WeatherData) = Unit
            override fun onAlarmDataChanged(data: AlarmData) = Unit
            override fun onZenDataChanged(data: ZenData) = Unit
        }

    override fun initialize(isDarkTheme: Boolean, dozeFraction: Float, foldFraction: Float) {
        smallFace.events.onThemeChanged(smallFace.theme.copy(isDarkTheme = isDarkTheme))
        largeFace.events.onThemeChanged(largeFace.theme.copy(isDarkTheme = isDarkTheme))
        smallFace.animations.doze(dozeFraction)
        largeFace.animations.doze(dozeFraction)
        smallFace.events.onTimeTick()
        largeFace.events.onTimeTick()
    }

    override fun dump(pw: PrintWriter) = pw.println("BlueOSCustomClockController(${config.id})")

    private fun ConstraintSet.applyBlueOSCustomLayout(): ConstraintSet = apply {
        val dp = appContext.resources.displayMetrics.density
        val startMargin =
            appContext.resources.getDimensionPixelSize(clocksR.dimen.clock_padding_start) +
                appContext.resources.getDimensionPixelSize(clocksR.dimen.status_view_margin_horizontal)
        val largeTop = appContext.getSafeStatusBarHeight() + (24f * dp).roundToInt()

        constrainWidth(ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE, ConstraintSet.MATCH_CONSTRAINT)
        constrainHeight(ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE, ConstraintSet.MATCH_CONSTRAINT)
        setMargin(ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE, ConstraintSet.TOP, largeTop)

        constrainWidth(ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL, ConstraintSet.MATCH_CONSTRAINT)
        constrainHeight(ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL, ConstraintSet.WRAP_CONTENT)
        connect(
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
            ConstraintSet.START,
            ConstraintSet.PARENT_ID,
            ConstraintSet.START,
            startMargin,
        )
        connect(
            ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
            ConstraintSet.END,
            ConstraintSet.PARENT_ID,
            ConstraintSet.END,
            (18f * dp).roundToInt(),
        )
    }

    private inner class Face(
        context: Context,
        isLargeClock: Boolean,
        seedColor: Int?,
    ) : ClockFaceController {
        override val view =
            viewFactory(context, !isLargeClock).apply {
                id =
                    if (isLargeClock) ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE
                    else ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL
                layoutParams =
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        gravity = Gravity.CENTER
                    }
                addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                    if (r > l && b > t) {
                        eventListeners.fire {
                            onBoundsChanged(
                                VRectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()),
                                isLargeClock,
                            )
                            onMaxSizeChanged(VPointF(r - l, b - t), isLargeClock)
                        }
                    }
                }
            }

        override val layout =
            object : DefaultClockFaceLayout(view) {
                override fun applyConstraints(constraints: ConstraintSet): ConstraintSet =
                    super.applyConstraints(constraints).applyBlueOSCustomLayout()

                override fun applyPreviewConstraints(
                    clockPreviewConfig: ClockPreviewConfig,
                    constraints: ConstraintSet,
                ): ConstraintSet =
                    super.applyPreviewConstraints(clockPreviewConfig, constraints)
                        .applyBlueOSCustomLayout()
            }

        override val config = ClockFaceConfig(hasCustomWeatherDataDisplay = isLargeClock)
        override var theme = ThemeConfig(isDarkTheme = true, seedColor = seedColor)

        override val events =
            object : ClockFaceEvents {
                override fun onTimeTick() = view.refreshTime()

                override fun onThemeChanged(theme: ThemeConfig) {
                    this@Face.theme = theme
                    view.setClockColors(theme.seedColor, theme.isDarkTheme)
                }

                override fun onFontSettingChanged(fontSizePx: Float) = Unit
                override fun onTargetRegionChanged(targetRegion: VRect) = Unit
                override fun onSecondaryDisplayChanged(onSecondaryDisplay: Boolean) = Unit
            }

        override val animations =
            object : ClockAnimations {
                override fun enter() = view.refreshTime()

                override fun doze(fraction: Float) {
                    if (!fraction.isFinite()) return
                    val p = fraction.coerceIn(0f, 1f)
                    view.setDozeProgress(
                        if (ValueAnimator.areAnimatorsEnabled()) p
                        else if (p >= 0.5f) 1f else 0f,
                    )
                }

                override fun fold(fraction: Float) = Unit
                override fun charge() = Unit
                override fun onPositionAnimated(anim: ClockPositionAnimationArgs) = Unit
                override fun onPickerCarouselSwiping(swipingFraction: Float) = Unit
                override fun onFidgetTap(x: Float, y: Float) = Unit
                override fun onFontAxesChanged(style: ClockAxisStyle) = Unit
            }
    }
}

// =================================================================================================
// 1. 7x9 LED DOT MATRIX CLOCK (ported from BlueOS 1.1)
// =================================================================================================

class DotMatrixClockView(context: Context, compact: Boolean) : BlueOSBaseClockView(context, compact) {
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val monoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val dotRect = RectF()
    private val diamondPath = Path()

    private var shapeMode = 0 // 0=round LEDs, 1=rounded squares, 2=diamonds
    private var showGrid = true
    private var layoutMode = 0 // 0=row (39x11), 1=stacked (18x22)
    private var showInfo = true

    init {
        initView()
    }

    override fun observedKeys() = listOf(
        BlueOSClockGraphics.KEY_MATRIX_SHAPE,
        BlueOSClockGraphics.KEY_MATRIX_GRID,
        BlueOSClockGraphics.KEY_MATRIX_LAYOUT,
        BlueOSClockGraphics.KEY_MATRIX_INFO,
    )

    override fun reloadClockSettings() {
        shapeMode = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_MATRIX_SHAPE, 0).coerceIn(0, 2)
        showGrid = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_MATRIX_GRID, 1) != 0
        layoutMode = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_MATRIX_LAYOUT, 0).coerceIn(0, 1)
        showInfo = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_MATRIX_INFO, 1) != 0
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = dozeProgress
        val e = d * d * (3f - 2f * d)
        val digitCol = BlueOSClockGraphics.blendArgb(lockDigitCol, aodDigitCol, d)
        val accentCol = BlueOSClockGraphics.blendArgb(lockAccentCol, aodAccentCol, d)
        val minutesCol = if (clockAccent == null) accentCol else digitCol
        val mutedCol = BlueOSClockGraphics.blendArgb(lockMutedCol, aodMutedCol, d)
        val ghostCol = if (showGrid) BlueOSClockGraphics.withAlpha(digitCol, ((1f - e) * 34f).roundToInt()) else 0

        canvas.save()
        if (e > 0.001f) {
            val s = 1f - 0.04f * e
            canvas.scale(s, s, w * 0.5f, h * 0.40f)
        }
        if (compact) {
            val cols = if (showGrid) 39 else 37
            val rows = if (showGrid) 11 else 9
            val pad = if (showGrid) 1 else 0
            val maxH = (56f * dp).coerceAtMost(h - 10f * dp)
            val cell = min((w - 16f * dp) / cols, maxH / rows)
            drawUnifiedRowMatrix(canvas, 4f * dp, (h - rows * cell) * 0.5f, cell, pad, digitCol, minutesCol, accentCol, ghostCol, e)
        } else {
            val cx = w * 0.5f
            val infoH = if (showInfo) 32f * dp else 0f
            if (layoutMode == 1) {
                val cols = if (showGrid) 18 else 16
                val rows = if (showGrid) 22 else 20
                val pad = if (showGrid) 1 else 0
                val cell = min(min(w - 64f * dp, 250f * dp) / cols, min(h - infoH - 36f * dp, 300f * dp) / rows)
                val ox = cx - cols * cell * 0.5f
                val oy = max(16f * dp, (h - rows * cell - infoH) * 0.36f)
                drawUnifiedStackedMatrix(canvas, ox, oy, cell, pad, digitCol, minutesCol, ghostCol, e)
                if (showInfo) drawInfoRow(canvas, cx, oy + rows * cell + 26f * dp, mutedCol, accentCol, e)
            } else {
                val cols = if (showGrid) 39 else 37
                val rows = if (showGrid) 11 else 9
                val pad = if (showGrid) 1 else 0
                val cell = min(min(w - 28f * dp, 368f * dp) / cols, 122f * dp / rows)
                val ox = cx - cols * cell * 0.5f
                val oy = max(24f * dp, (h - rows * cell - infoH) * 0.37f)
                drawUnifiedRowMatrix(canvas, ox, oy, cell, pad, digitCol, minutesCol, accentCol, ghostCol, e)
                if (showInfo) drawInfoRow(canvas, cx, oy + rows * cell + 28f * dp, mutedCol, accentCol, e)
            }
        }
        canvas.restore()
    }

    private fun drawUnifiedRowMatrix(
        canvas: Canvas, ox: Float, oy: Float, cell: Float, pad: Int,
        digitCol: Int, minutesCol: Int, accentCol: Int, ghostCol: Int, e: Float,
    ) {
        val hStr = hoursText.padStart(2, '0').takeLast(2)
        val mStr = minutesText.padStart(2, '0').takeLast(2)
        val cols = 37 + pad * 2
        val rows = 9 + pad * 2

        if (Color.alpha(ghostCol) > 2) {
            for (gr in 0 until rows) {
                val py = oy + (gr + 0.5f) * cell
                for (gc in 0 until cols) {
                    if (pad > 0 && (gr == 0 || gr == rows - 1) && (gc == 0 || gc == cols - 1)) continue
                    drawDot(canvas, ox + (gc + 0.5f) * cell, py, cell, ghostCol, lit = false, e = e)
                }
            }
        }

        drawGlyph7x9(canvas, hStr[0], ox + pad * cell, oy + pad * cell, cell, digitCol, e)
        drawGlyph7x9(canvas, hStr[1], ox + (pad + 9) * cell, oy + pad * cell, cell, digitCol, e)
        val colonX = ox + (pad + 18 + 0.5f) * cell
        drawDot(canvas, colonX, oy + (pad + 2 + 0.5f) * cell, cell * 1.06f, accentCol, lit = true, e = e)
        drawDot(canvas, colonX, oy + (pad + 6 + 0.5f) * cell, cell * 1.06f, accentCol, lit = true, e = e)
        drawGlyph7x9(canvas, mStr[0], ox + (pad + 21) * cell, oy + pad * cell, cell, minutesCol, e)
        drawGlyph7x9(canvas, mStr[1], ox + (pad + 30) * cell, oy + pad * cell, cell, minutesCol, e)
    }

    private fun drawUnifiedStackedMatrix(
        canvas: Canvas, ox: Float, oy: Float, cell: Float, pad: Int,
        digitCol: Int, minutesCol: Int, ghostCol: Int, e: Float,
    ) {
        val hStr = hoursText.padStart(2, '0').takeLast(2)
        val mStr = minutesText.padStart(2, '0').takeLast(2)
        val cols = 16 + pad * 2
        val rows = 20 + pad * 2

        if (Color.alpha(ghostCol) > 2) {
            for (gr in 0 until rows) {
                val py = oy + (gr + 0.5f) * cell
                for (gc in 0 until cols) {
                    if (pad > 0 && (gr == 0 || gr == rows - 1) && (gc == 0 || gc == cols - 1)) continue
                    drawDot(canvas, ox + (gc + 0.5f) * cell, py, cell, ghostCol, lit = false, e = e)
                }
            }
        }
        drawGlyph7x9(canvas, hStr[0], ox + pad * cell, oy + pad * cell, cell, digitCol, e)
        drawGlyph7x9(canvas, hStr[1], ox + (pad + 9) * cell, oy + pad * cell, cell, digitCol, e)
        drawGlyph7x9(canvas, mStr[0], ox + pad * cell, oy + (pad + 11) * cell, cell, minutesCol, e)
        drawGlyph7x9(canvas, mStr[1], ox + (pad + 9) * cell, oy + (pad + 11) * cell, cell, minutesCol, e)
    }

    private fun drawGlyph7x9(canvas: Canvas, ch: Char, ox: Float, oy: Float, cell: Float, litCol: Int, e: Float) {
        val rows = BlueOSClockGraphics.MATRIX_7X9.getOrElse(ch - '0') { BlueOSClockGraphics.MATRIX_7X9[0] }
        for (r in 0 until 9) {
            val mask = rows[r]
            val py = oy + (r + 0.5f) * cell
            for (c in 0 until 7) {
                if (((mask shr (6 - c)) and 1) == 1) {
                    drawDot(canvas, ox + (c + 0.5f) * cell, py, cell, litCol, lit = true, e = e)
                }
            }
        }
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, cell: Float, color: Int, lit: Boolean, e: Float) {
        val baseR = cell * (if (lit) (0.31f - 0.045f * e) else 0.25f)
        if (lit) {
            val bloomAlpha = ((1f - e) * 48f).roundToInt()
            if (bloomAlpha > 3) {
                glowPaint.color = BlueOSClockGraphics.withAlpha(color, bloomAlpha)
                canvas.drawCircle(x, y, baseR * 1.95f, glowPaint)
            }
        }
        dotPaint.color = color
        when (shapeMode) {
            1 -> {
                dotRect.set(x - baseR, y - baseR, x + baseR, y + baseR)
                canvas.drawRoundRect(dotRect, baseR * 0.44f, baseR * 0.44f, dotPaint)
            }
            2 -> {
                val dr = baseR * 1.12f
                diamondPath.reset()
                diamondPath.moveTo(x, y - dr)
                diamondPath.lineTo(x + dr, y)
                diamondPath.lineTo(x, y + dr)
                diamondPath.lineTo(x - dr, y)
                diamondPath.close()
                canvas.drawPath(diamondPath, dotPaint)
            }
            else -> canvas.drawCircle(x, y, baseR, dotPaint)
        }
        if (lit && e < 0.85f && shapeMode == 0) {
            val coreAlpha = ((1f - e) * 72f).roundToInt()
            dotPaint.color = BlueOSClockGraphics.withAlpha(Color.WHITE, coreAlpha)
            canvas.drawCircle(x, y, baseR * 0.44f, dotPaint)
        }
    }

    private fun drawInfoRow(canvas: Canvas, cx: Float, y: Float, mutedCol: Int, accentCol: Int, e: Float) {
        monoPaint.textSize = 11.2f * dp
        monoPaint.letterSpacing = 0.10f
        monoPaint.textAlign = Paint.Align.LEFT
        monoPaint.color = mutedCol

        val datePart = dateText.uppercase(Locale.getDefault())
        val batPart = if (batteryPct >= 0) "$batteryPct%" else null
        val wxPart = weatherText
        val sep = "   ·   "
        val sepW = monoPaint.measureText(sep)
        val iconR = 4.6f * dp
        val iconPad = iconR * 2f + 4.5f * dp

        var totalW = monoPaint.measureText(datePart)
        if (batPart != null) totalW += sepW + iconPad + monoPaint.measureText(batPart)
        if (wxPart != null) totalW += sepW + iconPad + monoPaint.measureText(wxPart)

        var x = cx - totalW * 0.5f
        canvas.drawText(datePart, x, y, monoPaint)
        x += monoPaint.measureText(datePart)

        if (batPart != null) {
            monoPaint.color = BlueOSClockGraphics.withAlpha(mutedCol, 150)
            canvas.drawText(sep, x, y, monoPaint); x += sepW
            BlueOSClockGraphics.drawSpecIcon(
                canvas, BlueOSClockGraphics.ICON_BATTERY,
                x + iconR, y - 3.6f * dp, iconR,
                if (batteryCharging) accentCol else mutedCol,
            )
            x += iconPad
            monoPaint.color = mutedCol
            canvas.drawText(batPart, x, y, monoPaint)
            x += monoPaint.measureText(batPart)
        }
        if (wxPart != null) {
            monoPaint.color = BlueOSClockGraphics.withAlpha(mutedCol, 150)
            canvas.drawText(sep, x, y, monoPaint); x += sepW
            BlueOSClockGraphics.drawSpecIcon(
                canvas, BlueOSClockGraphics.ICON_WEATHER,
                x + iconR, y - 3.6f * dp, iconR,
                BlueOSClockGraphics.withAlpha(accentCol, ((1f - e * 0.35f) * 230f).roundToInt()),
            )
            x += iconPad
            monoPaint.color = mutedCol
            canvas.drawText(wxPart, x, y, monoPaint)
        }
    }
}

// =================================================================================================
// 2. FASTFETCH 2.0 TERMINAL LOCKSCREEN CLOCK (ported from BlueOS 1.1)
// =================================================================================================

class FastfetchClockView(context: Context, compact: Boolean) : BlueOSBaseClockView(context, compact) {
    private data class TermTheme(
        val bgRgb: Int,
        val digitCol: Int,
        val textCol: Int,
        val mutedCol: Int,
        val accentCol: Int,
        val swatches: IntArray,
    )

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val monoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val monoBold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val digitPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("google-sans-flex-clock", Typeface.BOLD)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cardRect = RectF()
    private val swatchRect = RectF()

    private var themeId = 0   // 0=Monet, 1..9=terminal palettes
    private var layoutId = 0  // 0=Classic, 1=Banner, 2=Minimal
    private var frameId = 0   // 0=Rounded Card, 1=Terminal Window, 2=Sharp Box, 3=Frameless
    private var digitId = 0   // 0=Clean, 1=DotMatrix, 2=ASCII

    private val kernelStr: String by lazy {
        runCatching { Os.uname().release.substringBefore('-') }.getOrDefault("Linux")
    }
    private val deviceStr: String by lazy {
        Build.MODEL?.take(20) ?: Build.DEVICE
    }

    init {
        initView()
    }

    override fun observedKeys() = listOf(
        BlueOSClockGraphics.KEY_FF_THEME,
        BlueOSClockGraphics.KEY_FF_LAYOUT,
        BlueOSClockGraphics.KEY_FF_FRAME,
        BlueOSClockGraphics.KEY_FF_DIGITS,
    )

    override fun reloadClockSettings() {
        themeId = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_FF_THEME, 0).coerceIn(0, THEMES.size)
        layoutId = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_FF_LAYOUT, 0).coerceIn(0, 2)
        frameId = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_FF_FRAME, 0).coerceIn(0, 3)
        digitId = Settings.Secure.getInt(cr, BlueOSClockGraphics.KEY_FF_DIGITS, 0).coerceIn(0, 2)
    }

    private fun activeTheme(): TermTheme {
        if (themeId == 0) {
            val bgRgb = if (regionDark) 0x12151C else 0xF2F5FA
            return TermTheme(
                bgRgb = bgRgb,
                digitCol = lockDigitCol,
                textCol = lockTextCol,
                mutedCol = lockMutedCol,
                accentCol = lockAccentCol,
                swatches = intArrayOf(
                    0xFFE06C75.toInt(), 0xFF98C379.toInt(), 0xFFE5C07B.toInt(),
                    lockAccentCol, 0xFFC678DD.toInt(), 0xFF56B6C2.toInt(),
                ),
            )
        }
        return THEMES[(themeId - 1).coerceIn(0, THEMES.lastIndex)]
    }

    private fun uptimeStr(): String {
        val mins = (SystemClock.elapsedRealtime() / 60_000L).coerceAtLeast(0L)
        val h = mins / 60L
        val m = mins % 60L
        return if (h > 0L) "${h}h ${m}m" else "${m}m"
    }

    private fun memStr(): String {
        return try {
            val am = context.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val totalGb = mi.totalMem / (1024f * 1024f * 1024f)
            val usedGb = (mi.totalMem - mi.availMem) / (1024f * 1024f * 1024f)
            String.format(Locale.US, "%.1f / %.0f GiB", usedGb, totalGb)
        } catch (_: Throwable) {
            "—"
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = dozeProgress
        val e = d * d * (3f - 2f * d)
        val th = activeTheme()

        val digitCol = BlueOSClockGraphics.blendArgb(th.digitCol, aodDigitCol, d)
        val textCol = BlueOSClockGraphics.blendArgb(th.textCol, aodTextCol, d)
        val mutedCol = BlueOSClockGraphics.blendArgb(th.mutedCol, aodMutedCol, d)
        val accentCol = BlueOSClockGraphics.blendArgb(th.accentCol, aodAccentCol, d)

        if (compact) {
            drawCompact(canvas, w, h, digitCol, accentCol, mutedCol, e)
            return
        }

        val cardW = min(w - 28f * dp, 356f * dp)
        val cardH = when (layoutId) {
            2 -> 170f * dp
            1 -> 244f * dp
            else -> 228f * dp
        }.coerceAtMost(h - 24f * dp)
        val left = (w - cardW) * 0.5f
        val top = max(14f * dp, (h - cardH) * 0.34f)
        cardRect.set(left, top, left + cardW, top + cardH)

        // Terminal frame (fades cleanly on AOD so burn-in stays minimal)
        val frameAlpha = ((1f - e) * 218f).roundToInt()
        if (frameId != 3 && frameAlpha > 4) {
            val radius = when (frameId) {
                2 -> 4f * dp
                else -> 20f * dp
            }
            bgPaint.color = (th.bgRgb and 0x00FFFFFF) or (frameAlpha shl 24)
            canvas.drawRoundRect(cardRect, radius, radius, bgPaint)
            borderPaint.strokeWidth = 1.2f * dp
            borderPaint.color = BlueOSClockGraphics.withAlpha(accentCol, ((1f - e) * 90f).roundToInt())
            canvas.drawRoundRect(cardRect, radius, radius, borderPaint)
        }

        val pad = 16f * dp
        var y = top + pad

        // Window title bar (if Terminal Window frame)
        if (frameId == 1 && e < 0.85f) {
            val dotR = 4.2f * dp
            val dotY = y + 5f * dp
            val cols = intArrayOf(0xFFFF5F56.toInt(), 0xFFFFBD2E.toInt(), 0xFF27C93F.toInt())
            val a = ((1f - e) * 235f).roundToInt()
            for (i in 0..2) {
                dotPaint.color = BlueOSClockGraphics.withAlpha(cols[i], a)
                canvas.drawCircle(left + pad + i * 14f * dp + dotR, dotY, dotR, dotPaint)
            }
            monoPaint.textSize = 10.5f * dp
            monoPaint.color = BlueOSClockGraphics.withAlpha(mutedCol, a)
            monoPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("customos@android ~", left + cardW - pad, dotY + 3.5f * dp, monoPaint)
            monoPaint.textAlign = Paint.Align.LEFT
            y += 20f * dp
        } else {
            // Prompt line
            monoBold.textSize = 11f * dp
            monoBold.color = accentCol
            canvas.drawText("❯ fastfetch", left + pad, y + 10f * dp, monoBold)
            monoPaint.textSize = 10.5f * dp
            monoPaint.color = mutedCol
            monoPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(dateText, left + cardW - pad, y + 10f * dp, monoPaint)
            monoPaint.textAlign = Paint.Align.LEFT
            y += 22f * dp
        }

        // Clock time block
        val clockBottomY = drawFastfetchTime(canvas, left + pad, y, cardW - pad * 2f, digitCol, accentCol, e)
        y = clockBottomY + 12f * dp

        // Subtle divider
        if (layoutId != 2) {
            borderPaint.strokeWidth = 1f * dp
            borderPaint.color = BlueOSClockGraphics.withAlpha(mutedCol, ((1f - e) * 65f).roundToInt())
            canvas.drawLine(left + pad, y, left + cardW - pad, y, borderPaint)
            y += 14f * dp

            val specs = buildList {
                add("OS" to "CustomOS 17")
                add("Host" to deviceStr)
                add("Kernel" to kernelStr)
                add("Uptime" to uptimeStr())
                add("Memory" to memStr())
                val batSuffix = if (batteryCharging) " ⚡" else ""
                val wx = weatherText?.let { "  ·  $it" } ?: ""
                add("Power" to "$batteryPct%$batSuffix$wx")
            }

            if (layoutId == 0) {
                // Classic 2-column: ASCII emblem left + specs right
                val artW = 86f * dp
                drawAsciiEmblem(canvas, left + pad, y, artW, accentCol, digitCol)
                drawSpecs(canvas, left + pad + artW + 10f * dp, y, cardW - pad * 2f - artW - 10f * dp, specs, accentCol, textCol, mutedCol)
            } else {
                // Banner: full-width compact 2-column specs
                drawSpecs(canvas, left + pad, y, cardW - pad * 2f, specs, accentCol, textCol, mutedCol)
            }
        } else {
            // Minimal: single telemetry footer
            monoPaint.textSize = 11f * dp
            monoPaint.color = mutedCol
            val wx = weatherText?.let { "  ·  $it" } ?: ""
            canvas.drawText("CustomOS 17  ·  $batteryPct%$wx", left + pad, y + 10f * dp, monoPaint)
        }

        // Bottom ANSI color swatches (fades on AOD)
        val swatchAlpha = ((1f - e) * 230f).roundToInt()
        if (swatchAlpha > 6 && layoutId != 2) {
            val sw = 16f * dp
            val sh = 7f * dp
            val gap = 4f * dp
            val sy = top + cardH - pad - sh
            var sx = left + cardW - pad - th.swatches.size * (sw + gap) + gap
            for (c in th.swatches) {
                bgPaint.color = BlueOSClockGraphics.withAlpha(c, swatchAlpha)
                swatchRect.set(sx, sy, sx + sw, sy + sh)
                canvas.drawRoundRect(swatchRect, 3f * dp, 3f * dp, bgPaint)
                sx += sw + gap
            }
        }
    }

    private fun drawCompact(
        canvas: Canvas, w: Float, h: Float,
        digitCol: Int, accentCol: Int, mutedCol: Int, e: Float,
    ) {
        val x = 6f * dp
        monoBold.textSize = 12f * dp
        monoBold.color = accentCol
        canvas.drawText(">_", x, h * 0.52f, monoBold)
        digitPaint.textSize = 36f * dp
        digitPaint.color = digitCol
        canvas.drawText(hoursText, x + 22f * dp, h * 0.62f, digitPaint)
        val hw = digitPaint.measureText(hoursText)
        digitPaint.color = accentCol
        canvas.drawText(":", x + 22f * dp + hw, h * 0.60f, digitPaint)
        val cw = digitPaint.measureText(":")
        digitPaint.color = BlueOSClockGraphics.blendArgb(accentCol, digitCol, 0.25f)
        canvas.drawText(minutesText, x + 22f * dp + hw + cw, h * 0.62f, digitPaint)
        if (e < 0.8f) {
            monoPaint.textSize = 10.5f * dp
            monoPaint.color = mutedCol
            canvas.drawText("$dateText · $batteryPct%", x + 22f * dp, h * 0.86f, monoPaint)
        }
    }

    private fun drawFastfetchTime(
        canvas: Canvas, x: Float, top: Float, availW: Float,
        digitCol: Int, accentCol: Int, e: Float,
    ): Float {
        return when (digitId) {
            1 -> {
                // Dot Matrix digits inside Fastfetch
                val hStr = hoursText.padStart(2, '0').takeLast(2)
                val mStr = minutesText.padStart(2, '0').takeLast(2)
                val cell = min(availW / 37f, 48f * dp / 9f)
                val ox = x + (availW - 37f * cell) * 0.5f
                fun glyph(ch: Char, gx: Float, col: Int) {
                    val rows = BlueOSClockGraphics.MATRIX_7X9.getOrElse(ch - '0') { BlueOSClockGraphics.MATRIX_7X9[0] }
                    dotPaint.color = col
                    for (r in 0 until 9) {
                        val mask = rows[r]
                        for (c in 0 until 7) {
                            if (((mask shr (6 - c)) and 1) == 1) {
                                canvas.drawCircle(gx + (c + 0.5f) * cell, top + (r + 0.5f) * cell, cell * 0.34f, dotPaint)
                            }
                        }
                    }
                }
                glyph(hStr[0], ox, digitCol)
                glyph(hStr[1], ox + 9f * cell, digitCol)
                dotPaint.color = accentCol
                canvas.drawCircle(ox + 18.5f * cell, top + 2.5f * cell, cell * 0.38f, dotPaint)
                canvas.drawCircle(ox + 18.5f * cell, top + 6.5f * cell, cell * 0.38f, dotPaint)
                glyph(mStr[0], ox + 21f * cell, accentCol)
                glyph(mStr[1], ox + 30f * cell, accentCol)
                top + 9f * cell
            }
            2 -> {
                // Block ASCII Figlet digits
                val hStr = hoursText.padStart(2, '0').takeLast(2)
                val mStr = minutesText.padStart(2, '0').takeLast(2)
                val cell = min(availW / 25f, 44f * dp / 5f)
                val ox = x + (availW - 25f * cell) * 0.5f
                fun drawAsciiDigit(ch: Char, gx: Float, col: Int) {
                    val g = BlueOSClockGraphics.ASCII_DIGITS.getOrElse(ch - '0') { BlueOSClockGraphics.ASCII_DIGITS[0] }
                    dotPaint.color = col
                    for (r in 0 until 5) {
                        for (c in 0 until 5) {
                            if (g[r][c] != ' ') {
                                canvas.drawRect(gx + c * cell, top + r * cell, gx + (c + 1) * cell + 0.5f, top + (r + 1) * cell + 0.5f, dotPaint)
                            }
                        }
                    }
                }
                drawAsciiDigit(hStr[0], ox, digitCol)
                drawAsciiDigit(hStr[1], ox + 6f * cell, digitCol)
                dotPaint.color = accentCol
                canvas.drawRect(ox + 12f * cell, top + 1f * cell, ox + 13f * cell, top + 2f * cell, dotPaint)
                canvas.drawRect(ox + 12f * cell, top + 3f * cell, ox + 13f * cell, top + 4f * cell, dotPaint)
                drawAsciiDigit(mStr[0], ox + 14f * cell, accentCol)
                drawAsciiDigit(mStr[1], ox + 20f * cell, accentCol)
                top + 5f * cell
            }
            else -> {
                digitPaint.textSize = 54f * dp
                val hw = digitPaint.measureText(hoursText)
                val cw = digitPaint.measureText(":")
                val mw = digitPaint.measureText(minutesText)
                val sx = x + (availW - (hw + cw + mw)) * 0.5f
                val baseline = top + 46f * dp
                digitPaint.color = digitCol
                canvas.drawText(hoursText, sx, baseline, digitPaint)
                digitPaint.color = BlueOSClockGraphics.withAlpha(accentCol, ((1f - e * 0.2f) * 255f).roundToInt())
                canvas.drawText(":", sx + hw, baseline - 3f * dp, digitPaint)
                digitPaint.color = accentCol
                canvas.drawText(minutesText, sx + hw + cw, baseline, digitPaint)
                baseline + 4f * dp
            }
        }
    }

    private fun drawAsciiEmblem(canvas: Canvas, x: Float, y: Float, w: Float, accentCol: Int, textCol: Int) {
        val art = arrayOf(
            "   ▄▄▄▄▄   ",
            " ▄▀     ▀▄ ",
            "█   ▄█▄   █",
            "█    ▀    █",
            " ▀▄     ▄▀ ",
            "   ▀▀▀▀▀   ",
        )
        monoBold.textSize = 10.5f * dp
        val lineH = 13.5f * dp
        for ((i, line) in art.withIndex()) {
            monoBold.color = if (i == 2 || i == 3) accentCol else textCol
            canvas.drawText(line, x, y + (i + 1) * lineH, monoBold)
        }
    }

    private fun drawSpecs(
        canvas: Canvas, x: Float, y: Float, availW: Float,
        specs: List<Pair<String, String>>,
        accentCol: Int, textCol: Int, mutedCol: Int,
    ) {
        monoBold.textSize = 10.8f * dp
        monoPaint.textSize = 10.8f * dp
        val lineH = 15.2f * dp
        val keyW = 54f * dp
        for ((idx, pair) in specs.withIndex()) {
            val ly = y + (idx + 1) * lineH
            monoBold.color = accentCol
            canvas.drawText(pair.first, x, ly, monoBold)
            monoPaint.color = mutedCol
            canvas.drawText(":", x + keyW - 6f * dp, ly, monoPaint)
            monoPaint.color = textCol
            val maxValW = (availW - keyW - 2f * dp).coerceAtLeast(30f * dp)
            val ellipsized = android.text.TextUtils.ellipsize(
                pair.second, monoPaint, maxValW, android.text.TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(ellipsized, x + keyW + 2f * dp, ly, monoPaint)
        }
    }

    companion object {
        private val THEMES = arrayOf(
            // 1: Catppuccin Mocha
            TermTheme(0x1E1E2E, 0xFFCDD6F4.toInt(), 0xFFCDD6F4.toInt(), 0xFFA6ADC8.toInt(), 0xFF89B4FA.toInt(),
                intArrayOf(0xFFF38BA8.toInt(), 0xFFA6E3A1.toInt(), 0xFFF9E2AF.toInt(), 0xFF89B4FA.toInt(), 0xFFCBA6F7.toInt(), 0xFF94E2D5.toInt())),
            // 2: Tokyo Night
            TermTheme(0x1A1B26, 0xFFC0CAF5.toInt(), 0xFFC0CAF5.toInt(), 0xFF9AA5CE.toInt(), 0xFF7AA2F7.toInt(),
                intArrayOf(0xFFF7768E.toInt(), 0xFF9ECE6A.toInt(), 0xFFE0AF68.toInt(), 0xFF7AA2F7.toInt(), 0xFFBB9AF7.toInt(), 0xFF7DCFFF.toInt())),
            // 3: Gruvbox Dark
            TermTheme(0x282828, 0xFFFBF1C7.toInt(), 0xFFEBDBB2.toInt(), 0xFFBDAE93.toInt(), 0xFFFABD2F.toInt(),
                intArrayOf(0xFFFB4934.toInt(), 0xFFB8BB26.toInt(), 0xFFFABD2F.toInt(), 0xFF83A598.toInt(), 0xFFD3869B.toInt(), 0xFF8EC07C.toInt())),
            // 4: Nord
            TermTheme(0x2E3440, 0xFFECEFF4.toInt(), 0xFFE5E9F0.toInt(), 0xFFD8DEE9.toInt(), 0xFF88C0D0.toInt(),
                intArrayOf(0xFFBF616A.toInt(), 0xFFA3BE8C.toInt(), 0xFFEBCB8B.toInt(), 0xFF81A1C1.toInt(), 0xFFB48EAD.toInt(), 0xFF88C0D0.toInt())),
            // 5: Dracula
            TermTheme(0x282A36, 0xFFF8F8F2.toInt(), 0xFFF8F8F2.toInt(), 0xFFBDBED0.toInt(), 0xFFBD93F9.toInt(),
                intArrayOf(0xFFFF5555.toInt(), 0xFF50FA7B.toInt(), 0xFFF1FA8C.toInt(), 0xFFBD93F9.toInt(), 0xFFFF79C6.toInt(), 0xFF8BE9FD.toInt())),
            // 6: Rosé Pine
            TermTheme(0x191724, 0xFFE0DEF4.toInt(), 0xFFE0DEF4.toInt(), 0xFF908CAA.toInt(), 0xFFEBBCBA.toInt(),
                intArrayOf(0xFFEB6F92.toInt(), 0xFF31748F.toInt(), 0xFFF6C177.toInt(), 0xFF9CCFD8.toInt(), 0xFFC4A7E7.toInt(), 0xFFEBBCBA.toInt())),
            // 7: Phosphor Green
            TermTheme(0x061108, 0xFF66FF99.toInt(), 0xFF3CE87A.toInt(), 0xFF28A458.toInt(), 0xFF00FF66.toInt(),
                intArrayOf(0xFF00FF66.toInt(), 0xFF3CE87A.toInt(), 0xFF66FF99.toInt(), 0xFF28A458.toInt(), 0xFF1A7A40.toInt(), 0xFF99FFBB.toInt())),
            // 8: Amber CRT
            TermTheme(0x140E05, 0xFFFFCA66.toInt(), 0xFFFFB038.toInt(), 0xFFC28228.toInt(), 0xFFFFA014.toInt(),
                intArrayOf(0xFFFFA014.toInt(), 0xFFFFB038.toInt(), 0xFFFFCA66.toInt(), 0xFFC28228.toInt(), 0xFF8C5A18.toInt(), 0xFFFFDC99.toInt())),
            // 9: Deep Ocean
            TermTheme(0x0B1526, 0xFFF2F8FF.toInt(), 0xFFDCEBFF.toInt(), 0xFF8EB2DC.toInt(), 0xFF32B4FF.toInt(),
                intArrayOf(0xFF32B4FF.toInt(), 0xFF5EEAD4.toInt(), 0xFF93C5FD.toInt(), 0xFF60A5FA.toInt(), 0xFFA78BFA.toInt(), 0xFF38BDF8.toInt())),
        )
    }
}

// =================================================================================================
// PROGRAMMATIC VECTOR THUMBNAILS (Fastfetch & Dot Matrix)
// =================================================================================================

object BlueOSClockThumbnails {
    fun forClockId(clockId: String, resources: Resources): Drawable =
        ClockThumbDrawable(clockId, resources.displayMetrics.density)

    private class ClockThumbDrawable(
        private val clockId: String,
        private val dp: Float,
    ) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val aux = RectF()
        private var alphaVal = 255
        private var activeFilter: ColorFilter? = null

        override fun getIntrinsicWidth(): Int = (46f * dp).roundToInt()
        override fun getIntrinsicHeight(): Int = (46f * dp).roundToInt()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = min(b.width(), b.height()).toFloat()
            if (s <= 2f) return
            val ox = b.left + (b.width() - s) * 0.5f
            val oy = b.top + (b.height() - s) * 0.5f

            fill.colorFilter = activeFilter
            stroke.colorFilter = activeFilter

            canvas.save()
            canvas.translate(ox, oy)
            val full = BlueOSClockGraphics.withAlpha(Color.WHITE, alphaVal)
            val soft = BlueOSClockGraphics.withAlpha(Color.WHITE, (alphaVal * 0.52f).roundToInt())
            val mid = BlueOSClockGraphics.withAlpha(Color.WHITE, (alphaVal * 0.72f).roundToInt())

            when (clockId) {
                com.android.systemui.shared.clocks.BLUEOS_MATRIX_CLOCK_ID -> drawMatrixGlyph(canvas, s, full, mid)
                else -> drawFastfetchGlyph(canvas, s, full, soft)
            }
            canvas.restore()
        }

        private fun drawFastfetchGlyph(canvas: Canvas, s: Float, full: Int, soft: Int) {
            stroke.color = full
            stroke.strokeWidth = s * 0.072f
            canvas.drawLine(s * 0.14f, s * 0.22f, s * 0.34f, s * 0.36f, stroke)
            canvas.drawLine(s * 0.34f, s * 0.36f, s * 0.14f, s * 0.50f, stroke)
            canvas.drawLine(s * 0.41f, s * 0.50f, s * 0.62f, s * 0.50f, stroke)

            val bh = s * 0.068f
            val r = bh * 0.5f
            val ys = floatArrayOf(0.67f, 0.81f)
            val widths = floatArrayOf(0.50f, 0.38f)
            for (i in 0..1) {
                val cy = s * ys[i]
                fill.color = full
                aux.set(s * 0.14f, cy - r, s * 0.29f, cy + r)
                canvas.drawRoundRect(aux, r, r, fill)
                fill.color = soft
                aux.set(s * 0.36f, cy - r, s * (0.36f + widths[i]), cy + r)
                canvas.drawRoundRect(aux, r, r, fill)
            }
        }

        private fun drawMatrixGlyph(canvas: Canvas, s: Float, full: Int, mid: Int) {
            val g0 = intArrayOf(0b0110, 0b1001, 0b1001, 0b1001, 0b0110)
            val g9 = intArrayOf(0b0110, 0b1001, 0b0111, 0b0001, 0b0110)
            val g3 = intArrayOf(0b1110, 0b0001, 0b0110, 0b0001, 0b1110)
            val cell = s * 0.082f
            val rad = cell * 0.37f
            val ox = (s - 9.5f * cell) * 0.5f + cell * 0.5f
            val oy = (s - 11.2f * cell) * 0.5f + cell * 0.5f

            fun drawMini(g: IntArray, x0: Float, y0: Float, col: Int) {
                fill.color = col
                for (row in 0 until 5) {
                    val m = g[row]
                    for (c in 0 until 4) {
                        if (((m shr (3 - c)) and 1) == 1) {
                            canvas.drawCircle(x0 + c * cell, y0 + row * cell, rad, fill)
                        }
                    }
                }
            }
            drawMini(g0, ox, oy, full)
            drawMini(g9, ox + 5.5f * cell, oy, full)
            drawMini(g3, ox, oy + 6.2f * cell, mid)
            drawMini(g0, ox + 5.5f * cell, oy + 6.2f * cell, mid)
        }

        override fun setAlpha(alpha: Int) { alphaVal = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) {
            activeFilter = colorFilter
            invalidateSelf()
        }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun mutate(): Drawable = this
    }
}
