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

import static android.view.WindowManager.TRANSIT_CHANGE;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.SurfaceControl;
import android.view.animation.DecelerateInterpolator;
import android.window.TransitionInfo;
import android.window.TransitionRequestInfo;
import android.window.WindowContainerTransaction;

import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.wm.shell.common.DisplayController;
import com.android.wm.shell.common.DisplayLayout;
import com.android.wm.shell.transition.Transitions;

import java.util.ArrayList;

/**
 * Moves and resizes a phone floating window. The app keeps a full screen layout scaled into the
 * window (size compat), so moving and resizing only transform the task surface while the finger
 * moves; the new bounds are committed once the window has settled.
 */
class PenguinFloatPositioner implements TaskPositioner, Transitions.TransitionHandler {

    // Response 0.25 with 10% bounce for following the finger.
    private static final float FOLLOW_STIFFNESS = 631.65f;
    private static final float FOLLOW_DAMPING = 0.9f;
    // Response 0.28, slightly overdamped for settling back inside the limits.
    private static final float SETTLE_STIFFNESS = 503.55f;
    private static final float SETTLE_DAMPING = 1f;
    // Release of a move: carries the fling velocity into a soft landing.
    private static final float MOVE_STIFFNESS = 246.74f;
    private static final float MOVE_DAMPING = 0.9f;
    // Fling projection, as a fling with friction 1.6 would travel (v / (4.2 * friction)).
    private static final float FLING_PROJECTION = 1f / 6.72f;
    private static final long VELOCITY_WINDOW_MS = 80;
    private static final long VELOCITY_STALE_MS = 60;
    // COS release envelope: up to 40% of the window may sit past either side, the top stays
    // below the status bar and at least 44dp of the window stays above the navigation bar.
    private static final float SIDE_OVERFLOW = 0.4f;
    private static final float BOTTOM_KEEP_DP = 44f;
    // Past the side overflow, with the finger this close to the edge, it goes to the edge.
    private static final float EDGE_POINTER_DP = 40f;

    /** Told when a window is dragged or flung past a side edge. */
    interface EdgeListener {
        void onFlungToEdge(int taskId, Rect visualBounds);
    }

    /** Told when a window is shrunk past the small size: it parks in the corner. */
    interface MiniListener {
        void onShrunkToMini(int taskId, Rect visualBounds);
    }

    // Swipe up on the bottom bar: past this share of the window height, or flung, it closes.
    private static final float SWIPE_CLOSE_FRACTION = 0.2f;
    private static final float SWIPE_FLING_DP = 1000f;
    private static final float SWIPE_MIN_SCALE = 0.7f;

    private final Transitions mTransitions;
    private final CaptionWindowDecoration mDecoration;
    private final DisplayController mDisplayController;
    private final ArrayList<DragPositioningCallbackUtility.DragEventListener> mListeners =
            new ArrayList<>();

    private final Rect mStart = new Rect();
    private final Rect mCurrent = new Rect();
    private final PointF mDown = new PointF();
    private final FloatValueHolder mScaleHolder = new FloatValueHolder(1f);
    private final SpringAnimation mScaleAnim;
    private int mCtrlType;
    private boolean mIgnore;
    private boolean mResized;
    private boolean mReleased;
    private boolean mBusy;
    private float mMinScale;
    private float mMaxScale;
    private float mTargetScale = 1f;
    private IBinder mCommit;

    private final FloatValueHolder mXHolder = new FloatValueHolder();
    private final FloatValueHolder mYHolder = new FloatValueHolder();
    private final SpringAnimation mXAnim;
    private final SpringAnimation mYAnim;
    private final Rect mLimits = new Rect();
    private final Rect mMoveTarget = new Rect();
    private final long[] mSampleTime = new long[8];
    private final float[] mSampleX = new float[8];
    private final float[] mSampleY = new float[8];
    private int mSamples;
    private boolean mMoved;
    private boolean mMoveSettling;
    // The window was caught mid-landing: its surface is away from its bounds until it lands.
    private boolean mCaught;
    private boolean mAtEdge;
    private boolean mCanceled;
    private int mDisplayWidth;
    private float mEdgePointer;
    private EdgeListener mEdgeListener;
    private MiniListener mMiniListener;
    private DisplayLayout mLayout;
    private boolean mSwiping;
    private ValueAnimator mSwipeBack;

