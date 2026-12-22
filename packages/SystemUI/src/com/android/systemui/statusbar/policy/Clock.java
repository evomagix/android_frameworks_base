/*
 * Copyright (C) 2006 The Android Open Source Project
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

package com.android.systemui.statusbar.policy;

import android.annotation.NonNull;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.icu.lang.UCharacter;
import android.icu.text.DateTimePatternGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.os.SystemClock;
import android.os.UserHandle;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.CharacterStyle;
import android.text.style.RelativeSizeSpan;
import android.util.AttributeSet;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.widget.TextView;

import com.android.settingslib.Utils;
import com.android.settingslib.applications.InterestingConfigChanges;
import com.android.systemui.Dependency;
import com.android.systemui.FontSizeUtils;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.demomode.DemoModeCommandReceiver;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.phone.ui.StatusBarIconController;
import com.android.systemui.tuner.TunerService;
import com.android.systemui.tuner.TunerService.Tunable;

import lineageos.providers.LineageSettings;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Digital clock for the status bar.
 */
public class Clock extends TextView implements
        DemoModeCommandReceiver,
        Tunable,
        DarkReceiver {

    public static final String CLOCK_SECONDS = "clock_seconds";
    private static final String CLOCK_SUPER_PARCELABLE = "clock_super_parcelable";
    private static final String CURRENT_USER_ID = "current_user_id";
    private static final String SHOW_SECONDS = "show_seconds";
    private static final String VISIBILITY = "visibility";

    private final UserTracker mUserTracker;
    private int mCurrentUserId;

    private boolean mAttached;
    private boolean mScreenReceiverRegistered;
    private Calendar mCalendar;
    private String mContentDescriptionFormatString;
    private SimpleDateFormat mClockFormat;
    private SimpleDateFormat mContentDescriptionFormat;
    private Locale mLocale;
    private DateTimePatternGenerator mDateTimePatternGenerator;

    private static final int AM_PM_STYLE_NORMAL  = 0;
    private static final int AM_PM_STYLE_SMALL   = 1;
    private static final int AM_PM_STYLE_GONE    = 2;

    private int mAmPmStyle = AM_PM_STYLE_GONE;
    private boolean mShowSeconds;
    private boolean mShowWeekday;
    private ContentObserver mContentObserver;
    private Handler mSecondsHandler;

    // Tracks config changes that will make the clock change dimensions
    private final InterestingConfigChanges mInterestingConfigChanges;

    private boolean mShouldApplyPadding = true;

    /**
     * Color to be set on this {@link TextView}, when wallpaperTextColor is <b>not</b> utilized.
     */
    private int mNonAdaptedColor;

    private final BroadcastDispatcher mBroadcastDispatcher;

    private final UserTracker.Callback mUserChangedCallback =
            new UserTracker.Callback() {
                @Override
                public void onUserChanged(int newUser, @NonNull Context userContext) {
                    mCurrentUserId = newUser;
                    updateClock();
                }
            };

    public Clock(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Clock(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mBasePaddingStart = getPaddingStart();
        mBasePaddingTop = getPaddingTop();
        mBasePaddingEnd = getPaddingEnd();
        mBasePaddingBottom = getPaddingBottom();
        mBasePaddingCaptured = true;
        TypedArray a = context.getTheme().obtainStyledAttributes(
                attrs,
                R.styleable.Clock,
                0, 0);
        try {
            mAmPmStyle = readClockAmPm(context);
            mShowWeekday = readClockWeekday(context);
            mClockChipStyle = readClockChipStyle(context);
            mContentObserver = new ContentObserver(null) {
                @Override
                public void onChange(boolean selfChange) {
                    mAmPmStyle = readClockAmPm(context);
                    mShowWeekday = readClockWeekday(context);
                    mClockChipStyle = readClockChipStyle(context);
                    // Force refresh of dependent variables.
                    mContentDescriptionFormatString = "";
                    mDateTimePatternGenerator = null;
                    context.getMainExecutor().execute(() -> {
                        applyClockChip();
                        updateClock(true);
                    });
                }
            };
            mNonAdaptedColor = getCurrentTextColor();
            mColorCaptured = true;
        } finally {
            a.recycle();
        }
        mBroadcastDispatcher = Dependency.get(BroadcastDispatcher.class);
        mUserTracker = Dependency.get(UserTracker.class);
        mInterestingConfigChanges = new InterestingConfigChanges(
                ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY);

        setIncludeFontPadding(false);
        applyClockChip();
    }

    @Override
    public Parcelable onSaveInstanceState() {
        Bundle bundle = new Bundle();
        bundle.putParcelable(CLOCK_SUPER_PARCELABLE, super.onSaveInstanceState());
        bundle.putInt(CURRENT_USER_ID, mCurrentUserId);
        bundle.putBoolean(SHOW_SECONDS, mShowSeconds);
        bundle.putInt(VISIBILITY, getVisibility());

        return bundle;
    }

    @Override
    public void onRestoreInstanceState(Parcelable state) {
        if (!(state instanceof Bundle bundle)) {
            super.onRestoreInstanceState(state);
            return;
        }

        Parcelable superState = bundle.getParcelable(CLOCK_SUPER_PARCELABLE);
        super.onRestoreInstanceState(superState);
        if (bundle.containsKey(CURRENT_USER_ID)) {
            mCurrentUserId = bundle.getInt(CURRENT_USER_ID);
        }
        mShowSeconds = bundle.getBoolean(SHOW_SECONDS, false);
        if (bundle.containsKey(VISIBILITY)) {
            super.setVisibility(bundle.getInt(VISIBILITY));
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        if (!mAttached) {
            mAttached = true;
            IntentFilter filter = new IntentFilter();

            filter.addAction(Intent.ACTION_TIME_TICK);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);

            // NOTE: This receiver could run before this method returns, as it's not dispatching
            // on the main thread and BroadcastDispatcher may not need to register with Context.
            // The receiver will return immediately if the view does not have a Handler yet.
            mBroadcastDispatcher.registerReceiverWithHandler(mIntentReceiver, filter,
                    Dependency.get(Dependency.TIME_TICK_HANDLER), UserHandle.ALL);
            Dependency.get(TunerService.class).addTunable(this, CLOCK_SECONDS,
                    StatusBarIconController.ICON_HIDE_LIST);
            mContext.getContentResolver().registerContentObserver(
                    LineageSettings.System.getUriFor(LineageSettings.System.STATUS_BAR_AM_PM),
                    false, mContentObserver);
            mContext.getContentResolver().registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_clock_weekday"),
                    false, mContentObserver, UserHandle.USER_ALL);
            mContext.getContentResolver().registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("custom_sb_clock_chip"),
                    false, mContentObserver, UserHandle.USER_ALL);
            mUserTracker.addCallback(mUserChangedCallback, mContext.getMainExecutor());
            mCurrentUserId = mUserTracker.getUserId();
        }

        // The time zone may have changed while the receiver wasn't registered, so update the Time
        mCalendar = Calendar.getInstance(TimeZone.getDefault());
        mContentDescriptionFormatString = "";
        mDateTimePatternGenerator = null;

        // Make sure we update to the current time
        applyClockChip();
        updateClock();
        updateShowSeconds();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mScreenReceiverRegistered) {
            mScreenReceiverRegistered = false;
            mBroadcastDispatcher.unregisterReceiver(mScreenReceiver);
            if (mSecondsHandler != null) {
                mSecondsHandler.removeCallbacks(mSecondTick);
                mSecondsHandler = null;
            }
        }
        if (mAttached) {
            mBroadcastDispatcher.unregisterReceiver(mIntentReceiver);
            mAttached = false;
            mContext.getContentResolver().unregisterContentObserver(mContentObserver);
            Dependency.get(TunerService.class).removeTunable(this);
            mUserTracker.removeCallback(mUserChangedCallback);
        }
    }

    private final BroadcastReceiver mIntentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // If the handler is null, it means we received a broadcast while the view has not
            // finished being attached or in the process of being detached.
            // In that case, do not post anything.
            Handler handler = getHandler();
            if (handler == null) return;

            String action = intent.getAction();
            if (action.equals(Intent.ACTION_TIMEZONE_CHANGED)) {
                String tz = intent.getStringExtra(Intent.EXTRA_TIMEZONE);
                handler.post(() -> {
                    mCalendar = Calendar.getInstance(TimeZone.getTimeZone(tz));
                    if (mClockFormat != null) {
                        mClockFormat.setTimeZone(mCalendar.getTimeZone());
                    }
                    if (mContentDescriptionFormat != null) {
                        mContentDescriptionFormat.setTimeZone(mCalendar.getTimeZone());
                    }
                });
            } else if (action.equals(Intent.ACTION_CONFIGURATION_CHANGED)) {
                final Locale newLocale = getResources().getConfiguration().locale;
                handler.post(() -> {
                    if (!newLocale.equals(mLocale)) {
                        mLocale = newLocale;
                        // Force refresh of dependent variables.
                        mContentDescriptionFormatString = "";
                        mDateTimePatternGenerator = null;
                    }
                });
            }
            handler.post(() -> updateClock());
        }
    };

    final void updateClock(boolean forceTextUpdate) {
        if (mDemoMode || mCalendar == null) return;
        mCalendar.setTimeInMillis(System.currentTimeMillis());
        CharSequence smallTime = getSmallTime();
        // Setting text actually triggers a layout pass (because the text view is set to
        // wrap_content width and TextView always relayouts for this). Avoid needless
        // relayout if the text didn't actually change.
        if (forceTextUpdate || !TextUtils.equals(smallTime, getText())) {
            setText(smallTime);
        }
        setContentDescription(mContentDescriptionFormat.format(mCalendar.getTime()));
    }

    final void updateClock() {
        updateClock(false);
    }

    @Override
    public void onTuningChanged(String key, String newValue) {
        if (CLOCK_SECONDS.equals(key)) {
            mShowSeconds = TunerService.parseIntegerSwitch(newValue, false);
            updateShowSeconds();
        }
    }

    private int mClockChipStyle = 0;
    private int mBasePaddingStart;
    private int mBasePaddingTop;
    private int mBasePaddingEnd;
    private int mBasePaddingBottom;
    private boolean mBasePaddingCaptured;
    private boolean mUpdatingChipPadding;
    private boolean mColorCaptured;
    private boolean mUpdatingChipTextColor;

    private final Paint mChipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mChipRect = new RectF();
    private int mChipAccent1 = 0xFF1B6EF3;
    private int mChipAccent3 = 0xFF38BDF8;
    private float mGradientLeft = Float.NaN;
    private float mGradientRight = Float.NaN;
    private int mGradientColor1;
    private int mGradientColor3;

    private int getChipHorizontalPadding() {
        return Math.round(7f * getResources().getDisplayMetrics().density);
    }

    private int getChipVerticalPadding() {
        return Math.round(1.5f * getResources().getDisplayMetrics().density);
    }

    private static int readClockChipStyle(Context context) {
        return android.provider.Settings.Secure.getIntForUser(
                context.getContentResolver(), "custom_sb_clock_chip", 0,
                UserHandle.USER_CURRENT);
    }

    private void applyClockChipTextColor() {
        mUpdatingChipTextColor = true;
        try {
            if (mClockChipStyle == 1 || mClockChipStyle == 3) {
                super.setTextColor(Color.WHITE);
            } else {
                super.setTextColor(mNonAdaptedColor);
            }
        } finally {
            mUpdatingChipTextColor = false;
        }
    }

    private void applyClockChip() {
        float density = getResources().getDisplayMetrics().density;
        // Clear any View-level background; the chip is drawn around text bounds in onDraw()
        // so tall touch-target containers (such as the 48dp shade header) never stretch it.
        setBackground(null);

        mUpdatingChipPadding = true;
        try {
            if (mClockChipStyle == 0) {
                super.setPaddingRelative(
                        mBasePaddingStart, mBasePaddingTop, mBasePaddingEnd, mBasePaddingBottom);
            } else {
                int hPad = getChipHorizontalPadding();
                int vPad = getChipVerticalPadding();
                super.setPaddingRelative(
                        Math.max(mBasePaddingStart, hPad),
                        Math.max(mBasePaddingTop, vPad),
                        Math.max(mBasePaddingEnd, hPad),
                        Math.max(mBasePaddingBottom, vPad));
            }
        } finally {
            mUpdatingChipPadding = false;
        }

        if (mClockChipStyle != 0) {
            int accent1 = 0xFF1B6EF3;
            int accent3 = 0xFF38BDF8;
            try {
                accent1 = mContext.getColor(android.R.color.system_accent1_500);
                accent3 = mContext.getColor(android.R.color.system_accent3_400);
            } catch (Throwable ignored) {
            }
            mChipAccent1 = accent1;
            mChipAccent3 = accent3;
            mGradientLeft = Float.NaN;
            mGradientRight = Float.NaN;

            if (mClockChipStyle == 3) {
                mChipPaint.setStyle(Paint.Style.FILL);
                mChipPaint.setColor(Color.WHITE);
                mChipPaint.setAlpha(230);
            } else if (mClockChipStyle == 2) {
                mChipPaint.setShader(null);
                mChipPaint.setStyle(Paint.Style.STROKE);
                mChipPaint.setStrokeWidth(Math.max(1f, 1.3f * density));
                mChipPaint.setColor(accent1);
                mChipPaint.setAlpha(255);
            } else {
                mChipPaint.setShader(null);
                mChipPaint.setStyle(Paint.Style.FILL);
                mChipPaint.setColor((accent1 & 0x00FFFFFF) | 0xD8000000);
            }
        } else {
            mChipPaint.setShader(null);
        }

        applyClockChipTextColor();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mClockChipStyle != 0) {
            Layout layout = getLayout();
            CharSequence text = getText();
            if (layout != null && layout.getLineCount() > 0 && !TextUtils.isEmpty(text)) {
                float density = getResources().getDisplayMetrics().density;
                float hPad = 7f * density;
                float vPad = 1.5f * density;

                int scrollX = getScrollX();
                int scrollY = getScrollY();
                float textLeft = getCompoundPaddingLeft() + layout.getLineLeft(0);
                float textRight = getCompoundPaddingLeft() + layout.getLineRight(0);

                int baseline = getBaseline();
                Paint.FontMetrics fm = getPaint().getFontMetrics();
                float textTop;
                float textBottom;
                if (baseline > 0) {
                    textTop = baseline + fm.ascent;
                    textBottom = baseline + fm.descent;
                } else {
                    int vOffset = getExtendedPaddingTop();
                    textTop = vOffset + layout.getLineTop(0);
                    textBottom = vOffset + layout.getLineBottom(0);
                }

                float strokeInset =
                        (mClockChipStyle == 2) ? (mChipPaint.getStrokeWidth() * 0.5f) : 0f;

                float left = Math.max(scrollX + strokeInset, textLeft - hPad);
                float right = Math.min(scrollX + getWidth() - strokeInset, textRight + hPad);
                float top = Math.max(scrollY + strokeInset, textTop - vPad);
                float bottom = Math.min(scrollY + getHeight() - strokeInset, textBottom + vPad);

                if (right > left && bottom > top) {
                    mChipRect.set(left, top, right, bottom);
                    float radius = (bottom - top) * 0.5f;
                    if (mClockChipStyle == 3) {
                        if (mGradientLeft != left || mGradientRight != right
                                || mGradientColor1 != mChipAccent1
                                || mGradientColor3 != mChipAccent3) {
                            mChipPaint.setShader(new LinearGradient(
                                    left, 0f, right, 0f,
                                    mChipAccent1, mChipAccent3, Shader.TileMode.CLAMP));
                            mGradientLeft = left;
                            mGradientRight = right;
                            mGradientColor1 = mChipAccent1;
                            mGradientColor3 = mChipAccent3;
                        }
                        mChipPaint.setAlpha(230);
                    }
                    canvas.drawRoundRect(mChipRect, radius, radius, mChipPaint);
                }
            }
        }
        super.onDraw(canvas);
    }

    @Override
    public void setPaddingRelative(int start, int top, int end, int bottom) {
        if (mBasePaddingCaptured && !mUpdatingChipPadding) {
            mBasePaddingStart = start;
            mBasePaddingTop = top;
            mBasePaddingEnd = end;
            mBasePaddingBottom = bottom;
            if (mClockChipStyle != 0) {
                int hPad = getChipHorizontalPadding();
                int vPad = getChipVerticalPadding();
                super.setPaddingRelative(
                        Math.max(start, hPad),
                        Math.max(top, vPad),
                        Math.max(end, hPad),
                        Math.max(bottom, vPad));
                return;
            }
        }
        super.setPaddingRelative(start, top, end, bottom);
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        if (mBasePaddingCaptured && !mUpdatingChipPadding) {
            boolean isRtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            mBasePaddingStart = isRtl ? right : left;
            mBasePaddingTop = top;
            mBasePaddingEnd = isRtl ? left : right;
            mBasePaddingBottom = bottom;
            if (mClockChipStyle != 0) {
                int hPad = getChipHorizontalPadding();
                int vPad = getChipVerticalPadding();
                super.setPadding(
                        Math.max(left, hPad),
                        Math.max(top, vPad),
                        Math.max(right, hPad),
                        Math.max(bottom, vPad));
                return;
            }
        }
        super.setPadding(left, top, right, bottom);
    }

    @Override
    public void setTextColor(int color) {
        if (mColorCaptured && !mUpdatingChipTextColor) {
            mNonAdaptedColor = color;
            if (mClockChipStyle == 1 || mClockChipStyle == 3) {
                super.setTextColor(Color.WHITE);
                return;
            }
        }
        super.setTextColor(color);
    }

    @Override
    public void setTextAppearance(int resId) {
        super.setTextAppearance(resId);
        if (mColorCaptured) {
            mNonAdaptedColor = getCurrentTextColor();
            applyClockChip();
        }
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        mNonAdaptedColor = DarkIconDispatcher.getTint(areas, this, tint);
        applyClockChipTextColor();
    }

    // Update text color based when shade scrim changes color.
    public void onColorsChanged(boolean lightTheme) {
        final Context context = new ContextThemeWrapper(mContext,
                lightTheme ? R.style.Theme_SystemUI_LightWallpaper : R.style.Theme_SystemUI);
        mNonAdaptedColor = Utils.getColorAttrDefaultColor(context, R.attr.wallpaperTextColor);
        applyClockChipTextColor();
    }

    public void onDensityOrFontScaleChanged() {
        // Note that this class is not being registered as configuration listener when used
        // from compose. It will instead receive a normal "View#onConfigurationChanged".
        reloadDimens();
    }

    /**
     * Sets whether the clock should automatically apply padding from resources when configuration
     * changes. True by default.
     */
    public void setShouldApplyPadding(boolean shouldApply) {
        mShouldApplyPadding = shouldApply;
    }

    private void reloadDimens() {
        FontSizeUtils.updateFontSize(this, R.dimen.status_bar_clock_size);

        if (mShouldApplyPadding) {
            // Note: The padding for the clock in the shade is controlled by ShadeHeaderController
            // so this just affects the status bar clock.
            setPaddingRelative(
                    mContext.getResources().getDimensionPixelSize(
                            R.dimen.status_bar_clock_starting_padding),
                    0,
                    mContext.getResources().getDimensionPixelSize(
                            R.dimen.status_bar_clock_end_padding),
                    0);
        }
    }


    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        final boolean shouldReloadDimensions =
                mInterestingConfigChanges.applyNewConfig(newConfig);
        if (shouldReloadDimensions) {
            reloadDimens();
        }
        applyClockChip();
    }

    private int readClockAmPm(Context context) {
        return LineageSettings.System.getIntForUser(
                context.getContentResolver(), LineageSettings.System.STATUS_BAR_AM_PM,
                AM_PM_STYLE_GONE, UserHandle.USER_CURRENT);
    }

    private void updateShowSeconds() {
        if (mShowSeconds) {
            // Wait until we have a display to start trying to show seconds.
            if (mSecondsHandler == null && getDisplay() != null) {
                mSecondsHandler = new Handler();
                if (getDisplay().getState() == Display.STATE_ON) {
                    mSecondsHandler.postAtTime(mSecondTick,
                            SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
                }
                mScreenReceiverRegistered = true;
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_SCREEN_ON);
                mBroadcastDispatcher.registerReceiver(mScreenReceiver, filter);
            }
            setFontFeatureSettings("tnum");
        } else {
            if (mSecondsHandler != null) {
                mScreenReceiverRegistered = false;
                mBroadcastDispatcher.unregisterReceiver(mScreenReceiver);
                mSecondsHandler.removeCallbacks(mSecondTick);
                mSecondsHandler = null;
                updateClock();
            }
            setFontFeatureSettings(null);
        }
    }

    private CharSequence getSmallTime() {
        Context context = getContext();
        boolean is24 = DateFormat.is24HourFormat(context, mCurrentUserId);
        if (mDateTimePatternGenerator == null) {
            // Despite its name, getInstance creates a cloned instance, so reuse the generator to
            // avoid unnecessary churn.
            mDateTimePatternGenerator = DateTimePatternGenerator.getInstance(
                    context.getResources().getConfiguration().locale);
        }

        final char MAGIC1 = '\uEF00';
        final char MAGIC2 = '\uEF01';

        final String formatSkeleton = mShowSeconds
                ? is24 ? "Hms" : "hms"
                : is24 ? "Hm" : "hm";
        String format = mDateTimePatternGenerator.getBestPattern(formatSkeleton);
        if (!format.equals(mContentDescriptionFormatString)) {
            mContentDescriptionFormatString = format;
            mContentDescriptionFormat = new SimpleDateFormat(format);
            /*
             * Search for an unquoted "a" in the format string, so we can
             * add marker characters around it to let us find it again after
             * formatting and change its size.
             */
            if (mAmPmStyle != AM_PM_STYLE_NORMAL) {
                int a = -1;
                boolean quoted = false;
                for (int i = 0; i < format.length(); i++) {
                    char c = format.charAt(i);

                    if (c == '\'') {
                        quoted = !quoted;
                    }
                    if (!quoted && c == 'a') {
                        a = i;
                        break;
                    }
                }

                if (a >= 0) {
                    // Move a back so any whitespace before AM/PM is also in the alternate size.
                    final int b = a;
                    while (a > 0 && UCharacter.isUWhiteSpace(format.charAt(a - 1))) {
                        a--;
                    }
                    format = format.substring(0, a) + MAGIC1 + format.substring(a, b)
                            + "a" + MAGIC2 + format.substring(b + 1);
                }
            }
            mClockFormat = new SimpleDateFormat(format);
        }
        String result = mClockFormat.format(mCalendar.getTime());

        if (mAmPmStyle != AM_PM_STYLE_NORMAL) {
            int magic1 = result.indexOf(MAGIC1);
            int magic2 = result.indexOf(MAGIC2);
            if (magic1 >= 0 && magic2 > magic1) {
                SpannableStringBuilder formatted = new SpannableStringBuilder(result);
                if (mAmPmStyle == AM_PM_STYLE_GONE) {
                    formatted.delete(magic1, magic2 + 1);
                } else {
                    if (mAmPmStyle == AM_PM_STYLE_SMALL) {
                        CharacterStyle style = new RelativeSizeSpan(0.7f);
                        formatted.setSpan(style, magic1, magic2,
                                Spannable.SPAN_EXCLUSIVE_INCLUSIVE);
                    }
                    formatted.delete(magic2, magic2 + 1);
                    formatted.delete(magic1, magic1 + 1);
                }
                if (mShowWeekday
                        && !(getParent() instanceof androidx.constraintlayout.motion.widget.MotionLayout)) {
                    String day = new SimpleDateFormat("EEE", Locale.getDefault()).format(mCalendar.getTime());
                    formatted.insert(0, day + " ");
                }
                return formatted;
            }
        }

        if (mShowWeekday && !(getParent() instanceof androidx.constraintlayout.motion.widget.MotionLayout)) {
            String day = new SimpleDateFormat("EEE", Locale.getDefault()).format(mCalendar.getTime());
            return day + " " + result;
        }

        return result;

    }

    private static boolean readClockWeekday(Context context) {
        return android.provider.Settings.Secure.getIntForUser(
                context.getContentResolver(), "custom_clock_weekday", 0, UserHandle.USER_CURRENT) == 1;
    }

    private boolean mDemoMode;

    @Override
    public void dispatchDemoCommand(String command, Bundle args) {
        // Only registered for COMMAND_CLOCK
        String millis = args.getString("millis");
        String hhmm = args.getString("hhmm");
        if (millis != null) {
            mCalendar.setTimeInMillis(Long.parseLong(millis));
        } else if (hhmm != null && hhmm.length() == 4) {
            int hh = Integer.parseInt(hhmm.substring(0, 2));
            int mm = Integer.parseInt(hhmm.substring(2));
            boolean is24 = DateFormat.is24HourFormat(getContext(), mCurrentUserId);
            if (is24) {
                mCalendar.set(Calendar.HOUR_OF_DAY, hh);
            } else {
                mCalendar.set(Calendar.HOUR, hh);
            }
            mCalendar.set(Calendar.MINUTE, mm);
        }
        setText(getSmallTime());
        setContentDescription(mContentDescriptionFormat.format(mCalendar.getTime()));
    }

    @Override
    public void onDemoModeStarted() {
        mDemoMode = true;
    }

    @Override
    public void onDemoModeFinished() {
        mDemoMode = false;
        updateClock();
    }

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                if (mSecondsHandler != null) {
                    mSecondsHandler.removeCallbacks(mSecondTick);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                if (mSecondsHandler != null) {
                    mSecondsHandler.postAtTime(mSecondTick,
                            SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
                }
            }
        }
    };

    private final Runnable mSecondTick = new Runnable() {
        @Override
        public void run() {
            if (mCalendar != null) {
                updateClock();
            }
            mSecondsHandler.postAtTime(this, SystemClock.uptimeMillis() / 1000 * 1000 + 1000);
        }
    };
}

