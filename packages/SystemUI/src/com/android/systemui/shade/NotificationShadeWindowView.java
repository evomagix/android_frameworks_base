/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.shade;

import static android.os.Trace.TRACE_TAG_APP;
import static android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED;

import static com.android.systemui.Flags.enableViewCaptureTracing;
import static com.android.systemui.statusbar.phone.CentralSurfaces.DEBUG;

import android.annotation.ColorInt;
import android.annotation.DrawableRes;
import android.annotation.LayoutRes;
import android.annotation.Nullable;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.media.permission.SafeCloseable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Trace;
import android.util.AttributeSet;
import android.view.ActionMode;
import android.view.InputQueue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityEvent;

import com.android.app.viewcapture.ViewCaptureFactory;
import com.android.internal.view.FloatingActionMode;
import com.android.internal.widget.floatingtoolbar.FloatingToolbar;
import com.android.systemui.scene.ui.view.WindowRootView;
import com.android.systemui.statusbar.phone.ConfigurationForwarder;

/**
 * Combined keyguard and notification panel view. Also holding backdrop and scrims. This view can
 * serve as the root view of the main SysUI window, but because other views can also serve that
 * purpose, users of this class cannot assume it is the root.
 */
public class NotificationShadeWindowView extends WindowRootView {
    public static final String TAG = "NotificationShadeWindowView";

    // Implements the floating action mode for TextView's Cut/Copy/Past menu. Normally provided by
    // DecorView, but since this is a special window we have to roll our own.
    private View mFloatingActionModeOriginatingView;
    private ActionMode mFloatingActionMode;
    private FloatingToolbar mFloatingToolbar;
    private ViewTreeObserver.OnPreDrawListener mFloatingToolbarPreDrawListener;
    @Nullable private ConfigurationForwarder mConfigurationForwarder;

    private InteractionEventHandler mInteractionEventHandler;

    private SafeCloseable mViewCaptureCloseable;

    private boolean mAnimatingContentLaunch = false;

    private android.content.BroadcastReceiver mEdgePulseReceiver;
    private android.content.BroadcastReceiver mCustomScreenMediaReceiver;
    private android.database.ContentObserver mCustomLockVisualObserver;
    private long mEdgePulseStartMs = 0L;
    private long mChargePulseStartMs = 0L;
    private int mEdgeAccentColor = 0xFF1B6EF3;
    private int mEdgeStyle = 0; // 0=Monet, 1=Rainbow, 2=Neon Cyan, 3=White
    private int mChargeAccentColor = 0xFF38BDF8;
    private final android.graphics.Paint mEdgePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Matrix mEdgeRainbowMatrix = new android.graphics.Matrix();
    private android.graphics.SweepGradient mEdgeRainbowShader;
    private int mEdgeShaderW = 0;
    private int mEdgeShaderH = 0;
    private View mEdgePreviewOverlay;
    private final android.graphics.Paint mChargeWavePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private android.widget.ImageView mLockMediaArtView;
    private android.media.session.MediaSessionManager mMediaSessionManager;
    private android.media.session.MediaController mTrackedMediaController;
    private android.media.session.MediaSessionManager.OnActiveSessionsChangedListener mSessionsListener;
    private android.media.session.MediaController.Callback mMediaCallback;
    private boolean mLockMediaArtEnabled = true;
    private int mLockMediaArtBlurLevel = 1;
    private boolean mChargingPulseEnabled = true;
    private CustomPulseView mPulseView;
    private boolean mPulseEnabled = false;
    private int mPulseColorMode = 0;
    private int mPulseBars = 28;
    private boolean mPulseRounded = true;

    // Top 2dp Ambient Progress Line
    private boolean mProgressLineEnabled = true;
    private boolean mIsBatteryCharging = false;
    private float mBatteryLevelFraction = 0f;
    private int mProgressLineAccentColor = 0xFF38BDF8;
    private final android.graphics.Paint mProgressLinePaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private android.graphics.LinearGradient mProgressLineShader;
    private int mProgressLineShaderW = 0;
    private int mProgressLineShaderColor = 0;
    private final Runnable mProgressLineTick = new Runnable() {
        @Override
        public void run() {
            if (mProgressLineEnabled && computeMediaProgressFraction() >= 0f) {
                android.os.PowerManager pm =
                        getContext().getSystemService(android.os.PowerManager.class);
                if (pm == null || pm.isInteractive()) {
                    invalidate();
                    postDelayed(this, 500L);
                    return;
                }
            }
            updateCustomDrawState();
        }
    };

    // Minimal Edge Volume Line
    private boolean mEdgeVolumeLineEnabled = true;
    private long mVolumeBarStartMs = 0L;
    private float mVolumeBarFraction = 0f;
    private int mVolumeBarAccentColor = 0xFF1B6EF3;
    private final android.graphics.Paint mVolumeBarPaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    // Optional Touch Glow
    private boolean mTouchGlowEnabled = false;
    private long mTouchGlowStartMs = 0L;
    private float mTouchGlowX = 0f;
    private float mTouchGlowY = 0f;
    private int mTouchGlowAccentColor = 0xFF1B6EF3;
    private final android.graphics.Paint mTouchGlowPaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    // Status Bar Live Lyrics (Evolution X)
    private boolean mStatusBarLyricsEnabled = false;
    private String mCurrentLyric = null;
    private android.content.BroadcastReceiver mLyricsReceiver;
    private final android.graphics.Paint mLyricsPillPaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Paint mLyricsBorderPaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final android.text.TextPaint mLyricsTextPaint =
            new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    // CustomOS #10: Lockscreen Focus Ring & Gradual Night Grayscale
    private com.android.systemui.custom.CustomFocusRingController mFocusRingController;
    // CustomOS #4: Liquid Glass / Energy Pulse Charging Animation
    private com.android.systemui.custom.CustomChargingAnimOverlay mChargingAnimOverlay;

