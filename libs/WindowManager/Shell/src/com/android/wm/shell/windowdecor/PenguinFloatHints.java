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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.view.SurfaceControl;

import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.wm.shell.RootTaskDisplayAreaOrganizer;

/**
 * The two resize hints drawn just outside the bottom corners of a floating window. They live
 * beside the task (in its display area) so the task crop and rounded corners don't clip them,
 * fade in when the window settles or is touched, and fade out after a few seconds.
 */
final class PenguinFloatHints {

    private static final long HIDE_DELAY_MS = 5000;
    private static final int LAYER = 1_000_000;

    private final Context mContext;
    private final Handler mHandler;
    private final float mDensity;
    private final int mSize;
    private final float mCenterX;
    private final float mCenterY;
    private final HardwareBuffer[] mBuffers = new HardwareBuffer[4];
    private final Runnable mHideRunnable = () -> fadeTo(0f);
    private final FloatValueHolder mAlphaHolder = new FloatValueHolder(0f);
    private final SpringAnimation mAlphaAnim;

    private SurfaceControl mLeft;
    private SurfaceControl mRight;
    private boolean mPressed;
    private float mAlpha;
    private float mWindowAlpha = 1f;
    private boolean mSuppressed;
    // Last visible window corners, in display coordinates.
    private float mLeftX;
    private float mRightX;
    private float mBottomY;
    private float mCornerRadius;

    PenguinFloatHints(Context context, Handler handler) {
        mContext = context;
        mHandler = handler;
        mDensity = context.getResources().getDisplayMetrics().density;
        // Arc around the window corner plus a short tangent run along each edge.
        final float stroke = dp(5f) * 1.5f;
        final float radius = arcRadius(dp(18f));
        final float run = dp(7.2f);
        mSize = (int) Math.ceil(radius + 2 * run + 2 * stroke);
        mCenterX = mSize - run - stroke;
        mCenterY = run + stroke;
        mAlphaAnim = new SpringAnimation(mAlphaHolder);
        // Response 0.3, no bounce.
        mAlphaAnim.setSpring(new SpringForce().setStiffness(438.65f).setDampingRatio(1f));
        mAlphaAnim.setMinimumVisibleChange(1f / 256f);
        mAlphaAnim.addUpdateListener((a, value, velocity) -> {
            mAlpha = value;
            final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            applyAlpha(t);
            t.apply();
        });
    }

    private float dp(float v) {
        return v * mDensity;
    }

    private float arcRadius(float cornerRadius) {
        return cornerRadius + dp(6f);
    }

    boolean isCreated() {
        return mLeft != null;
    }

    void create(RootTaskDisplayAreaOrganizer rootTda, int displayId,
            SurfaceControl.Transaction t) {
        if (mLeft != null) return;
        mLeft = build(rootTda, displayId, "PenguinFloatHintLeft");
        mRight = build(rootTda, displayId, "PenguinFloatHintRight");
        setBuffers(t);
        t.setLayer(mLeft, LAYER).setLayer(mRight, LAYER)
                .setAlpha(mLeft, 0f).setAlpha(mRight, 0f)
                .show(mLeft).show(mRight);
    }

    private SurfaceControl build(RootTaskDisplayAreaOrganizer rootTda, int displayId,
            String name) {
        final SurfaceControl.Builder b = new SurfaceControl.Builder()
                .setName(name)
                .setFormat(PixelFormat.TRANSLUCENT)
                .setHidden(true)
                .setCallsite("PenguinFloatHints");
        rootTda.attachToDisplayArea(displayId, b);
        return b.build();
    }

    private HardwareBuffer buffer(boolean right, boolean pressed) {
        final int i = (right ? 2 : 0) + (pressed ? 1 : 0);
        if (mBuffers[i] == null) {
            final Bitmap bitmap = Bitmap.createBitmap(mSize, mSize, Bitmap.Config.ARGB_8888);
            final Canvas canvas = new Canvas(bitmap);
            if (right) {
                canvas.scale(-1f, 1f, mSize / 2f, mSize / 2f);
            }
            drawArc(canvas, pressed);
            final Bitmap hw = bitmap.copy(Bitmap.Config.HARDWARE, false);
            bitmap.recycle();
            mBuffers[i] = hw.getHardwareBuffer();
            hw.recycle();
        }
        return mBuffers[i];
    }

