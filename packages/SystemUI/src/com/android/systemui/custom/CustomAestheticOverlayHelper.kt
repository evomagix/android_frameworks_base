/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.custom

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.constraintlayout.helper.widget.Flow
import androidx.constraintlayout.widget.ConstraintLayout
import com.android.systemui.res.R
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reusable aesthetic overlay helper for CustomOS:
 * - #2 Power Menu Studio (custom_power_menu_style: 0=Classic, 1=Glass Cards, 2=Radial / Side Pill)
 * - #3 Frosted Glass Edge (custom_frosted_glass_edge, default 1): sleek translucent surface
 *   with a crisp 1px top specular glass border for Volume Dialog and Power Menu containers.
 */
object CustomAestheticOverlayHelper {

    const val KEY_POWER_MENU_STYLE = "custom_power_menu_style"
    const val KEY_FROSTED_GLASS_EDGE = "custom_frosted_glass_edge"

    const val POWER_MENU_CLASSIC = 0
    const val POWER_MENU_GLASS_CARDS = 1
    const val POWER_MENU_RADIAL = 2

    @JvmStatic
    fun isFrostedGlassEdgeEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_FROSTED_GLASS_EDGE,
                1,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(true)
    }

    @JvmStatic
    fun getPowerMenuStyle(context: Context): Int {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_POWER_MENU_STYLE,
                POWER_MENU_CLASSIC,
                UserHandle.USER_CURRENT,
            ).coerceIn(POWER_MENU_CLASSIC, POWER_MENU_RADIAL)
        }.getOrDefault(POWER_MENU_CLASSIC)
    }

    @JvmStatic
    @JvmOverloads
    fun applyFrostedGlassEdge(
        context: Context,
        view: View?,
        cornerRadiusDp: Float = 28f,
    ) {
        if (view == null || !isFrostedGlassEdgeEnabled(context)) return
        val density = context.resources.displayMetrics.density
        val radiusPx = cornerRadiusDp * density
        view.background = buildFrostedGlassDrawable(context, radiusPx, elevated = false)
        view.clipToOutline = true
    }

    @JvmStatic
    fun stylePowerMenuDialog(context: Context, rootView: View?) {
        if (rootView == null) return
        val listView = rootView.findViewById<ViewGroup>(android.R.id.list) ?: return
        val flow = rootView.findViewById<Flow>(R.id.list_flow)
        val density = context.resources.displayMetrics.density
        val style = getPowerMenuStyle(context)
        val frostedEdge = isFrostedGlassEdgeEnabled(context)

        when (style) {
            POWER_MENU_CLASSIC -> {
                if (frostedEdge) {
                    applyFrostedGlassEdge(context, listView, 32f)
                }
            }

            POWER_MENU_GLASS_CARDS -> {
                val padPx = (16f * density).roundToInt()
                listView.setPadding(padPx, padPx, padPx, padPx)
                if (frostedEdge) {
                    applyFrostedGlassEdge(context, listView, 32f)
                } else {
                    listView.background = buildFrostedGlassDrawable(context, 32f * density, elevated = false)
                    listView.clipToOutline = true
                }
                flow?.let {
                    it.setMaxElementsWrap(2)
                    val gapPx = (12f * density).roundToInt()
                    it.setHorizontalGap(gapPx)
                    it.setVerticalGap(gapPx)
                }
                val cardRadiusPx = 24f * density
                val cardPadH = (16f * density).roundToInt()
                val cardPadV = (14f * density).roundToInt()
                for (i in 0 until listView.childCount) {
                    val child = listView.getChildAt(i) ?: continue
                    if (child is Flow || child.id == R.id.list_flow) continue
                    child.background = buildFrostedGlassDrawable(context, cardRadiusPx, elevated = true)
                    child.clipToOutline = true
                    child.elevation = 4f * density
                    child.setPadding(cardPadH, cardPadV, cardPadH, cardPadV)
                }
            }

            POWER_MENU_RADIAL -> {
                // Align container near the right power-button edge as a compact vertical side pill
                val lp = rootView.layoutParams
                val edgeMarginPx = (12f * density).roundToInt()
                when (lp) {
                    is ConstraintLayout.LayoutParams -> {
                        lp.horizontalBias = 0.96f
                        lp.verticalBias = 0.38f
                        lp.marginEnd = edgeMarginPx
                        rootView.layoutParams = lp
                    }
                    is FrameLayout.LayoutParams -> {
                        lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        lp.marginEnd = edgeMarginPx
                        rootView.layoutParams = lp
                    }
                    is LinearLayout.LayoutParams -> {
                        lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        lp.marginEnd = edgeMarginPx
                        rootView.layoutParams = lp
                    }
                }
                val padH = (10f * density).roundToInt()
                val padV = (14f * density).roundToInt()
                listView.setPadding(padH, padV, padH, padV)
                listView.background = buildFrostedGlassDrawable(context, 36f * density, elevated = false)
                listView.clipToOutline = true

                flow?.let {
                    it.setMaxElementsWrap(1)
                    val gapPx = (8f * density).roundToInt()
                    it.setHorizontalGap(gapPx)
                    it.setVerticalGap(gapPx)
                }

                val pillRadiusPx = 999f * density
                val btnPadH = (14f * density).roundToInt()
                val btnPadV = (10f * density).roundToInt()
                for (i in 0 until listView.childCount) {
                    val child = listView.getChildAt(i) ?: continue
                    if (child is Flow || child.id == R.id.list_flow) continue
                    child.background = buildFrostedGlassDrawable(context, pillRadiusPx, elevated = true)
                    child.clipToOutline = true
                    child.elevation = 3f * density
                    child.setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
                }
            }
        }
    }

    private fun buildFrostedGlassDrawable(
        context: Context,
        cornerRadiusPx: Float,
        elevated: Boolean,
    ): LayerDrawable {
        val isDark =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val density = context.resources.displayMetrics.density
        val strokePx = max(1, (1f * density).roundToInt())

        val baseSurface =
            context.getColor(
                when {
                    isDark && elevated -> android.R.color.system_neutral1_800
                    isDark -> android.R.color.system_neutral1_900
                    elevated -> android.R.color.system_neutral1_10
                    else -> android.R.color.system_neutral1_50
                }
            )
        val surfaceAlpha =
            when {
                isDark && elevated -> 196
                isDark -> 182
                elevated -> 222
                else -> 208
            }
        val surfaceColor = (baseSurface and 0x00FFFFFF) or (surfaceAlpha shl 24)
        val perimeterRimColor =
            if (isDark) {
                if (elevated) 0x36FFFFFF else 0x2AFFFFFF
            } else {
                if (elevated) 0x99FFFFFF.toInt() else 0x7AFFFFFF
            }

        val baseDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(surfaceColor)
                setStroke(strokePx, perimeterRimColor)
            }

        // Crisp 1px top specular glass highlight sheen
        val topHighlightStart = if (isDark) 0x4DFFFFFF else 0xAAFFFFFF.toInt()
        val topHighlightMid = if (isDark) 0x0DFFFFFF else 0x26FFFFFF
        val specularHighlight =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topHighlightStart, topHighlightMid, 0x00FFFFFF),
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = max(0f, cornerRadiusPx - strokePx)
            }

        return LayerDrawable(arrayOf(baseDrawable, specularHighlight)).apply {
            setLayerInset(1, strokePx, strokePx, strokePx, strokePx)
        }
    }
}
