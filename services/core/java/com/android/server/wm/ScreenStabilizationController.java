/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.view.SurfaceControl;

/**
 * Gyroscope-based micro screen stabilization for reading while walking or in transit.
 * Translates the default TaskDisplayArea surface slightly to counter angular jitter.
 */
final class ScreenStabilizationController implements SensorEventListener {
    private static final String TAG = "ScreenStabilization";

    static final String KEY_ENABLED = "custom_screen_stabilization";
    static final String KEY_STRENGTH = "custom_screen_stabilization_strength";

    private final WindowManagerService mWmService;
    private final Context mContext;
    private final Handler mHandler;
    private SensorManager mSensorManager;
    private Sensor mGyroSensor;

    private boolean mEnabled = false;
    private boolean mScreenOn = true;
    private boolean mListening = false;
    private int mStrength = 2; // 1=Low, 2=Medium, 3=High

    private float mOffsetX = 0f;
    private float mOffsetY = 0f;
    private long mLastTimestampNs = 0L;

    ScreenStabilizationController(WindowManagerService wmService) {
        mWmService = wmService;
        mContext = wmService.mContext;
        mHandler = wmService.mH;
    }

    void systemReady() {
        final ContentResolver cr = mContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                reloadSettings();
            }
        };
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_ENABLED), false, observer,
                UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_STRENGTH), false, observer,
                UserHandle.USER_ALL);

        final IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    mScreenOn = false;
                    updateSensorRegistration();
                } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    mScreenOn = true;
                    updateSensorRegistration();
                }
            }
        }, filter, null, mHandler);

        reloadSettings();
    }

    private void reloadSettings() {
        final ContentResolver cr = mContext.getContentResolver();
        mEnabled = Settings.Secure.getIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT) == 1;
        mStrength = Math.max(1, Math.min(3, Settings.Secure.getIntForUser(
                cr, KEY_STRENGTH, 2, UserHandle.USER_CURRENT)));
        updateSensorRegistration();
    }

    private void updateSensorRegistration() {
        final boolean shouldListen = mEnabled && mScreenOn;
        if (shouldListen && !mListening) {
            if (mSensorManager == null) {
                mSensorManager = mContext.getSystemService(SensorManager.class);
            }
            if (mSensorManager != null && mGyroSensor == null) {
                mGyroSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            }
            if (mSensorManager != null && mGyroSensor != null) {
                mLastTimestampNs = 0L;
                mOffsetX = 0f;
                mOffsetY = 0f;
                mListening = mSensorManager.registerListener(
                        this, mGyroSensor, SensorManager.SENSOR_DELAY_GAME, mHandler);
                Slog.i(TAG, "Screen stabilization started (strength=" + mStrength + ")");
            }
        } else if (!shouldListen && mListening) {
            if (mSensorManager != null) {
                try {
                    mSensorManager.unregisterListener(this);
                } catch (Throwable ignored) {
                }
            }
            mListening = false;
            mOffsetX = 0f;
            mOffsetY = 0f;
            applyOffset(0f, 0f);
            Slog.i(TAG, "Screen stabilization stopped");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!mListening || event == null || event.values == null || event.values.length < 2) return;
        if (mLastTimestampNs == 0L) {
            mLastTimestampNs = event.timestamp;
            return;
        }
        final float dt = (event.timestamp - mLastTimestampNs) * 1e-9f;
        mLastTimestampNs = event.timestamp;
        if (dt <= 0f || dt > 0.1f) return;

        final float gain = mStrength == 1 ? 320f : (mStrength == 3 ? 680f : 480f);
        final float maxPx = mStrength == 1 ? 14f : (mStrength == 3 ? 32f : 22f);

        // High-pass leaky integration countering pitch (X) and yaw (Y)
        mOffsetX = (mOffsetX * 0.86f) - (event.values[1] * dt * gain);
        mOffsetY = (mOffsetY * 0.86f) - (event.values[0] * dt * gain);

        if (mOffsetX > maxPx) mOffsetX = maxPx;
        else if (mOffsetX < -maxPx) mOffsetX = -maxPx;
        if (mOffsetY > maxPx) mOffsetY = maxPx;
        else if (mOffsetY < -maxPx) mOffsetY = -maxPx;

        applyOffset(mOffsetX, mOffsetY);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private void applyOffset(float dx, float dy) {
        try {
            final DisplayContent dc = mWmService.getDefaultDisplayContentLocked();
            if (dc == null) return;
            final TaskDisplayArea tda = dc.getDefaultTaskDisplayArea();
            if (tda == null) return;
            final SurfaceControl sc = tda.getSurfaceControl();
            if (sc == null || !sc.isValid()) return;
            final SurfaceControl.Transaction t = mWmService.mTransactionFactory.get();
            t.setPosition(sc, dx, dy).apply();
        } catch (Throwable ignored) {
        }
    }
}
