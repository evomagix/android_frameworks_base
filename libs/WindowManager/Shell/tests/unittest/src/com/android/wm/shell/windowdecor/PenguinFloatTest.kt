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

package com.android.wm.shell.windowdecor

import android.content.res.Configuration
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import com.android.wm.shell.common.DisplayLayout
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when` as whenever

/** Layout, limits, swipe and menu rules of the ColorOS style floating windows. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class PenguinFloatTest {

    private fun layout(width: Int, height: Int, dpi: Int, stable: Rect): DisplayLayout {
        val layout = mock(DisplayLayout::class.java)
        whenever(layout.width()).thenReturn(width)
        whenever(layout.height()).thenReturn(height)
        whenever(layout.densityDpi()).thenReturn(dpi)
        doAnswer { (it.arguments[0] as Rect).set(stable); null }
            .`when`(layout).getStableBounds(any())
        return layout
    }

    // OP13: 1440x3168 at 504 dpi, status bar 150px, nav bar 168px.
    private val phoneStable = Rect(0, 150, 1440, 3000)
    private val phone = layout(1440, 3168, 504, phoneStable)
    private val phoneLand = layout(3168, 1440, 504, Rect(0, 150, 3000, 1440))
    // Pad 2 style tablet in landscape.
    private val tabletStable = Rect(0, 80, 3000, 2040)
    private val tablet = layout(3000, 2120, 420, tabletStable)

    private fun contextWithSw(sw: Int) =
        InstrumentationRegistry.getInstrumentation().targetContext.createConfigurationContext(
            Configuration().apply { smallestScreenWidthDp = sw })

    // ---- How many windows stay open ----

    @Test
    fun maxActive_phoneKeepsTwo() {
        assertThat(PenguinFloatLayout.maxActive(contextWithSw(411))).isEqualTo(2)
    }

    @Test
    fun maxActive_tabletKeepsSix() {
        assertThat(PenguinFloatLayout.maxActive(contextWithSw(800))).isEqualTo(6)
        assertThat(PenguinFloatLayout.maxActive(contextWithSw(600))).isEqualTo(6)
    }

    @Test
    fun toMinimize_roomLeft_nothingMinimized() {
        assertThat(PenguinFloatLayout.toMinimize(listOf(5), listOf(5), 2)).isEmpty()
        assertThat(PenguinFloatLayout.toMinimize(listOf(), listOf(), 2)).isEmpty()
    }

    @Test
    fun toMinimize_phoneFull_oldestGoesToEdge() {
        // 7 was used before 5: opening a third window minimizes 7.
        assertThat(PenguinFloatLayout.toMinimize(listOf(5, 7), listOf(7, 5), 2))
            .containsExactly(7)
    }

    @Test
    fun toMinimize_overLimit_minimizesDownToOneFree() {
        assertThat(PenguinFloatLayout.toMinimize(listOf(1, 2, 3), listOf(3, 1, 2), 2))
            .containsExactly(3, 1).inOrder()
    }

    @Test
    fun toMinimize_tablet_sixthIsKeptUntilSeventh() {
        val five = listOf(1, 2, 3, 4, 5)
        assertThat(PenguinFloatLayout.toMinimize(five, five, 6)).isEmpty()
        val six = listOf(1, 2, 3, 4, 5, 6)
        assertThat(PenguinFloatLayout.toMinimize(six, listOf(4, 1, 2, 3, 5, 6), 6))
            .containsExactly(4)
    }

    @Test
    fun toMinimize_unknownOrderCountsAsOldest() {
        assertThat(PenguinFloatLayout.toMinimize(listOf(5, 9), listOf(5), 2))
            .containsExactly(9)
    }

    // ---- Small windows parked top right ----

    @Test
    fun miniSlot_firstIsTopRightInsideMargin() {
        val slot = PenguinFloatLayout.miniSlot(phone, 0)!!
        val margin = PenguinFloatLayout.margin(phone)
        assertThat(slot.right).isEqualTo(phoneStable.right - margin)
        assertThat(slot.top).isEqualTo(phoneStable.top + margin)
        assertThat(slot.width()).isEqualTo(PenguinFloatLayout.miniWidth(phone))
    }

    @Test
    fun miniSlot_keepsDisplayAspect() {
        for (l in listOf(phone, phoneLand, tablet)) {
            val slot = PenguinFloatLayout.miniSlot(l, 0)!!
            val ratio = slot.height().toFloat() / slot.width()
            val display = l.height().toFloat() / l.width()
            assertThat(abs(ratio - display)).isLessThan(0.01f)
        }
    }

    @Test
    fun miniSlot_fillsLeftwardsThenNextRow() {
        val first = PenguinFloatLayout.miniSlot(phone, 0)!!
        val second = PenguinFloatLayout.miniSlot(phone, 1)!!
        assertThat(second.top).isEqualTo(first.top)
        assertThat(second.right).isLessThan(first.left)
        val columns = (phoneStable.width() - PenguinFloatLayout.margin(phone)) /
            (first.width() + PenguinFloatLayout.margin(phone))
        val nextRow = PenguinFloatLayout.miniSlot(phone, columns)!!
        assertThat(nextRow.right).isEqualTo(first.right)
        assertThat(nextRow.top).isGreaterThan(first.bottom)
    }

    @Test
    fun miniSlot_nullOnceScreenIsFull() {
        var i = 0
        while (PenguinFloatLayout.miniSlot(phone, i) != null) {
            assertThat(phoneStable.contains(PenguinFloatLayout.miniSlot(phone, i))).isTrue()
            i++
        }
        assertThat(i).isGreaterThan(1)
        assertThat(PenguinFloatLayout.miniSlot(phone, i)).isNull()
    }

    @Test
    fun miniSlot_tabletFitsSixWithoutOverlap() {
        val slots = (0 until 6).map { PenguinFloatLayout.miniSlot(tablet, it)!! }
        for (a in slots.indices) for (b in slots.indices) {
            if (a != b) assertThat(Rect.intersects(slots[a], slots[b])).isFalse()
        }
        slots.forEach { assertThat(tabletStable.contains(it)).isTrue() }
    }

    @Test
    fun miniSlot_landscapePhoneStaysOnScreen() {
        val slot = PenguinFloatLayout.miniSlot(phoneLand, 0)!!
        assertThat(Rect(0, 150, 3000, 1440).contains(slot)).isTrue()
    }

    @Test
    fun freeMiniSlot_emptyScreen_takesCorner() {
        assertThat(PenguinFloatLayout.freeMiniSlot(phone, listOf()))
            .isEqualTo(PenguinFloatLayout.miniSlot(phone, 0))
    }

    @Test
    fun freeMiniSlot_secondWindowGoesBesideFirst() {
        val first = PenguinFloatLayout.miniSlot(phone, 0)!!
        assertThat(PenguinFloatLayout.freeMiniSlot(phone, listOf(first)))
            .isEqualTo(PenguinFloatLayout.miniSlot(phone, 1))
    }

    @Test
    fun freeMiniSlot_largeWindowCoveringCorner_isSkipped() {
        // Covers the first two spots of the top row only.
        val big = Rect(600, 200, 1400, 1100)
        val slot = PenguinFloatLayout.freeMiniSlot(phone, listOf(big))
        assertThat(Rect.intersects(slot, big)).isFalse()
        assertThat(slot).isEqualTo(PenguinFloatLayout.miniSlot(phone, 2))
    }

    @Test
    fun freeMiniSlot_allCovered_fallsBackToCorner() {
        assertThat(PenguinFloatLayout.freeMiniSlot(phone, listOf(Rect(phoneStable))))
            .isEqualTo(PenguinFloatLayout.miniSlot(phone, 0))
    }

    // ---- Small or not: shrinking past the threshold parks it ----

    @Test
    fun isMini_smallSizeAndSnapMargin() {
        val w = PenguinFloatLayout.miniWidth(phone)
        assertThat(PenguinFloatLayout.isMini(Rect(0, 0, w, w * 2), phone)).isTrue()
        assertThat(PenguinFloatLayout.isMini(Rect(0, 0, (w * 1.29f).toInt(), 10), phone))
            .isTrue()
        assertThat(PenguinFloatLayout.isMini(Rect(0, 0, (w * 1.4f).toInt(), 10), phone))
            .isFalse()
        assertThat(PenguinFloatLayout.isMini(Rect(), phone)).isFalse()
    }

    @Test
    fun isMini_normalWindowIsNot() {
        val normal = PenguinFloatLayout.normalRect(phone, PenguinFloatLayout.miniSlot(phone, 0))
        assertThat(PenguinFloatLayout.isMini(normal, phone)).isFalse()
    }

    // ---- Tap a small window: it opens to the normal size ----

    @Test
    fun normalRect_centredLevelAndOnScreen() {
        for (l in listOf(phone, phoneLand, tablet)) {
            val stable = Rect().also { l.getStableBounds(it) }
            val mini = PenguinFloatLayout.miniSlot(l, 0)!!
            val r = PenguinFloatLayout.normalRect(l, mini)
            val margin = PenguinFloatLayout.margin(l)
            assertThat(r.left).isAtLeast(stable.left + margin)
            assertThat(r.right).isAtMost(stable.right - margin)
            assertThat(r.top).isAtLeast(stable.top + margin)
            assertThat(r.bottom).isAtMost(stable.bottom - margin)
            assertThat(abs(r.centerX() - stable.centerX())).isAtMost(1)
            val ratio = r.height().toFloat() / r.width()
            assertThat(abs(ratio - l.height().toFloat() / l.width())).isLessThan(0.01f)
        }
    }

    @Test
    fun normalRect_phoneIsLargeLikeCos() {
        val r = PenguinFloatLayout.normalRect(phone, PenguinFloatLayout.miniSlot(phone, 0))
        assertThat(r.width().toFloat() / phone.width()).isAtLeast(0.7f)
        assertThat(r.width().toFloat() / phone.width()).isAtMost(0.8f)
        assertThat(r.top).isEqualTo(PenguinFloatLayout.miniSlot(phone, 0)!!.top)
    }

    @Test
    fun normalRect_lowWindowIsPulledUpOnScreen() {
        val low = Rect(100, 2800, 500, 3100)
        val r = PenguinFloatLayout.normalRect(phone, low)
        assertThat(r.bottom).isAtMost(phoneStable.bottom - PenguinFloatLayout.margin(phone))
    }

    // ---- Swipe up on the bottom bar closes ----

    private val density = 3.15f

    @Test
    fun swipe_pastFifthOfHeight_closes() {
        assertThat(PenguinFloatPositioner.swipeCloses(-250f, 0f, 1000, density)).isTrue()
    }

    @Test
    fun swipe_shortSlowDrag_springsBack() {
        assertThat(PenguinFloatPositioner.swipeCloses(-150f, -200f, 1000, density)).isFalse()
    }

    @Test
    fun swipe_flingUp_closes() {
        assertThat(PenguinFloatPositioner.swipeCloses(-100f, -4000f, 1000, density)).isTrue()
    }

    @Test
    fun swipe_flingWithTinyMovement_doesNotClose() {
        assertThat(PenguinFloatPositioner.swipeCloses(-20f, -4000f, 1000, density)).isFalse()
    }

    @Test
    fun swipe_downwards_neverCloses() {
        assertThat(PenguinFloatPositioner.swipeCloses(400f, 3000f, 1000, density)).isFalse()
    }

    // ---- Menus ----

    @Test
    fun menu_twoFloatsNoFullscreenApp_hasNoSwap() {
        assertThat(PenguinFloatMenu.actions(false, false))
            .doesNotContain(PenguinFloatMenu.ACTION_SWAP)
        assertThat(PenguinFloatMenu.actions(false, false)).containsExactly(
            PenguinFloatMenu.ACTION_FULLSCREEN, PenguinFloatMenu.ACTION_SPLIT,
            PenguinFloatMenu.ACTION_MINIMIZE, PenguinFloatMenu.ACTION_CLOSE).inOrder()
    }

    @Test
    fun menu_fullscreenAppBehind_offersSwapLast() {
        val actions = PenguinFloatMenu.actions(false, true)
        assertThat(actions.last()).isEqualTo(PenguinFloatMenu.ACTION_SWAP)
        assertThat(actions).hasSize(5)
    }

    @Test
    fun menu_splitDivider_swapsOrSavesGroup() {
        for (canSwap in listOf(false, true)) {
            assertThat(PenguinFloatMenu.actions(true, canSwap)).containsExactly(
                PenguinFloatMenu.ACTION_SWAP, PenguinFloatMenu.ACTION_SAVE_GROUP).inOrder()
        }
    }

    @Test
    fun splitFloat_bottomPane_staysOnScreenAtNormalSize() {
        val stable = Rect(0, 120, 1440, 3048)
        val l = layout(1440, 3168, 560, stable)
        val pane = Rect(0, 1600, 1440, 3168)
        val r = PenguinFloatLayout.floatFromSplit(l, pane)
        assertThat(stable.contains(r)).isTrue()
        assertThat(r.width()).isEqualTo(PenguinFloatLayout.normalRect(l, pane).width())
    }
}
