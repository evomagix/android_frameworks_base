/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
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
import com.android.systemui.qs.pipeline.domain.interactor.PanelInteractor;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import javax.inject.Inject;

public class RebootTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "reboot";

    private static final int MODE_REBOOT = 0;
    private static final int MODE_RECOVERY = 1;
    private static final int MODE_BOOTLOADER = 2;
    private static final int MODE_SYSTEMUI = 3;
    private static final int MODE_COUNT = 4;

    private final PowerManager mPowerManager;
    private final PanelInteractor mPanelInteractor;
    private int mMode = MODE_REBOOT;

    @Inject
    public RebootTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger,
            PanelInteractor panelInteractor
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mPowerManager = mContext.getSystemService(PowerManager.class);
        mPanelInteractor = panelInteractor;
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    public Intent getLongClickIntent() {
        return null;
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_reboot_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        mMode = (mMode + 1) % MODE_COUNT;
        refreshState();
    }

    @Override
    protected void handleLongClick(@Nullable Expandable expandable) {
        final int selectedMode = mMode;
        mPanelInteractor.collapsePanels();
        mHandler.postDelayed(() -> {
            if (selectedMode == MODE_SYSTEMUI) {
                Process.killProcess(Process.myPid());
                return;
            }
            if (mPowerManager == null) return;
            switch (selectedMode) {
                case MODE_RECOVERY:
                    mPowerManager.reboot("recovery");
                    break;
                case MODE_BOOTLOADER:
                    mPowerManager.reboot("bootloader");
                    break;
                case MODE_REBOOT:
                default:
                    mPowerManager.reboot(null);
                    break;
            }
        }, 350L);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        switch (mMode) {
            case MODE_RECOVERY:
                state.label = mContext.getString(R.string.qs_reboot_recovery);
                break;
            case MODE_BOOTLOADER:
                state.label = mContext.getString(R.string.qs_reboot_bootloader);
                break;
            case MODE_SYSTEMUI:
                state.label = mContext.getString(R.string.qs_reboot_systemui);
                break;
            case MODE_REBOOT:
            default:
                state.label = mContext.getString(R.string.qs_reboot_label);
                break;
        }
        state.secondaryLabel = mContext.getString(R.string.qs_reboot_hold_hint);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_reboot);
        state.value = mMode != MODE_REBOOT;
        state.state = mMode != MODE_REBOOT ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
