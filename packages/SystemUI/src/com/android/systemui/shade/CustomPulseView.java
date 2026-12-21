/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.audiofx.Visualizer;
import android.util.Log;
import android.view.View;

/**
 * Lightweight, hardware-accelerated FFT audio visualizer for CustomOS lockscreen.
 * Allocates the platform Visualizer strictly while active media plays on lockscreen
 * and releases it immediately on pause, unlock, screen-off, or detach.
 */
public class CustomPulseView extends View {

    private static final String TAG = "CustomPulseView";

    private final Paint mBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mBarRect = new RectF();

    private Visualizer mVisualizer;
    private boolean mShouldRun = false;
    private int mBarCount = 28;
    private int mColorMode = 0; // 0=Monet, 1=Rainbow, 2=Cyan, 3=White
    private boolean mRoundedBars = true;
    private int mAccentColor = 0xFF1B6EF3;

    private float[] mTargetHeights = new float[48];
    private float[] mCurrentHeights = new float[48];
    private LinearGradient mRainbowShader;
    private int mShaderWidth = -1;

    private final Visualizer.OnDataCaptureListener mCaptureListener =
            new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(
                        Visualizer visualizer, byte[] waveform, int samplingRate) {
                    // Unused; FFT capture drives bars.
                }

                @Override
                public void onFftDataCapture(
                        Visualizer visualizer, byte[] fft, int samplingRate) {
                    if (fft == null || fft.length < 4 || !mShouldRun) return;
                    final int bars = mBarCount;
                    final int bins = Math.min(fft.length / 2, 128);
                    for (int i = 0; i < bars; i++) {
                        // Focus on musical frequencies (bins 1..48) with slight log spread
                        int binIdx = 1 + (i * Math.min(bins - 2, 48)) / Math.max(1, bars);
                        int rfkIdx = binIdx * 2;
                        if (rfkIdx + 1 >= fft.length) {
                            mTargetHeights[i] = 0f;
                            continue;
                        }
                        float rfk = fft[rfkIdx];
                        float ifk = fft[rfkIdx + 1];
                        float mag = (float) Math.hypot(rfk, ifk);
                        float db = mag > 1f ? (float) (20.0 * Math.log10(mag)) : 0f;
                        float norm = Math.max(0f, Math.min(1f, (db - 4f) / 34f));
                        mTargetHeights[i] = norm;
                    }
                    postInvalidateOnAnimation();
                }
            };

    public CustomPulseView(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        mBarPaint.setStyle(Paint.Style.FILL);
        setVisibility(GONE);
    }

    public void configure(int barCount, int colorMode, boolean rounded, int accentColor) {
        mBarCount = Math.max(16, Math.min(48, barCount));
        mColorMode = Math.max(0, Math.min(3, colorMode));
        mRoundedBars = rounded;
        mAccentColor = accentColor;
        mShaderWidth = -1;
        invalidate();
    }

    public void setActive(boolean active) {
        if (mShouldRun == active) return;
        mShouldRun = active;
        if (active) {
            setVisibility(VISIBLE);
            startVisualizer();
            postInvalidateOnAnimation();
        } else {
            stopVisualizer();
            for (int i = 0; i < mTargetHeights.length; i++) {
                mTargetHeights[i] = 0f;
                mCurrentHeights[i] = 0f;
            }
            setVisibility(GONE);
        }
    }

    private void startVisualizer() {
        if (mVisualizer != null) return;
        try {
            Visualizer v = new Visualizer(0);
            int[] range = Visualizer.getCaptureSizeRange();
            int captureSize = range.length >= 2 ? Math.min(range[1], 1024) : 256;
            v.setCaptureSize(captureSize);
            int maxRate = Visualizer.getMaxCaptureRate();
            v.setDataCaptureListener(mCaptureListener, Math.min(maxRate, 20000), false, true);
            v.setEnabled(true);
            mVisualizer = v;
        } catch (Throwable t) {
            Log.w(TAG, "Unable to attach audio Visualizer", t);
            stopVisualizer();
        }
    }

    private void stopVisualizer() {
        if (mVisualizer != null) {
            try {
                mVisualizer.setEnabled(false);
                mVisualizer.release();
            } catch (Throwable ignored) {
            }
            mVisualizer = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopVisualizer();
        mShouldRun = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!mShouldRun) return;

        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;

        final float density = getResources().getDisplayMetrics().density;
        final float maxBarHeight = Math.min(h * 0.24f, 150f * density);
        final float sideMargin = 16f * density;
        final float usableW = Math.max(1f, w - sideMargin * 2f);
        final int bars = mBarCount;
        final float slotW = usableW / bars;
        final float barW = Math.max(3f * density, slotW * 0.56f);
        final float radius = mRoundedBars ? barW * 0.5f : 2f * density;
        final float bottomY = h - (10f * density);

        if (mColorMode == 1) {
            if (mRainbowShader == null || mShaderWidth != w) {
                mShaderWidth = w;
                mRainbowShader = new LinearGradient(
                        sideMargin, bottomY, w - sideMargin, bottomY,
                        new int[]{0xFF38BDF8, 0xFF6366F1, 0xFFEC4899, 0xFFF59E0B, 0xFF10B981, 0xFF38BDF8},
                        null, Shader.TileMode.CLAMP);
            }
            mBarPaint.setShader(mRainbowShader);
            mBarPaint.setAlpha(210);
        } else {
            mBarPaint.setShader(null);
            int baseColor;
            if (mColorMode == 2) {
                baseColor = 0xFF38BDF8;
            } else if (mColorMode == 3) {
                baseColor = Color.WHITE;
            } else {
                baseColor = mAccentColor;
            }
            mBarPaint.setColor((baseColor & 0x00FFFFFF) | 0xC8000000);
        }

        boolean needsMoreFrames = false;
        for (int i = 0; i < bars; i++) {
            float target = mTargetHeights[i];
            float cur = mCurrentHeights[i];
            float next = target > cur
                    ? cur + (target - cur) * 0.55f
                    : cur + (target - cur) * 0.20f;
            if (next < 0.005f) next = 0f;
            mCurrentHeights[i] = next;
            if (Math.abs(next - target) > 0.005f || next > 0f) {
                needsMoreFrames = true;
            }

            float barH = Math.max(4f * density, next * maxBarHeight);
            float cx = sideMargin + (i + 0.5f) * slotW;
            mBarRect.set(cx - barW * 0.5f, bottomY - barH, cx + barW * 0.5f, bottomY);
            canvas.drawRoundRect(mBarRect, radius, radius, mBarPaint);
        }

        if (needsMoreFrames && mShouldRun) {
            postInvalidateOnAnimation();
        }
    }
}
