package com.android.systemui.qs.tiles;

import android.content.Intent;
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

public class GameModeTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "game_mode";
    private static final String KEY_FORCE_ACTIVE = "custom_game_mode_force_active";

    @Inject
    public GameModeTile(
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
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_game_mode_label);
    }

    private boolean isForced() {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_FORCE_ACTIVE, 0, UserHandle.USER_CURRENT) == 1;
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        boolean next = !isForced();
        Settings.Secure.putIntForUser(
                mContext.getContentResolver(), KEY_FORCE_ACTIVE, next ? 1 : 0, UserHandle.USER_CURRENT);
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        boolean active = isForced();
        state.label = mContext.getString(R.string.qs_game_mode_label);
        state.secondaryLabel = mContext.getString(active ? R.string.qs_game_mode_on : R.string.qs_game_mode_auto);
        state.value = active;
        state.state = active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        state.icon = ResourceIcon.get(R.drawable.ic_play_games);
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
