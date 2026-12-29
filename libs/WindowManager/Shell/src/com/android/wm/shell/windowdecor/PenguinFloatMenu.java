/*
 * Copyright (C) 2026 The PenguinOS Project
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

package com.android.wm.shell.windowdecor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewRootImpl;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.wm.shell.R;

import java.util.ArrayList;
import java.util.List;

public final class PenguinFloatMenu {

    static final int ACTION_FULLSCREEN = 0;
    static final int ACTION_SPLIT = 1;
    static final int ACTION_MINIMIZE = 2;
    static final int ACTION_CLOSE = 3;
    static final int ACTION_SWAP = 4;
    static final int ACTION_SAVE_GROUP = 5;

    interface Listener {
        void onAction(int taskId, int action);

        void onAlpha(int taskId, float alpha);

        void onDismissed();
    }

    private static final int MIN_ALPHA_PERCENT = 30;
    // COS popup list: content-measured width within 196-256dp, anchored 8dp into the window.
    private static final float CORNER_DP = 24f;
    private static final float MIN_WIDTH_DP = 196f;
    private static final float MAX_WIDTH_DP = 256f;
    private static final float ANCHOR_DP = 8f;
    private static final float EDGE_MARGIN_DP = 16f;
    private static final float SHADOW_PAD_DP = 12f;
    // Scale response 0.40 / bounce 0.20, opacity 0.27 / 0; close opacity 0.23 / 0.
    private static final float OPEN_STIFFNESS = 246.74f;
    private static final float OPEN_DAMPING = 0.8f;
    private static final float ALPHA_STIFFNESS = 541.53f;
    private static final float CLOSE_STIFFNESS = 746.27f;
    // The app grid: four columns, at most this share of the screen tall, then it scrolls.
    private static final int GRID_COLUMNS = 4;
    private static final float GRID_WIDTH_DP = 344f;
    private static final float GRID_MAX_HEIGHT = 0.6f;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final int mTaskId;
    private final boolean mCanSwap;
    private final float mAlpha;
    private final Listener mListener;
    private final float mDensity;
    // The split screen divider's menu: swapping the two apps or saving them as a group.
    private boolean mDividerOnly;
    private List<Item> mItems;
    private boolean mGrid;

    private FrameLayout mRoot;
    private LinearLayout mCard;
    private LinearLayout mList;
    private boolean mDismissed;
    private final java.util.ArrayList<SpringAnimation> mAnims = new java.util.ArrayList<>();

    PenguinFloatMenu(Context context, int taskId, boolean canSwap, float alpha,
            Listener listener) {
        mContext = context;
        mWindowManager = context.getSystemService(WindowManager.class);
        mTaskId = taskId;
        mCanSwap = canSwap;
        mAlpha = alpha;
        mListener = listener;
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    /** A row of a plain menu: an icon, a label and what it does. */
    public static final class Item {
        final int mIconRes;
        final Drawable mIcon;
        final CharSequence mLabel;
        final Runnable mAction;

        public Item(int iconRes, CharSequence label, Runnable action) {
            mIconRes = iconRes;
            mIcon = null;
            mLabel = label;
            mAction = action;
        }

        public Item(Drawable icon, CharSequence label, Runnable action) {
            mIconRes = 0;
            mIcon = icon;
            mLabel = label;
            mAction = action;
        }
    }

    /** A plain menu of {@code items}, such as a split screen app's menu. */
    public static PenguinFloatMenu forItems(Context context, List<Item> items) {
        final PenguinFloatMenu menu = new PenguinFloatMenu(context, -1, false, 1f,
                new Listener() {
                    @Override
                    public void onAction(int taskId, int action) {}

                    @Override
                    public void onAlpha(int taskId, float alpha) {}

                    @Override
                    public void onDismissed() {}
                });
        menu.mItems = items;
        return menu;
    }

    /** A grid of apps to pick from, such as the apps to switch a split screen app for. */
    public static PenguinFloatMenu forGrid(Context context, List<Item> items) {
        final PenguinFloatMenu menu = forItems(context, items);
        menu.mGrid = true;
        return menu;
    }

    /** The split screen divider's menu: swap the two apps or save them as an app group. */
    public static PenguinFloatMenu forDivider(Context context, Runnable onSwap,
            Runnable onSaveGroup) {
        final PenguinFloatMenu menu = new PenguinFloatMenu(context, -1, true, 1f,
                new Listener() {
                    @Override
                    public void onAction(int taskId, int action) {
                        if (action == ACTION_SWAP) onSwap.run();
                        if (action == ACTION_SAVE_GROUP) onSaveGroup.run();
                    }

                    @Override
                    public void onAlpha(int taskId, float alpha) {}

                    @Override
                    public void onDismissed() {}
                });
        menu.mDividerOnly = true;
        return menu;
    }

    /** Opens the divider menu below the handle at ({@code x}, {@code y}). */
    public void showBelow(int x, int y, Rect stable) {
        show(new Rect(x, y - dp(ANCHOR_DP), x + 1, y), stable);
    }

    /** Closes the menu if it is open. */
    public void close() {
        dismiss();
    }

    public boolean isShowing() {
        return mRoot != null && !mDismissed;
    }

    int getTaskId() {
        return mTaskId;
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    /**
     * Opens the menu over the top of the window, growing out of its handle, sized to the
     * window and kept inside {@code stable}.
     */
    void show(Rect window, Rect stable) {
        mRoot = new FrameLayout(mContext);
        mRoot.setClipChildren(false);
        mCard = new LinearLayout(mContext);
        mCard.setOrientation(LinearLayout.VERTICAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2242628);
        bg.setCornerRadius(dp(CORNER_DP));
        mCard.setBackground(bg);
        mCard.setPadding(0, dp(8), 0, dp(8));
        mCard.setElevation(dp(8));
        mCard.setClipToOutline(true);
        // Rows scroll when the screen is too short for all of them (landscape, large fonts).
        final ScrollView scroll = new ScrollView(mContext);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        mList = new LinearLayout(mContext);
        mList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(mList, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        mCard.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final int margin = dp(EDGE_MARGIN_DP);
        final int pad = dp(SHADOW_PAD_DP);
        final int gridWidth = Math.min(stable.width() - 2 * margin, dp(GRID_WIDTH_DP));
        if (mGrid) {
            addGrid(gridWidth);
        } else if (mItems != null) {
            for (Item item : mItems) {
                final View row = makeRow(item.mIconRes, item.mLabel);
                if (item.mIcon != null) {
                    final ImageView iv = (ImageView) ((ViewGroup) row).getChildAt(0);
                    iv.setImageDrawable(item.mIcon);
                    iv.setImageTintList(null);
                    iv.getLayoutParams().width = dp(24);
                    iv.getLayoutParams().height = dp(24);
                }
                row.setOnClickListener(v -> {
                    dismiss();
                    item.mAction.run();
                });
                mList.addView(row);
            }
        } else for (int action : actions(mDividerOnly, mCanSwap)) {
            if (action == ACTION_SWAP && !mDividerOnly) addDivider();
            addRow(iconFor(action), labelFor(action, mDividerOnly), action);
        }
        if (!mDividerOnly && mItems == null) {
            if (!mCanSwap) addDivider();
            final View transparency = makeRow(R.drawable.penguin_float_ic_transparency,
                    R.string.penguin_float_transparency);
            transparency.setOnClickListener(v -> showTransparency());
            mList.addView(transparency);
        }

        // Sized by its labels, like COS's popup list; a grid by its columns.
        mCard.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int width = mGrid ? gridWidth : Math.min(stable.width() - 2 * margin,
                Math.min(dp(MAX_WIDTH_DP), Math.max(dp(MIN_WIDTH_DP), mCard.getMeasuredWidth())));
        mCard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int maxHeight = mGrid ? Math.round(stable.height() * GRID_MAX_HEIGHT)
                : stable.height() - 2 * margin;
        final int height = Math.min(mCard.getMeasuredHeight(), maxHeight);

        final FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(width,
                height < mCard.getMeasuredHeight() ? height : ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(pad, pad, pad, pad);
        mRoot.addView(mCard, cardLp);

        // Anchor just inside the top centre of the window, kept clear of the screen edges.
        final int ax = Math.max(stable.left + margin + width / 2,
                Math.min(window.centerX(), stable.right - margin - width / 2));
        final int ay = Math.min(window.top + dp(ANCHOR_DP), stable.bottom - margin);
        final int left = ax - width / 2;
        // Below the anchor if it fits, else above it, else as high as allowed.
        final boolean below = ay + height <= stable.bottom - margin;
        int top;
        if (below) {
            top = Math.max(ay, stable.top + margin);
        } else if (ay - height >= stable.top + margin) {
            top = ay - height;
        } else {
            top = stable.top + margin;
        }

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                width + 2 * pad, height + 2 * pad,
                left - pad, top - pad, WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.LEFT | Gravity.TOP;
        lp.setTitle("PenguinFloatMenu");
        lp.setTrustedOverlay();
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;

        mRoot.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                dismiss();
                return true;
            }
            return false;
        });
        // Back needs the focus to close the menu.
        mRoot.setFocusableInTouchMode(true);
        mRoot.setOnKeyListener((v, keyCode, e) -> {
            if (keyCode != KeyEvent.KEYCODE_BACK) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) dismiss();
            return true;
        });
        mWindowManager.addView(mRoot, lp);
        mRoot.requestFocus();
        final ViewRootImpl vri = mRoot.getViewRootImpl();
        if (vri != null) {
            vri.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY, this::dismiss);
        }
        if (vri != null) {
            final BackgroundBlurDrawable blur = vri.createBackgroundBlurDrawable();
            blur.setBlurRadius(dp(28));
            blur.setCornerRadius(dp(CORNER_DP));
            blur.setColor(0xB3262626);
            mCard.setBackground(blur);
        }

        // Grow out of the handle at the top centre of the window.
        mCard.setPivotX(Math.max(0, Math.min(width, window.centerX() - left)));
        mCard.setPivotY(below ? 0 : height);
        mCard.setScaleX(0.5f);
        mCard.setScaleY(0.5f);
        mCard.setAlpha(0f);
        run(mCard, DynamicAnimation.SCALE_X, 1f);
        run(mCard, DynamicAnimation.SCALE_Y, 1f);
        run(mCard, DynamicAnimation.ALPHA, 1f, ALPHA_STIFFNESS, 1f);
    }

    static void spring(View v, DynamicAnimation.ViewProperty property, float to) {
        final SpringAnimation anim = new SpringAnimation(v, property, to);
        anim.getSpring().setDampingRatio(0.72f).setStiffness(SpringForce.STIFFNESS_MEDIUM);
        anim.start();
    }

    private SpringAnimation run(View v, DynamicAnimation.ViewProperty property, float to) {
        return run(v, property, to, OPEN_STIFFNESS, OPEN_DAMPING);
    }

    private SpringAnimation run(View v, DynamicAnimation.ViewProperty property, float to,
            float stiffness, float damping) {
        final SpringAnimation anim = new SpringAnimation(v, property, to);
        anim.getSpring().setDampingRatio(damping).setStiffness(stiffness);
        if (property == DynamicAnimation.ALPHA) {
            anim.setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA);
        } else {
            anim.setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
        }
        anim.start();
        mAnims.add(anim);
        return anim;
    }

    /**
     * The menu's actions in order: the split divider swaps or saves the pair; a floating window swaps only
     * when there is a full screen app to trade places with.
     */
    static List<Integer> actions(boolean dividerOnly, boolean canSwap) {
        if (dividerOnly) return List.of(ACTION_SWAP, ACTION_SAVE_GROUP);
        final ArrayList<Integer> out = new ArrayList<>(List.of(
                ACTION_FULLSCREEN, ACTION_SPLIT, ACTION_MINIMIZE, ACTION_CLOSE));
        if (canSwap) out.add(ACTION_SWAP);
        return out;
    }

    private static int iconFor(int action) {
        switch (action) {
            case ACTION_FULLSCREEN: return R.drawable.penguin_float_ic_fullscreen;
            case ACTION_SPLIT: return R.drawable.penguin_float_ic_split;
            case ACTION_MINIMIZE: return R.drawable.penguin_float_ic_minimize;
            case ACTION_CLOSE: return R.drawable.penguin_float_ic_close;
            case ACTION_SAVE_GROUP: return R.drawable.penguin_split_ic_app_group;
            default: return R.drawable.penguin_float_ic_swap;
        }
    }

    private static int labelFor(int action, boolean dividerOnly) {
        switch (action) {
            case ACTION_FULLSCREEN: return R.string.penguin_float_fullscreen;
            case ACTION_SPLIT: return R.string.penguin_float_split;
            case ACTION_MINIMIZE: return R.string.penguin_float_minimize;
            case ACTION_CLOSE: return R.string.penguin_float_close;
            case ACTION_SAVE_GROUP: return R.string.penguin_split_save_group;
            default: return dividerOnly ? R.string.penguin_split_swap : R.string.penguin_float_swap;
        }
    }

    private void addRow(int icon, int label, int action) {
        final View row = makeRow(icon, label);
        row.setOnClickListener(v -> {
            dismiss();
            mListener.onAction(mTaskId, action);
        });
        mList.addView(row);
    }

    private View makeRow(int icon, int label) {
        return makeRow(icon, mContext.getText(label));
    }

    private View makeRow(int icon, CharSequence label) {
        final LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(8), dp(20), dp(8));
        row.setMinimumHeight(dp(40));
        final TypedValue ripple = new TypedValue();
        mContext.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple,
                true);
        if (ripple.resourceId != 0) row.setBackgroundResource(ripple.resourceId);

        final ImageView iv = new ImageView(mContext);
        if (icon != 0) iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        row.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        final TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setSingleLine(true);
        final LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(dp(12));
        row.addView(tv, tlp);
        return row;
    }

    private void addGrid(int width) {
        final int cell = (width - dp(16)) / GRID_COLUMNS;
        LinearLayout row = null;
        for (int i = 0; i < mItems.size(); i++) {
            if (i % GRID_COLUMNS == 0) {
                row = new LinearLayout(mContext);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(8), 0, dp(8), 0);
                mList.addView(row);
            }
            final Item item = mItems.get(i);
            final LinearLayout c = new LinearLayout(mContext);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(dp(4), dp(8), dp(4), dp(8));
            final TypedValue ripple = new TypedValue();
            mContext.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple,
                    true);
            if (ripple.resourceId != 0) c.setBackgroundResource(ripple.resourceId);
            final ImageView iv = new ImageView(mContext);
            if (item.mIcon != null) {
                iv.setImageDrawable(item.mIcon);
            } else if (item.mIconRes != 0) {
                iv.setImageResource(item.mIconRes);
            }
            c.addView(iv, new LinearLayout.LayoutParams(dp(44), dp(44)));
            final TextView tv = new TextView(mContext);
            tv.setText(item.mLabel);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            final LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            c.addView(tv, tlp);
            c.setContentDescription(item.mLabel);
            c.setOnClickListener(v -> {
                dismiss();
                item.mAction.run();
            });
            row.addView(c, new LinearLayout.LayoutParams(cell,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void addDivider() {
        final View d = new View(mContext);
        d.setBackgroundColor(0x33FFFFFF);
        final int line = Math.max(1, dp(0.33f));
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, line);
        final int gap = (dp(12) - line) / 2;
        lp.setMargins(dp(20), gap, dp(20), gap);
        mList.addView(d, lp);
    }

    private void showTransparency() {
        mCard.removeAllViews();
        mCard.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView title = new TextView(mContext);
        title.setText(R.string.penguin_float_transparency);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mCard.addView(title);

        final SeekBar bar = new SeekBar(mContext);
        bar.setMax(100 - MIN_ALPHA_PERCENT);
        bar.setProgress(Math.round(mAlpha * 100) - MIN_ALPHA_PERCENT);
        bar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                mListener.onAlpha(mTaskId, (progress + MIN_ALPHA_PERCENT) / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        lp.topMargin = dp(6);
        mCard.addView(bar, lp);

        mCard.setScaleX(0.92f);
        mCard.setScaleY(0.92f);
        run(mCard, DynamicAnimation.SCALE_X, 1f);
        run(mCard, DynamicAnimation.SCALE_Y, 1f);
    }

    void dismiss() {
        if (mDismissed) return;
        mDismissed = true;
        mListener.onDismissed();
        final View root = mRoot;
        if (root == null) return;
        final Runnable remove = () -> {
            if (root.isAttachedToWindow()) {
                mWindowManager.removeViewImmediate(root);
            }
        };
        // Shrink back into the handle; the window goes whether or not the springs finish.
        for (SpringAnimation anim : mAnims) anim.cancel();
        mAnims.clear();
        final SpringAnimation fade = run(mCard, DynamicAnimation.ALPHA, 0f,
                CLOSE_STIFFNESS, 1f);
        fade.addEndListener((a, canceled, value, velocity) -> remove.run());
        run(mCard, DynamicAnimation.SCALE_X, 0.9f, CLOSE_STIFFNESS, 1f);
        run(mCard, DynamicAnimation.SCALE_Y, 0.9f, CLOSE_STIFFNESS, 1f);
        root.postDelayed(remove, 500);
    }
}
