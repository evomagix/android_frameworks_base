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

package com.android.wm.shell.splitscreen

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.wm.shell.common.split.SplitLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Expand and handle space rules of the ColorOS style split screen panes. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class PenguinSplitTest {

    private val span = 3168
    private val middle = 1560
    private val SCREEN = Rect(0, 0, 1440, 3168)
    private val LAND = Rect(0, 0, 3168, 1440)

    @Test
    fun expand_onlyMiddleTarget_topGetsTwoThirds() {
        assertThat(SplitLayout.expandPosition(middle, middle, span, true))
            .isEqualTo(middle + span / 6)
    }

    @Test
    fun expand_onlyMiddleTarget_bottomGetsTwoThirds() {
        assertThat(SplitLayout.expandPosition(middle, middle, span, false))
            .isEqualTo(middle - span / 6)
    }

    @Test
    fun expand_usesLargerSnapTargetWhenThereIsOne() {
        assertThat(SplitLayout.expandPosition(middle, 2100, span, true)).isEqualTo(2100)
    }

    @Test
    fun expanded_topPaneLarger_offersShrink() {
        val top = Rect(0, 0, 1440, 2100)
        val bottom = Rect(0, 2148, 1440, 3168)
        assertThat(PenguinSplitPanes.isExpanded(top, bottom, SCREEN, 76)).isTrue()
        assertThat(PenguinSplitPanes.isExpanded(bottom, top, SCREEN, 76)).isFalse()
    }

    @Test
    fun expanded_evenSplit_offersExpandToBoth() {
        val top = Rect(0, 0, 1440, 1560)
        val bottom = Rect(0, 1608, 1440, 3168)
        assertThat(PenguinSplitPanes.isExpanded(top, bottom, SCREEN, 76)).isFalse()
        assertThat(PenguinSplitPanes.isExpanded(bottom, top, SCREEN, 76)).isFalse()
    }

    @Test
    fun expanded_leftRightPanes_compareWidths() {
        val left = Rect(0, 0, 2100, 1440)
        val right = Rect(2148, 0, 3168, 1440)
        assertThat(PenguinSplitPanes.isExpanded(left, right, LAND, 76)).isTrue()
        assertThat(PenguinSplitPanes.isExpanded(right, left, LAND, 76)).isFalse()
    }

    @Test
    fun expanded_shrunkPaneOffScreen_comparesVisibleParts() {
        // Expand keeps both stages 2676 px tall and pushes the other one off the top.
        val top = Rect(0, -2216, 1440, 460)
        val bottom = Rect(0, 492, 1440, 3168)
        assertThat(PenguinSplitPanes.isExpanded(bottom, top, SCREEN, 76)).isTrue()
        assertThat(PenguinSplitPanes.isExpanded(top, bottom, SCREEN, 76)).isFalse()
    }

    @Test
    fun topInset_paneAtTop_coversStatusBar() {
        assertThat(PenguinSplitPanes.topInset(120, 0)).isEqualTo(120)
    }

    @Test
    fun topInset_lowerPane_hasNone() {
        assertThat(PenguinSplitPanes.topInset(120, 1600)).isEqualTo(0)
    }

    @Test
    fun topInset_leftRightPanes_bothCoverStatusBar() {
        assertThat(PenguinSplitPanes.topInset(84, 0)).isEqualTo(84)
    }
}