    PenguinFloatPositioner(Transitions transitions, CaptionWindowDecoration decoration,
            DisplayController displayController) {
        mTransitions = transitions;
        mDecoration = decoration;
        mDisplayController = displayController;
        mScaleAnim = new SpringAnimation(mScaleHolder);
        mScaleAnim.setSpring(new SpringForce(1f)
                .setStiffness(FOLLOW_STIFFNESS).setDampingRatio(FOLLOW_DAMPING));
        mScaleAnim.setMinimumVisibleChange(0.002f);
        mScaleAnim.addUpdateListener((a, value, velocity) -> applyScale(value));
        mScaleAnim.addEndListener((a, canceled, value, velocity) -> {
            if (!canceled && mReleased) commit();
        });
        mXAnim = new SpringAnimation(mXHolder);
        mYAnim = new SpringAnimation(mYHolder);
        for (SpringAnimation anim : new SpringAnimation[] {mXAnim, mYAnim}) {
            anim.setSpring(new SpringForce()
                    .setStiffness(MOVE_STIFFNESS).setDampingRatio(MOVE_DAMPING));
            anim.setMinimumVisibleChange(1f);
            anim.addUpdateListener((a, value, velocity) -> applyMove(
                    mXHolder.getValue(), mYHolder.getValue()));
            anim.addEndListener((a, canceled, value, velocity) -> {
                if (!canceled && mMoveSettling && !mXAnim.isRunning() && !mYAnim.isRunning()) {
                    mMoveSettling = false;
                    commitMove();
                }
            });
        }
    }

    void setEdgeListener(EdgeListener listener) {
        mEdgeListener = listener;
    }

    void setMiniListener(MiniListener listener) {
        mMiniListener = listener;
    }

    /**
     * Whether a swipe up on the bottom bar that moved {@code dy} and ended at velocity
     * {@code vy} (px, px/s; up is negative) closes a window {@code height} tall.
     */
    static boolean swipeCloses(float dy, float vy, int height, float density) {
        return -dy > height * SWIPE_CLOSE_FRACTION
                || (vy < -SWIPE_FLING_DP * density && dy < -24 * density);
    }

    /** Starts a swipe on the bottom bar at (x, y), in display coordinates. */
    void startSwipe(float x, float y) {
        mIgnore = mBusy || mCommit != null || mMoveSettling || mMoved;
        if (mIgnore) return;
        if (mSwipeBack != null) {
            mSwipeBack.removeAllListeners();
            mSwipeBack.cancel();
            mSwipeBack = null;
        }
        mSwiping = true;
        mCanceled = false;
        mStart.set(mDecoration.mTaskInfo.configuration.windowConfiguration.getBounds());
        mCurrent.set(mStart);
        mDown.set(x, y);
        mSamples = 0;
        addSample(x, y);
        mDecoration.suppressFloatHints();
    }

    /** The window shrinks a little and rises with the finger. */
    void swipeMove(float x, float y) {
        if (!mSwiping || mIgnore) return;
        addSample(x, y);
        float dy = y - mDown.y;
        if (dy > 0) dy *= 0.15f;
        final float progress = Math.max(0f, Math.min(1f, -dy / Math.max(1, mStart.height())));
        applySwipe(1f - (1f - SWIPE_MIN_SCALE) * progress,
                mStart.exactCenterX() + (x - mDown.x) * 0.3f, mStart.bottom + dy);
    }

    private void applySwipe(float scale, float centerX, float bottom) {
        final float w = mStart.width() * scale;
        final float h = mStart.height() * scale;
        final float left = centerX - w / 2f;
        final float top = bottom - h;
        mCurrent.set(Math.round(left), Math.round(top), Math.round(left + w),
                Math.round(top + h));
        final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        mDecoration.applyFloatTransform(t, left, top, scale);
        t.apply();
    }

