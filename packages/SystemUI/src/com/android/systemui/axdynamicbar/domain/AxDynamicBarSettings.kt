package com.android.systemui.axdynamicbar.domain

import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import com.android.systemui.axdynamicbar.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.EVENT_TYPE_IDS
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.util.settings.SecureSettings
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

@SysUISingleton
class AxDynamicBarSettings @Inject constructor(
    @Main private val mainHandler: Handler,
    private val secureSettings: SecureSettings,
) {
    companion object {
        const val KEY_ENABLED = "ax_dynamic_bar_enabled"
        const val KEY_EVENTS = "ax_dynamic_bar_events"
        const val KEY_KEYGUARD_ENABLED = "ax_dynamic_bar_keyguard_enabled"
        const val KEY_KEYGUARD_BATTERY_CHIP_MODE = "ax_dynamic_bar_keyguard_battery_chip_mode"
        const val KEY_COMPACT_NOTIFICATIONS = "ax_dynamic_bar_compact_notifications"
        const val KEY_HAPTICS = "ax_dynamic_bar_haptics"
        const val KEY_CHIP_MORPH = "ax_dynamic_bar_chip_morph"
        const val KEY_CHIP_STYLE = "ax_dynamic_bar_chip_style"
        const val KEY_KEYGUARD_MUSIC_PILL = "ax_dynamic_bar_keyguard_music_pill"
        const val KEY_NOW_PLAYING = "custom_dynamic_bar_now_playing"

        // CustomOS: one on/off Secure setting per event type, e.g. ax_dynamic_bar_event_media
        const val KEY_EVENT_PREFIX = "ax_dynamic_bar_event_"

        // CustomOS defaults: only media and ongoing activities (calls, timers,
        // recordings, navigation and other ongoing chips) are on out of the box.
        val DEFAULT_DISABLED_EVENTS = setOf(
            "sports", "bluetooth", "hotspot", "charging", "alarm", "ringer", "vpn",
            "clipboard", "notification", "app_switch", "torch", "biometric_unlock",
        )
    }

    private val _isEnabled = MutableStateFlow(false)
    @get:JvmName("getIsEnabled") val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isKeyguardEnabled = MutableStateFlow(false)
    val isKeyguardEnabled: StateFlow<Boolean> = _isKeyguardEnabled.asStateFlow()

    private val _keyguardBatteryChipMode = MutableStateFlow(1)
    val keyguardBatteryChipMode: StateFlow<Int> = _keyguardBatteryChipMode.asStateFlow()

    private val _compactNotifications = MutableStateFlow(true)
    val compactNotifications: StateFlow<Boolean> = _compactNotifications.asStateFlow()

    private val _hapticsEnabled = MutableStateFlow(true)
    val hapticsEnabled: StateFlow<Boolean> = _hapticsEnabled.asStateFlow()

    private val _chipMorphEnabled = MutableStateFlow(true)
    val chipMorphEnabled: StateFlow<Boolean> = _chipMorphEnabled.asStateFlow()

    private val _chipStyle = MutableStateFlow(0)
    val chipStyle: StateFlow<Int> = _chipStyle.asStateFlow()

    private val _isKeyguardMusicPillEnabled = MutableStateFlow(true)
    val isKeyguardMusicPillEnabled: StateFlow<Boolean> = _isKeyguardMusicPillEnabled.asStateFlow()

    private val _isNowPlayingEnabled = MutableStateFlow(true)
    val isNowPlayingEnabled: StateFlow<Boolean> = _isNowPlayingEnabled.asStateFlow()

    private val _disabledEventTypes = MutableStateFlow<Set<String>>(emptySet())
    val disabledEventTypes: StateFlow<Set<String>> = _disabledEventTypes.asStateFlow()

    init {
        refresh()
    }

    private val settingsObserver =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }

    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        refresh()
        secureSettings.registerContentObserverForUserSync(
            KEY_ENABLED,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_EVENTS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_ENABLED,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_BATTERY_CHIP_MODE,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_COMPACT_NOTIFICATIONS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_HAPTICS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_CHIP_MORPH,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_CHIP_STYLE,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_MUSIC_PILL,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_NOW_PLAYING,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        for (typeId in EVENT_TYPE_IDS.values) {
            secureSettings.registerContentObserverForUserSync(
                KEY_EVENT_PREFIX + typeId,
                false,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
    }

    fun destroy() {
        if (!initialized) return
        initialized = false
        secureSettings.getContentResolver().unregisterContentObserver(settingsObserver)
    }

    private fun refresh() {
        _isEnabled.value =
            secureSettings.getIntForUser(KEY_ENABLED, 1, UserHandle.USER_CURRENT) == 1 // CustomOS: on by default
        _isKeyguardEnabled.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_ENABLED, 0, UserHandle.USER_CURRENT) == 1 // CustomOS: off by default
        _keyguardBatteryChipMode.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_BATTERY_CHIP_MODE, 1, UserHandle.USER_CURRENT)
        _compactNotifications.value =
            secureSettings.getIntForUser(KEY_COMPACT_NOTIFICATIONS, 1, UserHandle.USER_CURRENT) == 1
        _hapticsEnabled.value =
            secureSettings.getIntForUser(KEY_HAPTICS, 1, UserHandle.USER_CURRENT) == 1
        _chipMorphEnabled.value =
            secureSettings.getIntForUser(KEY_CHIP_MORPH, 1, UserHandle.USER_CURRENT) == 1
        _chipStyle.value =
            secureSettings.getIntForUser(KEY_CHIP_STYLE, 0, UserHandle.USER_CURRENT)
        _isKeyguardMusicPillEnabled.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_MUSIC_PILL, 1, UserHandle.USER_CURRENT) == 1
        _isNowPlayingEnabled.value =
            secureSettings.getIntForUser(KEY_NOW_PLAYING, 1, UserHandle.USER_CURRENT) == 1

        val json = secureSettings.getStringForUser(KEY_EVENTS, UserHandle.USER_CURRENT) ?: ""
        val jsonDisabled: Set<String> =
            try {
                if (json.isBlank()) emptySet()
                else {
                    val arr = JSONArray(json)
                    (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
                }
            } catch (_: Exception) {
                emptySet()
            }
        val switchDisabled = EVENT_TYPE_IDS.values.filterTo(HashSet()) { typeId ->
            val default = if (typeId in DEFAULT_DISABLED_EVENTS) 0 else 1
            secureSettings.getIntForUser(KEY_EVENT_PREFIX + typeId, default, UserHandle.USER_CURRENT) == 0
        }
        _disabledEventTypes.value = jsonDisabled + switchDisabled
    }

    fun isEventEnabled(event: IslandEvent): Boolean {
        val typeId = EVENT_TYPE_IDS[event::class.java] ?: return true
        return typeId !in _disabledEventTypes.value
    }

    fun isNotificationEventsActive(): Boolean =
        _isEnabled.value && "notification" !in _disabledEventTypes.value

    fun isKeyguardBiometricUnlockEventsActive(): Boolean =
        _isEnabled.value && _isKeyguardEnabled.value &&
            "biometric_unlock" !in _disabledEventTypes.value
}
