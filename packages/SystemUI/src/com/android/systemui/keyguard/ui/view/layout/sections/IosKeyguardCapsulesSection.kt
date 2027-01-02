/*
 * Copyright (C) 2026 CustomOS Project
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

package com.android.systemui.keyguard.ui.view.layout.sections

import android.app.AlarmManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.Barrier
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.axdynamicbar.domain.AxDynamicBarInteractor
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.domain.interactor.KeyguardBlueprintInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.viewmodel.KeyguardClockViewModel
import com.android.systemui.keyguard.ui.viewmodel.KeyguardSmartspaceViewModel
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.shared.R as sharedR
import dagger.Lazy
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@SysUISingleton
class IosKeyguardCapsulesSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    @Application private val scope: CoroutineScope,
    private val keyguardClockViewModel: KeyguardClockViewModel,
    private val keyguardSmartspaceViewModel: KeyguardSmartspaceViewModel,
    private val dynamicBar: AxDynamicBarInteractor,
    private val blueprintInteractor: Lazy<KeyguardBlueprintInteractor>,
    private val activityStarter: ActivityStarter,
    private val falsingManager: Lazy<FalsingManager>,
) : KeyguardSection() {

    companion object {
        const val KEY_ENABLED = "ios_keyguard_capsules_enabled"
        const val KEY_COLOR_MODE = "custom_ls_widgets_color_mode"
        const val COLOR_MODE_DEFAULT = 0
        const val COLOR_MODE_MONET_ACCENT = 1
        const val COLOR_MODE_PURE_WHITE = 2
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val enabledFlow = MutableStateFlow(false)
    private var scrollContainer: HorizontalScrollView? = null
    private var capsulesRow: LinearLayout? = null
    private var batteryChip: TextView? = null
    private var wifiChip: TextView? = null
    private var mobileChip: TextView? = null
    private var alarmChip: TextView? = null
    private var ringerChip: TextView? = null

    private var receiverRegistered = false
    private var networkCallbackRegistered = false
    private var mobileDataObserverRegistered = false
    private var visibilityJob: Job? = null

    private val enabledObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            val enabled = isEnabled()
            enabledFlow.value = enabled
            if (enabled) {
                updateConnectivity()
                updateAlarm()
                updateRinger()
                refreshBatteryChipColor()
            }
            blueprintInteractor.get().refreshBlueprint()
        }
    }

    private val colorModeObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (enabledFlow.value) {
                updateConnectivity()
                updateAlarm()
                updateRinger()
                refreshBatteryChipColor()
            }
        }
    }

    private val mobileDataObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            updateConnectivity()
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> updateAlarm()
                AudioManager.RINGER_MODE_CHANGED_ACTION,
                AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION -> updateRinger()
                WifiManager.WIFI_STATE_CHANGED_ACTION -> updateConnectivity()
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = postConnectivityUpdate()
        override fun onLost(network: Network) = postConnectivityUpdate()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            postConnectivityUpdate()
    }

    init {
        enabledFlow.value = isEnabled()
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_ENABLED),
                false,
                enabledObserver,
                UserHandle.USER_ALL,
            )
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_COLOR_MODE),
                false,
                colorModeObserver,
                UserHandle.USER_ALL,
            )
        }
    }

    private fun postConnectivityUpdate() {
        mainHandler.post { updateConnectivity() }
    }

    private fun isEnabled(): Boolean {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_ENABLED,
                0,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(false)
    }

    private fun Int.dp(): Int =
        (this * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun getColorMode(): Int {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_COLOR_MODE,
                COLOR_MODE_DEFAULT,
                UserHandle.USER_CURRENT,
            )
        }.getOrDefault(COLOR_MODE_DEFAULT)
    }

    private fun resolveWidgetTint(active: Boolean): Int {
        return when (getColorMode()) {
            COLOR_MODE_MONET_ACCENT -> {
                val accent = runCatching {
                    context.getColor(android.R.color.system_accent1_200)
                }.getOrElse {
                    val tv = TypedValue()
                    if (context.theme.resolveAttribute(android.R.attr.colorAccent, tv, true)) {
                        tv.data
                    } else {
                        Color.WHITE
                    }
                }
                if (active) accent
                else Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent))
            }
            COLOR_MODE_PURE_WHITE -> {
                if (active) Color.WHITE else Color.argb(235, 255, 255, 255)
            }
            else -> {
                if (active) Color.WHITE else Color.argb(175, 255, 255, 255)
            }
        }
    }

    private fun refreshBatteryChipColor() {
        val chip = batteryChip ?: return
        chip.setTextColor(resolveWidgetTint(active = true))
        chip.background = createCapsuleDrawable(active = true)
    }

    private fun createCapsuleDrawable(active: Boolean = true): Drawable {
        val mode = getColorMode()
        val strokeColor = when (mode) {
            COLOR_MODE_MONET_ACCENT -> {
                val accent = resolveWidgetTint(active = true)
                Color.argb(if (active) 128 else 64, Color.red(accent), Color.green(accent), Color.blue(accent))
            }
            COLOR_MODE_PURE_WHITE -> {
                if (active) Color.argb(140, 255, 255, 255) else Color.argb(72, 255, 255, 255)
            }
            else -> {
                if (active) Color.argb(86, 255, 255, 255) else Color.argb(44, 255, 255, 255)
            }
        }
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20.dp().toFloat()
            setColor(if (active) Color.argb(56, 255, 255, 255) else Color.argb(26, 255, 255, 255))
            setStroke(1.dp(), strokeColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20.dp().toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.argb(96, 255, 255, 255)),
            content,
            mask,
        )
    }

    private fun buildCapsuleView(endMarginDp: Int = 8): TextView {
        return TextView(context).apply {
            background = createCapsuleDrawable(active = true)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            gravity = Gravity.CENTER
            maxLines = 1
            isClickable = true
            isFocusable = true
            setShadowLayer(2f, 0f, 1f, Color.argb(85, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = endMarginDp.dp()
            }
        }
    }

    private fun setCapsuleStyle(chip: TextView?, emoji: String, label: CharSequence, active: Boolean) {
        chip ?: return
        chip.setCompoundDrawablesRelative(null, null, null, null)
        chip.setTextColor(resolveWidgetTint(active))
        chip.background = createCapsuleDrawable(active)
        chip.text = "$emoji $label"
    }

    private fun isToggleBlockedOnLockscreen(): Boolean {
        val blocked = runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                "custom_lockscreen_block_qs",
                0,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(false)
        if (!blocked) return false
        val km = context.getSystemService(KeyguardManager::class.java)
        return km != null && km.isKeyguardSecure && km.isKeyguardLocked
    }

    private fun onCapsuleTap(view: View, action: () -> Unit) {
        if (falsingManager.get().isFalseTap(FalsingManager.LOW_PENALTY)) return
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        action()
    }

    private fun launchDismissingKeyguard(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        activityStarter.postStartActivityDismissingKeyguard(intent, /* delay= */ 0)
    }

    private fun toggleWifi() {
        if (isToggleBlockedOnLockscreen()) {
            launchDismissingKeyguard(Intent(Settings.ACTION_WIFI_SETTINGS))
            return
        }
        val wm = context.getSystemService(WifiManager::class.java) ?: return
        val enabled = runCatching { wm.isWifiEnabled }.getOrDefault(false)
        runCatching {
            @Suppress("DEPRECATION")
            wm.isWifiEnabled = !enabled
        }
        mainHandler.postDelayed({ updateConnectivity() }, 200L)
    }

    private fun toggleMobileData() {
        if (isToggleBlockedOnLockscreen()) {
            launchDismissingKeyguard(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
            return
        }
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return
        val enabled = runCatching { tm.isDataEnabled }.getOrDefault(false)
        runCatching { tm.isDataEnabled = !enabled }
        mainHandler.postDelayed({ updateConnectivity() }, 200L)
    }

    private fun cycleRingerMode() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val nextMode = when (audio.ringerModeInternal) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        runCatching {
            audio.ringerModeInternal = nextMode
            updateRinger()
        }
    }

    override fun addViews(constraintLayout: ConstraintLayout) {
        // Always attach the container so toggling the setting ON/OFF takes effect immediately
        // on blueprint refresh without requiring a SystemUI restart.
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        batteryChip = buildCapsuleView(endMarginDp = 7).apply {
            setOnClickListener { v ->
                onCapsuleTap(v) { launchDismissingKeyguard(Intent(Intent.ACTION_POWER_USAGE_SUMMARY)) }
            }
        }.also { row.addView(it) }

        wifiChip = buildCapsuleView(endMarginDp = 7).apply {
            setOnClickListener { v -> onCapsuleTap(v) { toggleWifi() } }
            setOnLongClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                launchDismissingKeyguard(Intent(Settings.ACTION_WIFI_SETTINGS))
                true
            }
        }.also { row.addView(it) }

        mobileChip = buildCapsuleView(endMarginDp = 7).apply {
            setOnClickListener { v -> onCapsuleTap(v) { toggleMobileData() } }
            setOnLongClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                launchDismissingKeyguard(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
                true
            }
        }.also { row.addView(it) }

        alarmChip = buildCapsuleView(endMarginDp = 7).apply {
            setOnClickListener { v ->
                onCapsuleTap(v) { launchDismissingKeyguard(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
            }
        }.also { row.addView(it) }

        ringerChip = buildCapsuleView(endMarginDp = 0).apply {
            setOnClickListener { v -> onCapsuleTap(v) { cycleRingerMode() } }
            setOnLongClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                launchDismissingKeyguard(Intent(Settings.ACTION_SOUND_SETTINGS))
                true
            }
        }.also { row.addView(it) }

        val scroller = HorizontalScrollView(context).apply {
            id = R.id.ios_keyguard_capsules_view
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            visibility = if (isEnabled()) View.VISIBLE else View.GONE
            addView(row)
        }

        constraintLayout.addView(scroller)
        capsulesRow = row
        scrollContainer = scroller
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        val scroller = scrollContainer ?: return

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            }
            val stickyBattery = context.registerReceiver(stateReceiver, filter, Context.RECEIVER_EXPORTED)
            receiverRegistered = true
            stickyBattery?.let { updateBattery(it) }
        }

        if (!networkCallbackRegistered) {
            runCatching {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm?.registerNetworkCallback(req, networkCallback)
                networkCallbackRegistered = true
            }
        }

        if (!mobileDataObserverRegistered) {
            runCatching {
                context.contentResolver.registerContentObserver(
                    Settings.Global.getUriFor("mobile_data"),
                    false,
                    mobileDataObserver,
                )
                mobileDataObserverRegistered = true
            }
        }

        // Fade smoothly during AOD / doze / bouncer to prevent OLED burn-in and clutter,
        // without fighting ConstraintSet visibility when toggling the feature.
        enabledFlow.value = isEnabled()
        visibilityJob?.cancel()
        visibilityJob = scope.launch(Dispatchers.Main.immediate) {
            combine(
                enabledFlow,
                dynamicBar.isDozing,
                dynamicBar.dozeAmount.map { it > 0.05f }.distinctUntilChanged(),
                dynamicBar.isBouncerShowing,
            ) { enabled, dozing, dozeAmt, bouncer ->
                enabled && !dozing && !dozeAmt && !bouncer
            }.distinctUntilChanged().collect { visible ->
                scroller.animate().cancel()
                val targetAlpha = if (visible) 1f else 0f
                listOf(batteryChip, wifiChip, mobileChip, alarmChip, ringerChip).forEach { chip ->
                    chip?.isEnabled = visible
                    chip?.isClickable = visible
                }
                scroller.animate().alpha(targetAlpha).setDuration(if (visible) 180L else 120L).start()
            }
        }

        updateConnectivity()
        updateAlarm()
        updateRinger()
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val emoji = if (charging) "⚡" else "🔋"
        setCapsuleStyle(batteryChip, emoji, "$pct%", active = true)
    }

    private fun updateConnectivity() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wm = context.getSystemService(WifiManager::class.java)
        val tm = context.getSystemService(TelephonyManager::class.java)

        var wifiConnected = false
        runCatching {
            val activeCaps = cm?.getNetworkCapabilities(cm.activeNetwork)
            if (activeCaps != null) {
                wifiConnected = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }

        // Wi-Fi capsule
        val wifiEnabled = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        val wifiActive = wifiConnected || wifiEnabled
        val wifiLabel = if (wifiActive) {
            context.getString(R.string.kg_capsule_wifi)
        } else {
            context.getString(R.string.kg_capsule_off)
        }
        setCapsuleStyle(wifiChip, "🛜", wifiLabel, active = wifiActive)

        // Mobile data capsule
        val dataEnabled = runCatching { tm?.isDataEnabled == true }.getOrDefault(false)
        val networkLabel = if (dataEnabled) {
            val netType = runCatching { tm?.dataNetworkType ?: TelephonyManager.NETWORK_TYPE_UNKNOWN }
                .getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
            when (netType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G"
                TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_HSDPA,
                TelephonyManager.NETWORK_TYPE_HSUPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE,
                TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                else -> context.getString(R.string.kg_capsule_mobile_data)
            }
        } else {
            context.getString(R.string.kg_capsule_off)
        }
        setCapsuleStyle(mobileChip, "📶", networkLabel, active = dataEnabled)
    }

    private fun updateAlarm() {
        val am = context.getSystemService(AlarmManager::class.java)
        val next = am?.nextAlarmClock
        if (next != null) {
            val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
            val formatted = DateFormat.format(pattern, Date(next.triggerTime))
            setCapsuleStyle(alarmChip, "⏰", formatted, active = true)
            alarmChip?.visibility = View.VISIBLE
        } else {
            alarmChip?.visibility = View.GONE
        }
    }

    private fun updateRinger() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val (emoji, textRes, active) = when (audio.ringerModeInternal) {
            AudioManager.RINGER_MODE_SILENT ->
                Triple("🔕", R.string.kg_capsule_ringer_silent, false)
            AudioManager.RINGER_MODE_VIBRATE ->
                Triple("📳", R.string.kg_capsule_ringer_vibrate, true)
            else ->
                Triple("🔔", R.string.kg_capsule_ringer_normal, true)
        }
        setCapsuleStyle(ringerChip, emoji, context.getString(textRes), active = active)
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        if (scrollContainer == null) return
        val enabled = isEnabled()
        val isLargeClock = keyguardClockViewModel.isLargeClockVisible.value
        capsulesRow?.gravity =
            (if (isLargeClock) Gravity.CENTER_HORIZONTAL else Gravity.START) or Gravity.CENTER_VERTICAL

        val startPadding =
            context.resources.getDimensionPixelSize(clocksR.dimen.clock_padding_start) +
                context.resources.getDimensionPixelSize(clocksR.dimen.status_view_margin_horizontal)

        constraintSet.apply {
            constrainWidth(R.id.ios_keyguard_capsules_view, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.ios_keyguard_capsules_view, ConstraintSet.WRAP_CONTENT)
            setVisibility(
                R.id.ios_keyguard_capsules_view,
                if (enabled) View.VISIBLE else View.GONE,
            )
            setAlpha(R.id.ios_keyguard_capsules_view, if (enabled) 1f else 0f)

            val preCapsulesIds = if (isLargeClock) {
                intArrayOf(
                    ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE,
                    sharedR.id.date_smartspace_view_large,
                    sharedR.id.weather_smartspace_view_large,
                    sharedR.id.bc_smartspace_view,
                    R.id.custom_smartspace_view,
                    R.id.keyguard_slice_view,
                    R.id.keyguard_weather_area,
                )
            } else {
                intArrayOf(
                    ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL,
                    sharedR.id.bc_smartspace_view,
                    sharedR.id.date_smartspace_view,
                    R.id.custom_smartspace_view,
                    R.id.keyguard_slice_view,
                    R.id.keyguard_weather_area,
                )
            }

            // Non-circular barrier above capsules: handles both large & small clock layouts
            createBarrier(
                R.id.smart_space_pre_capsules_barrier,
                Barrier.BOTTOM,
                0,
                *preCapsulesIds,
            )

            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                startPadding,
            )
            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.END,
                if (keyguardSmartspaceViewModel.isFullWidthShade.value) {
                    ConstraintSet.PARENT_ID
                } else {
                    R.id.split_shade_guideline
                },
                ConstraintSet.END,
                startPadding,
            )
            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.TOP,
                R.id.smart_space_pre_capsules_barrier,
                ConstraintSet.BOTTOM,
                if (isLargeClock) 12.dp() else 10.dp(),
            )

            // Downstream barrier includes capsules only when enabled so notifications sit below
            if (enabled) {
                createBarrier(
                    R.id.smart_space_barrier_bottom,
                    Barrier.BOTTOM,
                    0,
                    *intArrayOf(
                        sharedR.id.bc_smartspace_view,
                        sharedR.id.date_smartspace_view,
                        R.id.custom_smartspace_view,
                        R.id.keyguard_slice_view,
                        R.id.keyguard_weather_area,
                        R.id.ios_keyguard_capsules_view,
                    ),
                )
            }
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        visibilityJob?.cancel()
        visibilityJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(stateReceiver) }
            receiverRegistered = false
        }
        if (networkCallbackRegistered) {
            runCatching {
                context.getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
        if (mobileDataObserverRegistered) {
            runCatching { context.contentResolver.unregisterContentObserver(mobileDataObserver) }
            mobileDataObserverRegistered = false
        }
        scrollContainer?.let {
            it.animate().cancel()
            if (it.parent == constraintLayout) {
                constraintLayout.removeView(it)
            }
        }
        scrollContainer = null
        capsulesRow = null
        batteryChip = null
        wifiChip = null
        mobileChip = null
        alarmChip = null
        ringerChip = null
    }
}