    /**
     * Ends the swipe; true when it should close the window, which is then left where it is
     * drawn for the close animation to take over.
     */
    boolean swipeEnd(float x, float y) {
        if (!mSwiping || mIgnore) {
            mIgnore = false;
            return false;
        }
        final float density = mDecoration.mContext.getResources().getDisplayMetrics().density;
        final float dy = y - mDown.y;
        final PointF v = mCanceled ? new PointF() : velocity();
        if (!mCanceled && swipeCloses(dy, v.y, mStart.height(), density)) {
            return true;
        }
        // Not far enough: spring back into place.
        final float fromScale = mCurrent.width() / (float) Math.max(1, mStart.width());
        final float fromX = mCurrent.exactCenterX();
        final float fromBottom = mCurrent.bottom;
        mSwipeBack = ValueAnimator.ofFloat(0f, 1f);
        mSwipeBack.setDuration(300);
        mSwipeBack.setInterpolator(new DecelerateInterpolator(1.5f));
        mSwipeBack.addUpdateListener(a -> {
            final float f = (float) a.getAnimatedValue();
            applySwipe(fromScale + (1f - fromScale) * f,
                    fromX + (mStart.exactCenterX() - fromX) * f,
                    fromBottom + (mStart.bottom - fromBottom) * f);
        });
        mSwipeBack.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mSwipeBack = null;
                mSwiping = false;
                mDecoration.showFloatHints(false);
            }
        });
        mSwipeBack.start();
        return false;
    }

    /** The gesture was cancelled: the next end settles in place, without fling or edge. */
    void markCanceled() {
        mCanceled = true;
    }

    /**
     * Stops moving the window, dropping any pending bounds commit, and returns where it is
     * drawn so another animation can take the surface over from there.
     */
    Rect stopMotion() {
        final Rect visual = isActive() ? new Rect(mCurrent)
                : new Rect(mDecoration.mTaskInfo.configuration.windowConfiguration.getBounds());
        mMoveSettling = false;
        mCaught = false;
        mMoved = false;
        mSwiping = false;
        if (mSwipeBack != null) {
            mSwipeBack.removeAllListeners();
            mSwipeBack.cancel();
            mSwipeBack = null;
        }
        mReleased = false;
        mScaleAnim.cancel();
        mXAnim.cancel();
        mYAnim.cancel();
        if (!mBusy && mCommit == null) mCtrlType = CTRL_TYPE_UNDEFINED;
        return visual;
    }

    /** True while the window is moving, settling or committing its bounds. */
    boolean isActive() {
        return mBusy || mMoved || mMoveSettling || mCaught || mCommit != null
                || mScaleAnim.isRunning() || mSwiping;
    }

    /** The rectangle the window is drawn at right now. */
    Rect getVisualBounds() {
        return new Rect(mCurrent);
    }

    private boolean isResizing() {
        return mCtrlType != CTRL_TYPE_UNDEFINED;
    }

    @Override
    public Rect onDragPositioningStart(int ctrlType, int displayId, float x, float y,
            int inputMethodType) {
        // A resize that is still settling, or a commit in flight, owns the surface; so does a
        // landing window for anything but a new move.
        mIgnore = mBusy || mCommit != null || mSwiping
                || (mMoveSettling && ctrlType != CTRL_TYPE_UNDEFINED);
        if (mIgnore) return new Rect(mCurrent);
        mCtrlType = ctrlType;
        mCaught = mMoveSettling;
        if (mMoveSettling) {
            // Catch the window where it is while it lands.
            mMoveSettling = false;
            mXAnim.cancel();
            mYAnim.cancel();
            mStart.set(mCurrent);
        } else {
            mStart.set(mDecoration.mTaskInfo.configuration.windowConfiguration.getBounds());
            mCurrent.set(mStart);
        }
        mDown.set(x, y);
        mResized = false;
        mReleased = false;
        mMoved = false;
        mAtEdge = false;
        mCanceled = false;
        mSamples = 0;
        addSample(x, y);
        if (!isResizing()) {
            computeMoveLimits(displayId);
        } else {
            computeLimits(displayId);
            mTargetScale = 1f;
            mScaleHolder.setValue(1f);
            mDecoration.showFloatHints(true);
        }
        return new Rect(mStart);
    }

    private void computeMoveLimits(int displayId) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
        final float density = mDecoration.mContext.getResources().getDisplayMetrics().density;
        final Rect stable = new Rect();
        if (layout != null) {
            layout.getStableBounds(stable);
            mDisplayWidth = layout.width();
        } else {
            stable.set(mStart);
            mDisplayWidth = mStart.right;
        }
        mEdgePointer = EDGE_POINTER_DP * density;
        final int w = mStart.width();
        final int over = Math.round(w * SIDE_OVERFLOW);
        // Limits of the window's top-left corner when it lands.
        mLimits.set(-over, stable.top, mDisplayWidth - w + over,
                Math.max(stable.top, stable.bottom - Math.round(BOTTOM_KEEP_DP * density)));
    }

    /** True when more than the allowed share of the window is past a side of the display. */
    private boolean pastSide(float left) {
        final float over = mStart.width() * SIDE_OVERFLOW;
        return left < -over || left + mStart.width() > mDisplayWidth + over;
    }

    private void addSample(float x, float y) {
        final int i = mSamples % mSampleTime.length;
        mSampleTime[i] = SystemClock.uptimeMillis();
        mSampleX[i] = x;
        mSampleY[i] = y;
        mSamples++;
    }

    /** Finger velocity in px/s over the last few samples; zero if the finger has stopped. */
    private PointF velocity() {
        final PointF v = new PointF();
        if (mSamples < 2) return v;
        final int n = mSampleTime.length;
        final int last = (mSamples - 1) % n;
        final long now = SystemClock.uptimeMillis();
        if (now - mSampleTime[last] > VELOCITY_STALE_MS) return v;
        int first = last;
        for (int k = 1; k < Math.min(mSamples, n); k++) {
            final int i = (mSamples - 1 - k) % n;
            if (mSampleTime[last] - mSampleTime[i] > VELOCITY_WINDOW_MS) break;
            first = i;
        }
        final long dt = mSampleTime[last] - mSampleTime[first];
        if (dt <= 0) return v;
        v.set((mSampleX[last] - mSampleX[first]) * 1000f / dt,
                (mSampleY[last] - mSampleY[first]) * 1000f / dt);
        return v;
    }

    private void applyMove(float left, float top) {
        mCurrent.set(Math.round(left), Math.round(top),
                Math.round(left) + mStart.width(), Math.round(top) + mStart.height());
        final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        mDecoration.applyFloatTransform(t, left, top, 1f);
        t.apply();
    }

    private void computeLimits(int displayId) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
        final Rect stable = new Rect();
        if (layout != null) {
            layout.getStableBounds(stable);
        } else {
            stable.set(mStart);
        }
        final float density = mDecoration.mContext.getResources().getDisplayMetrics().density;
        final int margin = Math.round(8 * density);
        final int shortSide = layout != null ? Math.min(layout.width(), layout.height())
                : mStart.width();
        final float w = mStart.width();
        final float h = mStart.height();
        mLayout = layout;
        // Down to just under the small size, where it parks in the corner.
        mMinScale = Math.min(1f, layout != null
                ? PenguinFloatLayout.miniWidth(layout) * 0.9f / w : shortSide * 0.3f / w);
        // Grow toward the dragged corner without leaving the stable area.
        final float room = (mCtrlType & CTRL_TYPE_LEFT) != 0
                ? mStart.right - stable.left - margin
                : stable.right - margin - mStart.left;
        final float roomY = (mCtrlType & CTRL_TYPE_TOP) != 0
                ? mStart.bottom - stable.top - margin
                : stable.bottom - margin - mStart.top;
        mMaxScale = Math.max(1f, Math.min(Math.min(room / w, roomY / h),
                (shortSide - 48 * density) / w));
    }

    @Override
    public Rect onDragPositioningMove(int displayId, float x, float y) {
        if (mIgnore) return new Rect(mCurrent);
        final float dx = x - mDown.x;
        final float dy = y - mDown.y;
        if (!isResizing()) {
            addSample(x, y);
            if (!mMoved) {
                mMoved = true;
                mDecoration.suppressFloatHints();
            }
            // Follow the finger freely; limits apply when it lands.
            applyMove(mStart.left + dx, mStart.top + dy);
            final boolean atEdge = pastSide(mCurrent.left)
                    && (x < mEdgePointer || x > mDisplayWidth - mEdgePointer);
            if (atEdge != mAtEdge) {
                mAtEdge = atEdge;
                if (atEdge) mDecoration.performFloatHaptic();
            }
            return new Rect(mCurrent);
        }
        if (!mResized) {
            mResized = true;
            mBusy = true;
            for (DragPositioningCallbackUtility.DragEventListener l : mListeners) {
                l.onDragMove(mDecoration.mTaskInfo.taskId);
            }
        }
        mTargetScale = resist(projectScale(dx, dy));
        mScaleAnim.getSpring().setStiffness(FOLLOW_STIFFNESS).setDampingRatio(FOLLOW_DAMPING);
        mScaleAnim.animateToFinalPosition(mTargetScale);
        return rectFor(mTargetScale);
    }

    /** Projects the finger travel onto the window diagonal: the window keeps its aspect. */
    private float projectScale(float dx, float dy) {
        final float w = mStart.width();
        final float h = mStart.height();
        final float sx = (mCtrlType & CTRL_TYPE_LEFT) != 0 ? -1f
                : (mCtrlType & CTRL_TYPE_RIGHT) != 0 ? 1f : 0f;
        final float sy = (mCtrlType & CTRL_TYPE_TOP) != 0 ? -1f
                : (mCtrlType & CTRL_TYPE_BOTTOM) != 0 ? 1f : 0f;
        final float ax = sx * w;
        final float ay = sy * h;
        final float len = ax * ax + ay * ay;
        if (len == 0f) return 1f;
        return 1f + (dx * ax + dy * ay) / len;
    }

    /** Rubber-bands past the limits instead of stopping dead. */
    private float resist(float scale) {
        if (scale > mMaxScale) {
            final float range = mMaxScale * 0.1f;
            final float over = scale - mMaxScale;
            return mMaxScale + range * over / (over + range);
        }
        if (scale < mMinScale) {
            final float range = mMinScale * 0.2f;
            final float under = mMinScale - scale;
            return mMinScale - range * under / (under + range);
        }
        return scale;
    }

    private Rect rectFor(float scale) {
        final int w = Math.round(mStart.width() * scale);
        final int h = Math.round(mStart.height() * scale);
        final int left = (mCtrlType & CTRL_TYPE_LEFT) != 0 ? mStart.right - w : mStart.left;
        final int top = (mCtrlType & CTRL_TYPE_TOP) != 0 ? mStart.bottom - h : mStart.top;
        return new Rect(left, top, left + w, top + h);
    }

    private void applyScale(float scale) {
        final float w = mStart.width() * scale;
        final float h = mStart.height() * scale;
        final float left = (mCtrlType & CTRL_TYPE_LEFT) != 0 ? mStart.right - w : mStart.left;
        final float top = (mCtrlType & CTRL_TYPE_TOP) != 0 ? mStart.bottom - h : mStart.top;
        mCurrent.set(Math.round(left), Math.round(top), Math.round(left + w),
                Math.round(top + h));
        final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        mDecoration.applyFloatTransform(t, left, top, scale);
        t.apply();
    }

    @Override
    public Rect onDragPositioningEnd(int displayId, float x, float y) {
        if (mIgnore) {
            mIgnore = false;
            return new Rect(mCurrent);
        }
        if (!isResizing()) {
            if (!mMoved) {
                if (mCaught) {
                    // A tap caught it mid-landing: let it land where it is.
                    mCaught = false;
                    settleMove(new PointF());
                    return new Rect(mMoveTarget);
                }
                return new Rect(mStart);
            }
            mMoved = false;
            mCaught = false;
            final PointF v = mCanceled ? new PointF() : velocity();
            if (!mCanceled && mEdgeListener != null
                    && (mAtEdge || pastSide(mCurrent.left + v.x * FLING_PROJECTION))) {
                // Dragged or flung off the side: it becomes the edge bubble.
                mAtEdge = false;
                mEdgeListener.onFlungToEdge(mDecoration.mTaskInfo.taskId, new Rect(mCurrent));
                return new Rect(mCurrent);
            }
            settleMove(v);
            return new Rect(mMoveTarget);
        }
        mDecoration.showFloatHints(false);
        if (!mResized) {
            mCtrlType = CTRL_TYPE_UNDEFINED;
            return new Rect(mStart);
        }
        final float end = Math.max(mMinScale, Math.min(mMaxScale, mTargetScale));
        if (mMiniListener != null && mLayout != null && !mCanceled
                && PenguinFloatLayout.isMini(rectFor(end), mLayout)
                && !PenguinFloatLayout.isMini(mStart, mLayout)) {
            // Shrunk to the small size: hand it over to park in the corner.
            mReleased = false;
            mScaleAnim.cancel();
            finishResize();
            mMiniListener.onShrunkToMini(mDecoration.mTaskInfo.taskId, new Rect(mCurrent));
            return rectFor(end);
        }
        mTargetScale = end;
        mReleased = true;
        mScaleAnim.getSpring().setStiffness(SETTLE_STIFFNESS).setDampingRatio(SETTLE_DAMPING);
        mScaleAnim.animateToFinalPosition(end);
        if (!mScaleAnim.isRunning() && mReleased) {
            commit();
        }
        return rectFor(end);
    }

    /** Lets the window glide to where the fling would take it, inside the screen. */
    private void settleMove(PointF v) {
        final float x = mCurrent.left;
        final float y = mCurrent.top;
        final float tx = clamp(x + v.x * FLING_PROJECTION, mLimits.left, mLimits.right);
        final float ty = clamp(y + v.y * FLING_PROJECTION, mLimits.top, mLimits.bottom);
        mMoveTarget.set(Math.round(tx), Math.round(ty),
                Math.round(tx) + mStart.width(), Math.round(ty) + mStart.height());
        mMoveSettling = true;
        mXHolder.setValue(x);
        mYHolder.setValue(y);
        mXAnim.setStartVelocity(v.x).animateToFinalPosition(mMoveTarget.left);
        mYAnim.setStartVelocity(v.y).animateToFinalPosition(mMoveTarget.top);
        if (!mXAnim.isRunning() && !mYAnim.isRunning()) {
            mMoveSettling = false;
            commitMove();
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private void commitMove() {
        applyMove(mMoveTarget.left, mMoveTarget.top);
        final Rect bounds = mDecoration.mTaskInfo.configuration.windowConfiguration.getBounds();
        if (mMoveTarget.equals(bounds)) {
            mDecoration.showFloatHints(false);
            return;
        }
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(mDecoration.mTaskInfo.token, new Rect(mMoveTarget));
        mCommit = mTransitions.startTransition(TRANSIT_CHANGE, wct, this);
    }

    private void commit() {
        mReleased = false;
        final Rect end = rectFor(mTargetScale);
        if (end.equals(mStart)) {
            final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            mDecoration.applyFloatTransform(t, mStart.left, mStart.top, 1f);
            t.apply();
            finishResize();
            return;
        }
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(mDecoration.mTaskInfo.token, end);
        mCommit = mTransitions.startTransition(TRANSIT_CHANGE, wct, this);
    }

    private void finishResize() {
        mBusy = false;
        mCtrlType = CTRL_TYPE_UNDEFINED;
        mCommit = null;
    }

    @Override
    public boolean startAnimation(@NonNull IBinder transition, @NonNull TransitionInfo info,
            @NonNull SurfaceControl.Transaction startTransaction,
            @NonNull SurfaceControl.Transaction finishTransaction,
            @NonNull Transitions.TransitionFinishCallback finishCallback) {
        for (TransitionInfo.Change change : info.getChanges()) {
            if (change.getSnapshot() != null) {
                startTransaction.hide(change.getSnapshot());
            }
            if (change.getTaskInfo() == null
                    || change.getTaskInfo().taskId != mDecoration.mTaskInfo.taskId) {
                continue;
            }
            // Swap the scaled surface for the resized task in the same frame.
            final Rect end = change.getEndAbsBounds();
            startTransaction.setWindowCrop(change.getLeash(), end.width(), end.height());
            mDecoration.applyFloatTransform(startTransaction, change.getEndRelOffset().x,
                    change.getEndRelOffset().y, 1f);
            finishTransaction.setWindowCrop(change.getLeash(), end.width(), end.height())
                    .setMatrix(change.getLeash(), 1, 0, 0, 1)
                    .setPosition(change.getLeash(), change.getEndRelOffset().x,
                            change.getEndRelOffset().y);
        }
        startTransaction.apply();
        if (transition.equals(mCommit)) {
            finishResize();
            mDecoration.showFloatHints(false);
        }
        finishCallback.onTransitionFinished(null);
        return true;
    }

    @Nullable
    @Override
    public WindowContainerTransaction handleRequest(@NonNull IBinder transition,
            @NonNull TransitionRequestInfo request) {
        return null;
    }

    @Override
    public void onTransitionConsumed(@NonNull IBinder transition, boolean aborted,
            @Nullable SurfaceControl.Transaction finishTransaction) {
        if (!transition.equals(mCommit)) return;
        finishResize();
        if (aborted) {
            // Nothing changed in WM: put the surface back where the task really is.
            final Rect bounds = mDecoration.mTaskInfo.configuration.windowConfiguration
                    .getBounds();
            mCurrent.set(bounds);
            final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            mDecoration.applyFloatTransform(t, bounds.left, bounds.top, 1f);
            t.apply();
        }
        mDecoration.showFloatHints(false);
    }

    @Override
    public boolean isResizingOrAnimating() {
        return false;
    }

    @Override
    public void addDragEventListener(
            DragPositioningCallbackUtility.DragEventListener dragEventListener) {
        mListeners.add(dragEventListener);
    }

    @Override
    public void removeDragEventListener(
            DragPositioningCallbackUtility.DragEventListener dragEventListener) {
        mListeners.remove(dragEventListener);
    }

    @Override
    public void close() {
        if (mSwipeBack != null) {
            mSwipeBack.removeAllListeners();
            mSwipeBack.cancel();
        }
        mScaleAnim.cancel();
        mMoveSettling = false;
        mCaught = false;
        mXAnim.cancel();
        mYAnim.cancel();
    }
}
