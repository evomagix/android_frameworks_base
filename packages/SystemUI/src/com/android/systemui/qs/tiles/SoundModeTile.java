/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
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

public class SoundModeTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "sound_mode";

    private final AudioManager mAudioManager;
    private boolean mListening = false;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshState();
        }
    };

    @Inject
    public SoundModeTile(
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
        mAudioManager = mContext.getSystemService(AudioManager.class);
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
            IntentFilter filter = new IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION);
            mContext.registerReceiver(mReceiver, filter);
        } else {
            try {
                mContext.unregisterReceiver(mReceiver);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_SOUND_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_sound_mode_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        if (mAudioManager == null) return;
        int cur = mAudioManager.getRingerModeInternal();
        int next;
        switch (cur) {
            case AudioManager.RINGER_MODE_NORMAL:
                next = AudioManager.RINGER_MODE_VIBRATE;
                break;
            case AudioManager.RINGER_MODE_VIBRATE:
                next = AudioManager.RINGER_MODE_SILENT;
                break;
            case AudioManager.RINGER_MODE_SILENT:
            default:
                next = AudioManager.RINGER_MODE_NORMAL;
                break;
        }
        mAudioManager.setRingerModeInternal(next);
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        int mode = mAudioManager != null
                ? mAudioManager.getRingerModeInternal()
                : AudioManager.RINGER_MODE_NORMAL;
        state.label = mContext.getString(R.string.qs_sound_mode_label);
        switch (mode) {
            case AudioManager.RINGER_MODE_VIBRATE:
                state.secondaryLabel = mContext.getString(R.string.qs_sound_mode_vibrate);
                state.icon = ResourceIcon.get(R.drawable.ic_qs_sound_vibrate);
                state.value = true;
                state.state = Tile.STATE_ACTIVE;
                break;
            case AudioManager.RINGER_MODE_SILENT:
                state.secondaryLabel = mContext.getString(R.string.qs_sound_mode_silent);
                state.icon = ResourceIcon.get(R.drawable.ic_qs_sound_silent);
                state.value = false;
                state.state = Tile.STATE_INACTIVE;
                break;
            case AudioManager.RINGER_MODE_NORMAL:
            default:
                state.secondaryLabel = mContext.getString(R.string.qs_sound_mode_ring);
                state.icon = ResourceIcon.get(R.drawable.ic_qs_sound_ring);
                state.value = true;
                state.state = Tile.STATE_ACTIVE;
                break;
        }
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
