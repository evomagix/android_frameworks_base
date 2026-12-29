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
import android.graphics.Rect;

import com.android.wm.shell.common.DisplayLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Window sizes for ColorOS style floating windows. A window is the display scaled down, so the
 * app keeps its full screen layout: a small one parks in the top right corner and a tap opens
 * it to the normal size.
 */
public final class PenguinFloatLayout {

    private static final float MINI_SCALE = 0.3f;
    private static final float MINI_MAX_WIDTH_DP = 240f;
    private static final float NORMAL_SCALE = 0.8f;
    private static final float NORMAL_MAX_WIDTH_DP = 420f;
    private static final float NORMAL_MAX_HEIGHT = 0.85f;
    // A window released at most this much larger than the small size becomes the small window.
    private static final float MINI_SNAP = 1.3f;
    private static final float MARGIN_DP = 10f;

    private PenguinFloatLayout() {}

    /** How many floating windows stay open at once; older ones go to the edge bubble. */
    static int maxActive(Context context) {
        return context.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? 6 : 2;
    }

    private static float density(DisplayLayout layout) {
        return layout.densityDpi() / 160f;
    }

    static int margin(DisplayLayout layout) {
        return Math.round(MARGIN_DP * density(layout));
    }

    static float miniScale(DisplayLayout layout) {
        return Math.min(MINI_SCALE, MINI_MAX_WIDTH_DP * density(layout) / layout.width());
    }

    static float normalScale(DisplayLayout layout) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        return Math.min(NORMAL_SCALE, Math.min(
                NORMAL_MAX_WIDTH_DP * density(layout) / layout.width(),
                NORMAL_MAX_HEIGHT * stable.height() / layout.height()));
    }

    static int miniWidth(DisplayLayout layout) {
        return Math.round(layout.width() * miniScale(layout));
    }

    static boolean isMini(Rect bounds, DisplayLayout layout) {
        return !bounds.isEmpty() && bounds.width() <= miniWidth(layout) * MINI_SNAP;
    }

    /**
     * The {@code index}th parking spot for a small window, filling rows from the top right
     * corner leftwards; null once the screen is full.
     */
    static Rect miniSlot(DisplayLayout layout, int index) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final int m = margin(layout);
        final float scale = miniScale(layout);
        final int w = Math.round(layout.width() * scale);
        final int h = Math.round(layout.height() * scale);
        final int columns = Math.max(1, (stable.width() - m) / (w + m));
        final int row = index / columns;
        final int column = index % columns;
        final int right = stable.right - m - column * (w + m);
        final int top = stable.top + m + row * (h + m);
        if (top + h > stable.bottom) return null;
        return new Rect(right - w, top, right, top + h);
    }

    /** The first parking spot no other window covers. */
    static Rect freeMiniSlot(DisplayLayout layout, List<Rect> others) {
        for (int i = 0; ; i++) {
            final Rect slot = miniSlot(layout, i);
            if (slot == null) return miniSlot(layout, 0);
            boolean free = true;
            for (Rect other : others) {
                if (Rect.intersects(slot, other)) {
                    free = false;
                    break;
                }
            }
            if (free) return slot;
        }
    }

    /**
     * The windows to send to the edge bubble so a new one fits under {@code max}: the ones
     * used longest ago first, by {@code order} (oldest first; unknown ids count as oldest).
     */
    static List<Integer> toMinimize(List<Integer> visible, List<Integer> order, int max) {
        final ArrayList<Integer> left = new ArrayList<>(visible);
        final ArrayList<Integer> out = new ArrayList<>();
        while (!left.isEmpty() && left.size() >= max) {
            Integer oldest = left.get(0);
            for (Integer id : left) {
                if (order.indexOf(id) < order.indexOf(oldest)) oldest = id;
            }
            left.remove(oldest);
            out.add(oldest);
        }
        return out;
    }

    /** The floating window a split screen app becomes, level with its pane. */
    public static Rect floatFromSplit(DisplayLayout layout, Rect pane) {
        return normalRect(layout, pane);
    }

    /** The normal size window, level with {@code from}, centred and kept on screen. */
    static Rect normalRect(DisplayLayout layout, Rect from) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final float scale = normalScale(layout);
        final int w = Math.round(layout.width() * scale);
        final int h = Math.round(layout.height() * scale);
        final int m = margin(layout);
        int left = stable.centerX() - w / 2;
        int top = from.top;
        left = Math.max(stable.left + m, Math.min(stable.right - m - w, left));
        top = Math.max(stable.top + m, Math.min(stable.bottom - m - h, top));
        return new Rect(left, top, left + w, top + h);
    }
}
