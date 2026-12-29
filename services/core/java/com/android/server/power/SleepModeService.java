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

import android.annotation.Nullable;
import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

import com.android.server.SystemService;
import com.android.server.twilight.TwilightListener;
import com.android.server.twilight.TwilightManager;
import com.android.server.twilight.TwilightState;

import java.util.Calendar;

public class SleepModeService extends SystemService {
    private static final String TAG = "SleepModeService";

    private static final int MODE_DISABLED = 0;
    private static final int MODE_NIGHT = 1;
    private static final int MODE_TIME = 2;
    private static final int MODE_MIXED_SUNSET = 3;
    private static final int MODE_MIXED_SUNRISE = 4;

    private final SleepModeController mSleepModeController;
    private final AlarmManager mAlarmManager;
    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private TwilightManager mTwilightManager;
    private TwilightState mTwilightState;

    private int mMode = MODE_DISABLED;
    private boolean mActive = false;
    private boolean mIsNextActivate = false;

    private final TwilightListener mTwilightListener = new TwilightListener() {
        @Override
        public void onTwilightStateChanged(@Nullable TwilightState state) {
            if (mMode != MODE_NIGHT && mMode < MODE_MIXED_SUNSET) {
                setTwilightListener(false);
                return;
            }
            if (state == null) return;
            mTwilightState = state;
            if (mMode < MODE_MIXED_SUNSET) mHandler.post(() -> maybeActivateSleepMode());
            else mHandler.post(() -> maybeActivateTime());
        }
    };

