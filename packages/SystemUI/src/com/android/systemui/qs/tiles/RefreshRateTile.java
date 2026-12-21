/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.view.Display;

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

public class RefreshRateTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "refresh_rate";

    private static final int MODE_AUTO = 0;
    private static final int MODE_60 = 1;
    private static final int MODE_MAX = 2;

    private final float mMaxRefreshRate;
    private boolean mListening = false;

    private final ContentObserver mObserver = new ContentObserver(mUiHandler) {
        @Override
        public void onChange(boolean selfChange) {
            refreshState();
        }
    };

    @Inject
    public RefreshRateTile(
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
        mMaxRefreshRate = detectMaxRefreshRate();
    }

    private float detectMaxRefreshRate() {
        float max = 120f;
        try {
            DisplayManager dm = mContext.getSystemService(DisplayManager.class);
            Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display != null) {
                float found = 60f;
                for (Display.Mode m : display.getSupportedModes()) {
                    if (m.getRefreshRate() > found) {
                        found = m.getRefreshRate();
                    }
                }
                if (found >= 60f) {
                    max = Math.round(found);
                }
            }
        } catch (Throwable ignored) { }
        return max;
    }

    private int readCurrentMode() {
        ContentResolver cr = mContext.getContentResolver();
        float peak = Settings.System.getFloatForUser(
                cr, Settings.System.PEAK_REFRESH_RATE, mMaxRefreshRate, UserHandle.USER_CURRENT);
        float min = Settings.System.getFloatForUser(
                cr, Settings.System.MIN_REFRESH_RATE, 0f, UserHandle.USER_CURRENT);
        if (peak <= 61f) {
            return MODE_60;
        }
        if (min >= mMaxRefreshRate - 2f) {
            return MODE_MAX;
        }
        return MODE_AUTO;
    }

    private void applyMode(int mode) {
        ContentResolver cr = mContext.getContentResolver();
        switch (mode) {
            case MODE_60:
                Settings.System.putFloatForUser(
                        cr, Settings.System.MIN_REFRESH_RATE, 60f, UserHandle.USER_CURRENT);
                Settings.System.putFloatForUser(
                        cr, Settings.System.PEAK_REFRESH_RATE, 60f, UserHandle.USER_CURRENT);
                break;
            case MODE_MAX:
                Settings.System.putFloatForUser(
                        cr, Settings.System.MIN_REFRESH_RATE, mMaxRefreshRate, UserHandle.USER_CURRENT);
                Settings.System.putFloatForUser(
                        cr, Settings.System.PEAK_REFRESH_RATE, mMaxRefreshRate, UserHandle.USER_CURRENT);
                break;
            case MODE_AUTO:
            default:
                Settings.System.putFloatForUser(
                        cr, Settings.System.MIN_REFRESH_RATE, 0f, UserHandle.USER_CURRENT);
                Settings.System.putFloatForUser(
                        cr, Settings.System.PEAK_REFRESH_RATE, mMaxRefreshRate, UserHandle.USER_CURRENT);
                break;
        }
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        if (mListening == listening) return;
        mListening = listening;
        ContentResolver cr = mContext.getContentResolver();
        if (listening) {
            cr.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.PEAK_REFRESH_RATE),
                    false, mObserver, UserHandle.USER_ALL);
            cr.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.MIN_REFRESH_RATE),
                    false, mObserver, UserHandle.USER_ALL);
        } else {
            cr.unregisterContentObserver(mObserver);
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_DISPLAY_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_refresh_rate_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        int cur = readCurrentMode();
        int next = (cur + 1) % 3;
        applyMode(next);
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        int mode = readCurrentMode();
        int maxInt = Math.round(mMaxRefreshRate);
        state.label = mContext.getString(R.string.qs_refresh_rate_label);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_refresh_rate);
        if (mode == MODE_60) {
            state.secondaryLabel = "60 Hz";
            state.value = false;
            state.state = Tile.STATE_INACTIVE;
        } else if (mode == MODE_MAX) {
            state.secondaryLabel = maxInt + " Hz";
            state.value = true;
            state.state = Tile.STATE_ACTIVE;
        } else {
            state.secondaryLabel = mContext.getString(R.string.qs_refresh_rate_auto, maxInt);
            state.value = true;
            state.state = Tile.STATE_ACTIVE;
        }
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
