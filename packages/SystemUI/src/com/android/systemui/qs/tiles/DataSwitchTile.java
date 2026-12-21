/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.text.TextUtils;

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

import java.util.List;

import javax.inject.Inject;

public class DataSwitchTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "data_switch";
    private static final String ACTION_DEFAULT_DATA_SUB_CHANGED =
            "android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED";

    private final SubscriptionManager mSubscriptionManager;
    private boolean mListening = false;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshState();
        }
    };

    private final SubscriptionManager.OnSubscriptionsChangedListener mSubListener =
            new SubscriptionManager.OnSubscriptionsChangedListener() {
                @Override
                public void onSubscriptionsChanged() {
                    refreshState();
                }
            };

    @Inject
    public DataSwitchTile(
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
        mSubscriptionManager = mContext.getSystemService(SubscriptionManager.class);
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
        if (listening) {
            IntentFilter filter = new IntentFilter(ACTION_DEFAULT_DATA_SUB_CHANGED);
            mContext.registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
            if (mSubscriptionManager != null) {
                mSubscriptionManager.addOnSubscriptionsChangedListener(
                        mContext.getMainExecutor(), mSubListener);
            }
        } else {
            try {
                mContext.unregisterReceiver(mReceiver);
            } catch (IllegalArgumentException ignored) { }
            if (mSubscriptionManager != null) {
                mSubscriptionManager.removeOnSubscriptionsChangedListener(mSubListener);
            }
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_data_switch_label);
    }

    @Nullable
    private List<SubscriptionInfo> getActiveSubs() {
        if (mSubscriptionManager == null) return null;
        try {
            return mSubscriptionManager.getActiveSubscriptionInfoList();
        } catch (SecurityException ignored) {
            return null;
        }
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        List<SubscriptionInfo> subs = getActiveSubs();
        if (subs == null || subs.size() < 2) {
            refreshState();
            return;
        }
        int currentSubId = SubscriptionManager.getDefaultDataSubscriptionId();
        int currentIdx = -1;
        for (int i = 0; i < subs.size(); i++) {
            if (subs.get(i).getSubscriptionId() == currentSubId) {
                currentIdx = i;
                break;
            }
        }
        SubscriptionInfo nextSub = subs.get((currentIdx + 1) % subs.size());
        int targetSubId = nextSub.getSubscriptionId();
        mHandler.post(() -> {
            if (mSubscriptionManager != null) {
                mSubscriptionManager.setDefaultDataSubId(targetSubId);
            }
            refreshState();
        });
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        state.label = mContext.getString(R.string.qs_data_switch_label);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_data_switch);
        List<SubscriptionInfo> subs = getActiveSubs();
        if (subs == null || subs.size() < 2) {
            state.secondaryLabel = mContext.getString(R.string.qs_data_switch_single_sim);
            state.value = false;
            state.state = Tile.STATE_UNAVAILABLE;
            return;
        }

        int currentSubId = SubscriptionManager.getDefaultDataSubscriptionId();
        SubscriptionInfo active = null;
        for (SubscriptionInfo info : subs) {
            if (info.getSubscriptionId() == currentSubId) {
                active = info;
                break;
            }
        }
        if (active == null) {
            active = subs.get(0);
        }
        CharSequence displayName = active.getDisplayName();
        if (TextUtils.isEmpty(displayName)) {
            displayName = mContext.getString(
                    R.string.qs_data_switch_sim_slot, active.getSimSlotIndex() + 1);
        }
        state.secondaryLabel = displayName;
        state.value = true;
        state.state = Tile.STATE_ACTIVE;
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
