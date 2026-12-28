/*
 * SPDX-FileCopyrightText: 2026 m89wppy (BlueOS)
 * SPDX-License-Identifier: Apache-2.0
 *
 * Part of BlueOS by m89wppy: https://github.com/m89wppy/BlueOS
 * Reusing this code (as it is, changed or renamed)? Keep this notice, copy NOTICE and say
 * "based on BlueOS by m89wppy" with the link in your project's description. See LICENSE.
 */

package com.android.systemui.axdynamicbar.ui

import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.view.animation.PathInterpolator
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Coordinates AxDynamicBar expansion/active state with StatusBar views:
 * - Smoothly fades the status bar under an expanded island / alert card (transitionAlpha)
 * - Signals NotificationIconContainer & StatusIconContainer to tighten icon spacing beside
 *   an active compact pill so more icons fit before collapsing into a dot.
 */
object AxDynamicBarStatusBarBridge {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val coverListeners = CopyOnWriteArraySet<Runnable>()
    private val layoutListeners = CopyOnWriteArraySet<Runnable>()

    @Volatile private var chipActive: Boolean = false
    @Volatile private var coverAlpha: Float = 1f
    private var alphaAnim: ValueAnimator? = null
    private var targetAlpha: Float = 1f

    @JvmStatic
    fun isChipActive(): Boolean = chipActive

    @JvmStatic
    fun getStatusBarAlpha(): Float = coverAlpha

    @JvmStatic
    fun addStatusBarCoverListener(listener: Runnable) {
        coverListeners.add(listener)
    }

    @JvmStatic
    fun removeStatusBarCoverListener(listener: Runnable) {
        coverListeners.remove(listener)
    }

    @JvmStatic
    fun addStatusBarLayoutListener(listener: Runnable) {
        layoutListeners.add(listener)
    }

    @JvmStatic
    fun removeStatusBarLayoutListener(listener: Runnable) {
        layoutListeners.remove(listener)
    }

    fun setChipActive(active: Boolean) {
        if (chipActive == active) return
        chipActive = active
        mainHandler.post {
            for (l in layoutListeners) l.run()
        }
    }

    fun setOverlayExpanded(expanded: Boolean) {
        val next = if (expanded) 0f else 1f
        if (next == targetAlpha) return
        targetAlpha = next
        mainHandler.post {
            alphaAnim?.cancel()
            alphaAnim = ValueAnimator.ofFloat(coverAlpha, targetAlpha).apply {
                duration = if (expanded) 160L else 220L
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener {
                    coverAlpha = it.animatedValue as Float
                    for (l in coverListeners) l.run()
                }
                start()
            }
        }
    }
}
