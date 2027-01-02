/*
 * SPDX-FileCopyrightText: 2026 CustomOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.view.layout.sections

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.Barrier
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.axdynamicbar.data.source.MediaIslandManager
import com.android.systemui.axdynamicbar.domain.AxDynamicBarInteractor
import com.android.systemui.axdynamicbar.model.IslandEvent
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.viewmodel.KeyguardClockViewModel
import com.android.systemui.keyguard.ui.viewmodel.KeyguardSmartspaceViewModel
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.statusbar.lockscreen.LockscreenSmartspaceController
import dagger.Lazy
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.omnirom.omnijaws.client.OmniJawsClient

/**
 * CustomOS native Lockscreen Smartspace (At a Glance).
 *
 * Activated when `lockscreen_smartspace_enabled` is ON and Google's proprietary
 * `BcSmartspaceDataPlugin` is absent. Displays:
 * - Row 1: localized date + inline OmniJaws weather icon & temperature
 * - Row 2: highest-priority contextual subtitle (Now Playing media, upcoming calendar event,
 *          next alarm within 24h, localized weather condition/city, or charging/low battery)
 */
@SysUISingleton
class CustomSmartspaceSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    @Application private val scope: CoroutineScope,
    private val smartspaceController: LockscreenSmartspaceController,
    private val keyguardClockViewModel: KeyguardClockViewModel,
    private val keyguardSmartspaceViewModel: KeyguardSmartspaceViewModel,
    private val mediaIslandManager: MediaIslandManager,
    private val dynamicBar: AxDynamicBarInteractor,
    private val userTracker: UserTracker,
    private val activityStarter: ActivityStarter,
    private val falsingManager: Lazy<FalsingManager>,
) : KeyguardSection(), OmniJawsClient.OmniJawsObserver {

    private data class CalendarItem(
        val eventId: Long,
        val title: String,
        val beginMs: Long,
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var headerRow: LinearLayout? = null
    private var dateView: TextView? = null
    private var weatherGroup: LinearLayout? = null
    private var weatherIcon: ImageView? = null
    private var weatherTemp: TextView? = null
    private var subtitleView: TextView? = null

    private var active = false
    private var receiverRegistered = false
    private var omniRegistered = false
    private var colorModeObserverRegistered = false
    private var mediaJob: Job? = null
    private var dozeJob: Job? = null
    private var calendarJob: Job? = null

    private var currentMedia: IslandEvent.Media? = null
    private var currentWeather: OmniJawsClient.WeatherInfo? = null
    private var currentCalendar: CalendarItem? = null
    private var nextAlarmMs: Long? = null
    private var batteryPct: Int = -1
    private var batteryCharging: Boolean = false
    private var lastCalendarQueryMs: Long = 0L

    private var subtitleClickAction: (() -> Unit)? = null

    private val colorModeObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            applyWidgetColorMode()
        }
    }

    private fun readWidgetColorMode(): Int {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_WIDGETS_COLOR_MODE,
                COLOR_MODE_DEFAULT,
                UserHandle.USER_CURRENT,
            )
        }.getOrDefault(COLOR_MODE_DEFAULT)
    }

    private fun applyWidgetColorMode() {
        val mode = readWidgetColorMode()
        val primaryColor: Int
        val secondaryColor: Int
        when (mode) {
            COLOR_MODE_MONET_ACCENT -> {
                primaryColor = runCatching {
                    context.getColor(android.R.color.system_accent1_200)
                }.getOrElse {
                    val tv = TypedValue()
                    if (context.theme.resolveAttribute(android.R.attr.colorAccent, tv, true)) {
                        tv.data
                    } else {
                        Color.WHITE
                    }
                }
                secondaryColor = Color.argb(
                    230,
                    Color.red(primaryColor),
                    Color.green(primaryColor),
                    Color.blue(primaryColor),
                )
            }
            COLOR_MODE_PURE_WHITE -> {
                primaryColor = Color.WHITE
                secondaryColor = Color.WHITE
            }
            else -> {
                primaryColor = Color.WHITE
                secondaryColor = Color.argb(235, 255, 255, 255)
            }
        }
        dateView?.setTextColor(primaryColor)
        weatherTemp?.setTextColor(primaryColor)
        subtitleView?.setTextColor(secondaryColor)
        weatherIcon?.let { iconView ->
            if (mode == COLOR_MODE_DEFAULT) {
                iconView.clearColorFilter()
            } else {
                iconView.setColorFilter(primaryColor, PorterDuff.Mode.SRC_IN)
            }
        }
    }

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_DATE_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_LOCALE_CHANGED -> {
                    updateDate()
                    refreshAlarm()
                    maybeRefreshCalendar(force = intent.action != Intent.ACTION_TIME_TICK)
                    renderSubtitle()
                }
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> {
                    refreshAlarm()
                    renderSubtitle()
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    updateBatteryFromIntent(intent)
                    renderSubtitle()
                }
            }
        }
    }

    private fun shouldShow(): Boolean =
        !smartspaceController.isEnabled && smartspaceController.isWeatherEnabled

    private fun Int.dp(): Int =
        (this * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun onTap(view: View, action: () -> Unit) {
        if (falsingManager.get().isFalseTap(FalsingManager.LOW_PENALTY)) return
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        action()
    }

    private fun launchIntent(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        activityStarter.postStartActivityDismissingKeyguard(intent, /* delay= */ 0)
    }

    private fun openCalendar(eventId: Long? = null) {
        val intent = if (eventId != null) {
            Intent(Intent.ACTION_VIEW).setData(
                ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            )
        } else {
            val builder = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
            ContentUris.appendId(builder, System.currentTimeMillis())
            Intent(Intent.ACTION_VIEW).setData(builder.build())
        }
        runCatching { launchIntent(intent) }
    }

    private fun openWeather() {
        val intent = Intent(Intent.ACTION_MAIN).setClassName(
            "org.omnirom.omnijaws",
            "org.omnirom.omnijaws.SettingsActivity",
        )
        runCatching { launchIntent(intent) }
    }

    private fun openAlarms() {
        runCatching { launchIntent(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
    }

    override fun addViews(constraintLayout: ConstraintLayout) {
        active = shouldShow()
        if (!active) return

        val container = LinearLayout(context).apply {
            id = R.id.custom_smartspace_view
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 4.dp(), 0, 6.dp())
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val dateTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(3f, 0f, 1.5f, Color.argb(110, 0, 0, 0))
            isClickable = true
            isFocusable = true
            setOnClickListener { v -> onTap(v) { openCalendar() } }
        }
        header.addView(dateTv)

        val weatherRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setPadding(10.dp(), 0, 0, 0)
            setOnClickListener { v -> onTap(v) { openWeather() } }
        }

        val sepTv = TextView(context).apply {
            text = "·"
            setTextColor(Color.argb(170, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, 8.dp(), 0)
            setShadowLayer(2f, 0f, 1f, Color.argb(100, 0, 0, 0))
        }
        weatherRow.addView(sepTv)

        val wIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(20.dp(), 20.dp()).apply {
                marginEnd = 5.dp()
            }
        }
        weatherRow.addView(wIcon)

        val wTemp = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            setShadowLayer(3f, 0f, 1.5f, Color.argb(110, 0, 0, 0))
        }
        weatherRow.addView(wTemp)
        header.addView(weatherRow)

        val subTv = TextView(context).apply {
            setTextColor(Color.argb(235, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(2.5f, 0f, 1f, Color.argb(105, 0, 0, 0))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = 4.dp()
            }
            setOnClickListener { v ->
                subtitleClickAction?.let { action -> onTap(v, action) }
            }
        }

        container.addView(header)
        container.addView(subTv)
        constraintLayout.addView(container)

        rootView = container
        headerRow = header
        dateView = dateTv
        weatherGroup = weatherRow
        weatherIcon = wIcon
        weatherTemp = wTemp
        subtitleView = subTv
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        if (!active || rootView == null) return

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_LOCALE_CHANGED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
            val sticky = runCatching {
                context.registerReceiver(broadcastReceiver, filter, Context.RECEIVER_EXPORTED)
            }.getOrNull()
            receiverRegistered = true
            sticky?.let { updateBatteryFromIntent(it) }
        }

        if (!omniRegistered) {
            runCatching {
                OmniJawsClient.get().addObserver(context, this)
                omniRegistered = true
            }
        }

        if (!colorModeObserverRegistered) {
            runCatching {
                context.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_WIDGETS_COLOR_MODE),
                    false,
                    colorModeObserver,
                    UserHandle.USER_ALL,
                )
                colorModeObserverRegistered = true
            }
        }

        mediaJob?.cancel()
        mediaJob = scope.launch(Dispatchers.Main.immediate) {
            mediaIslandManager.mediaEvent.collect { event ->
                currentMedia = event
                renderSubtitle()
            }
        }

        dozeJob?.cancel()
        dozeJob = scope.launch(Dispatchers.Main.immediate) {
            dynamicBar.isDozing.collect { dozing ->
                val alpha = if (dozing) 0.85f else 1f
                rootView?.alpha = alpha
                if (!dozing) {
                    updateDate()
                    refreshAlarm()
                    refreshWeather()
                    maybeRefreshCalendar(force = false)
                    renderSubtitle()
                }
            }
        }

        updateDate()
        refreshAlarm()
        refreshWeather()
        maybeRefreshCalendar(force = true)
        renderSubtitle()
        applyWidgetColorMode()
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        if (!active || rootView == null) return

        val isLargeClock = keyguardClockViewModel.isLargeClockVisible.value
        val belowLargeClock =
            isLargeClock && keyguardClockViewModel.shouldDateWeatherBeBelowLargeClock.value
        val dateWeatherPaddingStart = KeyguardSmartspaceViewModel.getDateWeatherStartMargin(context)

        val gravity = if (belowLargeClock) Gravity.CENTER_HORIZONTAL else Gravity.START
        rootView?.gravity = gravity
        headerRow?.gravity = gravity or Gravity.CENTER_VERTICAL
        subtitleView?.gravity = gravity

        constraintSet.apply {
            constrainWidth(R.id.custom_smartspace_view, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.custom_smartspace_view, ConstraintSet.WRAP_CONTENT)
            connect(
                R.id.custom_smartspace_view,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                dateWeatherPaddingStart,
            )
            connect(
                R.id.custom_smartspace_view,
                ConstraintSet.END,
                if (keyguardSmartspaceViewModel.isFullWidthShade.value) {
                    ConstraintSet.PARENT_ID
                } else {
                    R.id.split_shade_guideline
                },
                ConstraintSet.END,
                dateWeatherPaddingStart,
            )
            if (belowLargeClock) {
                connect(
                    R.id.custom_smartspace_view,
                    ConstraintSet.TOP,
                    ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE,
                    ConstraintSet.BOTTOM,
                    context.resources.getDimensionPixelSize(R.dimen.smartspace_padding_vertical),
                )
            } else if (isLargeClock) {
                connect(
                    R.id.custom_smartspace_view,
                    ConstraintSet.TOP,
                    R.id.small_clock_guideline_top,
                    ConstraintSet.BOTTOM,
                    4.dp(),
                )
            } else {
                connect(
                    R.id.custom_smartspace_view,
                    ConstraintSet.TOP,
                    ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
                    ConstraintSet.BOTTOM,
                    4.dp(),
                )
            }

            createBarrier(
                R.id.smart_space_barrier_bottom,
                Barrier.BOTTOM,
                0,
                *intArrayOf(
                    R.id.custom_smartspace_view,
                    R.id.keyguard_slice_view,
                    R.id.keyguard_weather_area,
                ),
            )
            createBarrier(
                R.id.smart_space_barrier_top,
                Barrier.TOP,
                0,
                R.id.custom_smartspace_view,
            )
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        mediaJob?.cancel()
        mediaJob = null
        dozeJob?.cancel()
        dozeJob = null
        calendarJob?.cancel()
        calendarJob = null

        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(broadcastReceiver) }
            receiverRegistered = false
        }
        if (omniRegistered) {
            runCatching { OmniJawsClient.get().removeObserver(context, this) }
            omniRegistered = false
        }
        if (colorModeObserverRegistered) {
            runCatching { context.contentResolver.unregisterContentObserver(colorModeObserver) }
            colorModeObserverRegistered = false
        }

        rootView?.let { constraintLayout.removeView(it) }
        rootView = null
        headerRow = null
        dateView = null
        weatherGroup = null
        weatherIcon = null
        weatherTemp = null
        subtitleView = null
        active = false
    }

    override fun weatherUpdated() {
        mainHandler.post {
            refreshWeather()
            renderSubtitle()
        }
    }

    override fun weatherError(errorReason: Int) {
        if (errorReason == OmniJawsClient.EXTRA_ERROR_DISABLED) {
            mainHandler.post {
                currentWeather = null
                weatherGroup?.visibility = View.GONE
                renderSubtitle()
            }
        }
    }

    private fun updateDate() {
        val tv = dateView ?: return
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val pattern = DateFormat.getBestDateTimePattern(locale, "EEEMMMd")
        val raw = DateFormat.format(pattern, Date()).toString()
        tv.text = raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    private fun refreshWeather() {
        val group = weatherGroup ?: return
        try {
            val client = OmniJawsClient.get()
            if (!client.isOmniJawsEnabled(context)) {
                currentWeather = null
                group.visibility = View.GONE
                return
            }
            client.queryWeather(context)
            val info = client.weatherInfo
            currentWeather = info
            if (info != null && !info.temp.isNullOrBlank()) {
                val drawable = client.getWeatherConditionImage(context, info.conditionCode)
                weatherIcon?.setImageDrawable(drawable)
                weatherIcon?.visibility = if (drawable != null) View.VISIBLE else View.GONE
                weatherTemp?.text = "${info.temp}${info.tempUnits.orEmpty()}"
                group.visibility = View.VISIBLE
            } else {
                group.visibility = View.GONE
            }
        } catch (_: Throwable) {
            currentWeather = null
            group.visibility = View.GONE
        }
    }

    private fun refreshAlarm() {
        nextAlarmMs = runCatching {
            val am = context.getSystemService(AlarmManager::class.java)
            am?.getNextAlarmClock(userTracker.userId)?.triggerTime
        }.getOrNull()
    }

    private fun updateBatteryFromIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) {
            batteryPct = ((level * 100) / scale).coerceIn(0, 100)
        }
        batteryCharging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun maybeRefreshCalendar(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCalendarQueryMs < CALENDAR_REFRESH_MS) return
        lastCalendarQueryMs = now
        calendarJob?.cancel()
        calendarJob = scope.launch(Dispatchers.IO) {
            val next = queryNextCalendarEvent(now)
            withContext(Dispatchers.Main.immediate) {
                currentCalendar = next
                renderSubtitle()
            }
        }
    }

    private fun queryNextCalendarEvent(nowMs: Long): CalendarItem? {
        return try {
            val endMs = nowMs + 12L * 60L * 60L * 1000L
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
                ContentUris.appendId(this, nowMs)
                ContentUris.appendId(this, endMs)
            }.build()
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.ALL_DAY,
            )
            val selection = "${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ? AND " +
                "${CalendarContract.Instances.VISIBLE} = 1"
            val args = arrayOf(CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString())
            context.contentResolver.query(
                uri,
                projection,
                selection,
                args,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val allDay = c.getInt(3) != 0
                    val title = c.getString(1)?.trim()
                    if (!allDay && !title.isNullOrEmpty()) {
                        return CalendarItem(
                            eventId = c.getLong(0),
                            title = title,
                            beginMs = c.getLong(2),
                        )
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun renderSubtitle() {
        val tv = subtitleView ?: return
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val isEs = locale.language.startsWith("es", ignoreCase = true)

        // 1. Now Playing media
        val media = currentMedia
        if (media != null && media.isPlaying && media.track.isNotBlank()) {
            val label = if (media.artist.isNotBlank()) {
                "♪  ${media.track} · ${media.artist}"
            } else {
                "♪  ${media.track}"
            }
            tv.text = label
            tv.visibility = View.VISIBLE
            subtitleClickAction = { mediaIslandManager.openMediaApp() }
            return
        }

        // 2. Upcoming calendar event (within 12h)
        val cal = currentCalendar
        val now = System.currentTimeMillis()
        if (cal != null && cal.beginMs >= now - 30L * 60L * 1000L) {
            val timeStr = DateFormat.getTimeFormat(context).format(Date(cal.beginMs))
            tv.text = "📅  ${cal.title} · $timeStr"
            tv.visibility = View.VISIBLE
            subtitleClickAction = { openCalendar(cal.eventId) }
            return
        }

        // 3. Next alarm within 24h
        val alarm = nextAlarmMs
        if (alarm != null && alarm > now && alarm - now <= 24L * 60L * 60L * 1000L) {
            val pattern = DateFormat.getBestDateTimePattern(
                locale,
                if (DateFormat.is24HourFormat(context)) "EEE HH:mm" else "EEE h:mm a",
            )
            val alarmStr = DateFormat.format(pattern, Date(alarm)).toString()
            tv.text = "⏰  $alarmStr"
            tv.visibility = View.VISIBLE
            subtitleClickAction = { openAlarms() }
            return
        }

        // 4. Weather condition & city
        val weather = currentWeather
        if (weather != null) {
            val cond = localizeCondition(weather.condition.orEmpty(), locale)
            val city = weather.city.orEmpty().trim()
            val detail = when {
                cond.isNotEmpty() && city.isNotEmpty() -> "$cond · $city"
                cond.isNotEmpty() -> cond
                city.isNotEmpty() -> city
                else -> ""
            }
            if (detail.isNotEmpty()) {
                tv.text = detail
                tv.visibility = View.VISIBLE
                subtitleClickAction = { openWeather() }
                return
            }
        }

        // 5. Charging or low battery context
        if (batteryCharging && batteryPct >= 0) {
            tv.text = if (isEs) "⚡  Cargando · $batteryPct%" else "⚡  Charging · $batteryPct%"
            tv.visibility = View.VISIBLE
            subtitleClickAction = null
            return
        }
        if (batteryPct in 1..15) {
            tv.text = if (isEs) "🔋  Batería baja · $batteryPct%" else "🔋  Low battery · $batteryPct%"
            tv.visibility = View.VISIBLE
            subtitleClickAction = null
            return
        }

        tv.visibility = View.GONE
        subtitleClickAction = null
    }

    private fun localizeCondition(condition: String, locale: Locale): String {
        if (condition.isBlank()) return ""
        val lower = condition.lowercase(Locale.ROOT)
        if (!locale.language.startsWith("en", ignoreCase = true)) {
            for ((key, resId) in WEATHER_CONDITIONS) {
                if (lower.contains(key)) {
                    return context.resources.getString(resId)
                }
            }
        }
        return lower.split(" ").joinToString(" ") { word ->
            word.replaceFirstChar { it.titlecase(locale) }
        }
    }

    companion object {
        private const val CALENDAR_REFRESH_MS = 5L * 60L * 1000L
        private const val KEY_WIDGETS_COLOR_MODE = "custom_ls_widgets_color_mode"
        private const val COLOR_MODE_DEFAULT = 0
        private const val COLOR_MODE_MONET_ACCENT = 1
        private const val COLOR_MODE_PURE_WHITE = 2

        private val WEATHER_CONDITIONS = mapOf(
            "clouds" to R.string.weather_condition_clouds,
            "rain" to R.string.weather_condition_rain,
            "clear" to R.string.weather_condition_clear,
            "storm" to R.string.weather_condition_storm,
            "snow" to R.string.weather_condition_snow,
            "wind" to R.string.weather_condition_wind,
            "mist" to R.string.weather_condition_mist,
        )
    }
}
