/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.quicksettings.Tile;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import javax.inject.Inject;

public class CompassTile extends QSTileImpl<BooleanState> implements SensorEventListener {

    public static final String TILE_SPEC = "compass";

    private static final float ALPHA = 0.25f;
    private static final long UPDATE_INTERVAL_MS = 150L;

    private final SensorManager mSensorManager;
    @Nullable private final Sensor mAccelSensor;
    @Nullable private final Sensor mMagSensor;

    private boolean mActive = false;
    private boolean mListening = false;
    private boolean mSensorsRegistered = false;

    private float[] mGravity;
    private float[] mGeomagnetic;
    private final float[] mR = new float[9];
    private final float[] mOrientation = new float[3];
    private float mDegrees = -1f;
    private long mLastUpdateMs = 0L;

    @Inject
    public CompassTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mSensorManager = mContext.getSystemService(SensorManager.class);
        if (mSensorManager != null) {
            mAccelSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            mMagSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        } else {
            mAccelSensor = null;
            mMagSensor = null;
        }
    }

    @Override
    public boolean isAvailable() {
        return mAccelSensor != null && mMagSensor != null;
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        mListening = listening;
        updateSensorRegistration();
    }

    @Override
    protected void handleDestroy() {
        mActive = false;
        mListening = false;
        updateSensorRegistration();
        super.handleDestroy();
    }

    private void updateSensorRegistration() {
        boolean shouldRegister = mActive && mListening && mSensorManager != null
                && mAccelSensor != null && mMagSensor != null;
        if (shouldRegister && !mSensorsRegistered) {
            mSensorsRegistered = true;
            mSensorManager.registerListener(this, mAccelSensor, SensorManager.SENSOR_DELAY_UI);
            mSensorManager.registerListener(this, mMagSensor, SensorManager.SENSOR_DELAY_UI);
        } else if (!shouldRegister && mSensorsRegistered) {
            mSensorsRegistered = false;
            if (mSensorManager != null) {
                mSensorManager.unregisterListener(this);
            }
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return null;
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_compass_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        mActive = !mActive;
        if (!mActive) {
            mDegrees = -1f;
            mGravity = null;
            mGeomagnetic = null;
        }
        updateSensorRegistration();
        refreshState();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!mActive) return;
        if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            mGravity = lowPass(event.values, mGravity);
        } else if (event.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            mGeomagnetic = lowPass(event.values, mGeomagnetic);
        }
        if (mGravity == null || mGeomagnetic == null) return;

        long now = SystemClock.uptimeMillis();
        if (now - mLastUpdateMs < UPDATE_INTERVAL_MS) return;

        if (SensorManager.getRotationMatrix(mR, null, mGravity, mGeomagnetic)) {
            SensorManager.getOrientation(mR, mOrientation);
            float deg = (float) Math.toDegrees(mOrientation[0]);
            deg = (deg + 360f) % 360f;
            mDegrees = deg;
            mLastUpdateMs = now;
            refreshState();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // No-op
    }

    private static float[] lowPass(float[] input, @Nullable float[] output) {
        if (output == null) {
            return input.clone();
        }
        for (int i = 0; i < input.length; i++) {
            output[i] = output[i] + ALPHA * (input[i] - output[i]);
        }
        return output;
    }

    private String formatHeading(float degrees) {
        int deg = Math.round(degrees) % 360;
        int dirRes;
        if (deg >= 338 || deg < 23) {
            dirRes = R.string.qs_compass_n;
        } else if (deg < 68) {
            dirRes = R.string.qs_compass_ne;
        } else if (deg < 113) {
            dirRes = R.string.qs_compass_e;
        } else if (deg < 158) {
            dirRes = R.string.qs_compass_se;
        } else if (deg < 203) {
            dirRes = R.string.qs_compass_s;
        } else if (deg < 248) {
            dirRes = R.string.qs_compass_sw;
        } else if (deg < 293) {
            dirRes = R.string.qs_compass_w;
        } else {
            dirRes = R.string.qs_compass_nw;
        }
        return mContext.getString(dirRes) + " " + deg + "\u00B0";
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        state.label = mContext.getString(R.string.qs_compass_label);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_compass);
        state.value = mActive;
        if (mActive) {
            state.state = Tile.STATE_ACTIVE;
            state.secondaryLabel = mDegrees >= 0f
                    ? formatHeading(mDegrees)
                    : mContext.getString(R.string.qs_compass_init);
        } else {
            state.state = Tile.STATE_INACTIVE;
            state.secondaryLabel = "";
        }
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
