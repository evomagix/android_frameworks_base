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

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.util.ArrayMap;
import android.util.SparseArray;
import android.view.SurfaceControl;
import android.window.TransitionInfo;
import android.window.TransitionRequestInfo;
import android.window.WindowContainerTransaction;

import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.wm.shell.transition.Transitions;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring motion for phone floating windows. A motion owns the task surface from its start
 * until it lands; when it runs inside a transition, the transition finishes only then, so no
 * other handler or finish transaction moves the window halfway.
 */
final class PenguinFloatMotion implements Transitions.TransitionHandler {

    /** Response 0.4 with a light bounce: moving and snapping windows. */
    static final float MOVE_STIFFNESS = 250f;
    static final float MOVE_DAMPING = 0.86f;
    /** Response 0.3, no bounce: maximize, close and minimize. */
    static final float SETTLE_STIFFNESS = 438.65f;
    static final float SETTLE_DAMPING = 1f;

    interface DecorLookup {
        @Nullable CaptionWindowDecoration get(int taskId);
    }

    /** Where a window starts and how it moves. The end comes from the transition if unset. */
    static final class Spec {
        final int mTaskId;
        final RectF mFrom;
        @Nullable Rect mTo;
        @Nullable Rect mTarget;
        // Unscaled width of the task surface, which the scale is relative to.
        float mBaseWidth;
        float mAlphaFrom = -1f;
        float mAlphaTo = -1f;
        float mRadiusFrom = -1f;
        float mRadiusTo = -1f;
        float mRadiusFinal = -1f;
        float mStiffness = MOVE_STIFFNESS;
        float mDamping = MOVE_DAMPING;
        boolean mShow;

        Spec(int taskId, RectF from) {
            mTaskId = taskId;
            mFrom = new RectF(from);
        }

        Spec(int taskId, Rect from) {
            this(taskId, new RectF(from));
        }

        Spec alpha(float from, float to) {
            mAlphaFrom = from;
            mAlphaTo = to;
            return this;
        }

        /** Animates the visible corner radius; {@code end} is set once the motion lands. */
        Spec radius(float from, float to, float end) {
            mRadiusFrom = from;
            mRadiusTo = to;
            mRadiusFinal = end;
            return this;
        }

        Spec spring(float stiffness, float damping) {
            mStiffness = stiffness;
            mDamping = damping;
            return this;
        }

        Spec show() {
            mShow = true;
            return this;
        }

        /** Ends at {@code visual} instead of the task's end bounds, e.g. a minimized bubble. */
        Spec target(RectF visual) {
            mTarget = new Rect(Math.round(visual.left), Math.round(visual.top),
                    Math.round(visual.right), Math.round(visual.bottom));
            return this;
        }
    }

    private final Transitions mTransitions;
    private final DecorLookup mLookup;
    private final ArrayMap<IBinder, Pending> mPending = new ArrayMap<>();
    private final SparseArray<Anim> mRunning = new SparseArray<>();

    private static final class Pending {
        final List<Spec> mSpecs;
        final Runnable mOnFinished;

        Pending(List<Spec> specs, Runnable onFinished) {
            mSpecs = specs;
            mOnFinished = onFinished;
        }
    }

    PenguinFloatMotion(Transitions transitions, DecorLookup lookup) {
        mTransitions = transitions;
        mLookup = lookup;
    }

    /** Starts a transition for {@code wct}; its task changes move as {@code specs} describe. */
    IBinder start(int type, WindowContainerTransaction wct, List<Spec> specs,
            @Nullable Runnable onFinished) {
        for (Spec spec : specs) {
            finishNow(spec.mTaskId);
        }
        final IBinder transition = mTransitions.startTransition(type, wct, this);
        mPending.put(transition, new Pending(new ArrayList<>(specs), onFinished));
        return transition;
    }

    boolean isRunning(int taskId) {
        return mRunning.contains(taskId);
    }

    /** Jumps a running motion of the task to its end, e.g. when the user grabs it again. */
    void finishNow(int taskId) {
        final Anim anim = mRunning.get(taskId);
        if (anim != null) anim.skip();
    }

