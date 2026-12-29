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

package com.android.wm.shell.splitscreen;

import static android.app.ActivityTaskManager.INVALID_TASK_ID;
import static android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
import static android.view.WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION;
import static android.view.WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY;
import static android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_INDEX_UNDEFINED;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_BOTTOM_OR_RIGHT;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_TOP_OR_LEFT;
import static com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_FULLSCREEN_REQUEST;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningTaskInfo;
import android.app.ActivityTaskManager;
import android.app.PendingIntent;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.icu.text.Collator;
import android.os.AsyncTask;
import android.os.Binder;
import android.os.IBinder;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.ArrayMap;
import android.util.Log;
import android.view.IWindow;
import android.view.SurfaceControl;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowlessWindowManager;
import android.widget.Toast;
import android.window.WindowContainerTransaction;

import com.android.internal.annotations.VisibleForTesting;
import com.android.wm.shell.R;
import com.android.wm.shell.ShellTaskOrganizer;
import com.android.wm.shell.common.DisplayController;
import com.android.wm.shell.common.DisplayLayout;
import com.android.wm.shell.common.ShellExecutor;
import com.android.wm.shell.windowdecor.PenguinFloatLayout;
import com.android.wm.shell.windowdecor.PenguinFloatMenu;

import java.util.ArrayList;
import java.util.List;

/**
 * ColorOS style split screen panes: each app gets a "..." handle at its top, in space kept
 * free above the app, which opens the app's menu.
 */
final class PenguinSplitPanes {

    private static final String TAG = "PenguinSplitPanes";

    /** Asks the launcher to save the two split apps as an app group on the home screen. */
    static final String ACTION_SAVE_APP_PAIR = "com.android.launcher3.action.SAVE_APP_PAIR";
    static final String EXTRA_COMPONENTS = "components";
    static final String EXTRA_USERS = "users";
    static final String EXTRA_SNAP_POSITION = "snap_position";

    private static final float HANDLE_WIDTH_DP = 72f;

    private final Context mContext;
    private final StageCoordinator mCoordinator;
    private final ShellTaskOrganizer mTaskOrganizer;
    private final DisplayController mDisplayController;
    private final ShellExecutor mMainExecutor;
    private final IBinder mInsetsOwner = new Binder();
    private final ArrayMap<StageTaskListener, Handle> mHandles = new ArrayMap<>();
    private PenguinFloatMenu mMenu;

    PenguinSplitPanes(Context context, StageCoordinator coordinator,
            ShellTaskOrganizer taskOrganizer, DisplayController displayController,
            ShellExecutor mainExecutor) {
        mContext = context;
        mMainExecutor = mainExecutor;
        mCoordinator = coordinator;
        mTaskOrganizer = taskOrganizer;
        mDisplayController = displayController;
    }

    private int captionHeight() {
        return mContext.getResources().getDimensionPixelSize(R.dimen.penguin_split_caption_height);
    }