    public NotificationShadeWindowView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setMotionEventSplittingEnabled(false);
        float density = context.getResources().getDisplayMetrics().density;
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(6.0f * density);
        mChargeWavePaint.setStyle(Paint.Style.STROKE);
        mChargeWavePaint.setStrokeWidth(14.0f * density);
        mLyricsPillPaint.setStyle(Paint.Style.FILL);
        mLyricsPillPaint.setColor(0xB8121418);
        mLyricsBorderPaint.setStyle(Paint.Style.STROKE);
        mLyricsBorderPaint.setStrokeWidth(1.0f * density);
        mLyricsBorderPaint.setColor(0x33FFFFFF);
        mLyricsTextPaint.setColor(0xF5FFFFFF);
        mLyricsTextPaint.setTextSize(12.5f * density);
        mLyricsTextPaint.setTypeface(
                android.graphics.Typeface.create("sans-serif-medium",
                        android.graphics.Typeface.NORMAL));
    }

    private int resolveCustomAccentColor(Context ctx) {
        int customAccent = android.provider.Settings.Secure.getIntForUser(
                ctx.getContentResolver(), "custom_monet_accent_color", 0,
                android.os.UserHandle.USER_CURRENT);
        return customAccent != 0
                ? customAccent
                : ctx.getColor(android.R.color.system_accent1_400);
    }

    private void readCustomLockVisualSettings() {
        Context ctx = getContext();
        android.content.ContentResolver cr = ctx.getContentResolver();
        mLockMediaArtEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_lockscreen_media_art", 1, android.os.UserHandle.USER_CURRENT) == 1;
        mLockMediaArtBlurLevel = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_lockscreen_media_art_blur", 1, android.os.UserHandle.USER_CURRENT);
        int chargingPlugStyle = android.provider.Settings.System.getIntForUser(
                cr, "charging_plug_animation", 0, android.os.UserHandle.USER_CURRENT);
        mChargingPulseEnabled = chargingPlugStyle == 0 && android.provider.Settings.Secure.getIntForUser(
                cr, "custom_charging_pulse", 1, android.os.UserHandle.USER_CURRENT) == 1;
        mPulseEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_pulse_enabled", 0, android.os.UserHandle.USER_CURRENT) == 1;
        mPulseColorMode = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_pulse_color_mode", 0, android.os.UserHandle.USER_CURRENT);
        mPulseBars = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_pulse_bars", 28, android.os.UserHandle.USER_CURRENT);
        mPulseRounded = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_pulse_rounded", 1, android.os.UserHandle.USER_CURRENT) == 1;
        mProgressLineEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_statusbar_progress_line", 1, android.os.UserHandle.USER_CURRENT) == 1;
        mEdgeVolumeLineEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_edge_volume_line", 1, android.os.UserHandle.USER_CURRENT) == 1;
        mTouchGlowEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_touch_glow", 0, android.os.UserHandle.USER_CURRENT) == 1;
        mStatusBarLyricsEnabled = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_statusbar_lyrics_enabled", 0, android.os.UserHandle.USER_CURRENT) == 1;
        if (!mStatusBarLyricsEnabled) {
            mCurrentLyric = null;
        }
        int resolvedAccent = resolveCustomAccentColor(ctx);
        mProgressLineAccentColor = resolvedAccent;
        mTouchGlowAccentColor = resolvedAccent;
        if (!mEdgeVolumeLineEnabled) {
            mVolumeBarStartMs = 0L;
        }
        if (!mTouchGlowEnabled) {
            mTouchGlowStartMs = 0L;
            mTouchGlowPaint.setShader(null);
        }
        if (mPulseView != null) {
            mPulseView.configure(mPulseBars, mPulseColorMode, mPulseRounded, resolvedAccent);
        }
        if (mFocusRingController != null) {
            mFocusRingController.reloadSettings();
        }
        applyLockMediaArtBlur();
        updateLockMediaArt();
        updateCustomDrawState();
    }

    private float computeMediaProgressFraction() {
        if (mTrackedMediaController == null) return -1f;
        android.media.session.PlaybackState st = mTrackedMediaController.getPlaybackState();
        if (st == null || st.getState() != android.media.session.PlaybackState.STATE_PLAYING) {
            return -1f;
        }
        android.media.MediaMetadata meta = mTrackedMediaController.getMetadata();
        long duration = meta != null
                ? meta.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) : 0L;
        if (duration <= 0L) return -1f;
        long pos = st.getPosition();
        long updateTime = st.getLastPositionUpdateTime();
        if (updateTime > 0L) {
            long delta = android.os.SystemClock.elapsedRealtime() - updateTime;
            if (delta > 0L) {
                pos += (long) (delta * st.getPlaybackSpeed());
            }
        }
        return Math.max(0f, Math.min(1f, pos / (float) duration));
    }

    private boolean isAmbientProgressLineActive() {
        if (!mProgressLineEnabled) return false;
        android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) return false;
        return mIsBatteryCharging || mChargePulseStartMs > 0L || computeMediaProgressFraction() >= 0f;
    }

    private boolean isStatusBarLyricsActive() {
        if (!mStatusBarLyricsEnabled || mCurrentLyric == null || mCurrentLyric.isEmpty()) {
            return false;
        }
        android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            return false;
        }
        return true;
    }

    private boolean hasActiveCustomDraw() {
        return mEdgePulseStartMs > 0L
                || mChargePulseStartMs > 0L
                || mVolumeBarStartMs > 0L
                || mTouchGlowStartMs > 0L
                || isAmbientProgressLineActive()
                || isStatusBarLyricsActive()
                || (mFocusRingController != null && mFocusRingController.shouldDrawFocusRing())
                || (mChargingAnimOverlay != null && mChargingAnimOverlay.isActive());
    }

    private void updateCustomDrawState() {
        boolean active = hasActiveCustomDraw();
        setWillNotDraw(!DEBUG && !active);
        if (active) {
            invalidate();
        }
        removeCallbacks(mProgressLineTick);
        if (mProgressLineEnabled && computeMediaProgressFraction() >= 0f) {
            android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
            if (pm == null || pm.isInteractive()) {
                postDelayed(mProgressLineTick, 500L);
            }
        }
    }

    private void applyLockMediaArtBlur() {
        if (mLockMediaArtView == null) return;
        float density = getResources().getDisplayMetrics().density;
        float radiusDp = mLockMediaArtBlurLevel == 0 ? 18f : (mLockMediaArtBlurLevel == 2 ? 46f : 30f);
        float radiusPx = Math.max(1f, radiusDp * density);
        mLockMediaArtView.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                radiusPx, radiusPx, android.graphics.Shader.TileMode.CLAMP));
    }

    private void bindActiveMediaController(java.util.List<android.media.session.MediaController> controllers) {
        android.media.session.MediaController next = null;
        if (controllers != null) {
            for (android.media.session.MediaController c : controllers) {
                if (c == null) continue;
                android.media.session.PlaybackState st = c.getPlaybackState();
                if (st != null && st.getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                    next = c;
                    break;
                }
            }
            if (next == null && !controllers.isEmpty()) {
                next = controllers.get(0);
            }
        }
        if (mTrackedMediaController == next) {
            updateLockMediaArt();
            return;
        }
        if (mTrackedMediaController != null && mMediaCallback != null) {
            try {
                mTrackedMediaController.unregisterCallback(mMediaCallback);
            } catch (Throwable ignored) { }
        }
        mTrackedMediaController = next;
        if (mTrackedMediaController != null && mMediaCallback != null) {
            try {
                mTrackedMediaController.registerCallback(mMediaCallback);
            } catch (Throwable ignored) { }
        }
        updateLockMediaArt();
        updateCustomDrawState();
    }

    private void updateLockMediaArt() {
        if (mLockMediaArtView == null) return;
        Context ctx = getContext();
        android.app.KeyguardManager km = ctx.getSystemService(android.app.KeyguardManager.class);
        android.os.PowerManager pm = ctx.getSystemService(android.os.PowerManager.class);
        boolean lockedAndInteractive = km != null && km.isKeyguardLocked()
                && pm != null && pm.isInteractive();
        boolean isPlaying = false;
        if (mTrackedMediaController != null) {
            android.media.session.PlaybackState st = mTrackedMediaController.getPlaybackState();
            isPlaying = st != null
                    && st.getState() == android.media.session.PlaybackState.STATE_PLAYING;
        }
        if (mPulseView != null) {
            mPulseView.setActive(mPulseEnabled && lockedAndInteractive && isPlaying);
        }
        android.graphics.Bitmap art = null;
        if (mLockMediaArtEnabled && lockedAndInteractive && isPlaying && mTrackedMediaController != null) {
            android.media.MediaMetadata meta = mTrackedMediaController.getMetadata();
            if (meta != null) {
                art = meta.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (art == null) {
                    art = meta.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
                }
                if (art == null) {
                    art = meta.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                }
            }
        }
        if (art != null && !art.isRecycled()) {
            mLockMediaArtView.setImageBitmap(art);
            if (mLockMediaArtView.getVisibility() != View.VISIBLE || mLockMediaArtView.getAlpha() < 0.99f) {
                mLockMediaArtView.animate().cancel();
                mLockMediaArtView.setVisibility(View.VISIBLE);
                mLockMediaArtView.animate().alpha(1f).setDuration(320L).start();
            }
        } else if (mLockMediaArtView.getVisibility() == View.VISIBLE) {
            mLockMediaArtView.animate().cancel();
            mLockMediaArtView.animate().alpha(0f).setDuration(220L).withEndAction(() -> {
                if (mLockMediaArtView != null && mLockMediaArtView.getAlpha() <= 0.01f) {
                    mLockMediaArtView.setVisibility(View.GONE);
                    mLockMediaArtView.setImageDrawable(null);
                }
            }).start();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mLockMediaArtView == null) {
            mLockMediaArtView = new android.widget.ImageView(getContext());
            mLockMediaArtView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            mLockMediaArtView.setClickable(false);
            mLockMediaArtView.setFocusable(false);
            mLockMediaArtView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            mLockMediaArtView.setColorFilter(0x80000000, android.graphics.PorterDuff.Mode.SRC_OVER);
            mLockMediaArtView.setAlpha(0f);
            mLockMediaArtView.setVisibility(View.GONE);
            addView(mLockMediaArtView, 0, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        }
        if (mPulseView == null) {
            mPulseView = new CustomPulseView(getContext());
            addView(mPulseView, 1, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        }
        if (mEdgePulseReceiver == null) {
            mEdgePulseReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, android.content.Intent intent) {
                    boolean forcePreview = intent != null && intent.getBooleanExtra("preview", false);
                    boolean fromDozeSuppressed = intent != null
                            && intent.getBooleanExtra("from_doze_suppressed", false);
                    boolean enabled = android.provider.Settings.Secure.getIntForUser(
                            ctx.getContentResolver(), "custom_edge_lighting", 1,
                            android.os.UserHandle.USER_CURRENT) == 1;
                    if (!enabled && !forcePreview) return;

                    int faceDownMode = android.provider.Settings.Secure.getIntForUser(
                            ctx.getContentResolver(), "custom_edge_lighting_face_down", 0,
                            android.os.UserHandle.USER_CURRENT);
                    // 0 = Always (normal), 1 = Face-down only (OrionOS), 2 = Always + Face-down
                    if (!forcePreview) {
                        if (faceDownMode == 0 && fromDozeSuppressed) return;
                        if (faceDownMode == 1 || (faceDownMode == 2 && fromDozeSuppressed)) {
                            triggerEdgePulseIfFaceDown(ctx);
                            return;
                        }
                    }
                    triggerEdgeLightingNow(ctx, forcePreview);
                }
            };
            getContext().registerReceiver(
                    mEdgePulseReceiver,
                    new android.content.IntentFilter("org.custom.action.EDGE_LIGHTING_PULSE"),
                    Context.RECEIVER_EXPORTED);
        }
        if (mCustomScreenMediaReceiver == null) {
            mCustomScreenMediaReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, android.content.Intent intent) {
                    String action = intent != null ? intent.getAction() : null;
                    if (android.content.Intent.ACTION_POWER_CONNECTED.equals(action)) {
                        mIsBatteryCharging = true;
                        mProgressLineAccentColor = resolveCustomAccentColor(ctx);
                        if (mChargingAnimOverlay != null
                                && mChargingAnimOverlay.readStyle()
                                        != com.android.systemui.custom.CustomChargingAnimOverlay.STYLE_CLASSIC) {
                            mChargingAnimOverlay.trigger(mProgressLineAccentColor);
                            setWillNotDraw(false);
                            postInvalidateOnAnimation();
                        } else if (mChargingPulseEnabled) {
                            mChargeAccentColor = mProgressLineAccentColor;
                            mChargePulseStartMs = android.os.SystemClock.uptimeMillis();
                            setWillNotDraw(false);
                            postInvalidateOnAnimation();
                        } else {
                            updateCustomDrawState();
                        }
                    } else if (android.content.Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                        mIsBatteryCharging = false;
                        if (mChargingAnimOverlay != null) {
                            mChargingAnimOverlay.cancel();
                        }
                        updateCustomDrawState();
                    } else if (android.content.Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                        int status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
                        int plugged = intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0);
                        mIsBatteryCharging =
                                status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                                || (status == android.os.BatteryManager.BATTERY_STATUS_FULL
                                        && plugged != 0);
                        int level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                        int scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                        if (level >= 0 && scale > 0) {
                            mBatteryLevelFraction = Math.max(0f, Math.min(1f, level / (float) scale));
                        }
                        if (mProgressLineEnabled) {
                            updateCustomDrawState();
                        }
                    } else if ("android.media.VOLUME_CHANGED_ACTION".equals(action)) {
                        if (!mEdgeVolumeLineEnabled) return;
                        int streamType = intent.getIntExtra(
                                "android.media.EXTRA_VOLUME_STREAM_TYPE",
                                android.media.AudioManager.STREAM_MUSIC);
                        int vol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        android.media.AudioManager am =
                                ctx.getSystemService(android.media.AudioManager.class);
                        if (am != null) {
                            int max = am.getStreamMaxVolume(streamType);
                            int min = am.getStreamMinVolume(streamType);
                            if (vol < 0) {
                                vol = am.getStreamVolume(streamType);
                            }
                            if (max > min) {
                                mVolumeBarFraction = Math.max(0f,
                                        Math.min(1f, (vol - min) / (float) (max - min)));
                            } else {
                                mVolumeBarFraction = vol > 0 ? 1f : 0f;
                            }
                        }
                        mVolumeBarAccentColor = resolveCustomAccentColor(ctx);
                        mVolumeBarStartMs = android.os.SystemClock.uptimeMillis();
                        setWillNotDraw(false);
                        postInvalidateOnAnimation();
                    } else {
                        if (android.content.Intent.ACTION_SCREEN_ON.equals(action)
                                && mFocusRingController != null) {
                            mFocusRingController.onScreenOn();
                        }
                        post(() -> {
                            updateLockMediaArt();
                            updateCustomDrawState();
                        });
                    }
                }
            };
            android.content.IntentFilter sysFilter = new android.content.IntentFilter();
            sysFilter.addAction(android.content.Intent.ACTION_POWER_CONNECTED);
            sysFilter.addAction(android.content.Intent.ACTION_POWER_DISCONNECTED);
            sysFilter.addAction(android.content.Intent.ACTION_BATTERY_CHANGED);
            sysFilter.addAction("android.media.VOLUME_CHANGED_ACTION");
            sysFilter.addAction(android.content.Intent.ACTION_SCREEN_ON);
            sysFilter.addAction(android.content.Intent.ACTION_SCREEN_OFF);
            sysFilter.addAction(android.content.Intent.ACTION_USER_PRESENT);
            getContext().registerReceiver(mCustomScreenMediaReceiver, sysFilter);
        }
        if (mCustomLockVisualObserver == null) {
            mCustomLockVisualObserver = new android.database.ContentObserver(
                    new android.os.Handler(android.os.Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    readCustomLockVisualSettings();
                }
            };
            android.content.ContentResolver cr = getContext().getContentResolver();
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_lockscreen_media_art"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_lockscreen_media_art_blur"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_charging_pulse"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.System.getUriFor("charging_plug_animation"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_pulse_enabled"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_pulse_color_mode"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_pulse_bars"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_pulse_rounded"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_statusbar_progress_line"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_edge_volume_line"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_touch_glow"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_monet_accent_color"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_statusbar_lyrics_enabled"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_ls_focus_ring"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_ls_focus_ring_goal_min"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_night_zen_grayscale"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_charging_anim_style"),
                    false, mCustomLockVisualObserver, android.os.UserHandle.USER_ALL);
        }
        if (mChargingAnimOverlay == null) {
            mChargingAnimOverlay = new com.android.systemui.custom.CustomChargingAnimOverlay(
                    getContext(),
                    () -> {
                        setWillNotDraw(false);
                        postInvalidateOnAnimation();
                    });
        }
        if (mFocusRingController == null) {
            mFocusRingController = new com.android.systemui.custom.CustomFocusRingController(
                    getContext(),
                    () -> {
                        updateCustomDrawState();
                        invalidate();
                    });
        }
        mFocusRingController.attach();
        if (mLyricsReceiver == null) {
            mLyricsReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, android.content.Intent intent) {
                    if (intent == null) return;
                    String lyric = intent.getStringExtra("lyric");
                    if (lyric != null) {
                        lyric = lyric.trim();
                    }
                    if (!mStatusBarLyricsEnabled || lyric == null || lyric.isEmpty()) {
                        mCurrentLyric = null;
                    } else {
                        mCurrentLyric = lyric;
                    }
                    updateCustomDrawState();
                    invalidate();
                }
            };
            getContext().registerReceiver(
                    mLyricsReceiver,
                    new android.content.IntentFilter("org.customos.action.LYRICS_UPDATE"),
                    Context.RECEIVER_EXPORTED);
        }
        if (mSessionsListener == null) {
            mMediaCallback = new android.media.session.MediaController.Callback() {
                @Override
                public void onMetadataChanged(android.media.MediaMetadata metadata) {
                    post(() -> {
                        updateLockMediaArt();
                        updateCustomDrawState();
                    });
                }
                @Override
                public void onPlaybackStateChanged(android.media.session.PlaybackState state) {
                    post(() -> {
                        updateLockMediaArt();
                        updateCustomDrawState();
                    });
                }
            };
            mSessionsListener = controllers -> post(() -> bindActiveMediaController(controllers));
            mMediaSessionManager = getContext().getSystemService(
                    android.media.session.MediaSessionManager.class);
            if (mMediaSessionManager != null) {
                try {
                    mMediaSessionManager.addOnActiveSessionsChangedListener(mSessionsListener, null);
                    bindActiveMediaController(mMediaSessionManager.getActiveSessions(null));
                } catch (Throwable ignored) { }
            }
        }
        readCustomLockVisualSettings();
        updateCustomDrawState();
        if (enableViewCaptureTracing()) {
            mViewCaptureCloseable = ViewCaptureFactory.getInstance(getContext())
                .startCapture(getRootView(), ".NotificationShadeWindowView");
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mEdgePulseReceiver != null) {
            try {
                getContext().unregisterReceiver(mEdgePulseReceiver);
            } catch (IllegalArgumentException ignored) { }
            mEdgePulseReceiver = null;
        }
        if (mLyricsReceiver != null) {
            try {
                getContext().unregisterReceiver(mLyricsReceiver);
            } catch (IllegalArgumentException ignored) { }
            mLyricsReceiver = null;
        }
        mCurrentLyric = null;
        if (mCustomScreenMediaReceiver != null) {
            try {
                getContext().unregisterReceiver(mCustomScreenMediaReceiver);
            } catch (IllegalArgumentException ignored) { }
            mCustomScreenMediaReceiver = null;
        }
        if (mCustomLockVisualObserver != null) {
            try {
                getContext().getContentResolver().unregisterContentObserver(mCustomLockVisualObserver);
            } catch (Throwable ignored) { }
            mCustomLockVisualObserver = null;
        }
        if (mTrackedMediaController != null && mMediaCallback != null) {
            try {
                mTrackedMediaController.unregisterCallback(mMediaCallback);
            } catch (Throwable ignored) { }
            mTrackedMediaController = null;
        }
        if (mMediaSessionManager != null && mSessionsListener != null) {
            try {
                mMediaSessionManager.removeOnActiveSessionsChangedListener(mSessionsListener);
            } catch (Throwable ignored) { }
            mSessionsListener = null;
        }
        if (mPulseView != null) {
            mPulseView.setActive(false);
        }
        if (mFocusRingController != null) {
            mFocusRingController.detach();
        }
        if (mChargingAnimOverlay != null) {
            mChargingAnimOverlay.cancel();
        }
        removeCallbacks(mProgressLineTick);
        if (mEdgePulseStartMs > 0L || mChargePulseStartMs > 0L
                || mVolumeBarStartMs > 0L || mTouchGlowStartMs > 0L) {
            mEdgePulseStartMs = 0L;
            mChargePulseStartMs = 0L;
            mVolumeBarStartMs = 0L;
            mTouchGlowStartMs = 0L;
            mTouchGlowPaint.setShader(null);
        }
        setWillNotDraw(!DEBUG);
        dismissEdgePreviewOverlay();
        if (mViewCaptureCloseable != null) {
            mViewCaptureCloseable.close();
        }
    }

    protected void setInteractionEventHandler(InteractionEventHandler listener) {
        mInteractionEventHandler = listener;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mTouchGlowEnabled && ev != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mTouchGlowX = ev.getX();
            mTouchGlowY = ev.getY();
            mTouchGlowStartMs = android.os.SystemClock.uptimeMillis();
            setWillNotDraw(false);
            postInvalidateOnAnimation();
        }
        Boolean result = mInteractionEventHandler.handleDispatchTouchEvent(ev);

        result = result != null ? result : super.dispatchTouchEvent(ev);

        TouchLogger.logDispatchTouch(TAG, ev, result);

        mInteractionEventHandler.dispatchTouchEventComplete();

        return result;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        boolean intercept = mInteractionEventHandler.shouldInterceptTouchEvent(ev);
        if (!intercept) {
            intercept = super.onInterceptTouchEvent(ev);
        }
        if (intercept) {
            mInteractionEventHandler.didIntercept(ev);
        }

        return intercept;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        boolean handled = mInteractionEventHandler.handleTouchEvent(ev);

        if (!handled) {
            handled = super.onTouchEvent(ev);
        }

        if (!handled) {
            mInteractionEventHandler.didNotHandleTouchEvent(ev);
        }

        return handled;
    }

    @Override
    public void onMovedToDisplay(int displayId, Configuration config) {
        super.onMovedToDisplay(displayId, config);
        ShadeTraceLogger.logOnMovedToDisplay(displayId, config);
        if (mConfigurationForwarder != null) {
            mConfigurationForwarder.dispatchOnMovedToDisplay(displayId, config);
        }
        // When the window is moved we're only receiving a call to this method instead of the
        // onConfigurationChange itself. Let's just trigegr a normal config change.
        onConfigurationChanged(config);
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        ShadeTraceLogger.logOnConfigChanged(newConfig);
    }

    @Override
    public boolean requestSendAccessibilityEvent(View child, AccessibilityEvent event) {
        if (mAnimatingContentLaunch && event.getEventType() == TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
            // Block accessibility focus events during launch animations to avoid stray TalkBack
            // announcements.
            return false;
        }

        return super.requestSendAccessibilityEvent(child, event);
    }

    public void setAnimatingContentLaunch(boolean animating) {
        mAnimatingContentLaunch = animating;
    }

    public void setConfigurationForwarder(ConfigurationForwarder configurationForwarder) {
        mConfigurationForwarder = configurationForwarder;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        boolean keepAnimating = false;
        if (mEdgePulseStartMs > 0L) {
            long elapsed = android.os.SystemClock.uptimeMillis() - mEdgePulseStartMs;
            if (elapsed < 2600L) {
                float phase = (elapsed % 1300L) / 1300f;
                int alpha = Math.max(0, Math.min(255, (int) ((1.0f - (elapsed / 2600f))
                        * (0.5f + 0.5f * Math.sin(phase * Math.PI * 2.0)) * 245f)));
                if (mEdgeStyle == 1 && getWidth() > 0 && getHeight() > 0) {
                    if (mEdgeRainbowShader == null
                            || mEdgeShaderW != getWidth() || mEdgeShaderH != getHeight()) {
                        mEdgeShaderW = getWidth();
                        mEdgeShaderH = getHeight();
                        mEdgeRainbowShader = new android.graphics.SweepGradient(
                                mEdgeShaderW * 0.5f, mEdgeShaderH * 0.5f,
                                new int[]{0xFF38BDF8, 0xFFA855F7, 0xFFEC4899, 0xFFF59E0B, 0xFF34D399, 0xFF38BDF8},
                                null);
                    }
                    mEdgeRainbowMatrix.setRotate((elapsed / 2600f) * 360f,
                            mEdgeShaderW * 0.5f, mEdgeShaderH * 0.5f);
                    mEdgeRainbowShader.setLocalMatrix(mEdgeRainbowMatrix);
                    mEdgePaint.setShader(mEdgeRainbowShader);
                    mEdgePaint.setAlpha(alpha);
                } else {
                    mEdgePaint.setShader(null);
                    mEdgePaint.setColor((alpha << 24) | (mEdgeAccentColor & 0x00FFFFFF));
                }
                float halfStroke = mEdgePaint.getStrokeWidth() * 0.5f;
                float cornerRadius = 32f * getResources().getDisplayMetrics().density;
                android.view.WindowInsets insets = getRootWindowInsets();
                if (insets != null) {
                    android.view.RoundedCorner topLeft = insets.getRoundedCorner(
                            android.view.RoundedCorner.POSITION_TOP_LEFT);
                    if (topLeft != null && topLeft.getRadius() > 0) {
                        cornerRadius = Math.max(0f, topLeft.getRadius() - halfStroke);
                    }
                }
                canvas.drawRoundRect(
                        halfStroke, halfStroke,
                        getWidth() - halfStroke, getHeight() - halfStroke,
                        cornerRadius, cornerRadius, mEdgePaint);
                keepAnimating = true;
            } else {
                mEdgePulseStartMs = 0L;
                mEdgePaint.setShader(null);
            }
        }
        if (mChargePulseStartMs > 0L) {
            long elapsed = android.os.SystemClock.uptimeMillis() - mChargePulseStartMs;
            if (elapsed < 1300L) {
                float t = elapsed / 1300f;
                float eased = 1f - (1f - t) * (1f - t) * (1f - t);
                int waveAlpha = (int) ((1f - t) * (1f - t) * 200f);
                float cx = getWidth() * 0.5f;
                float cy = getHeight();
                float maxR = Math.max(getWidth(), getHeight()) * 0.65f;
                float radius = maxR * eased;
                mChargeWavePaint.setColor((Math.max(0, Math.min(255, waveAlpha)) << 24)
                        | (mChargeAccentColor & 0x00FFFFFF));
                canvas.drawCircle(cx, cy, radius, mChargeWavePaint);
                if (t > 0.14f) {
                    float t2 = (t - 0.14f) / 0.86f;
                    float eased2 = 1f - (1f - t2) * (1f - t2) * (1f - t2);
                    int alpha2 = (int) ((1f - t2) * (1f - t2) * 130f);
                    mChargeWavePaint.setColor((Math.max(0, Math.min(255, alpha2)) << 24)
                            | (mChargeAccentColor & 0x00FFFFFF));
                    canvas.drawCircle(cx, cy, maxR * 0.78f * eased2, mChargeWavePaint);
                }
                keepAnimating = true;
            } else {
                mChargePulseStartMs = 0L;
            }
        }
        if (mProgressLineEnabled && getWidth() > 0) {
            android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
            if (pm == null || pm.isInteractive()) {
                float progress = computeMediaProgressFraction();
                if (progress < 0f && (mIsBatteryCharging || mChargePulseStartMs > 0L)) {
                    progress = mBatteryLevelFraction;
                }
                if (progress >= 0f) {
                    float density = getResources().getDisplayMetrics().density;
                    float heightPx = 2f * density;
                    float lineW = Math.max(heightPx, getWidth() * Math.max(0.02f, progress));
                    int accent = mProgressLineAccentColor;
                    int roundedW = Math.round(lineW);
                    if (mProgressLineShader == null
                            || mProgressLineShaderW != roundedW
                            || mProgressLineShaderColor != accent) {
                        mProgressLineShaderW = roundedW;
                        mProgressLineShaderColor = accent;
                        int startColor = (0x99 << 24) | (accent & 0x00FFFFFF);
                        int midColor = (0xEE << 24) | (accent & 0x00FFFFFF);
                        mProgressLineShader = new android.graphics.LinearGradient(
                                0f, 0f, Math.max(1f, lineW), 0f,
                                new int[]{startColor, midColor, 0xFFFFFFFF},
                                new float[]{0f, 0.85f, 1f},
                                android.graphics.Shader.TileMode.CLAMP);
                    }
                    mProgressLinePaint.setShader(mProgressLineShader);
                    canvas.drawRect(0f, 0f, lineW, heightPx, mProgressLinePaint);
                }
            }
        }
        if (mVolumeBarStartMs > 0L) {
            long elapsed = android.os.SystemClock.uptimeMillis() - mVolumeBarStartMs;
            if (elapsed < 1400L && mEdgeVolumeLineEnabled && getWidth() > 0 && getHeight() > 0) {
                float alphaFactor;
                if (elapsed < 120L) {
                    alphaFactor = elapsed / 120f;
                } else if (elapsed < 950L) {
                    alphaFactor = 1f;
                } else {
                    float fadeT = (elapsed - 950L) / 450f;
                    alphaFactor = (1f - fadeT) * (1f - fadeT);
                }
                float density = getResources().getDisplayMetrics().density;
                float barWidth = 3f * density;
                float rightMargin = 2f * density;
                float top = getHeight() * 0.22f;
                float bottom = getHeight() * 0.46f;
                float trackHeight = bottom - top;
                float left = getWidth() - rightMargin - barWidth;
                float right = getWidth() - rightMargin;
                float radius = barWidth * 0.5f;

                int trackAlpha = Math.max(0, Math.min(255, (int) (alphaFactor * 72f)));
                mVolumeBarPaint.setColor((trackAlpha << 24) | 0x00FFFFFF);
                canvas.drawRoundRect(left, top, right, bottom, radius, radius, mVolumeBarPaint);

                float fillHeight = trackHeight * mVolumeBarFraction;
                if (fillHeight > 0.5f) {
                    int fillAlpha = Math.max(0, Math.min(255, (int) (alphaFactor * 240f)));
                    mVolumeBarPaint.setColor(
                            (fillAlpha << 24) | (mVolumeBarAccentColor & 0x00FFFFFF));
                    canvas.drawRoundRect(
                            left, bottom - fillHeight, right, bottom, radius, radius, mVolumeBarPaint);
                }
                keepAnimating = true;
            } else {
                mVolumeBarStartMs = 0L;
            }
        }
        if (mTouchGlowStartMs > 0L) {
            long elapsed = android.os.SystemClock.uptimeMillis() - mTouchGlowStartMs;
            if (elapsed < 360L && mTouchGlowEnabled) {
                float t = elapsed / 360f;
                float eased = 1f - (1f - t) * (1f - t);
                float density = getResources().getDisplayMetrics().density;
                float radius = Math.max(1f, (28f * density) * (0.35f + 0.65f * eased));
                int centerAlpha = Math.max(0, Math.min(255, (int) ((1f - t) * (1f - t) * 120f)));
                int midAlpha = Math.max(0, Math.min(255, (int) ((1f - t) * (1f - t) * 48f)));
                int rgb = mTouchGlowAccentColor & 0x00FFFFFF;
                mTouchGlowPaint.setShader(new android.graphics.RadialGradient(
                        mTouchGlowX, mTouchGlowY, radius,
                        new int[]{(centerAlpha << 24) | rgb, (midAlpha << 24) | rgb, rgb},
                        new float[]{0f, 0.55f, 1f},
                        android.graphics.Shader.TileMode.CLAMP));
                canvas.drawCircle(mTouchGlowX, mTouchGlowY, radius, mTouchGlowPaint);
                keepAnimating = true;
            } else {
                mTouchGlowStartMs = 0L;
                mTouchGlowPaint.setShader(null);
            }
        }
        if (isStatusBarLyricsActive() && getWidth() > 0 && getHeight() > 0) {
            float density = getResources().getDisplayMetrics().density;
            float sideMargin = 16f * density;
            float horizPad = 14f * density;
            float vertPad = 5f * density;
            float maxPillW = Math.max(0f, getWidth() - (sideMargin * 2f));
            float maxTextW = Math.max(0f, maxPillW - (horizPad * 2f));
            if (maxTextW > 1f) {
                CharSequence ellipsized = android.text.TextUtils.ellipsize(
                        mCurrentLyric, mLyricsTextPaint, maxTextW,
                        android.text.TextUtils.TruncateAt.END);
                String text = ellipsized != null ? ellipsized.toString() : "";
                if (!text.isEmpty()) {
                    float textW = mLyricsTextPaint.measureText(text);
                    Paint.FontMetrics fm = mLyricsTextPaint.getFontMetrics();
                    float textH = fm.descent - fm.ascent;
                    float pillW = Math.min(maxPillW, textW + (horizPad * 2f));
                    float pillH = textH + (vertPad * 2f);
                    float left = (getWidth() - pillW) * 0.5f;
                    float top = 44f * density;
                    float right = left + pillW;
                    float bottom = top + pillH;
                    float radius = pillH * 0.5f;
                    canvas.drawRoundRect(left, top, right, bottom, radius, radius, mLyricsPillPaint);
                    canvas.drawRoundRect(left, top, right, bottom, radius, radius, mLyricsBorderPaint);
                    float textX = left + (pillW - textW) * 0.5f;
                    float textY = top + vertPad - fm.ascent;
                    canvas.drawText(text, textX, textY, mLyricsTextPaint);
                }
            }
        }
        if (mFocusRingController != null && mFocusRingController.shouldDrawFocusRing()
                && getWidth() > 0 && getHeight() > 0) {
            int topInset = 0;
            android.view.WindowInsets insets = getRootWindowInsets();
            if (insets != null) {
                topInset = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
            }
            mFocusRingController.drawFocusRing(canvas, getWidth(), topInset);
        }
        if (mChargingAnimOverlay != null && mChargingAnimOverlay.isActive()
                && getWidth() > 0 && getHeight() > 0) {
            if (mChargingAnimOverlay.draw(canvas, getWidth(), getHeight())) {
                keepAnimating = true;
            }
        }
        if (keepAnimating) {
            postInvalidateOnAnimation();
        } else if (!hasActiveCustomDraw()) {
            setWillNotDraw(!DEBUG);
        }
    }

    private void dismissEdgePreviewOverlay() {
        if (mEdgePreviewOverlay != null) {
            try {
                android.view.WindowManager wm = getContext().getSystemService(
                        android.view.WindowManager.class);
                if (wm != null) {
                    wm.removeViewImmediate(mEdgePreviewOverlay);
                }
            } catch (Throwable ignored) { }
            mEdgePreviewOverlay = null;
        }
    }

    private void showEdgePreviewOverlay(Context ctx, int style, int widthDp, int accentColor) {
        dismissEdgePreviewOverlay();
        android.view.WindowManager wm = ctx.getSystemService(android.view.WindowManager.class);
        if (wm == null) return;
        final long startMs = android.os.SystemClock.uptimeMillis();
        final float strokePx = Math.max(3, Math.min(10, widthDp))
                * ctx.getResources().getDisplayMetrics().density;
        final android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(strokePx);
        final android.graphics.Matrix matrix = new android.graphics.Matrix();

        final View overlay = new View(ctx) {
            private android.graphics.SweepGradient mRainbow;
            private int mW = 0;
            private int mH = 0;

            @Override
            protected void onDraw(Canvas canvas) {
                long elapsed = android.os.SystemClock.uptimeMillis() - startMs;
                if (elapsed >= 2000L) {
                    post(() -> dismissEdgePreviewOverlay());
                    return;
                }
                float phase = (elapsed % 1000L) / 1000f;
                int alpha = Math.max(0, Math.min(255, (int) ((1.0f - (elapsed / 2000f))
                        * (0.5f + 0.5f * Math.sin(phase * Math.PI * 2.0)) * 245f)));
                int w = getWidth();
                int h = getHeight();
                if (style == 1 && w > 0 && h > 0) {
                    if (mRainbow == null || mW != w || mH != h) {
                        mW = w;
                        mH = h;
                        mRainbow = new android.graphics.SweepGradient(
                                w * 0.5f, h * 0.5f,
                                new int[]{0xFF38BDF8, 0xFFA855F7, 0xFFEC4899,
                                        0xFFF59E0B, 0xFF34D399, 0xFF38BDF8},
                                null);
                    }
                    matrix.setRotate((elapsed / 2000f) * 360f, w * 0.5f, h * 0.5f);
                    mRainbow.setLocalMatrix(matrix);
                    paint.setShader(mRainbow);
                    paint.setAlpha(alpha);
                } else {
                    paint.setShader(null);
                    paint.setColor((alpha << 24) | (accentColor & 0x00FFFFFF));
                }
                float halfStroke = strokePx * 0.5f;
                float cornerRadius = 32f * getResources().getDisplayMetrics().density;
                android.view.WindowInsets insets = getRootWindowInsets();
                if (insets != null) {
                    android.view.RoundedCorner topLeft = insets.getRoundedCorner(
                            android.view.RoundedCorner.POSITION_TOP_LEFT);
                    if (topLeft != null && topLeft.getRadius() > 0) {
                        cornerRadius = Math.max(0f, topLeft.getRadius() - halfStroke);
                    }
                }
                canvas.drawRoundRect(
                        halfStroke, halfStroke,
                        w - halfStroke, h - halfStroke,
                        cornerRadius, cornerRadius, paint);
                postInvalidateOnAnimation();
            }
        };

        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode =
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setTitle("CustomEdgeLightingPreview");
        lp.setFitInsetsTypes(0);
        try {
            wm.addView(overlay, lp);
            mEdgePreviewOverlay = overlay;
            overlay.postInvalidateOnAnimation();
        } catch (Throwable ignored) { }
    }

    @Override
    public void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (DEBUG) {
            Paint pt = new Paint();
            pt.setColor(0x80FFFF00);
            pt.setStrokeWidth(12.0f);
            pt.setStyle(Paint.Style.STROKE);
            canvas.drawRect(0, 0, canvas.getWidth(), canvas.getHeight(), pt);
        }
    }

    @Override
    public ActionMode startActionModeForChild(View originalView, ActionMode.Callback callback,
            int type) {
        if (type == ActionMode.TYPE_FLOATING) {
            return startActionMode(originalView, callback);
        }
        return super.startActionModeForChild(originalView, callback, type);
    }

    private ActionMode createFloatingActionMode(
            View originatingView, ActionMode.Callback2 callback) {
        if (mFloatingActionMode != null) {
            mFloatingActionMode.finish();
        }
        cleanupFloatingActionModeViews();
        mFloatingToolbar = new FloatingToolbar(mFakeWindow);
        final FloatingActionMode mode =
                new FloatingActionMode(mContext, callback, originatingView, mFloatingToolbar);
        mFloatingActionModeOriginatingView = originatingView;
        mFloatingToolbarPreDrawListener = () -> {
            mode.updateViewLocationInWindow();
            return true;
        };
        return mode;
    }

    private void setHandledFloatingActionMode(ActionMode mode) {
        mFloatingActionMode = mode;
        mFloatingActionMode.invalidate();  // Will show the floating toolbar if necessary.
        mFloatingActionModeOriginatingView.getViewTreeObserver()
                .addOnPreDrawListener(mFloatingToolbarPreDrawListener);
    }

    private void cleanupFloatingActionModeViews() {
        if (mFloatingToolbar != null) {
            mFloatingToolbar.dismiss();
            mFloatingToolbar = null;
        }
        if (mFloatingActionModeOriginatingView != null) {
            if (mFloatingToolbarPreDrawListener != null) {
                mFloatingActionModeOriginatingView.getViewTreeObserver()
                        .removeOnPreDrawListener(mFloatingToolbarPreDrawListener);
                mFloatingToolbarPreDrawListener = null;
            }
            mFloatingActionModeOriginatingView = null;
        }
    }

    private ActionMode startActionMode(
            View originatingView, ActionMode.Callback callback) {
        ActionMode.Callback2 wrappedCallback = new ActionModeCallback2Wrapper(callback);
        ActionMode mode = createFloatingActionMode(originatingView, wrappedCallback);
        if (wrappedCallback.onCreateActionMode(mode, mode.getMenu())) {
            setHandledFloatingActionMode(mode);
        } else {
            mode = null;
        }
        return mode;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        Trace.beginSection("NotificationShadeWindowView#onMeasure");
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        Trace.endSection();
    }

    @Override
    public void requestLayout() {
        Trace.instant(TRACE_TAG_APP, "NotificationShadeWindowView#requestLayout");
        super.requestLayout();
    }

    private class ActionModeCallback2Wrapper extends ActionMode.Callback2 {
        private final ActionMode.Callback mWrapped;

        ActionModeCallback2Wrapper(ActionMode.Callback wrapped) {
            mWrapped = wrapped;
        }

        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            return mWrapped.onCreateActionMode(mode, menu);
        }

        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            requestFitSystemWindows();
            return mWrapped.onPrepareActionMode(mode, menu);
        }

        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            return mWrapped.onActionItemClicked(mode, item);
        }

        public void onDestroyActionMode(ActionMode mode) {
            mWrapped.onDestroyActionMode(mode);
            if (mode == mFloatingActionMode) {
                cleanupFloatingActionModeViews();
                mFloatingActionMode = null;
            }
            requestFitSystemWindows();
        }

        @Override
        public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
            if (mWrapped instanceof ActionMode.Callback2) {
                ((ActionMode.Callback2) mWrapped).onGetContentRect(mode, view, outRect);
            } else {
                super.onGetContentRect(mode, view, outRect);
            }
        }
    }

    interface InteractionEventHandler {
        /**
         * Returns a result for {@link ViewGroup#dispatchTouchEvent(MotionEvent)} or null to defer
         * to the super method.
         */
        Boolean handleDispatchTouchEvent(MotionEvent ev);

        /**
         * Called after all dispatching is done.
         */

        void dispatchTouchEventComplete();

        /**
         * Returns if the view should intercept the touch event.
         *
         * The touch event may still be interecepted if
         * {@link ViewGroup#onInterceptTouchEvent(MotionEvent)} decides to do so.
         */
        boolean shouldInterceptTouchEvent(MotionEvent ev);

        /**
         * Called when the view decides to intercept the touch event.
         */
        void didIntercept(MotionEvent ev);

        boolean handleTouchEvent(MotionEvent ev);

        void didNotHandleTouchEvent(MotionEvent ev);
    }

    /**
     * Minimal window to satisfy FloatingToolbar.
     */
    private final Window mFakeWindow = new Window(mContext) {
        @Override
        public void takeSurface(SurfaceHolder.Callback2 callback) {
        }

        @Override
        public void takeInputQueue(InputQueue.Callback callback) {
        }

        @Override
        public boolean isFloating() {
            return false;
        }

        @Override
        public void alwaysReadCloseOnTouchAttr() {
        }

        @Override
        public void setContentView(@LayoutRes int layoutResID) {
        }

        @Override
        public void setContentView(View view) {
        }

        @Override
        public void setContentView(View view, ViewGroup.LayoutParams params) {
        }

        @Override
        public void addContentView(View view, ViewGroup.LayoutParams params) {
        }

        @Override
        public void clearContentView() {
        }

        @Override
        public View getCurrentFocus() {
            return null;
        }

        @Override
        public LayoutInflater getLayoutInflater() {
            return null;
        }

        @Override
        public void setTitle(CharSequence title) {
        }

        @Override
        public void setTitleColor(@ColorInt int textColor) {
        }

        @Override
        public void openPanel(int featureId, KeyEvent event) {
        }

        @Override
        public void closePanel(int featureId) {
        }

        @Override
        public void togglePanel(int featureId, KeyEvent event) {
        }

        @Override
        public void invalidatePanelMenu(int featureId) {
        }

        @Override
        public boolean performPanelShortcut(int featureId, int keyCode, KeyEvent event, int flags) {
            return false;
        }

        @Override
        public boolean performPanelIdentifierAction(int featureId, int id, int flags) {
            return false;
        }

        @Override
        public void closeAllPanels() {
        }

        @Override
        public boolean performContextMenuIdentifierAction(int id, int flags) {
            return false;
        }

        @Override
        public void onConfigurationChanged(Configuration newConfig) {
        }

        @Override
        public void setBackgroundDrawable(Drawable drawable) {
        }

        @Override
        public void setFeatureDrawableResource(int featureId, @DrawableRes int resId) {
        }

        @Override
        public void setFeatureDrawableUri(int featureId, Uri uri) {
        }

        @Override
        public void setFeatureDrawable(int featureId, Drawable drawable) {
        }

        @Override
        public void setFeatureDrawableAlpha(int featureId, int alpha) {
        }

        @Override
        public void setFeatureInt(int featureId, int value) {
        }

        @Override
        public void takeKeyEvents(boolean get) {
        }

        @Override
        public boolean superDispatchKeyEvent(KeyEvent event) {
            return false;
        }

        @Override
        public boolean superDispatchKeyShortcutEvent(KeyEvent event) {
            return false;
        }

        @Override
        public boolean superDispatchTouchEvent(MotionEvent event) {
            return false;
        }

        @Override
        public boolean superDispatchTrackballEvent(MotionEvent event) {
            return false;
        }

        @Override
        public boolean superDispatchGenericMotionEvent(MotionEvent event) {
            return false;
        }

        @Override
        public View getDecorView() {
            return NotificationShadeWindowView.this;
        }

        @Override
        public View peekDecorView() {
            return null;
        }

        @Override
        public Bundle saveHierarchyState() {
            return null;
        }

        @Override
        public void restoreHierarchyState(Bundle savedInstanceState) {
        }

        @Override
        protected void onActive() {
        }

        @Override
        public void setChildDrawable(int featureId, Drawable drawable) {
        }

        @Override
        public void setChildInt(int featureId, int value) {
        }

        @Override
        public boolean isShortcutKey(int keyCode, KeyEvent event) {
            return false;
        }

        @Override
        public void setVolumeControlStream(int streamType) {
        }

        @Override
        public int getVolumeControlStream() {
            return 0;
        }

        @Override
        public int getStatusBarColor() {
            return 0;
        }

        @Override
        public void setStatusBarColor(@ColorInt int color) {
        }

        @Override
        public int getNavigationBarColor() {
            return 0;
        }

        @Override
        public void setNavigationBarColor(@ColorInt int color) {
        }

        @Override
        public void setDecorCaptionShade(int decorCaptionShade) {
        }

        @Override
        public void setResizingCaptionDrawable(Drawable drawable) {
        }

        @Override
        public void onMultiWindowModeChanged() {
        }

        @Override
        public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        }

        @Override
        public WindowInsetsController getInsetsController() {
            return null;
        }
    };

    private void triggerEdgeLightingNow(Context ctx, boolean forceOverlay) {
        mEdgeStyle = android.provider.Settings.Secure.getIntForUser(
                ctx.getContentResolver(), "custom_edge_lighting_style", 0,
                android.os.UserHandle.USER_CURRENT);
        int widthDp = android.provider.Settings.Secure.getIntForUser(
                ctx.getContentResolver(), "custom_edge_lighting_width", 6,
                android.os.UserHandle.USER_CURRENT);
        float density = ctx.getResources().getDisplayMetrics().density;
        mEdgePaint.setStrokeWidth(Math.max(3, Math.min(10, widthDp)) * density);
        if (mEdgeStyle == 2) {
            mEdgeAccentColor = 0xFF00E5FF;
        } else if (mEdgeStyle == 3) {
            mEdgeAccentColor = 0xFFFFFFFF;
        } else {
            mEdgeAccentColor = resolveCustomAccentColor(ctx);
        }
        if (forceOverlay || getVisibility() != View.VISIBLE
                || getWidth() <= 0 || getHeight() <= 0) {
            showEdgePreviewOverlay(ctx, mEdgeStyle, widthDp, mEdgeAccentColor);
        } else {
            mEdgePulseStartMs = android.os.SystemClock.uptimeMillis();
            setWillNotDraw(false);
            postInvalidateOnAnimation();
        }
    }

    /**
     * One-shot zero-idle-drain accelerometer check for OrionOS Face-Down Ambient Edge Lighting.
     * Fires the luminous edge overlay when the device is resting face-down on a surface.
     */
    private void triggerEdgePulseIfFaceDown(Context ctx) {
        android.hardware.SensorManager sm =
                ctx.getSystemService(android.hardware.SensorManager.class);
        if (sm == null) return;
        android.hardware.Sensor accel =
                sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
        if (accel == null) return;
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        final boolean[] handled = new boolean[] { false };
        final android.hardware.SensorEventListener listener = new android.hardware.SensorEventListener() {
            @Override
            public void onSensorChanged(android.hardware.SensorEvent event) {
                if (handled[0] || event == null || event.values == null || event.values.length < 3) {
                    return;
                }
                handled[0] = true;
                try {
                    sm.unregisterListener(this);
                } catch (Throwable ignored) { }
                float x = event.values[0];
                float y = event.values[1];
                float z = event.values[2];
                if (z < -7.5f && Math.abs(x) < 3.5f && Math.abs(y) < 3.5f) {
                    triggerEdgeLightingNow(ctx, true);
                }
            }

            @Override
            public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) { }
        };
        if (sm.registerListener(listener, accel, android.hardware.SensorManager.SENSOR_DELAY_FASTEST, handler)) {
            handler.postDelayed(() -> {
                if (!handled[0]) {
                    handled[0] = true;
                    try {
                        sm.unregisterListener(listener);
                    } catch (Throwable ignored) { }
                }
            }, 300L);
        }
    }

}

