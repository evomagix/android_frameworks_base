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
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.Prefs;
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

public class PrivateDnsTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "private_dns";

    private static final String MODE_OFF = "off";
    private static final String MODE_OPPORTUNISTIC = "opportunistic";
    private static final String MODE_HOSTNAME = "hostname";
    private static final String PREF_LAST_ACTIVE_DNS_MODE = "private_dns_tile_last_active_mode";

    private boolean mListening = false;
    private String mLastSavedMode = null;

    private void rememberActiveMode(String mode) {
        if ((MODE_HOSTNAME.equals(mode) || MODE_OPPORTUNISTIC.equals(mode))
                && !mode.equals(mLastSavedMode)) {
            mLastSavedMode = mode;
            Prefs.putString(mContext, PREF_LAST_ACTIVE_DNS_MODE, mode);
        }
    }

    private String resolveRestoreMode() {
        boolean hasSpecifier = !TextUtils.isEmpty(getSpecifier());
        String lastActive = mLastSavedMode != null
                ? mLastSavedMode
                : Prefs.getString(mContext, PREF_LAST_ACTIVE_DNS_MODE, null);
        if (MODE_HOSTNAME.equals(lastActive) && hasSpecifier) {
            return MODE_HOSTNAME;
        }
        if (MODE_OPPORTUNISTIC.equals(lastActive)) {
            return MODE_OPPORTUNISTIC;
        }
        return hasSpecifier ? MODE_HOSTNAME : MODE_OPPORTUNISTIC;
    }

    private final ContentObserver mObserver = new ContentObserver(mUiHandler) {
        @Override
        public void onChange(boolean selfChange) {
            refreshState();
        }
    };

    @Inject
    public PrivateDnsTile(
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
                    Settings.Global.getUriFor(Settings.Global.PRIVATE_DNS_MODE),
                    false, mObserver);
            cr.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.PRIVATE_DNS_SPECIFIER),
                    false, mObserver);
        } else {
            cr.unregisterContentObserver(mObserver);
        }
    }

    private String getCurrentMode() {
        String mode = Settings.Global.getString(
                mContext.getContentResolver(), Settings.Global.PRIVATE_DNS_MODE);
        if (TextUtils.isEmpty(mode)) {
            mode = Settings.Global.getString(
                    mContext.getContentResolver(), Settings.Global.PRIVATE_DNS_DEFAULT_MODE);
        }
        return TextUtils.isEmpty(mode) ? MODE_OPPORTUNISTIC : mode;
    }

    private String getSpecifier() {
        String spec = Settings.Global.getString(
                mContext.getContentResolver(), Settings.Global.PRIVATE_DNS_SPECIFIER);
        return spec != null ? spec.trim() : "";
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_private_dns_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        String cur = getCurrentMode();
        String next;
        if (MODE_OFF.equals(cur)) {
            next = resolveRestoreMode();
        } else {
            rememberActiveMode(cur);
            next = MODE_OFF;
        }
        Settings.Global.putString(
                mContext.getContentResolver(), Settings.Global.PRIVATE_DNS_MODE, next);
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        String mode = getCurrentMode();
        rememberActiveMode(mode);
        String specifier = getSpecifier();
        state.label = mContext.getString(R.string.qs_private_dns_label);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_private_dns);
        if (MODE_OFF.equals(mode)) {
            state.secondaryLabel = mContext.getString(R.string.qs_private_dns_off);
            state.value = false;
            state.state = Tile.STATE_INACTIVE;
        } else if (MODE_HOSTNAME.equals(mode) && !TextUtils.isEmpty(specifier)) {
            state.secondaryLabel = specifier;
            state.value = true;
            state.state = Tile.STATE_ACTIVE;
        } else {
            state.secondaryLabel = mContext.getString(R.string.qs_private_dns_auto);
            state.value = true;
            state.state = Tile.STATE_ACTIVE;
        }
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
