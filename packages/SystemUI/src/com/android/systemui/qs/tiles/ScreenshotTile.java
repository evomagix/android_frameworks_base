/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.util.ScreenshotHelper;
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

public class ScreenshotTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "screenshot";
    private static final long COLLAPSE_DELAY_MS = 450L;

    private final PanelInteractor mPanelInteractor;
    private final ScreenshotHelper mScreenshotHelper;

    @Inject
    public ScreenshotTile(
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
        mPanelInteractor = panelInteractor;
        mScreenshotHelper = new ScreenshotHelper(mContext);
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
        return mContext.getString(R.string.qs_screenshot_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        takeScreenshot(WindowManager.TAKE_SCREENSHOT_FULLSCREEN);
    }

    @Override
    protected void handleLongClick(@Nullable Expandable expandable) {
        takeScreenshot(WindowManager.TAKE_SCREENSHOT_SELECTED_REGION);
    }

    private void takeScreenshot(int type) {
        mPanelInteractor.collapsePanels();
        mUiHandler.postDelayed(() -> mScreenshotHelper.takeScreenshot(
                type,
                WindowManager.ScreenshotSource.SCREENSHOT_OTHER,
                mUiHandler,
                null
        ), COLLAPSE_DELAY_MS);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        state.label = mContext.getString(R.string.qs_screenshot_label);
        state.secondaryLabel = mContext.getString(R.string.qs_screenshot_hint);
        state.icon = ResourceIcon.get(R.drawable.ic_qs_screenshot);
        state.value = false;
        state.state = Tile.STATE_INACTIVE;
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