    private int topInset(int displayId, Rect pane) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
        return topInset(layout != null ? layout.stableInsets().top : 0, pane.top);
    }

    /** The status bar's share of a pane: all of it for a pane at the top of the screen. */
    @VisibleForTesting
    static int topInset(int statusBarBottom, int paneTop) {
        return Math.max(0, statusBarBottom - paneTop);
    }

    /** Keeps room for the handle above the app in {@code stage}. */
    void applyInsets(WindowContainerTransaction wct, StageTaskListener stage, Rect pane) {
        if (stage == null || stage.mRootTaskInfo == null) return;
        final int top = topInset(stage.mRootTaskInfo.displayId, pane) + captionHeight();
        wct.addInsetsSource(stage.mRootTaskInfo.token, mInsetsOwner, 0 /* index */,
                WindowInsets.Type.captionBar(), Insets.of(0, top, 0, 0), (Rect[]) null,
                0 /* flags */);
    }

    /** Puts the handle at the top centre of {@code stage}, which fills {@code pane}. */
    void position(SurfaceControl.Transaction t, StageTaskListener stage, Rect pane) {
        if (stage == null || stage.mRootLeash == null || stage.mRootTaskInfo == null) return;
        Handle handle = mHandles.get(stage);
        final float density = mContext.getResources().getDisplayMetrics().density;
        if (handle != null && (handle.mHostLeash != stage.mRootLeash
                || handle.mDensity != density)) {
            handle.release(t);
            handle = null;
        }
        if (handle == null) {
            handle = new Handle(stage);
            handle.inflate(density);
            mHandles.put(stage, handle);
        }
        handle.mPane.set(pane);
        handle.mTop = topInset(stage.mRootTaskInfo.displayId, pane);
        if (handle.mLeash != null) {
            t.setPosition(handle.mLeash, (pane.width() - handle.mWidth) / 2f, handle.mTop);
            t.setLayer(handle.mLeash, Integer.MAX_VALUE - 1);
            t.show(handle.mLeash);
        }
    }

    /** Sends the two split apps to the launcher to save as an app group. */
    void saveAppGroup(StageTaskListener topLeft, StageTaskListener bottomRight,
            int snapPosition) {
        final RunningTaskInfo first = topTask(topLeft);
        final RunningTaskInfo second = topTask(bottomRight);
        final ComponentName a = first != null ? component(first) : null;
        final ComponentName b = second != null ? component(second) : null;
        final ComponentName recents = ComponentName.unflattenFromString(mContext.getString(
                com.android.internal.R.string.config_recentsComponentName));
        if (a == null || b == null || recents == null) {
            Log.w(TAG, "saveAppGroup: nothing to save");
            return;
        }
        final Intent intent = new Intent(ACTION_SAVE_APP_PAIR)
                .setPackage(recents.getPackageName())
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(EXTRA_COMPONENTS, new String[] {a.flattenToString(), b.flattenToString()})
                .putExtra(EXTRA_USERS, new int[] {first.userId, second.userId})
                .putExtra(EXTRA_SNAP_POSITION, snapPosition);
        mContext.sendBroadcastAsUser(intent, UserHandle.CURRENT);
    }

    private RunningTaskInfo topTask(StageTaskListener stage) {
        final int taskId = stage != null ? stage.getTopVisibleChildTaskId() : INVALID_TASK_ID;
        return taskId == INVALID_TASK_ID ? null : mTaskOrganizer.getRunningTaskInfo(taskId);
    }

    private static ComponentName component(TaskInfo task) {
        if (task.baseIntent != null && task.baseIntent.getComponent() != null) {
            return task.baseIntent.getComponent();
        }
        return task.realActivity;
    }

    /** Closes an open pane menu, e.g. when split screen goes away under it. */
    void dismissMenu() {
        mMainExecutor.execute(this::closeMenu);
    }

    private void closeMenu() {
        if (mMenu != null) {
            mMenu.close();
            mMenu = null;
        }
    }

    private Rect stable(Handle handle) {
        final Rect stable = new Rect();
        final DisplayLayout layout =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        if (layout != null) {
            layout.getStableBounds(stable);
        } else {
            stable.set(handle.mPane);
        }
        return stable;
    }

    private void showMenu(Handle handle, List<PenguinFloatMenu.Item> items) {
        closeMenu();
        mMenu = PenguinFloatMenu.forItems(mContext, items);
        mMenu.showBelow(handle.mPane.centerX(),
                handle.mPane.top + handle.mTop + captionHeight(), stable(handle));
    }

    private void showAppMenu(Handle handle) {
        if (handle.mStage.mRootTaskInfo == null) return;
        final int taskId = handle.mStage.getTopVisibleChildTaskId();
        if (taskId == INVALID_TASK_ID) return;
        final boolean topLeft = mCoordinator.getTopLeftStage() == handle.mStage;
        final StageTaskListener other = topLeft
                ? mCoordinator.getBottomRightStage() : mCoordinator.getTopLeftStage();
        final DisplayLayout display =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        final boolean expanded = display != null && other != null && other.mRootTaskInfo != null
                && isExpanded(
                handle.mStage.mRootTaskInfo.configuration.windowConfiguration.getBounds(),
                other.mRootTaskInfo.configuration.windowConfiguration.getBounds(),
                new Rect(0, 0, display.width(), display.height()),
                Math.round(24 * mContext.getResources().getDisplayMetrics().density));
        final List<PenguinFloatMenu.Item> items = List.of(
                new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_fullscreen,
                        mContext.getText(R.string.penguin_float_fullscreen),
                        () -> mCoordinator.dismissSplitScreen(taskId,
                                EXIT_REASON_FULLSCREEN_REQUEST)),
                new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_float,
                        mContext.getText(R.string.penguin_split_float),
                        () -> toFloat(handle, taskId)),
                new PenguinFloatMenu.Item(expanded ? R.drawable.penguin_split_ic_shrink
                        : R.drawable.penguin_split_ic_expand,
                        mContext.getText(expanded ? R.string.penguin_split_shrink
                                : R.string.penguin_split_expand),
                        () -> mCoordinator.setSplitSideExpanded(topLeft, !expanded)),
                new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_switch,
                        mContext.getText(R.string.penguin_split_switch),
                        () -> showSwitchMenu(handle, taskId, topLeft)),
                new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_close,
                        mContext.getText(R.string.penguin_float_close),
                        () -> mCoordinator.closeTask(taskId)));
        showMenu(handle, items);
    }

    /**
     * Whether the pane {@code mine} has the larger share of {@code screen} than {@code other}.
     * An expanded split keeps the shrunk stage at full size, partly off screen, so only the
     * on-screen parts are compared.
     */
    @VisibleForTesting
    static boolean isExpanded(Rect mine, Rect other, Rect screen, int slack) {
        final Rect a = new Rect(mine);
        final Rect b = new Rect(other);
        if (!a.intersect(screen)) a.setEmpty();
        if (!b.intersect(screen)) b.setEmpty();
        final boolean leftRight = mine.top == other.top;
        final int sa = leftRight ? a.width() : a.height();
        final int sb = leftRight ? b.width() : b.height();
        return sa - sb > slack;
    }

    /** The app leaves split screen as a floating window over the other one. */
    private void toFloat(Handle handle, int taskId) {
        final DisplayLayout layout =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        if (layout == null) return;
        mCoordinator.moveSplitTaskToFloat(taskId,
                PenguinFloatLayout.floatFromSplit(layout, handle.mPane));
    }

    /** Offers every app to put in place of the app in this pane, loaded off this thread. */
    private void showSwitchMenu(Handle handle, int taskId, boolean topLeft) {
        final StageTaskListener other = topLeft
                ? mCoordinator.getBottomRightStage() : mCoordinator.getTopLeftStage();
        final int otherId = other != null ? other.getTopVisibleChildTaskId() : INVALID_TASK_ID;
        final RunningTaskInfo current = mTaskOrganizer.getRunningTaskInfo(taskId);
        final ComponentName currentApp = current != null ? component(current) : null;
        final int position = topLeft ? SPLIT_POSITION_TOP_OR_LEFT
                : SPLIT_POSITION_BOTTOM_OR_RIGHT;
        final int displayId = handle.mStage.mRootTaskInfo.displayId;
        final float density = mContext.getResources().getDisplayMetrics().density;
        AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            final List<AppEntry> apps = loadApps(currentApp, taskId, otherId, density);
            mMainExecutor.execute(() -> {
                if (apps.isEmpty()) {
                    Toast.makeText(mContext, R.string.penguin_split_no_apps,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                final List<PenguinFloatMenu.Item> items = new ArrayList<>();
                for (AppEntry app : apps) {
                    items.add(new PenguinFloatMenu.Item(app.mIcon, app.mLabel,
                            () -> switchTo(app, position, displayId)));
                }
                closeMenu();
                mMenu = PenguinFloatMenu.forGrid(mContext, items);
                mMenu.showBelow(handle.mPane.centerX(),
                        handle.mPane.top + handle.mTop + captionHeight(), stable(handle));
            });
        });
    }

    /** An app to switch to: its running task if it has one, else its launcher activity. */
    private static final class AppEntry {
        final ComponentName mComponent;
        final UserHandle mUser;
        final CharSequence mLabel;
        final Drawable mIcon;
        int mTaskId = INVALID_TASK_ID;

        AppEntry(ComponentName component, UserHandle user, CharSequence label, Drawable icon) {
            mComponent = component;
            mUser = user;
            mLabel = label;
            mIcon = icon;
        }
    }

    private List<AppEntry> loadApps(ComponentName currentApp, int taskId, int otherId,
            float density) {
        final LauncherApps launcherApps = mContext.getSystemService(LauncherApps.class);
        final UserManager userManager = mContext.getSystemService(UserManager.class);
        final List<AppEntry> out = new ArrayList<>();
        final int dpi = Math.round(density * 160);
        for (UserHandle user : userManager.getUserProfiles()) {
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, user)) {
                final ComponentName cn = info.getComponentName();
                if (currentApp != null && user.getIdentifier() == ActivityManager.getCurrentUser()
                        && cn.getPackageName().equals(currentApp.getPackageName())) {
                    continue;
                }
                out.add(new AppEntry(cn, user, info.getLabel(), info.getBadgedIcon(dpi)));
            }
        }
        final Collator collator = Collator.getInstance();
        out.sort((a, b) -> collator.compare(String.valueOf(a.mLabel), String.valueOf(b.mLabel)));
        // Apps already running come back as they were instead of starting again.
        final List<ActivityManager.RecentTaskInfo> recents = ActivityTaskManager.getInstance()
                .getRecentTasks(64, ActivityManager.RECENT_IGNORE_UNAVAILABLE,
                        ActivityManager.getCurrentUser());
        for (ActivityManager.RecentTaskInfo task : recents) {
            if (task.taskId == taskId || task.taskId == otherId) continue;
            if (task.getActivityType() != ACTIVITY_TYPE_STANDARD || !task.supportsMultiWindow) {
                continue;
            }
            final ComponentName cn = component(task);
            if (cn == null) continue;
            for (AppEntry app : out) {
                if (app.mTaskId == INVALID_TASK_ID && app.mUser.getIdentifier() == task.userId
                        && app.mComponent.getPackageName().equals(cn.getPackageName())) {
                    app.mTaskId = task.taskId;
                    break;
                }
            }
        }
        return out;
    }

    private void switchTo(AppEntry app, int position, int displayId) {
        if (app.mTaskId != INVALID_TASK_ID) {
            mCoordinator.startTask(app.mTaskId, position, null /* options */,
                    null /* hideTaskToken */, SPLIT_INDEX_UNDEFINED);
            return;
        }
        final Intent intent = Intent.makeMainActivity(app.mComponent)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        final PendingIntent pi = PendingIntent.getActivityAsUser(mContext, 0 /* requestCode */,
                intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                null /* options */, app.mUser);
        mCoordinator.startIntent(pi, null /* fillInIntent */, position, null /* options */,
                null /* hideTaskToken */, null /* transaction */, SPLIT_INDEX_UNDEFINED,
                displayId);
    }

    /** The "..." handle of one pane, in a window on top of the pane's apps. */
    private final class Handle extends WindowlessWindowManager {
        final StageTaskListener mStage;
        final Rect mPane = new Rect();
        int mTop;
        int mWidth;
        float mDensity;
        SurfaceControl mHostLeash;
        SurfaceControl mLeash;
        SurfaceControlViewHost mViewHost;

        Handle(StageTaskListener stage) {
            super(mContext.getResources().getConfiguration(), null /* rootSurface */,
                    null /* hostInputToken */);
            mStage = stage;
        }

        @Override
        protected SurfaceControl getParentSurface(IWindow window,
                WindowManager.LayoutParams attrs) {
            mLeash = new SurfaceControl.Builder()
                    .setContainerLayer()
                    .setName(TAG)
                    .setHidden(true)
                    .setParent(mHostLeash)
                    .setCallsite("PenguinSplitPanes.Handle")
                    .build();
            return mLeash;
        }

        void inflate(float density) {
            mHostLeash = mStage.mRootLeash;
            mDensity = density;
            final Context context = mContext.createWindowContext(mContext.getDisplay(),
                    TYPE_APPLICATION_OVERLAY, null /* options */);
            mViewHost = new SurfaceControlViewHost(context, context.getDisplay(), this, TAG);
            mWidth = Math.round(HANDLE_WIDTH_DP * density);
            final DotsView dots = new DotsView(context, density);
            dots.setContentDescription(context.getString(R.string.penguin_split_menu));
            dots.setOnClickListener(v -> showAppMenu(this));
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(mWidth,
                    captionHeight(), TYPE_APPLICATION_OVERLAY,
                    FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
            lp.token = new Binder();
            lp.setTitle(TAG);
            lp.privateFlags |= PRIVATE_FLAG_NO_MOVE_ANIMATION | PRIVATE_FLAG_TRUSTED_OVERLAY;
            mViewHost.setView(dots, lp);
        }

        void release(SurfaceControl.Transaction t) {
            if (mViewHost != null) {
                mViewHost.release();
                mViewHost = null;
            }
            if (mLeash != null) {
                t.remove(mLeash);
                mLeash = null;
            }
            mHostLeash = null;
        }
    }

    /** Three grey dots, dimmed while pressed. */
    private static final class DotsView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mRadius;
        private final float mGap;

        DotsView(Context context, float density) {
            super(context);
            mRadius = 2f * density;
            mGap = 7f * density;
            mPaint.setColor(0xFF9A9A9A);
            setClickable(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float cx = getWidth() / 2f;
            final float cy = getHeight() / 2f;
            for (int i = -1; i <= 1; i++) {
                canvas.drawCircle(cx + i * mGap, cy, mRadius, mPaint);
            }
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            setAlpha(isPressed() ? 0.5f : 1f);
        }
    }
}
