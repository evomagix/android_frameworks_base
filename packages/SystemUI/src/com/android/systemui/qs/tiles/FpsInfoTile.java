/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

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

import java.util.Locale;

import javax.inject.Inject;

public class FpsInfoTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "fps_info";

    private boolean mActive = false;
    private View mOverlayView;
    private View mDotView;
    private TextView mLabelView;
    private WindowManager.LayoutParams mLayoutParams;
    private int mFrameCount = 0;
    private long mLastSampleNs = 0L;

    private final Choreographer.FrameCallback mFrameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!mActive) return;
            if (mLastSampleNs == 0L) {
                mLastSampleNs = frameTimeNanos;
                mFrameCount = 0;
            } else {
                mFrameCount++;
                long elapsedNs = frameTimeNanos - mLastSampleNs;
                if (elapsedNs >= 500_000_000L) {
                    int fps = Math.round((mFrameCount * 1_000_000_000f) / elapsedNs);
                    mLastSampleNs = frameTimeNanos;
                    mFrameCount = 0;
                    updateOverlayText(fps);
                }
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    @Inject
    public FpsInfoTile(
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
        return new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_fps_info_label);
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        mActive = !mActive;
        mUiHandler.post(() -> {
            if (mActive) {
                showOverlay();
            } else {
                hideOverlay();
            }
        });
        refreshState();
    }

    @Override
    protected void handleDestroy() {
        mActive = false;
        mUiHandler.post(this::hideOverlay);
        super.handleDestroy();
    }

    private void showOverlay() {
        if (mOverlayView != null) return;
        WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm == null) return;

        float density = mContext.getResources().getDisplayMetrics().density;
        int padH = Math.round(10f * density);
        int padV = Math.round(5f * density);
        int dotSize = Math.round(7f * density);

        int accent = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), "custom_monet_accent_color", 0,
                UserHandle.USER_CURRENT);
        if (accent == 0) {
            accent = mContext.getColor(android.R.color.system_accent1_400);
        }

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(16f * density);
        pillBg.setColor(0xCC0E1015);
        pillBg.setStroke(Math.max(1, Math.round(1f * density)), (0x66 << 24) | (accent & 0x00FFFFFF));

        LinearLayout container = new LinearLayout(mContext);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setPadding(padH, padV, padH, padV);
        container.setBackground(pillBg);

        View dot = new View(mContext);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0xFF4ADE80);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.setMarginEnd(Math.round(6f * density));
        container.addView(dot, dotLp);

        TextView tv = new TextView(mContext);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setText("-- FPS");
        container.addView(tv);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = Math.round(16f * density);
        lp.y = Math.round(52f * density);
        lp.setTitle("CustomOSFpsOverlay");

        container.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + Math.round(e.getRawX() - touchX);
                        lp.y = startY + Math.round(e.getRawY() - touchY);
                        try {
                            wm.updateViewLayout(container, lp);
                        } catch (Throwable ignored) { }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(container, lp);
            mOverlayView = container;
            mDotView = dot;
            mLabelView = tv;
            mLayoutParams = lp;
            mLastSampleNs = 0L;
            mFrameCount = 0;
            Choreographer.getInstance().postFrameCallback(mFrameCallback);
        } catch (Throwable ignored) { }
    }

    private void hideOverlay() {
        Choreographer.getInstance().removeFrameCallback(mFrameCallback);
        if (mOverlayView != null) {
            try {
                WindowManager wm = mContext.getSystemService(WindowManager.class);
                if (wm != null) {
                    wm.removeViewImmediate(mOverlayView);
                }
            } catch (Throwable ignored) { }
            mOverlayView = null;
            mDotView = null;
            mLabelView = null;
            mLayoutParams = null;
        }
    }

    private void updateOverlayText(int fps) {
        if (mLabelView == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(fps).append(" FPS");
        try {
            Intent sticky = mContext.registerReceiver(
                    null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                int tempTenths = sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (tempTenths != Integer.MIN_VALUE) {
                    sb.append(String.format(Locale.US, " · %.1f°C", tempTenths / 10f));
                }
                int mv = sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                BatteryManager bm = mContext.getSystemService(BatteryManager.class);
                if (bm != null && mv > 0) {
                    int ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    float watts = Math.abs(ua / 1_000_000f) * (mv / 1000f);
                    if (watts >= 0.05f && watts < 60f) {
                        sb.append(String.format(Locale.US, " · %.1fW", watts));
                    }
                }
            }
        } catch (Throwable ignored) { }

        mLabelView.setText(sb.toString());
        if (mDotView != null && mDotView.getBackground() instanceof GradientDrawable) {
            int dotColor = fps >= 85 ? 0xFF4ADE80 : (fps >= 50 ? 0xFFFACC15 : 0xFFF87171);
            ((GradientDrawable) mDotView.getBackground()).setColor(dotColor);
        }
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        state.label = mContext.getString(R.string.qs_fps_info_label);
        state.secondaryLabel = mContext.getString(
                mActive ? R.string.qs_fps_info_on : R.string.qs_fps_info_off);
        state.value = mActive;
        state.state = mActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        state.icon = ResourceIcon.get(R.drawable.ic_qs_fps_info);
    }

    @Override
    public int getMetricsCategory() {
        return 0;
    }
}
