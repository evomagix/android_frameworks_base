package com.android.systemui.qs.tiles;

import android.app.ActivityTaskManager;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.inject.Inject;

public class AppProfileTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "app_thermal_profile";
    private static final String KEY_THERMAL_PROFILES = "custom_thermal_profiles";
    private static final int[] LABEL_RES = {R.string.qs_app_profile_balanced, R.string.qs_app_profile_saver, R.string.qs_app_profile_perf, R.string.qs_app_profile_game};

    @Inject
    public AppProfileTile(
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
        return mContext.getString(R.string.qs_app_profile_label);
    }

    private String getTopPackage() {
        try {
            List<?> tasks = ActivityTaskManager.getService().getTasks(1, false, false, android.view.Display.DEFAULT_DISPLAY);
            if (tasks != null && !tasks.isEmpty()) {
                android.app.ActivityManager.RunningTaskInfo info =
                        (android.app.ActivityManager.RunningTaskInfo) tasks.get(0);
                if (info.topActivity != null) {
                    return info.topActivity.getPackageName();
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private Map<String, Integer> loadMap() {
        Map<String, Integer> map = new LinkedHashMap<>();
        String raw = Settings.Secure.getStringForUser(
                mContext.getContentResolver(), KEY_THERMAL_PROFILES, UserHandle.USER_CURRENT);
        if (!TextUtils.isEmpty(raw)) {
            for (String entry : raw.split("\\|")) {
                int sep = entry.lastIndexOf(':');
                if (sep > 0) {
                    try {
                        map.put(entry.substring(0, sep), Integer.parseInt(entry.substring(sep + 1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return map;
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        String pkg = getTopPackage();
        if (TextUtils.isEmpty(pkg)) return;
        Map<String, Integer> map = loadMap();
        int next = (map.getOrDefault(pkg, 0) + 1) % 4;
        if (next == 0) map.remove(pkg);
        else map.put(pkg, next);

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('|');
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        Settings.Secure.putStringForUser(
                mContext.getContentResolver(), KEY_THERMAL_PROFILES, sb.toString(), UserHandle.USER_CURRENT);
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        String pkg = getTopPackage();
        int mode = TextUtils.isEmpty(pkg) ? 0 : loadMap().getOrDefault(pkg, 0);
        state.label = mContext.getString(R.string.qs_app_profile_label);
        state.secondaryLabel = mContext.getString(LABEL_RES[mode]);
        state.value = mode != 0;
        state.state = mode != 0 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        state.icon = ResourceIcon.get(R.drawable.ic_qs_profiles);
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
