/*
 * Copyright (C) 2008 The Android Open Source Project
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

package com.android.systemui.statusbar.phone;

import static com.android.systemui.Flags.edtNotAllowedOnStatusBar;

import android.annotation.Nullable;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Region;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityEvent;
import android.view.flags.Flags;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.android.internal.policy.SystemBarUtils;
import com.android.systemui.Gefingerpoken;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.gesture.StatusBarLongPressGestureDetector;
import com.android.systemui.statusbar.phone.userswitcher.StatusBarUserSwitcherContainer;
import com.android.systemui.user.ui.binder.StatusBarUserChipViewBinder;
import com.android.systemui.user.ui.viewmodel.StatusBarUserChipViewModel;
import com.android.systemui.util.leak.RotationUtils;

import java.util.Objects;
import java.util.function.BooleanSupplier;

public class PhoneStatusBarView extends FrameLayout {
    private static final String TAG = "PhoneStatusBarView";

    private int mRotationOrientation = -1;
    @Nullable
    private View mCutoutSpace;
    @Nullable
    private DisplayCutout mDisplayCutout;
    @Nullable
    private Rect mDisplaySize;
    private int mStatusBarHeight;
    @Nullable
    private Gefingerpoken mTouchEventHandler;
    @Nullable
    private BooleanSupplier mIsStatusBarInteractiveSupplier;
    @Nullable
    private HasCornerCutoutFetcher mHasCornerCutoutFetcher;
    @Nullable
    private InsetsFetcher mInsetsFetcher;
    private int mDensity;
    private float mFontScale;
    private StatusBarLongPressGestureDetector mStatusBarLongPressGestureDetector;
    private final Region mTouchableRegion = Region.obtain();

    /**
     * Draw this many pixels into the left/right side of the cutout to optimally use the space
     */
    private int mCutoutSideNudge = 0;

    private final Runnable mAxIslandCoverListener = () -> {
        float alpha = com.android.systemui.axdynamicbar.ui.AxDynamicBarStatusBarBridge
                .getStatusBarAlpha();
        View contents = findViewById(R.id.status_bar_contents);
        if (contents != null) contents.setTransitionAlpha(alpha);
        View centered = findViewById(R.id.centered_area);
        if (centered != null) centered.setTransitionAlpha(alpha);
    };

    private final Runnable mAxIslandLayoutListener = this::requestLayout;

    public PhoneStatusBarView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    void setLongPressGestureDetector(
            StatusBarLongPressGestureDetector statusBarLongPressGestureDetector) {
        mStatusBarLongPressGestureDetector = statusBarLongPressGestureDetector;
    }

    void setTouchEventHandler(Gefingerpoken handler) {
        mTouchEventHandler = handler;
    }

    void setIsStatusBarInteractiveSupplier(BooleanSupplier isStatusBarInteractiveSupplier) {
        mIsStatusBarInteractiveSupplier = isStatusBarInteractiveSupplier;
    }

    void setHasCornerCutoutFetcher(@NonNull HasCornerCutoutFetcher cornerCutoutFetcher) {
        mHasCornerCutoutFetcher = cornerCutoutFetcher;
        updateCutoutLocation();
    }

    void setInsetsFetcher(@NonNull InsetsFetcher insetsFetcher) {
        mInsetsFetcher = insetsFetcher;
        updateSafeInsets();
    }

    void init(StatusBarUserChipViewModel viewModel) {
        StatusBarUserSwitcherContainer container = findViewById(R.id.user_switcher_container);
        StatusBarUserChipViewBinder.bind(container, viewModel);
    }

    /** Updates the status bar's touchable region. */
    public void updateTouchableRegion(Region touchableRegion) {
        mTouchableRegion.set(touchableRegion);
        getViewRootImpl().setTouchableRegion(touchableRegion);
    }

    @Override
    public void onFinishInflate() {
        super.onFinishInflate();
        mCutoutSpace = findViewById(R.id.cutout_space_view);

        updateResources();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        com.android.systemui.axdynamicbar.ui.AxDynamicBarStatusBarBridge
                .addStatusBarCoverListener(mAxIslandCoverListener);
        com.android.systemui.axdynamicbar.ui.AxDynamicBarStatusBarBridge
                .addStatusBarLayoutListener(mAxIslandLayoutListener);
        mAxIslandCoverListener.run();
        if (updateDisplayParameters()) {
            updateLayoutForCutout();
        }
        if (edtNotAllowedOnStatusBar()) {
            // See b/482405546: the status bar sometimes uses a light theme, e.g. when the user's
            // wallpaper is light. The expanded dark theme feature inverts colors in light theme
            // view hierarchies so it may incorrectly invert the status bar in this case. To avoid
            // this we directly tell expanded dark theme to ignore this view hierarchy.
            getViewRootImpl().setForceInvertAllowed(false);
        }
        registerBatteryBarObservers();
    }

    @Override
    protected void onDetachedFromWindow() {
        com.android.systemui.axdynamicbar.ui.AxDynamicBarStatusBarBridge
                .removeStatusBarCoverListener(mAxIslandCoverListener);
        com.android.systemui.axdynamicbar.ui.AxDynamicBarStatusBarBridge
                .removeStatusBarLayoutListener(mAxIslandLayoutListener);
        super.onDetachedFromWindow();
        unregisterBatteryBarObservers();
        mDisplayCutout = null;
    }

    // Per b/300629388, we let the PhoneStatusBarView detect onConfigurationChanged to
    // updateResources, instead of letting the PhoneStatusBarViewController detect onConfigChanged
    // then notify PhoneStatusBarView.
    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateResources();

        // May trigger cutout space layout-ing
        if (updateDisplayParameters()) {
            updateLayoutForCutout();
            requestLayout();
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (updateDisplayParameters()) {
            updateLayoutForCutout();
            requestLayout();
        }
        return super.onApplyWindowInsets(insets);
    }

    /**
     * @return boolean indicating if we need to update the cutout location / margins
     */
    private boolean updateDisplayParameters() {
        boolean changed = false;
        int newRotation = RotationUtils.getExactRotation(mContext);
        if (newRotation != mRotationOrientation) {
            changed = true;
            mRotationOrientation = newRotation;
        }

        if (!Objects.equals(getRootWindowInsets().getDisplayCutout(), mDisplayCutout)) {
            changed = true;
            mDisplayCutout = getRootWindowInsets().getDisplayCutout();
        }

        Configuration newConfiguration = mContext.getResources().getConfiguration();
        final Rect newSize = newConfiguration.windowConfiguration.getMaxBounds();
        if (!Objects.equals(newSize, mDisplaySize)) {
            changed = true;
            mDisplaySize = newSize;
        }

        int density = newConfiguration.densityDpi;
        if (density != mDensity) {
            changed = true;
            mDensity = density;
        }
        float fontScale = newConfiguration.fontScale;
        if (fontScale != mFontScale) {
            changed = true;
            mFontScale = fontScale;
        }
        return changed;
    }

    @Override
    public boolean onRequestSendAccessibilityEventInternal(View child, AccessibilityEvent event) {
        if (super.onRequestSendAccessibilityEventInternal(child, event)) {
            // The status bar is very small so augment the view that the user is touching
            // with the content of the status bar a whole. This way an accessibility service
            // may announce the current item as well as the entire content if appropriate.
            AccessibilityEvent record = AccessibilityEvent.obtain();
            onInitializeAccessibilityEvent(record);
            dispatchPopulateAccessibilityEvent(record);
            event.appendRecord(record);
            return true;
        }
        return false;
    }

    @Override
    public boolean dispatchHoverEvent(MotionEvent event) {
        if (mIsStatusBarInteractiveSupplier != null
                && !mIsStatusBarInteractiveSupplier.getAsBoolean()) {
            // Consume the event to prevent any calls to #onHoverEvent on status bar view or its
            // components, essentially making the status bar and its children completely
            // non-interactive.
            return true;
        }
        return super.dispatchHoverEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (mIsStatusBarInteractiveSupplier != null
                && !mIsStatusBarInteractiveSupplier.getAsBoolean()) {
            // Consume the event to prevent any calls to #onTouchEvent on status bar view or its
            // components, essentially making the status bar and its children completely
            // non-interactive.
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // Touch events outside of the touchable regions are still received by this view. Touch
        // events started within the view should not be handled to allow app handle views behind
        // the status bar to handle the event. ACTION_MOVE and ACTION_UP events outside the
        // touchable region should still be handled so that an open notification shade can be
        // correctly updated and closed.
        if (event.getAction() == MotionEvent.ACTION_DOWN
                && !mTouchableRegion.contains((int) event.getX(), (int) event.getY())) {
            return false;
        }

        if (mStatusBarLongPressGestureDetector != null && !Flags.scrollToTop()) {
            mStatusBarLongPressGestureDetector.handleTouch(event);
        }
        if (mTouchEventHandler == null) {
            if (Flags.scrollToTop()) {
                return false;
            }
            Log.w(
                    TAG,
                    String.format(
                            "onTouch: No touch handler provided; eating gesture at (%d,%d)",
                            (int) event.getX(),
                            (int) event.getY()
                    )
            );
            return true;
        }
        return mTouchEventHandler.onTouchEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        return mTouchEventHandler != null
                ? mTouchEventHandler.onInterceptTouchEvent(event)
                : super.onInterceptTouchEvent(event);
    }

    public void updateResources() {
        mCutoutSideNudge = getResources().getDimensionPixelSize(
                R.dimen.display_cutout_margin_consumption);

        updateStatusBarHeight();
    }

    private void updateStatusBarHeight() {
        final int waterfallTopInset =
                mDisplayCutout == null ? 0 : mDisplayCutout.getWaterfallInsets().top;
        ViewGroup.LayoutParams layoutParams = getLayoutParams();
        mStatusBarHeight = SystemBarUtils.getStatusBarHeight(mContext);
        layoutParams.height = mStatusBarHeight - waterfallTopInset;
        updateSystemIconsContainerHeight();
        updatePaddings();
        setLayoutParams(layoutParams);
    }

    private void updateSystemIconsContainerHeight() {
        View systemIconsContainer = findViewById(R.id.system_icons);
        ViewGroup.LayoutParams layoutParams = systemIconsContainer.getLayoutParams();
        int newSystemIconsHeight =
                getResources().getDimensionPixelSize(R.dimen.status_bar_icon_container_height);
        if (layoutParams.height != newSystemIconsHeight) {
            layoutParams.height = newSystemIconsHeight;
            systemIconsContainer.setLayoutParams(layoutParams);
        }
    }

    private void updatePaddings() {
        int statusBarPaddingStart = getResources().getDimensionPixelSize(
                R.dimen.status_bar_padding_start);

        findViewById(R.id.status_bar_contents).setPaddingRelative(
                statusBarPaddingStart,
                getResources().getDimensionPixelSize(R.dimen.status_bar_padding_top),
                getResources().getDimensionPixelSize(R.dimen.status_bar_padding_end),
                0);

        findViewById(R.id.notification_lights_out)
                .setPaddingRelative(0, statusBarPaddingStart, 0, 0);

        findViewById(R.id.system_icons).setPaddingRelative(
                getResources().getDimensionPixelSize(R.dimen.status_bar_icons_padding_start),
                getResources().getDimensionPixelSize(R.dimen.status_bar_icons_padding_top),
                getResources().getDimensionPixelSize(R.dimen.status_bar_icons_padding_end),
                getResources().getDimensionPixelSize(R.dimen.status_bar_icons_padding_bottom)
        );
    }

    private void updateLayoutForCutout() {
        updateStatusBarHeight();
        updateCutoutLocation();
        updateSafeInsets();
    }

    private void updateCutoutLocation() {
        // Not all layouts have a cutout (e.g., Car)
        if (mCutoutSpace == null) {
            return;
        }

        boolean hasCornerCutout;
        if (mHasCornerCutoutFetcher != null) {
            hasCornerCutout = mHasCornerCutoutFetcher.fetchHasCornerCutout();
        } else {
            Log.e(TAG, "mHasCornerCutoutFetcher unexpectedly null");
            hasCornerCutout = true;
        }

        if (mDisplayCutout == null || mDisplayCutout.isEmpty() || hasCornerCutout) {
            mCutoutSpace.setVisibility(View.GONE);
            return;
        }

        mCutoutSpace.setVisibility(View.VISIBLE);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mCutoutSpace.getLayoutParams();

        Rect bounds = mDisplayCutout.getBoundingRectTop();

        bounds.left = bounds.left + mCutoutSideNudge;
        bounds.right = bounds.right - mCutoutSideNudge;
        lp.width = bounds.width();
        lp.height = bounds.height();
    }

    private void updateSafeInsets() {
        if (mInsetsFetcher == null) {
            Log.e(TAG, "mInsetsFetcher unexpectedly null");
            return;
        }

        Insets insets = mInsetsFetcher.fetchInsets();
        setPadding(
                insets.left,
                insets.top,
                insets.right,
                getPaddingBottom());

        // Apply negative paddings to centered area layout so that we'll actually be on the center.
        Display display = getDisplay();
        final int winRotation = display != null ? display.getRotation() : Surface.ROTATION_0;
        LayoutParams centeredAreaParams =
                (LayoutParams) findViewById(R.id.centered_area).getLayoutParams();
        centeredAreaParams.leftMargin =
                winRotation == Surface.ROTATION_0 ? -insets.left : 0;
        centeredAreaParams.rightMargin =
                winRotation == Surface.ROTATION_0 ? -insets.right : 0;
    }

    private final android.graphics.Paint mBatteryBarPaint = new android.graphics.Paint();
    private boolean mBatteryBarEnabled = false;
    private float mBatteryBarHeightPx = 0f;
    private int mBatteryLevel = 100;
    private android.database.ContentObserver mBatteryBarObserver;
    private android.content.BroadcastReceiver mBatteryBarReceiver;
    private android.widget.ImageView mCustomLogoView;
    private boolean mIsKeyguardShowing = true;
    private int mCustomLogoStyle = 0;
    private boolean mCustomLogoAccent = false;
    private int mLastLogoTint = 0;

    /**
     * Driven by HomeStatusBarViewBinder based on HomeStatusBarViewModel visibility so the
     * CustomOS status bar logo hides cleanly on keyguard, AOD, shade and heads-up overlays.
     */
    public void setKeyguardShowing(boolean showing) {
        if (mIsKeyguardShowing == showing) return;
        mIsKeyguardShowing = showing;
        updateCustomLogoSettings();
    }

    private void ensureCustomLogoView() {
        if (mCustomLogoView != null) return;
        android.view.View startContainer = findViewById(R.id.status_bar_start_side_content);
        if (!(startContainer instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup vg = (android.view.ViewGroup) startContainer;
        android.view.ViewGroup targetRow = vg;
        if (vg.getChildCount() > 0 && vg.getChildAt(0) instanceof android.widget.LinearLayout) {
            targetRow = (android.view.ViewGroup) vg.getChildAt(0);
        }
        float density = getResources().getDisplayMetrics().density;
        int sizePx = Math.round(16f * density);
        android.widget.ImageView iv = new android.widget.ImageView(getContext());
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iv.setVisibility(View.GONE);
        android.widget.LinearLayout.LayoutParams lp =
                new android.widget.LinearLayout.LayoutParams(sizePx, sizePx);
        lp.gravity = android.view.Gravity.CENTER_VERTICAL;
        lp.setMarginEnd(Math.round(5f * density));
        targetRow.addView(iv, 0, lp);
        mCustomLogoView = iv;
    }

    private void updateCustomLogoTint() {
        if (mCustomLogoView == null || mCustomLogoStyle == 0) return;
        int tintColor;
        if (mCustomLogoAccent) {
            int custom = android.provider.Settings.Secure.getIntForUser(
                    getContext().getContentResolver(), "custom_monet_accent_color", 0,
                    android.os.UserHandle.USER_CURRENT);
            tintColor = custom != 0
                    ? custom
                    : getContext().getColor(android.R.color.system_accent1_400);
        } else {
            android.view.View clockView = findViewById(R.id.clock);
            if (clockView instanceof android.widget.TextView) {
                tintColor = ((android.widget.TextView) clockView).getCurrentTextColor();
            } else {
                tintColor = 0xFFFFFFFF;
            }
        }
        if (tintColor != mLastLogoTint) {
            mLastLogoTint = tintColor;
            mCustomLogoView.setImageTintList(android.content.res.ColorStateList.valueOf(tintColor));
        }
    }

    private void updateCustomLogoSettings() {
        ensureCustomLogoView();
        if (mCustomLogoView == null) return;
        android.content.ContentResolver cr = getContext().getContentResolver();
        mCustomLogoStyle = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_sb_logo", 0, android.os.UserHandle.USER_CURRENT);
        mCustomLogoAccent = android.provider.Settings.Secure.getIntForUser(
                cr, "custom_sb_logo_accent", 0, android.os.UserHandle.USER_CURRENT) == 1;
        int resId = 0;
        if (mCustomLogoStyle == 1) {
            resId = R.drawable.ic_sb_logo_customos;
        } else if (mCustomLogoStyle == 2) {
            resId = R.drawable.ic_sb_logo_bolt;
        } else if (mCustomLogoStyle == 3) {
            resId = R.drawable.ic_sb_logo_android;
        }
        if (resId != 0 && !mIsKeyguardShowing) {
            mCustomLogoView.setImageResource(resId);
            mCustomLogoView.setVisibility(View.VISIBLE);
            updateCustomLogoTint();
        } else {
            mCustomLogoView.setVisibility(View.GONE);
        }
    }

    private void updateBatteryBarSettings() {
        android.content.ContentResolver cr = getContext().getContentResolver();
        mBatteryBarEnabled = android.provider.Settings.System.getIntForUser(
                cr, "custom_battery_bar", 0, android.os.UserHandle.USER_CURRENT) == 1;
        int thicknessDp = android.provider.Settings.System.getIntForUser(
                cr, "custom_battery_bar_thickness", 2, android.os.UserHandle.USER_CURRENT);
        mBatteryBarHeightPx = Math.max(1, thicknessDp) * getResources().getDisplayMetrics().density;
        if (mBatteryBarEnabled) {
            registerBatteryLevelReceiver();
        } else {
            unregisterBatteryLevelReceiver();
        }
        updateCustomLogoSettings();
        invalidate();
    }

    private void registerBatteryLevelReceiver() {
        if (mBatteryBarReceiver != null) return;
        mBatteryBarReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, android.content.Intent intent) {
                int level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    int pct = Math.max(0, Math.min(100, (level * 100) / scale));
                    if (pct != mBatteryLevel) {
                        mBatteryLevel = pct;
                        invalidate();
                    }
                }
            }
        };
        android.content.Intent sticky = getContext().registerReceiver(
                mBatteryBarReceiver,
                new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            int level = sticky.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = sticky.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
            if (level >= 0 && scale > 0) {
                mBatteryLevel = Math.max(0, Math.min(100, (level * 100) / scale));
            }
        }
    }

    private void unregisterBatteryLevelReceiver() {
        if (mBatteryBarReceiver != null) {
            try {
                getContext().unregisterReceiver(mBatteryBarReceiver);
            } catch (IllegalArgumentException ignored) { }
            mBatteryBarReceiver = null;
        }
    }

    private void registerBatteryBarObservers() {
        if (mBatteryBarObserver != null) return;
        android.content.ContentResolver cr = getContext().getContentResolver();
        mBatteryBarObserver = new android.database.ContentObserver(
                new android.os.Handler(android.os.Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                updateBatteryBarSettings();
            }
        };
        try {
            cr.registerContentObserver(
                    android.provider.Settings.System.getUriFor("custom_battery_bar"),
                    false, mBatteryBarObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.System.getUriFor("custom_battery_bar_thickness"),
                    false, mBatteryBarObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_sb_logo"),
                    false, mBatteryBarObserver, android.os.UserHandle.USER_ALL);
            cr.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_sb_logo_accent"),
                    false, mBatteryBarObserver, android.os.UserHandle.USER_ALL);
        } catch (Exception ignored) { }
        updateBatteryBarSettings();
    }

    private void unregisterBatteryBarObservers() {
        unregisterBatteryLevelReceiver();
        if (mBatteryBarObserver != null) {
            try {
                getContext().getContentResolver().unregisterContentObserver(mBatteryBarObserver);
            } catch (Exception ignored) { }
            mBatteryBarObserver = null;
        }
    }

    @Override
    protected void dispatchDraw(android.graphics.Canvas canvas) {
        updateCustomLogoTint();
        super.dispatchDraw(canvas);
        if (mBatteryBarEnabled && getWidth() > 0) {
            int color = mBatteryLevel <= 15 ? 0xFFFF3B30
                    : (mBatteryLevel <= 30 ? 0xFFFFCC00 : 0xFF34C759);
            mBatteryBarPaint.setColor(color);
            canvas.drawRect(0f, 0f, getWidth() * (mBatteryLevel / 100f),
                    mBatteryBarHeightPx, mBatteryBarPaint);
        }
    }

    interface HasCornerCutoutFetcher {
        boolean fetchHasCornerCutout();
    }

    interface InsetsFetcher {
        Insets fetchInsets();
    }
}
