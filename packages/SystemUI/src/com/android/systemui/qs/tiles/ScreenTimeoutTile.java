/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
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

public class ScreenTimeoutTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "screen_timeout";

    private static final int[] TIMEOUT_STEPS_MS = {
            30_000,
            60_000,
            120_000,
            300_000,
            600_000
    };

    private boolean mListening = false;

    private final ContentObserver mObserver = new ContentObserver(mUiHandler) {
        @Override
        public void onChange(boolean selfChange) {
            refreshState();
        }
    };

    @Inject
    public ScreenTimeoutTile(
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
                    Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT),
                    false, mObserver, UserHandle.USER_ALL);
        } else {
            cr.unregisterContentObserver(mObserver);
        }
    }

    private int readTimeoutMs() {
        return Settings.System.getIntForUser(
                mContext.getContentResolver(),
                Settings.System.SCREEN_OFF_TIMEOUT,
                60_000,
                UserHandle.USER_CURRENT);
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_DISPLAY_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_screen_timeout_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        int cur = readTimeoutMs();
        int next = TIMEOUT_STEPS_MS[0];
        for (int step : TIMEOUT_STEPS_MS) {
            if (step > cur) {
                next = step;
                break;
            }
        }
        Settings.System.putIntForUser(
                mContext.getContentResolver(),
                Settings.System.SCREEN_OFF_TIMEOUT,
                next,
                UserHandle.USER_CURRENT);
        refreshState();
    }

    private String formatTimeout(int ms) {
        if (ms < 60_000) {
            int sec = Math.max(1, Math.round(ms / 1000f));
            return mContext.getString(R.string.qs_screen_timeout_seconds, sec);
        }
        int min = Math.max(1, Math.round(ms / 60_000f));
        return mContext.getString(R.string.qs_screen_timeout_minutes, min);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        int cur = readTimeoutMs();
        state.label = mContext.getString(R.string.qs_screen_timeout_label);
        state.secondaryLabel = formatTimeout(cur);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_screen_timeout);
        boolean extended = cur >= 120_000;
        state.value = extended;
        state.state = extended ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