    @Override
    public boolean startAnimation(@NonNull IBinder transition, @NonNull TransitionInfo info,
            @NonNull SurfaceControl.Transaction startTransaction,
            @NonNull SurfaceControl.Transaction finishTransaction,
            @NonNull Transitions.TransitionFinishCallback finishCallback) {
        final Pending pending = mPending.remove(transition);
        final ArrayList<Anim> anims = new ArrayList<>();
        for (TransitionInfo.Change change : info.getChanges()) {
            if (change.getSnapshot() != null) {
                startTransaction.hide(change.getSnapshot());
            }
            if (pending == null || change.getTaskInfo() == null) continue;
            final Spec spec = find(pending.mSpecs, change.getTaskInfo().taskId);
            if (spec == null) continue;
            final Rect end = new Rect(change.getEndAbsBounds());
            end.offsetTo(change.getEndRelOffset().x, change.getEndRelOffset().y);
            spec.mTo = spec.mTarget != null ? spec.mTarget : end;
            spec.mBaseWidth = end.width();
            final SurfaceControl leash = change.getLeash();
            startTransaction.setWindowCrop(leash, end.width(), end.height());
            if (spec.mShow) startTransaction.show(leash);
            final Anim anim = new Anim(leash, spec, null);
            anim.apply(finishTransaction, 1f);
            if (spec.mFrom.equals(new RectF(spec.mTo)) && spec.mAlphaFrom == spec.mAlphaTo
                    && spec.mRadiusFrom < 0) {
                // Nothing to animate; don't hold the transition open.
                anim.apply(startTransaction, 1f);
                continue;
            }
            anim.apply(startTransaction, 0f);
            anims.add(anim);
        }
        startTransaction.apply();
        final Runnable onFinished = pending != null ? pending.mOnFinished : null;
        if (anims.isEmpty()) {
            finishCallback.onTransitionFinished(null);
            if (onFinished != null) onFinished.run();
            return true;
        }
        final int[] left = {anims.size()};
        for (Anim anim : anims) {
            anim.mOnEnd = () -> {
                if (--left[0] == 0) {
                    finishCallback.onTransitionFinished(null);
                    if (onFinished != null) onFinished.run();
                }
            };
            anim.start();
        }
        return true;
    }

    @Nullable
    private static Spec find(List<Spec> specs, int taskId) {
        for (Spec spec : specs) {
            if (spec.mTaskId == taskId) return spec;
        }
        return null;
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
        final Pending pending = mPending.remove(transition);
        if (pending != null && pending.mOnFinished != null) pending.mOnFinished.run();
    }

    private final class Anim {
        final SurfaceControl mLeash;
        final Spec mSpec;
        final FloatValueHolder mHolder = new FloatValueHolder(0f);
        final SpringAnimation mSpring;
        Runnable mOnEnd;
        boolean mDone;

        Anim(SurfaceControl leash, Spec spec, @Nullable Runnable onEnd) {
            mLeash = leash;
            mSpec = spec;
            mOnEnd = onEnd;
            mSpring = new SpringAnimation(mHolder);
            mSpring.setSpring(new SpringForce(1f)
                    .setStiffness(spec.mStiffness).setDampingRatio(spec.mDamping));
            mSpring.setMinimumVisibleChange(0.002f);
            mSpring.addUpdateListener((a, value, velocity) -> {
                final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                apply(t, value);
                t.apply();
            });
            mSpring.addEndListener((a, canceled, value, velocity) -> end());
        }

        void start() {
            final Anim old = mRunning.get(mSpec.mTaskId);
            if (old != null && old != this) old.skip();
            mRunning.put(mSpec.mTaskId, this);
            mSpring.start();
        }

        void skip() {
            if (mDone) return;
            if (mSpring.isRunning()) {
                // skipToEnd needs a spring that can settle; ours always does.
                mSpring.skipToEnd();
            } else {
                final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                apply(t, 1f);
                t.apply();
                end();
            }
        }

        private void end() {
            if (mDone) return;
            mDone = true;
            if (mRunning.get(mSpec.mTaskId) == this) mRunning.remove(mSpec.mTaskId);
            if (mOnEnd != null) mOnEnd.run();
        }

        void apply(SurfaceControl.Transaction t, float p) {
            if (!mLeash.isValid() || mSpec.mTo == null) return;
            final RectF from = mSpec.mFrom;
            final Rect to = mSpec.mTo;
            final float x = from.left + (to.left - from.left) * p;
            final float y = from.top + (to.top - from.top) * p;
            final float w = from.width() + (to.width() - from.width()) * p;
            final float scale = mSpec.mBaseWidth > 0 ? w / mSpec.mBaseWidth : 1f;
            final float q = Math.max(0f, Math.min(1f, p));
            final CaptionWindowDecoration decor = mLookup.get(mSpec.mTaskId);
            if (decor != null && mSpec.mRadiusFrom < 0) {
                decor.applyFloatTransform(t, x, y, scale);
            } else {
                t.setMatrix(mLeash, scale, 0, 0, scale).setPosition(mLeash, x, y);
                if (mSpec.mRadiusFrom >= 0) {
                    final float r = mSpec.mRadiusFrom + (mSpec.mRadiusTo - mSpec.mRadiusFrom) * q;
                    t.setCornerRadius(mLeash, p >= 1f ? mSpec.mRadiusFinal : r / scale);
                }
            }
            if (mSpec.mAlphaFrom >= 0) {
                // Alpha leads the geometry, like the faster alpha springs COS pairs with it.
                final float qa = Math.min(1f, q * 1.5f);
                final float a = mSpec.mAlphaFrom + (mSpec.mAlphaTo - mSpec.mAlphaFrom) * qa;
                if (decor != null) {
                    decor.applyFloatAlpha(t, a);
                } else {
                    t.setAlpha(mLeash, a);
                }
            }
        }
    }
}