    private final BroadcastReceiver mTimeChangedReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mMode != MODE_TIME && mMode < MODE_MIXED_SUNSET) {
                setTimeReceiver(false);
                return;
            }
            mHandler.post(() -> maybeActivateTime());
        }
    };

    private class Alarm implements AlarmManager.OnAlarmListener {
        @Override
        public void onAlarm() {
            setAutoSleepModeActive(mIsNextActivate);
            if (mMode == MODE_TIME || mMode >= MODE_MIXED_SUNSET) {
                maybeActivateTime(false);
            } else {
                maybeActivateNight(false);
            }
        }

        public void set(Calendar time) {
            set(time.getTimeInMillis());
        }

        public void set(long time) {
            cancel();
            if (mAlarmManager != null) {
                mAlarmManager.setExact(AlarmManager.RTC_WAKEUP, time, TAG, this, mHandler);
            }
        }

        public void cancel() {
            if (mAlarmManager != null) {
                mAlarmManager.cancel(this);
            }
        }
    }

    private final Alarm mAlarm = new Alarm();

    private class SettingsObserver extends ContentObserver {
        SettingsObserver(Handler handler) {
            super(handler);
        }

        void observe() {
            ContentResolver resolver = mContext.getContentResolver();
            resolver.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.SLEEP_MODE_AUTO_MODE),
                    false, this, UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.SLEEP_MODE_AUTO_TIME),
                    false, this, UserHandle.USER_ALL);
        }

        @Override
        public void onChange(boolean selfChange, Uri uri) {
            mHandler.post(() -> initState());
        }
    }

    private final SettingsObserver mSettingsObserver;

    public SleepModeService(Context context) {
        super(context);
        mContext = context;
        mAlarmManager = context.getSystemService(AlarmManager.class);
        mSettingsObserver = new SettingsObserver(mHandler);
        mSleepModeController = new SleepModeController(mContext);
    }

    @Override
    public void onStart() {
        publishLocalService(SleepModeService.class, this);
        mSettingsObserver.observe();
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == SystemService.PHASE_SYSTEM_SERVICES_READY) {
            mTwilightManager = getLocalService(TwilightManager.class);
        } else if (phase == SystemService.PHASE_BOOT_COMPLETED) {
            mHandler.post(() -> {
                mActive = Settings.Secure.getIntForUser(
                        mContext.getContentResolver(),
                        Settings.Secure.SLEEP_MODE_AUTO_ACTIVE,
                        0,
                        UserHandle.USER_CURRENT) == 1;
                initState();
            });
        }
    }

    private void setTimeReceiver(boolean register) {
        if (register) {
            final IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            mContext.registerReceiver(mTimeChangedReceiver, filter);
            return;
        }
        try {
            mContext.unregisterReceiver(mTimeChangedReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private void setTwilightListener(boolean register) {
        if (mTwilightManager == null) return;
        if (register) {
            try {
                mTwilightManager.registerListener(mTwilightListener, mHandler);
                mTwilightState = mTwilightManager.getLastTwilightState();
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            mTwilightManager.unregisterListener(mTwilightListener);
        } catch (Exception ignored) {
        }
    }

    private void initState() {
        final int prevMode = mMode;
        mMode = Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_AUTO_MODE,
                MODE_DISABLED,
                UserHandle.USER_CURRENT);
        mAlarm.cancel();
        switch (mMode) {
            default:
            case MODE_DISABLED:
                if (prevMode != MODE_DISABLED) setAutoSleepModeActive(false);
                if (prevMode == MODE_TIME || prevMode >= MODE_MIXED_SUNSET) setTimeReceiver(false);
                if (prevMode == MODE_NIGHT || prevMode >= MODE_MIXED_SUNSET) {
                    setTwilightListener(false);
                }
                return;
            case MODE_TIME:
                if (prevMode != MODE_TIME && prevMode < MODE_MIXED_SUNSET) setTimeReceiver(true);
                if (prevMode == MODE_NIGHT || prevMode >= MODE_MIXED_SUNSET) {
                    setTwilightListener(false);
                }
                break;
            case MODE_NIGHT:
                if (prevMode != MODE_NIGHT && prevMode < MODE_MIXED_SUNSET) {
                    setTwilightListener(true);
                }
                if (prevMode == MODE_TIME || prevMode >= MODE_MIXED_SUNSET) setTimeReceiver(false);
                break;
            case MODE_MIXED_SUNSET:
            case MODE_MIXED_SUNRISE:
                if (prevMode != MODE_NIGHT && prevMode < MODE_MIXED_SUNSET) {
                    setTwilightListener(true);
                }
                if (prevMode != MODE_TIME && prevMode < MODE_MIXED_SUNSET) setTimeReceiver(true);
                break;
        }
        maybeActivateSleepMode();
    }

    private void maybeActivateSleepMode() {
        switch (mMode) {
            case MODE_NIGHT:
                maybeActivateNight(true);
                break;
            case MODE_TIME:
            case MODE_MIXED_SUNSET:
            case MODE_MIXED_SUNRISE:
                maybeActivateTime(true);
                break;
            default:
                break;
        }
    }

    private void maybeActivateNight(boolean setActive) {
        if (mTwilightState == null) return;
        mIsNextActivate = !mTwilightState.isNight();
        final long next = mIsNextActivate
                ? mTwilightState.sunsetTimeMillis()
                : mTwilightState.sunriseTimeMillis();
        if (next > System.currentTimeMillis()) mAlarm.set(next);
        if (setActive) mHandler.post(() -> setAutoSleepModeActive(!mIsNextActivate));
    }

    private void maybeActivateTime() {
        maybeActivateTime(true);
    }

    private void maybeActivateTime(boolean setActive) {
        try {
            Calendar currentTime = Calendar.getInstance();
            Calendar since = Calendar.getInstance();
            Calendar till = Calendar.getInstance();
            String value = Settings.Secure.getStringForUser(
                    mContext.getContentResolver(),
                    Settings.Secure.SLEEP_MODE_AUTO_TIME,
                    UserHandle.USER_CURRENT);
            if (value == null || !value.contains(",")) value = "22:00,07:00";
            String[] times = value.split(",", 2);
            String[] sinceValues = times[0].trim().split(":", 2);
            String[] tillValues = times[1].trim().split(":", 2);
            since.set(Calendar.HOUR_OF_DAY, Integer.parseInt(sinceValues[0]));
            since.set(Calendar.MINUTE, Integer.parseInt(sinceValues[1]));
            since.set(Calendar.SECOND, 0);
            till.set(Calendar.HOUR_OF_DAY, Integer.parseInt(tillValues[0]));
            till.set(Calendar.MINUTE, Integer.parseInt(tillValues[1]));
            till.set(Calendar.SECOND, 0);

            if (mMode >= MODE_MIXED_SUNSET) {
                if (mTwilightState == null) return;
                if (mMode == MODE_MIXED_SUNSET) {
                    since.setTimeInMillis(mTwilightState.sunsetTimeMillis());
                } else {
                    till.setTimeInMillis(mTwilightState.sunriseTimeMillis());
                    if (!mTwilightState.isNight()) till.add(Calendar.DATE, 1);
                }
            }

            if (currentTime.before(since) && currentTime.before(till)
                    && till.compareTo(since) < 0) {
                since.add(Calendar.DATE, -1);
            }
            if (since.after(till)) till.add(Calendar.DATE, 1);
            if (currentTime.after(since) && currentTime.compareTo(till) >= 0) {
                since.add(Calendar.DATE, 1);
                till.add(Calendar.DATE, 1);
            }
            if (since.compareTo(till) == 0) return;

            mIsNextActivate = currentTime.before(since);
            mAlarm.set(mIsNextActivate ? since : till);

            if (setActive) {
                setAutoSleepModeActive(
                        currentTime.compareTo(since) >= 0 && currentTime.before(till));
            }
        } catch (Exception e) {
            Slog.w(TAG, "Failed computing Sleep Mode schedule", e);
        }
    }

    private void setAutoSleepModeActive(boolean active) {
        if (mActive == active) return;
        mActive = active;
        Settings.Secure.putIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_AUTO_ACTIVE,
                active ? 1 : 0,
                UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.SLEEP_MODE_ENABLED,
                active ? 1 : 0,
                UserHandle.USER_CURRENT);
    }
}
