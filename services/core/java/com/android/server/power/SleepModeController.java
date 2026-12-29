/*
 * Copyright (C) 2021 Havoc-OS
 * Copyright (C) 2026 Lunaris-AOSP
 * Copyright (C) 2026 CustomOS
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
package com.android.server.power;

import static android.provider.Settings.Global.ZEN_MODE_IMPORTANT_INTERRUPTIONS;
import static android.provider.Settings.Global.ZEN_MODE_OFF;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.SensorPrivacyManager;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Slog;

import com.android.internal.util.ArrayUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Applies and restores device radios, sensors, ringer/DND, grayscale, and battery saver
 * states when Sleep Mode is toggled on or off.
 */
public final class SleepModeController {
    private static final String TAG = "SleepModeController";
    private static final String CHANNEL_ID = "custom_sleep_mode";
    private static final int SLEEP_NOTIFICATION_ID = 727;
    public static final String ACTION_SLEEP_MODE_TURN_OFF =
            "android.intent.action.CUSTOM_SLEEP_MODE_TURN_OFF";

    private static final String STATE_WIFI = "wifi";
    private static final String STATE_BLUETOOTH = "bluetooth";
    private static final String STATE_CELLULAR = "cellular";
    private static final String STATE_SENSORS = "sensors";
    private static final String STATE_RINGER = "ringer";
    private static final String STATE_ZEN = "zen";
    private static final String STATE_GRAYSCALE = "grayscale";
    private static final String STATE_BATTERY_SAVER = "battery_saver";

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private AudioManager mAudioManager;
    private NotificationManager mNotificationManager;
    private WifiManager mWifiManager;
    private SensorPrivacyManager mSensorPrivacyManager;
    private PowerManager mPowerManager;
    private BluetoothAdapter mBluetoothAdapter;
    private boolean mSleepModeEnabled;

