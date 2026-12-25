/*
 * Copyright (C) 2026 MistOS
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
package com.android.systemui.util;

import static com.android.systemui.statusbar.StatusBarState.KEYGUARD;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Point;
import android.graphics.Rect;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.net.Uri;
import java.util.List;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.MathUtils;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.android.systemui.Dependency;
import com.android.systemui.statusbar.phone.ScrimController;
import com.android.systemui.statusbar.phone.ScrimState;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.res.R;


public class WallpaperDepthUtils {

    private static final String WALLPAPER_DEPTH_KEY = "system:depth_wallpaper_subject_image_uri";
    private static final String WALLPAPER_DEPTH_ENABLED_KEY = "system:depth_wallpaper_enabled";
    private static final String WALLPAPER_DEPTH_OPACITY_KEY = "system:depth_wallpaper_opacity";
    private static final String WALLPAPER_DEPTH_OFFSET_X_KEY = "system:depth_wallpaper_offset_x";
    private static final String WALLPAPER_DEPTH_OFFSET_Y_KEY = "system:depth_wallpaper_offset_y";
    private static final String WALLPAPER_DEPTH_BOTTOM_FADE_KEY = "system:depth_wallpaper_bottom_fade";
    private static final String WALLPAPER_DEPTH_FADE_CURVE_KEY = "system:depth_wallpaper_fade_curve";
    private static final String WALLPAPER_DEPTH_BOTTOM_INSET_KEY = "system:depth_wallpaper_bottom_inset";
    private static final String WALLPAPER_DEPTH_SPATIAL_KEY = "system:depth_wallpaper_spatial_effect";

    private static final int DEFAULT_FADE_CURVE_PERCENT = 50;
    private static final int DEFAULT_BOTTOM_FADE_DP = 100;
    private static final int DEFAULT_BOTTOM_INSET_DP = 180;

    private static WallpaperDepthUtils instance;
    private FrameLayout mLockScreenBackground;
    private FrameLayout mLockScreenSubject;

    private final Context mContext;
    private final ScrimController mScrimController;
    private final TunerService mTunerService;
    private final SpatialEffectController mSpatialEffectController;

    private boolean mDWallpaperEnabled;
    private boolean mSpatialEffectEnabled;
    private int mDWallOpacity = 255;
    private String mWallpaperSubjectPath;
    private boolean mDozing;
    private boolean mBouncerShowing;
    private boolean mGlanceableHubShowing;
    private boolean mDynamicBarExpanded;
    private boolean mWallpaperLoaded = false;
    private boolean mWallpaperColorsListenerRegistered = false;
    private String mPreviousWallpaperPath;
    private LoadWallpaperTask mCurrentLoadTask;
    private Bitmap mWallpaperBitmap;
    private Bitmap mBackgroundBitmap;
    private int mOffsetX;
    private int mOffsetY;
    private boolean mUnlocking;

    private int mBottomFadeDp = DEFAULT_BOTTOM_FADE_DP;
    private int mFadeCurvePercent = DEFAULT_FADE_CURVE_PERCENT;
    private int mBottomInsetDp = DEFAULT_BOTTOM_INSET_DP;

    private WallpaperDepthUtils(Context context, ScrimController scrimController) {
        mContext = context.getApplicationContext();
        mScrimController = scrimController;
        mTunerService = Dependency.get(TunerService.class);
        mSpatialEffectController = new SpatialEffectController(mContext);
        mTunerService.addTunable(mTunable, WALLPAPER_DEPTH_KEY,
                WALLPAPER_DEPTH_ENABLED_KEY, WALLPAPER_DEPTH_OPACITY_KEY,
                WALLPAPER_DEPTH_OFFSET_X_KEY, WALLPAPER_DEPTH_OFFSET_Y_KEY,
                WALLPAPER_DEPTH_BOTTOM_FADE_KEY, WALLPAPER_DEPTH_FADE_CURVE_KEY,
                WALLPAPER_DEPTH_BOTTOM_INSET_KEY, WALLPAPER_DEPTH_SPATIAL_KEY);

        mLockScreenBackground = new FrameLayout(mContext) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return false;
            }
        };
        FrameLayout.LayoutParams bgLp = new FrameLayout.LayoutParams(-1, -1);
        mLockScreenBackground.setLayoutParams(bgLp);
        mLockScreenBackground.setClickable(false);
        mLockScreenBackground.setLongClickable(false);
        mLockScreenBackground.setFocusable(false);
        mLockScreenBackground.setFocusableInTouchMode(false);
        mLockScreenBackground.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        mLockScreenSubject = new FrameLayout(mContext) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                ViewGroup parent = (ViewGroup) getParent();
                if (parent != null && mLockScreenBackground.getParent() == null) {
                    View scrimBehind = parent.findViewById(
                            com.android.systemui.res.R.id.scrim_behind);
                    int scrimIndex = parent.indexOfChild(scrimBehind);
                    parent.addView(mLockScreenBackground, Math.max(0, scrimIndex));
                }
            }

            @Override
            protected void onDetachedFromWindow() {
                super.onDetachedFromWindow();
                if (mLockScreenBackground.getParent() != null) {
                    ((ViewGroup) mLockScreenBackground.getParent())
                            .removeView(mLockScreenBackground);
                }
                WallpaperDepthUtils.this.onDetachedFromWindow();
            }
        };

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        mLockScreenSubject.setLayoutParams(lp);
        mLockScreenSubject.setClickable(false);
        mLockScreenSubject.setLongClickable(false);
        mLockScreenSubject.setFocusable(false);
        mLockScreenSubject.setFocusableInTouchMode(false);
        mLockScreenSubject.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        mSpatialEffectController.attachBackgroundView(mLockScreenBackground);
        mSpatialEffectController.attachSubjectView(mLockScreenSubject);

        mLockScreenSubject.addOnLayoutChangeListener((v, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            int height = bottom - top;
            int oldWidth = oldRight - oldLeft;
            int oldHeight = oldBottom - oldTop;
            if (width != oldWidth || height != oldHeight) {
                updateDepthWallpaperVisibility();
            }
        });

        WallpaperManager wm = WallpaperManager.getInstance(mContext);
        if (wm != null) {
            try {
                wm.addOnColorsChangedListener(mWallpaperColorsListener,
                        new Handler(Looper.getMainLooper()));
                mWallpaperColorsListenerRegistered = true;
            } catch (Exception ignored) {
            }
        }

        ScrimUtils.get().addListener(mScrimEventListener);
    }

    private final ScrimUtils.ScrimEventListener mScrimEventListener =
            new ScrimUtils.ScrimEventListener() {
                @Override
                public void onDozingChanged(boolean dozing) {
                    WallpaperDepthUtils.this.onDozingChanged(dozing);
                }

                @Override
                public void onPrimaryBouncerShowingChanged(boolean showing) {
                    onBouncerShowingChanged(showing);
                }

                @Override
                public void onKeyguardGoingAwayChanged(boolean goingAway) {
                    if (goingAway) {
                        onUnlockStarted();
                    } else {
                        onUnlockCompleted();
                    }
                }

                @Override
                public void onKeyguardFadingAwayChanged(boolean fadingAway) {
                    if (fadingAway) {
                        onUnlockStarted();
                    } else {
                        onUnlockCompleted();
                    }
                }

                @Override
                public void onKeyguardShowingChanged(boolean showing) {
                    if (showing) {
                        mUnlocking = false;
                        updateDepthWallpaperVisibility();
                    } else {
                        hideDepthWallpaper();
                    }
                }

                @Override
                public void onBarStateChanged(int state) {
                    updateDepthWallpaperVisibility();
                }

                @Override
                public void onQsVisibilityChanged(boolean visible) {
                    if (visible) {
                        hideDepthWallpaperImmediate();
                    } else {
                        updateDepthWallpaperVisibility();
                    }
                }

                @Override
                public void onScreenTurnedOff() {
                    mUnlocking = false;
                    hideDepthWallpaperImmediate();
                }
            };

    public static WallpaperDepthUtils getInstance(
            Context context, ScrimController scrimController) {
        if (instance == null) {
            instance = new WallpaperDepthUtils(context, scrimController);
        }
        return instance;
    }

    public static WallpaperDepthUtils get() {
        return instance;
    }

    private final WallpaperManager.OnColorsChangedListener mWallpaperColorsListener =
            (colors, which) -> {
                if (!mWallpaperLoaded && isDWallpaperEnabled()) {
                    Log.d("WallpaperDepthUtils",
                            "onColorsChanged: WPMS ready, retrying background load");
                    updateDepthWallpaper(false);
                }
            };

    public void onUnlockStarted() {
        mUnlocking = true;
        hideDepthWallpaperImmediate();
        updateSpatialEffectActive();
    }

    public void onUnlockCancelled() {
        mUnlocking = false;
        updateDepthWallpaperVisibility();
        updateSpatialEffectActive();
    }

    public void onUnlockCompleted() {
        mUnlocking = false;
        updateSpatialEffectActive();
    }

    public void onDozingChanged(boolean dozing) {
        if (mDozing == dozing) {
            return;
        }
        mDozing = dozing;
        if (mDozing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void onBouncerShowingChanged(boolean showing) {
        if (mBouncerShowing == showing) {
            return;
        }
        mBouncerShowing = showing;
        if (mBouncerShowing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void setDynamicBarExpanded(boolean expanded) {
        if (mDynamicBarExpanded == expanded) {
            return;
        }
        mDynamicBarExpanded = expanded;
        if (expanded) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void onGlanceableHubShowingChanged(boolean showing) {
        if (mGlanceableHubShowing == showing) {
            return;
        }
        mGlanceableHubShowing = showing;
        if (mGlanceableHubShowing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    private final TunerService.Tunable mTunable = new TunerService.Tunable() {
        @Override
        public void onTuningChanged(String key, String newValue) {
            switch (key) {
                case WALLPAPER_DEPTH_ENABLED_KEY:
                    mDWallpaperEnabled = TunerService.parseIntegerSwitch(newValue, false);
                    updateDepthWallpaper(true);
                    updateSpatialEffectActive();
                    break;

                case WALLPAPER_DEPTH_KEY:
                    mPreviousWallpaperPath = mWallpaperSubjectPath;
                    mWallpaperSubjectPath = newValue;
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OPACITY_KEY:
                    int opacity = TunerService.parseInteger(newValue, 100);
                    mDWallOpacity = Math.round(opacity * 2.55f);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OFFSET_X_KEY:
                    mOffsetX = TunerService.parseInteger(newValue, 0);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OFFSET_Y_KEY:
                    mOffsetY = TunerService.parseInteger(newValue, 0);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_BOTTOM_FADE_KEY:
                    mBottomFadeDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_FADE_DP);
                    applyBottomFade();
                    break;

                case WALLPAPER_DEPTH_FADE_CURVE_KEY:
                    mFadeCurvePercent = TunerService.parseInteger(
                            newValue, DEFAULT_FADE_CURVE_PERCENT);
                    applyFadeCurve();
                    break;

                case WALLPAPER_DEPTH_BOTTOM_INSET_KEY:
                    mBottomInsetDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_INSET_DP);
                    applyBottomInset();
                    break;

                case WALLPAPER_DEPTH_SPATIAL_KEY:
                    mSpatialEffectEnabled =
                            TunerService.parseIntegerSwitch(newValue, false);
                    updateSpatialEffectActive();
                    break;

                default:
                    break;
            }
        }
    };

    public void setSubjectAlpha(float subjectAlpha) {
        if (mLockScreenSubject == null) {
            return;
        }
        mLockScreenSubject.post(() -> mLockScreenSubject.setAlpha(subjectAlpha));
    }

    private void applyBottomFade() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeHeightPx(dpToPx(mBottomFadeDp));
        }
    }

    private void applyBottomInset() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setBottomInsetPx(dpToPx(mBottomInsetDp));
        }
    }

    private void applyFadeCurve() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeCurveExponent(computeFadeCurveExponent());
        }
    }

    private float computeFadeCurveExponent() {
        float percent = MathUtils.constrain(mFadeCurvePercent, 0, 100) / 100f;
        return 0.2f + percent * 0.8f;
    }

    private int dpToPx(int dp) {
        DisplayMetrics displayMetrics =
                mContext.getResources().getDisplayMetrics();
        return Math.round(dp * displayMetrics.density);
    }

    public void updateDepthWallpaper() {
        updateDepthWallpaper(false);
    }

    public FrameLayout getDepthWallpaperView() {
        return mLockScreenSubject;
    }

    public FrameLayout getBackgroundView() {
        return mLockScreenBackground;
    }

    private boolean isDWallpaperEnabled() {
        return mDWallpaperEnabled
                && mWallpaperSubjectPath != null
                && !mWallpaperSubjectPath.isEmpty();
    }

    private boolean isLandscape() {
        try {
            WindowManager wm = mContext.getSystemService(WindowManager.class);
            if (wm != null) {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                if (bounds != null && bounds.width() > bounds.height()) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }

        try {
            Display display = mContext.getDisplay();
            if (display != null) {
                int rotation = display.getRotation();
                if (rotation == Surface.ROTATION_90
                        || rotation == Surface.ROTATION_270) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }

        if (mLockScreenSubject != null && mLockScreenSubject.isAttachedToWindow()) {
            int w = mLockScreenSubject.getWidth();
            int h = mLockScreenSubject.getHeight();
            if (w > 0 && h > 0 && w > h) {
                return true;
            }
        }

        return mContext.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean canShowDepthWallpaper() {
        ScrimState currentState = mScrimController.getState();
        boolean albumArtVisible = false;

        return mLockScreenSubject != null
                && isDWallpaperEnabled()
                && !mDozing
                && !mBouncerShowing
                && !mGlanceableHubShowing
                && !mDynamicBarExpanded
                && !mUnlocking
                && currentState == ScrimState.KEYGUARD
                && !isLandscape()
                && !albumArtVisible;
    }

    public void updateDepthWallpaperVisibility() {
        if (mLockScreenSubject == null || !isDWallpaperEnabled()) {
            return;
        }

        int subjectVisibility =
                canShowDepthWallpaper() ? View.VISIBLE : View.GONE;

        if (mLockScreenSubject.getVisibility() == subjectVisibility
                && (mLockScreenBackground == null
                || mLockScreenBackground.getVisibility() == subjectVisibility)) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.setVisibility(subjectVisibility);

            if (mLockScreenBackground != null) {
                mLockScreenBackground.setVisibility(subjectVisibility);
            }

            if (subjectVisibility == View.VISIBLE) {
                mLockScreenSubject.invalidate();

                if (mLockScreenBackground != null) {
                    mLockScreenBackground.invalidate();
                }
            }
        });

        updateSpatialEffectActive();
    }

    public void hideDepthWallpaper() {
        if (mLockScreenSubject == null
                || mLockScreenSubject.getVisibility() == View.GONE) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.setVisibility(View.GONE);

            if (mLockScreenBackground != null) {
                mLockScreenBackground.setVisibility(View.GONE);
            }
        });

        updateSpatialEffectActive();
    }

    public void hideDepthWallpaperImmediate() {
        if (mLockScreenSubject == null) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.animate().cancel();

            if (mLockScreenBackground != null) {
                mLockScreenBackground.animate().cancel();
            }

            mLockScreenSubject.animate()
                    .alpha(0f)
                    .setDuration(120)
                    .withEndAction(() -> {
                        mLockScreenSubject.setVisibility(View.GONE);
                        mLockScreenSubject.setAlpha(1f);

                        if (mLockScreenBackground != null) {
                            mLockScreenBackground.setVisibility(View.GONE);
                            mLockScreenBackground.setAlpha(1f);
                        }
                    })
                    .start();

            if (mLockScreenBackground != null) {
                mLockScreenBackground.animate()
                        .alpha(0f)
                        .setDuration(120)
                        .start();
            }
        });

        updateSpatialEffectActive();
    }

    private void updateSpatialEffectActive() {
        if (mSpatialEffectController == null) {
            return;
        }

        boolean active = mSpatialEffectEnabled && canShowDepthWallpaper();
        mSpatialEffectController.setActive(active);
    }

    public Bitmap getResizedBitmap(
            Bitmap wallpaperBitmap, float xOffsetDp, float yOffsetDp) {
        Rect displayBounds = mContext
                .getSystemService(WindowManager.class)
                .getCurrentWindowMetrics()
                .getBounds();

        DisplayMetrics displayMetrics =
                mContext.getResources().getDisplayMetrics();

        int targetWidth = Math.min(displayBounds.width(), displayBounds.height());
        int targetHeight = Math.max(displayBounds.width(), displayBounds.height());

        float xOffsetPx = xOffsetDp * displayMetrics.density;
        float yOffsetPx = yOffsetDp * displayMetrics.density;

        float ratioW = targetWidth
                / (float) wallpaperBitmap.getWidth();
        float ratioH = targetHeight
                / (float) wallpaperBitmap.getHeight();

        int desiredHeight = Math.round(
                Math.max(ratioH, ratioW) * wallpaperBitmap.getHeight());
        int desiredWidth = Math.round(
                Math.max(ratioH, ratioW) * wallpaperBitmap.getWidth());

        desiredHeight = Math.max(desiredHeight, 0);
        desiredWidth = Math.max(desiredWidth, 0);

        Bitmap scaledWallpaperBitmap = Bitmap.createScaledBitmap(
                wallpaperBitmap, desiredWidth, desiredHeight, true);

        int xPixelShift = Math.max(
                (desiredWidth - targetWidth) / 2, 0)
                - Math.round(xOffsetPx);

        int yPixelShift = Math.max(
                (desiredHeight - targetHeight) / 2, 0)
                - Math.round(yOffsetPx);

        int cropWidth = Math.min(
                targetWidth,
                scaledWallpaperBitmap.getWidth() - xPixelShift);

        int cropHeight = Math.min(
                targetHeight,
                scaledWallpaperBitmap.getHeight() - yPixelShift);

        scaledWallpaperBitmap = Bitmap.createBitmap(
                scaledWallpaperBitmap,
                Math.max(xPixelShift, 0),
                Math.max(yPixelShift, 0),
                cropWidth,
                cropHeight);

        return scaledWallpaperBitmap;
    }

    private Bitmap cropToDisplay(Bitmap bitmap) {
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Rect displayBounds = mContext
                .getSystemService(WindowManager.class)
                .getCurrentWindowMetrics()
                .getBounds();
        int targetWidth = Math.min(displayBounds.width(), displayBounds.height());
        int targetHeight = Math.max(displayBounds.width(), displayBounds.height());
        if (targetWidth <= 0 || targetHeight <= 0) {
            return bitmap;
        }

        WallpaperManager wm = WallpaperManager.getInstance(mContext);
        if (wm == null) {
            return bitmap;
        }

        int which = (wm.getWallpaperFile(WallpaperManager.FLAG_LOCK) != null)
                ? WallpaperManager.FLAG_LOCK
                : WallpaperManager.FLAG_SYSTEM;

        try {
            List<Rect> crops = wm.getBitmapCrops(
                    List.of(new Point(targetWidth, targetHeight)), which, false);
            if (crops != null && !crops.isEmpty() && crops.get(0) != null) {
                Rect wallpaperFrame = crops.get(0);
                if (wallpaperFrame.width() > 0 && wallpaperFrame.height() > 0) {
                    float screenRatio = targetWidth / (float) targetHeight;
                    float frameRatio = wallpaperFrame.width() / (float) wallpaperFrame.height();
                    boolean isRtl = mContext.getResources().getConfiguration().getLayoutDirection()
                            == View.LAYOUT_DIRECTION_RTL;
                    Rect visibleCrop;
                    if (frameRatio >= screenRatio) {
                        int visibleW = Math.round(wallpaperFrame.height() * screenRatio);
                        int visibleLeft = isRtl ? (wallpaperFrame.right - visibleW) : wallpaperFrame.left;
                        visibleCrop = new Rect(
                                visibleLeft,
                                wallpaperFrame.top,
                                visibleLeft + visibleW,
                                wallpaperFrame.bottom);
                    } else {
                        int visibleH = Math.round(wallpaperFrame.width() / screenRatio);
                        int topOffset = (wallpaperFrame.height() - visibleH) / 2;
                        visibleCrop = new Rect(
                                wallpaperFrame.left,
                                wallpaperFrame.top + topOffset,
                                wallpaperFrame.right,
                                wallpaperFrame.top + topOffset + visibleH);
                    }

                    Log.i("WallpaperDepthUtils", "=== DEPTH WALLPAPER DIAGNOSTIC LOG (BACKGROUND CROP) ===");
                    Log.i("WallpaperDepthUtils", "bg bitmap: width=" + bitmap.getWidth() + ", height=" + bitmap.getHeight());
                    Log.i("WallpaperDepthUtils", "display: width=" + targetWidth + ", height=" + targetHeight + ", screenRatio=" + screenRatio + ", frameRatio=" + frameRatio + ", isRtl=" + isRtl);
                    Log.i("WallpaperDepthUtils", "wallpaperFrame: left=" + wallpaperFrame.left + ", top=" + wallpaperFrame.top + ", right=" + wallpaperFrame.right + ", bottom=" + wallpaperFrame.bottom);
                    Log.i("WallpaperDepthUtils", "visibleCrop: left=" + visibleCrop.left + ", top=" + visibleCrop.top + ", right=" + visibleCrop.right + ", bottom=" + visibleCrop.bottom);
                    Log.i("WallpaperDepthUtils", "==========================================================");

                    int cl = Math.max(0, Math.min(visibleCrop.left, bitmap.getWidth() - 1));
                    int ct = Math.max(0, Math.min(visibleCrop.top, bitmap.getHeight() - 1));
                    int cw = Math.min(visibleCrop.width(), bitmap.getWidth() - cl);
                    int ch = Math.min(visibleCrop.height(), bitmap.getHeight() - ct);
                    if (cw > 0 && ch > 0 && (cl > 0 || ct > 0
                            || cw < bitmap.getWidth() || ch < bitmap.getHeight())) {
                        Bitmap cropped = Bitmap.createBitmap(bitmap, cl, ct, cw, ch);
                        if (cropped != bitmap) {
                            bitmap.recycle();
                            return cropped;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w("WallpaperDepthUtils", "Failed to crop background bitmap to display", e);
        }
        return bitmap;
    }

    public void updateDepthWallpaper(boolean forced) {
        if (mLockScreenSubject == null || !isDWallpaperEnabled()) {
            return;
        }

        boolean pathChanged = mPreviousWallpaperPath != null
                && !mPreviousWallpaperPath.equals(mWallpaperSubjectPath);

        if (!mWallpaperLoaded || pathChanged || forced) {
            Log.d(
                    "WallpaperDepthUtils",
                    "updateDepthWallpaper: "
                            + (!mWallpaperLoaded && !forced
                            ? "first load"
                            : "update required"));

            if (mCurrentLoadTask != null) {
                mCurrentLoadTask.cancel(false);
                mCurrentLoadTask = null;
            }
            mCurrentLoadTask = new LoadWallpaperTask();
            mCurrentLoadTask.execute();

            mPreviousWallpaperPath = mWallpaperSubjectPath;
        }

        updateDepthWallpaperVisibility();
    }

    private Bitmap loadSystemWallpaperBitmap() {
        WallpaperManager wm = WallpaperManager.getInstance(mContext);

        if (wm == null) {
            return null;
        }

        try {
            ParcelFileDescriptor pfd =
                    wm.getWallpaperFile(WallpaperManager.FLAG_LOCK);

            if (pfd != null) {
                Bitmap bmp = BitmapFactory.decodeFileDescriptor(
                        pfd.getFileDescriptor());
                pfd.close();

                if (bmp != null) {
                    return bmp;
                }
            }
        } catch (Exception ignored) {
        }

        try {
            ParcelFileDescriptor pfd =
                    wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM);

            if (pfd != null) {
                Bitmap bmp = BitmapFactory.decodeFileDescriptor(
                        pfd.getFileDescriptor());
                pfd.close();

                if (bmp != null) {
                    return bmp;
                }
            }
        } catch (Exception ignored) {
        }

        try {
            Drawable drawable = wm.getDrawable();

            if (drawable instanceof BitmapDrawable
                    && ((BitmapDrawable) drawable).getBitmap() != null) {
                return ((BitmapDrawable) drawable)
                        .getBitmap()
                        .copy(Bitmap.Config.ARGB_8888, false);
            }
        } catch (Exception ignored) {
        }

        return null;
    }

    private static final class WallpaperLayers {
        final Drawable background;
        final Drawable subject;

        WallpaperLayers(Drawable bg, Drawable fg) {
            this.background = bg;
            this.subject = fg;
        }
    }

    private class LoadWallpaperTask
            extends AsyncTask<Void, Void, WallpaperLayers> {

        @Override
        protected WallpaperLayers doInBackground(Void... voids) {
            try {
                Log.d(
                        "LoadWallpaperTask",
                        "Wallpaper path: " + mWallpaperSubjectPath);

                Bitmap bitmap =
                        BitmapFactory.decodeFile(mWallpaperSubjectPath);

                if (bitmap == null) {
                    Log.d(
                            "LoadWallpaperTask",
                            "Failed to decode bitmap from file");
                    return null;
                }

                Bitmap resizedBitmap =
                        getResizedBitmap(bitmap, mOffsetX, mOffsetY);

                Log.i("WallpaperDepthUtils", "=== LOAD SUBJECT DIAGNOSTIC ===");
                Log.i("WallpaperDepthUtils", "subject raw file: width=" + bitmap.getWidth() + ", height=" + bitmap.getHeight());
                Log.i("WallpaperDepthUtils", "subject resized: width=" + (resizedBitmap != null ? resizedBitmap.getWidth() : 0)
                        + ", height=" + (resizedBitmap != null ? resizedBitmap.getHeight() : 0)
                        + ", mOffsetX=" + mOffsetX + ", mOffsetY=" + mOffsetY);
                Log.i("WallpaperDepthUtils", "===============================");

                if (resizedBitmap == null) {
                    Log.d(
                            "LoadWallpaperTask",
                            "Failed to decode resized bitmap from file");
                    return null;
                }

                if (mWallpaperBitmap != null) {
                    mWallpaperBitmap = null;
                }

                mWallpaperBitmap = resizedBitmap;

                Drawable bitmapDrawable =
                        new FadeBottomDrawable(
                                mWallpaperBitmap,
                                dpToPx(mBottomFadeDp));

                ((FadeBottomDrawable) bitmapDrawable)
                        .setFadeCurveExponent(
                                computeFadeCurveExponent());

                ((FadeBottomDrawable) bitmapDrawable)
                        .setBottomInsetPx(
                                dpToPx(mBottomInsetDp));

                bitmapDrawable.setAlpha(255);

                Drawable backgroundDrawable = null;
                Bitmap bgRaw = loadSystemWallpaperBitmap();

                if (bgRaw != null) {
                    bgRaw = cropToDisplay(bgRaw);
                    Bitmap resizedBg =
                            getResizedBitmap(
                                    bgRaw,
                                    mOffsetX,
                                    mOffsetY);

                    if (resizedBg != null) {
                        if (mBackgroundBitmap != null) {
                            mBackgroundBitmap = null;
                        }

                        mBackgroundBitmap = resizedBg;

                        backgroundDrawable =
                                new BitmapDrawable(
                                        mContext.getResources(),
                                        mBackgroundBitmap);

                        backgroundDrawable.setAlpha(255);
                    }
                }

                return new WallpaperLayers(
                        backgroundDrawable,
                        bitmapDrawable);

            } catch (OutOfMemoryError e) {
                Log.e(
                        "LoadWallpaperTask",
                        "Out of memory error",
                        e);
                return null;

            } catch (Exception e) {
                Log.e(
                        "LoadWallpaperTask",
                        "Error loading wallpaper",
                        e);
                return null;
            }
        }

        @Override
        protected void onPostExecute(WallpaperLayers layers) {
            if (this != mCurrentLoadTask) {
                Log.d("LoadWallpaperTask",
                        "Discarding stale task result — a newer task is active");
                return;
            }
            mCurrentLoadTask = null;

            if (layers == null
                    || layers.subject == null
                    || mWallpaperBitmap == null) {
                Log.d(
                        "LoadWallpaperTask",
                        "decodeFile returned nothing, skipping "
                                + "application of subject as background");
                return;
            }

            if (mLockScreenBackground != null
                    && layers.background != null) {
                mLockScreenBackground.setBackground(
                        layers.background);
            }

            if (mLockScreenSubject != null
                    && layers.subject != null) {
                mLockScreenSubject.setBackground(
                        layers.subject);

                mLockScreenSubject.getBackground()
                        .setAlpha(mDWallOpacity);

                mWallpaperLoaded = true;

                Log.d(
                        "LoadWallpaperTask",
                        "Subject Loaded!");

                updateSpatialEffectActive();

            } else {
                updateDepthWallpaperVisibility();
            }
        }

        @Override
        protected void onCancelled() {
            super.onCancelled();
            if (this == mCurrentLoadTask) {
                mCurrentLoadTask = null;
                mWallpaperBitmap = null;
                mBackgroundBitmap = null;
            }
        }
    }

    public void onDetachedFromWindow() {
        if (mCurrentLoadTask != null) {
            mCurrentLoadTask.cancel(false);
            mCurrentLoadTask = null;
        }
        if (mWallpaperColorsListenerRegistered) {
            try {
                WallpaperManager wm = WallpaperManager.getInstance(mContext);
                if (wm != null) {
                    wm.removeOnColorsChangedListener(mWallpaperColorsListener);
                }
            } catch (Exception ignored) {
            }
            mWallpaperColorsListenerRegistered = false;
        }
        mTunerService.removeTunable(mTunable);
        mSpatialEffectController.destroy();
        mWallpaperBitmap = null;
        mBackgroundBitmap = null;
        mWallpaperLoaded = false;
    }

    private static final class FadeBottomDrawable extends Drawable {

        private static final int GRADIENT_STOPS = 16;
        private static final float DEFAULT_FADE_CURVE_EXPONENT = 0.45f;

        private final Bitmap mBitmap;
        private final Paint mBitmapPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        private int mFadeHeightPx;
        private float mFadeCurveExponent = DEFAULT_FADE_CURVE_EXPONENT;
        private boolean mShaderDirty = true;
        private int mBottomInsetPx;

        FadeBottomDrawable(@NonNull Bitmap bitmap, int fadeHeightPx) {
            mBitmap = bitmap;
            mFadeHeightPx = Math.max(0, fadeHeightPx);
        }

        void setFadeHeightPx(int fadeHeightPx) {
            fadeHeightPx = Math.max(0, fadeHeightPx);
            if (mFadeHeightPx != fadeHeightPx) {
                mFadeHeightPx = fadeHeightPx;
                mShaderDirty = true;
                invalidateSelf();
            }
        }

        void setBottomInsetPx(int bottomInsetPx) {
            bottomInsetPx = Math.max(0, bottomInsetPx);
            if (mBottomInsetPx != bottomInsetPx) {
                mBottomInsetPx = bottomInsetPx;
                mShaderDirty = true;
                invalidateSelf();
            }
        }

        void setFadeCurveExponent(float exponent) {
            exponent = Math.max(0.05f, exponent);
            if (Float.compare(mFadeCurveExponent, exponent) != 0) {
                mFadeCurveExponent = exponent;
                mShaderDirty = true;
                invalidateSelf();
            }
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            mShaderDirty = true;
        }

        private void updateShader() {
            Rect bounds = getBounds();
            if (bounds.isEmpty() || mBitmap == null || mBitmap.getWidth() == 0
                    || mBitmap.getHeight() == 0) {
                mBitmapPaint.setShader(null);
                return;
            }
            final float clipLine = bounds.bottom - mBottomInsetPx;
            BitmapShader bitmapShader =
                    new BitmapShader(mBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float scale = Math.max(
                    bounds.width() / (float) mBitmap.getWidth(),
                    bounds.height() / (float) mBitmap.getHeight());
            float dx = bounds.left
                    + (bounds.width() - mBitmap.getWidth() * scale) * 0.5f;
            float dy = bounds.top
                    + (bounds.height() - mBitmap.getHeight() * scale) * 0.5f;
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            bitmapShader.setLocalMatrix(matrix);

            if (mFadeHeightPx <= 0) {
                buildClippedShader(bitmapShader, bounds, clipLine, clipLine);
                return;
            }

            float fadeStart = clipLine - mFadeHeightPx;
            buildClippedShader(bitmapShader, bounds, fadeStart, clipLine);
        }

        private void buildClippedShader(BitmapShader bitmapShader, Rect bounds, float fadeStart,
                float clipLine) {
            int[] colors = new int[GRADIENT_STOPS + 1];
            float[] positions = new float[GRADIENT_STOPS + 1];
            for (int i = 0; i <= GRADIENT_STOPS; i++) {
                float t = (float) i / GRADIENT_STOPS;
                positions[i] = t;
                float visibility = (1f - (float) Math.pow(t, mFadeCurveExponent));
                int alpha = Math.round(visibility * 255f);
                colors[i] = Color.argb(alpha, 255, 255, 255);
            }
            colors[GRADIENT_STOPS] = Color.argb(0, 255, 255, 255);

            LinearGradient maskGradient = new LinearGradient(
                    bounds.left, fadeStart,
                    0f, clipLine,
                    colors, positions,
                    Shader.TileMode.CLAMP);

            mBitmapPaint.setShader(
                    new ComposeShader(bitmapShader, maskGradient, PorterDuff.Mode.DST_IN));
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            if (mBitmap == null || mBitmap.isRecycled()) {
                return;
            }
            if (mShaderDirty) {
                updateShader();
                mShaderDirty = false;
            }
            if (mBitmapPaint.getShader() == null) {
                return;
            }
            canvas.drawRect(getBounds(), mBitmapPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            if (mBitmapPaint.getAlpha() != alpha) {
                mBitmapPaint.setAlpha(alpha);
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return mBitmapPaint.getAlpha();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            mBitmapPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return mBitmap != null ? mBitmap.getWidth() : -1;
        }

        @Override
        public int getIntrinsicHeight() {
            return mBitmap != null ? mBitmap.getHeight() : -1;
        }
    }
}