    /** Draws the bottom-left hint; the right one is its mirror image. */
    private void drawArc(Canvas canvas, boolean pressed) {
        final float radius = arcRadius(dp(18f));
        final float run = dp(7.2f);
        // Sweep of 61 degrees centred on the corner diagonal (135 degrees, pointing down-left).
        final float start = 135f - 30.5f;
        final float sweep = 61f;
        final RectF oval = new RectF(mCenterX - radius, mCenterY - radius,
                mCenterX + radius, mCenterY + radius);
        final Path path = new Path();
        final double a0 = Math.toRadians(start);
        final double a1 = Math.toRadians(start + sweep);
        final float x0 = mCenterX + radius * (float) Math.cos(a0);
        final float y0 = mCenterY + radius * (float) Math.sin(a0);
        // Tangent run leading into the arc along the bottom edge.
        path.moveTo(x0 + run * (float) Math.sin(a0), y0 - run * (float) Math.cos(a0));
        path.lineTo(x0, y0);
        path.arcTo(oval, start, sweep, false);
        final float x1 = mCenterX + radius * (float) Math.cos(a1);
        final float y1 = mCenterY + radius * (float) Math.sin(a1);
        path.lineTo(x1 - run * (float) Math.sin(a1), y1 + run * (float) Math.cos(a1));

        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(dp(5f) * (pressed ? 1.5f : 1f));
        // A soft dark halo keeps the white stroke readable over light content.
        paint.setColor(Color.argb(40, 0, 0, 0));
        paint.setStrokeWidth(paint.getStrokeWidth() + dp(1.5f));
        canvas.drawPath(path, paint);
        paint.setStrokeWidth(dp(5f) * (pressed ? 1.5f : 1f));
        paint.setColor(Color.argb(235, 255, 255, 255));
        canvas.drawPath(path, paint);
    }

    private void setBuffers(SurfaceControl.Transaction t) {
        t.setBuffer(mLeft, buffer(false, mPressed));
        t.setBuffer(mRight, buffer(true, mPressed));
    }

    /**
     * Places the hints around a window whose visible frame is (x, y, width, height) with the
     * given visible corner radius.
     */
    void follow(SurfaceControl.Transaction t, float x, float y, float width, float height,
            float cornerRadius) {
        mLeftX = x;
        mRightX = x + width;
        mBottomY = y + height;
        mCornerRadius = cornerRadius;
        if (mLeft == null) return;
        // The buffers are drawn for an 18dp corner; keep the arc concentric for other radii.
        final float shift = arcRadius(cornerRadius) - arcRadius(dp(18f));
        final float inset = cornerRadius;
        t.setPosition(mLeft, mLeftX + inset - mCenterX - shift * 0.7071f,
                mBottomY - inset - mCenterY + shift * 0.7071f);
        t.setPosition(mRight, mRightX - inset - (mSize - mCenterX) + shift * 0.7071f,
                mBottomY - inset - mCenterY + shift * 0.7071f);
    }

    /** Multiplies the hint alpha with the window's own alpha (transparency, hidden floats). */
    void setWindowAlpha(SurfaceControl.Transaction t, float alpha) {
        mWindowAlpha = alpha;
        applyAlpha(t);
    }

    private void applyAlpha(SurfaceControl.Transaction t) {
        if (mLeft == null || !mLeft.isValid()) return;
        final float a = mSuppressed ? 0f : mAlpha * mWindowAlpha;
        t.setAlpha(mLeft, a).setAlpha(mRight, a);
    }

    /** Shows the hints, then hides them again after a while unless pressed. */
    void show(boolean pressed) {
        mSuppressed = false;
        if (mLeft != null && mPressed != pressed) {
            mPressed = pressed;
            final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            setBuffers(t);
            t.apply();
        }
        mHandler.removeCallbacks(mHideRunnable);
        if (!pressed) {
            mHandler.postDelayed(mHideRunnable, HIDE_DELAY_MS);
        }
        fadeTo(1f);
    }

    /** Hides the hints at once, e.g. while another transition owns the window. */
    void suppress(SurfaceControl.Transaction t) {
        mSuppressed = true;
        mHandler.removeCallbacks(mHideRunnable);
        mAlphaAnim.cancel();
        mAlpha = 0f;
        mAlphaHolder.setValue(0f);
        applyAlpha(t);
    }

    private void fadeTo(float alpha) {
        if (mLeft == null) return;
        mAlphaAnim.animateToFinalPosition(alpha);
    }

    void release() {
        mHandler.removeCallbacks(mHideRunnable);
        mAlphaAnim.cancel();
        final SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        if (mLeft != null) t.remove(mLeft);
        if (mRight != null) t.remove(mRight);
        t.apply();
        mLeft = null;
        mRight = null;
        for (int i = 0; i < mBuffers.length; i++) {
            if (mBuffers[i] != null) {
                mBuffers[i].close();
                mBuffers[i] = null;
            }
        }
    }
}