    private final BroadcastReceiver mTurnOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ACTION_SLEEP_MODE_TURN_OFF.equals(intent.getAction())) {
                Settings.Secure.putIntForUser(
                        mContext.getContentResolver(),
                        Settings.Secure.SLEEP_MODE_ENABLED,
                        0,
                        UserHandle.USER_CURRENT);
            }
        }
    };

    public SleepModeController(Context context) {
        mContext = context;
        mAudioManager = context.getSystemService(AudioManager.class);
        mNotificationManager = context.getSystemService(NotificationManager.class);
        mWifiManager = context.getSystemService(WifiManager.class);
        mSensorPrivacyManager = context.getSystemService(SensorPrivacyManager.class);
        mPowerManager = context.getSystemService(PowerManager.class);
        mBluetoothAdapter = BluetoothAdapter.getDefaultAdapter();

        mSleepModeEnabled = Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_ENABLED,
                0,
                UserHandle.USER_CURRENT) == 1;

        mContext.registerReceiver(
                mTurnOffReceiver,
                new IntentFilter(ACTION_SLEEP_MODE_TURN_OFF),
                Context.RECEIVER_NOT_EXPORTED);

        ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                update();
            }
        };
        mContext.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.SLEEP_MODE_ENABLED),
                false,
                observer,
                UserHandle.USER_ALL);
    }

    private void update() {
        boolean enabled = Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_ENABLED,
                0,
                UserHandle.USER_CURRENT) == 1;
        if (enabled == mSleepModeEnabled) return;
        mSleepModeEnabled = enabled;
        if (enabled) {
            enable();
        } else {
            disable();
        }
    }

    private TelephonyManager getTelephonyManager() {
        TelephonyManager tm = mContext.getSystemService(TelephonyManager.class);
        if (tm == null) return null;
        int subId = SubscriptionManager.getDefaultDataSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            SubscriptionManager sm = mContext.getSystemService(SubscriptionManager.class);
            if (sm != null) {
                int[] active = sm.getActiveSubscriptionIdList();
                if (!ArrayUtils.isEmpty(active)) subId = active[0];
            }
        }
        return SubscriptionManager.isValidSubscriptionId(subId)
                ? tm.createForSubscriptionId(subId) : tm;
    }

    private boolean isToggleEnabled(String key, int defaultVal) {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(), key, defaultVal, UserHandle.USER_CURRENT) == 1;
    }

    private boolean isWifiEnabled() {
        try {
            if (mWifiManager == null) mWifiManager = mContext.getSystemService(WifiManager.class);
            return mWifiManager != null && mWifiManager.isWifiEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private void setWifiEnabled(boolean enable) {
        try {
            if (mWifiManager == null) mWifiManager = mContext.getSystemService(WifiManager.class);
            if (mWifiManager != null) mWifiManager.setWifiEnabled(enable);
        } catch (Exception ignored) {
        }
    }

    private boolean isBluetoothEnabled() {
        try {
            if (mBluetoothAdapter == null) mBluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
            return mBluetoothAdapter != null && mBluetoothAdapter.isEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private void setBluetoothEnabled(boolean enable) {
        try {
            if (mBluetoothAdapter == null) mBluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
            if (mBluetoothAdapter != null) {
                if (enable) mBluetoothAdapter.enable();
                else mBluetoothAdapter.disable();
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isDataEnabled() {
        try {
            TelephonyManager tm = getTelephonyManager();
            return tm != null && tm.isDataEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private void setDataEnabled(boolean enable) {
        try {
            TelephonyManager tm = getTelephonyManager();
            if (tm != null) tm.setDataEnabled(enable);
        } catch (Exception ignored) {
        }
    }

    private boolean isSensorEnabled() {
        try {
            if (mSensorPrivacyManager == null) {
                mSensorPrivacyManager = mContext.getSystemService(SensorPrivacyManager.class);
            }
            return mSensorPrivacyManager != null
                    && !mSensorPrivacyManager.isAllSensorPrivacyEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private void setSensorEnabled(boolean enable) {
        try {
            if (mSensorPrivacyManager == null) {
                mSensorPrivacyManager = mContext.getSystemService(SensorPrivacyManager.class);
            }
            if (mSensorPrivacyManager != null) {
                mSensorPrivacyManager.setAllSensorPrivacy(!enable);
            }
        } catch (Exception ignored) {
        }
    }

    private int getZenMode() {
        try {
            if (mNotificationManager == null) {
                mNotificationManager = mContext.getSystemService(NotificationManager.class);
            }
            return mNotificationManager != null ? mNotificationManager.getZenMode() : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private void setZenMode(int mode) {
        try {
            if (mNotificationManager == null) {
                mNotificationManager = mContext.getSystemService(NotificationManager.class);
            }
            if (mNotificationManager != null && mode >= 0) {
                mNotificationManager.setZenMode(mode, null, TAG);
            }
        } catch (Exception ignored) {
        }
    }

    private int getRingerModeInternal() {
        try {
            if (mAudioManager == null) mAudioManager = mContext.getSystemService(AudioManager.class);
            return mAudioManager != null ? mAudioManager.getRingerModeInternal() : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private void setRingerModeInternal(int mode) {
        try {
            if (mAudioManager == null) mAudioManager = mContext.getSystemService(AudioManager.class);
            if (mAudioManager != null && mode >= 0) {
                mAudioManager.setRingerModeInternal(mode);
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isGrayscaleEnabled() {
        return Settings.Secure.getIntForUser(mContext.getContentResolver(),
                Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED, 0,
                UserHandle.USER_CURRENT) == 1;
    }

    private void setGrayscaleEnabled(boolean enable) {
        ContentResolver cr = mContext.getContentResolver();
        if (enable) {
            Settings.Secure.putIntForUser(cr,
                    Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER, 0, UserHandle.USER_CURRENT);
        }
        Settings.Secure.putIntForUser(cr,
                Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED,
                enable ? 1 : 0, UserHandle.USER_CURRENT);
    }

    private boolean isBatterySaverEnabled() {
        try {
            if (mPowerManager == null) mPowerManager = mContext.getSystemService(PowerManager.class);
            return mPowerManager != null && mPowerManager.isPowerSaveMode();
        } catch (Exception e) {
            return false;
        }
    }

    private void setBatterySaverEnabled(boolean enable) {
        try {
            if (mPowerManager == null) mPowerManager = mContext.getSystemService(PowerManager.class);
            if (mPowerManager != null) mPowerManager.setPowerSaveModeEnabled(enable);
        } catch (Exception ignored) {
        }
    }

    private void enable() {
        if (!ActivityManager.isSystemReady()) return;

        final boolean disableWifi =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_WIFI_TOGGLE, 1) && isWifiEnabled();
        final boolean disableBluetooth =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_BLUETOOTH_TOGGLE, 1)
                        && isBluetoothEnabled();
        final boolean disableData =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_CELLULAR_TOGGLE, 0) && isDataEnabled();
        final boolean disableSensors =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_SENSORS_TOGGLE, 0) && isSensorEnabled();
        final boolean enableGrayscale =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_GRAYSCALE_TOGGLE, 1)
                        && !isGrayscaleEnabled();
        final boolean enableBatterySaver =
                isToggleEnabled(Settings.Secure.SLEEP_MODE_BATTERY_SAVER_TOGGLE, 1)
                        && !isBatterySaverEnabled();
        final int ringerMode = Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_RINGER_MODE,
                2,
                UserHandle.USER_CURRENT);

        final JSONObject state = new JSONObject();
        try {
            state.put(STATE_WIFI, disableWifi);
            state.put(STATE_BLUETOOTH, disableBluetooth);
            state.put(STATE_CELLULAR, disableData);
            state.put(STATE_SENSORS, disableSensors);
            state.put(STATE_GRAYSCALE, enableGrayscale);
            state.put(STATE_BATTERY_SAVER, enableBatterySaver);
            if (ringerMode != 0) {
                state.put(STATE_RINGER, getRingerModeInternal());
                state.put(STATE_ZEN, getZenMode());
            }
        } catch (JSONException e) {
            Slog.e(TAG, "Unable to save sleep state", e);
        }
        Settings.Global.putString(
                mContext.getContentResolver(),
                Settings.Global.SLEEP_MODE_SAVED_STATE,
                state.toString());

        if (disableWifi) setWifiEnabled(false);
        if (disableBluetooth) setBluetoothEnabled(false);
        if (disableData) setDataEnabled(false);
        if (disableSensors) setSensorEnabled(false);
        if (enableGrayscale) setGrayscaleEnabled(true);
        if (enableBatterySaver) setBatterySaverEnabled(true);

        if (ringerMode == 1) {
            setRingerModeInternal(AudioManager.RINGER_MODE_VIBRATE);
            setZenMode(ZEN_MODE_OFF);
        } else if (ringerMode == 2) {
            setRingerModeInternal(AudioManager.RINGER_MODE_NORMAL);
            setZenMode(ZEN_MODE_IMPORTANT_INTERRUPTIONS);
        } else if (ringerMode == 3) {
            setRingerModeInternal(AudioManager.RINGER_MODE_SILENT);
            setZenMode(ZEN_MODE_OFF);
        }

        postActiveNotification();
        Slog.i(TAG, "Sleep Mode enabled");
    }

    private void disable() {
        if (!ActivityManager.isSystemReady()) return;

        final ContentResolver resolver = mContext.getContentResolver();
        final String saved = Settings.Global.getString(
                resolver, Settings.Global.SLEEP_MODE_SAVED_STATE);
        JSONObject state = new JSONObject();
        if (saved != null && !saved.isEmpty()) {
            try {
                state = new JSONObject(saved);
            } catch (JSONException e) {
                Slog.e(TAG, "Unable to read saved sleep state", e);
            }
        }

        if (state.optBoolean(STATE_WIFI) && !isWifiEnabled()) setWifiEnabled(true);
        if (state.optBoolean(STATE_BLUETOOTH) && !isBluetoothEnabled()) setBluetoothEnabled(true);
        if (state.optBoolean(STATE_CELLULAR) && !isDataEnabled()) setDataEnabled(true);
        if (state.optBoolean(STATE_SENSORS)) setSensorEnabled(true);
        if (state.optBoolean(STATE_GRAYSCALE) && isGrayscaleEnabled()) setGrayscaleEnabled(false);
        if (state.optBoolean(STATE_BATTERY_SAVER) && isBatterySaverEnabled()) {
            setBatterySaverEnabled(false);
        }
        if (state.has(STATE_RINGER)) {
            setRingerModeInternal(state.optInt(STATE_RINGER, AudioManager.RINGER_MODE_NORMAL));
        }
        if (state.has(STATE_ZEN)) {
            setZenMode(state.optInt(STATE_ZEN, ZEN_MODE_OFF));
        }

        Settings.Global.putString(resolver, Settings.Global.SLEEP_MODE_SAVED_STATE, "");
        cancelActiveNotification();
        Slog.i(TAG, "Sleep Mode disabled and previous state restored");
    }

    private void postActiveNotification() {
        try {
            if (mNotificationManager == null) {
                mNotificationManager = mContext.getSystemService(NotificationManager.class);
            }
            if (mNotificationManager == null) return;
            boolean isEs = "es".equalsIgnoreCase(Locale.getDefault().getLanguage());
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    isEs ? "Modo Sueño" : "Sleep Mode",
                    NotificationManager.IMPORTANCE_LOW);
            mNotificationManager.createNotificationChannel(ch);

            Intent offIntent = new Intent(ACTION_SLEEP_MODE_TURN_OFF)
                    .setPackage(mContext.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(
                    mContext, 0, offIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification notif = new Notification.Builder(mContext, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(isEs ? "Modo Sueño activo" : "Sleep Mode active")
                    .setContentText(isEs
                            ? "Toca para desactivar y restaurar tu configuración"
                            : "Tap to turn off and restore your settings")
                    .setOngoing(true)
                    .setContentIntent(pi)
                    .build();
            mNotificationManager.notify(SLEEP_NOTIFICATION_ID, notif);
        } catch (Throwable t) {
            Slog.w(TAG, "Failed posting Sleep Mode notification", t);
        }
    }

    private void cancelActiveNotification() {
        try {
            if (mNotificationManager != null) {
                mNotificationManager.cancel(SLEEP_NOTIFICATION_ID);
            }
        } catch (Throwable ignored) {
        }
    }
}
