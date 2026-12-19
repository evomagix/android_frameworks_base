/*
 * SPDX-FileCopyrightText: CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package org.custom.clocks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import com.android.internal.annotations.Keep
import com.android.systemui.plugins.annotations.Requires
import com.android.systemui.plugins.keyguard.ui.clocks.AxisType
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAxisStyle
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFontAxis
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFontAxis.Companion.merge
import com.android.systemui.plugins.keyguard.ui.clocks.ClockMessageBuffers
import com.android.systemui.plugins.keyguard.ui.clocks.ClockMetadata
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPickerConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockProviderPlugin
import com.android.systemui.plugins.keyguard.ui.clocks.ClockSettings

/** Clock ids, defaults and the sliders/toggles each one gets in Wallpaper & style. */
object DriftClocks {
    const val TALL = "CUSTOM_TALL"
    const val GLASS = "CUSTOM_GLASS"
    const val FLOW = "CUSTOM_FLOW"
    const val ANALOG = "CUSTOM_ANALOG"
    const val NEON = "CUSTOM_NEON"
    const val EDITORIAL = "CUSTOM_EDITORIAL"
    const val PILL = "CUSTOM_PILL"
    const val SPLIT = "CUSTOM_SPLIT"
    const val MONO = "CUSTOM_MONO"

    val ALL = listOf(TALL, GLASS, FLOW, ANALOG, NEON, EDITORIAL, PILL, SPLIT, MONO)

    fun defaults(id: String): DriftStyle = when (id) {
        TALL -> DriftStyle(
            mode = DriftMode.DIGITAL,
            weight = 650f,
            width = 40f,
            height = 130f,
            stacked = true,
            twoTone = true,
        )
        GLASS -> DriftStyle(
            mode = DriftMode.DIGITAL,
            weight = 800f,
            width = 100f,
            height = 100f,
            glass = true,
            date = true,
            align = 1f,
        )
        ANALOG -> DriftStyle(
            mode = DriftMode.ANALOG,
            twoTone = true,
            date = true,
            align = 1f,
        )
        NEON -> DriftStyle(
            mode = DriftMode.NEON,
            weight = 700f,
            width = 80f,
            height = 115f,
            stacked = true,
            outline = true,
            twoTone = true,
            align = 1f,
        )
        EDITORIAL -> DriftStyle(
            mode = DriftMode.EDITORIAL,
            weight = 400f,
            width = 100f,
            height = 115f,
            twoTone = true,
            date = true,
            align = 1f,
        )
        PILL -> DriftStyle(
            mode = DriftMode.PILL,
            weight = 800f,
            width = 95f,
            height = 100f,
            date = true,
            align = 1f,
        )
        SPLIT -> DriftStyle(
            mode = DriftMode.SPLIT,
            weight = 850f,
            width = 85f,
            height = 110f,
            stacked = true,
            twoTone = true,
            date = true,
            align = 0f,
        )
        MONO -> DriftStyle(
            mode = DriftMode.MONO,
            weight = 700f,
            width = 95f,
            height = 105f,
            date = true,
            align = 1f,
        )
        else -> DriftStyle(
            mode = DriftMode.DIGITAL,
            weight = 900f,
            width = 120f,
            height = 100f,
            line = true,
            date = true,
        )
    }

    fun styleFor(id: String, axes: ClockAxisStyle): DriftStyle {
        val d = defaults(id)
        fun f(k: String, def: Float) = axes[k] ?: def
        fun b(k: String, def: Boolean) = (axes[k] ?: if (def) 1f else 0f) >= 0.5f
        return DriftStyle(
            mode = d.mode,
            weight = f("wght", d.weight),
            width = f("wdth", d.width),
            height = f("tall", d.height),
            slant = f("slnt", d.slant),
            twoTone = b("twotone", d.twoTone),
            outline = b("outline", d.outline),
            stacked = b("stack", d.stacked),
            glass = b("glass", d.glass),
            align = f("align", d.align),
            date = b("date", d.date),
            line = b("line", d.line),
        )
    }

    fun axes(ctx: Context, id: String): List<ClockFontAxis> {
        val d = defaults(id)
        fun s(r: Int) = ctx.getString(r)
        fun bool(v: Boolean) = if (v) 1f else 0f
        if (d.mode == DriftMode.ANALOG) {
            return listOf(
                ClockFontAxis("twotone", AxisType.Boolean, 1f, 0f, bool(d.twoTone), s(R.string.ax_twotone), s(R.string.ax_twotone_desc)),
                ClockFontAxis("date", AxisType.Boolean, 1f, 0f, bool(d.date), s(R.string.ax_date), s(R.string.ax_date_desc)),
            )
        }
        return listOf(
            ClockFontAxis("wght", AxisType.Float, 1000f, 100f, d.weight, s(R.string.ax_weight), s(R.string.ax_weight_desc)),
            ClockFontAxis("wdth", AxisType.Float, 151f, 25f, d.width, s(R.string.ax_width), s(R.string.ax_width_desc)),
            ClockFontAxis("tall", AxisType.Float, 200f, 100f, d.height, s(R.string.ax_height), s(R.string.ax_height_desc)),
            ClockFontAxis("slnt", AxisType.Float, 12f, 0f, d.slant, s(R.string.ax_slant), s(R.string.ax_slant_desc)),
            ClockFontAxis("align", AxisType.Float, 2f, 0f, d.align, s(R.string.ax_align), s(R.string.ax_align_desc)),
            ClockFontAxis("stack", AxisType.Boolean, 1f, 0f, bool(d.stacked), s(R.string.ax_stack), s(R.string.ax_stack_desc)),
            ClockFontAxis("twotone", AxisType.Boolean, 1f, 0f, bool(d.twoTone), s(R.string.ax_twotone), s(R.string.ax_twotone_desc)),
            ClockFontAxis("outline", AxisType.Boolean, 1f, 0f, bool(d.outline), s(R.string.ax_outline), s(R.string.ax_outline_desc)),
            ClockFontAxis("glass", AxisType.Boolean, 1f, 0f, bool(d.glass), s(R.string.ax_glass), s(R.string.ax_glass_desc)),
            ClockFontAxis("date", AxisType.Boolean, 1f, 0f, bool(d.date), s(R.string.ax_date), s(R.string.ax_date_desc)),
            ClockFontAxis("line", AxisType.Boolean, 1f, 0f, bool(d.line), s(R.string.ax_line), s(R.string.ax_line_desc)),
        )
    }

    fun name(ctx: Context, id: String) = ctx.getString(when (id) {
        TALL -> R.string.dv_tall_name
        GLASS -> R.string.dv_glass_name
        ANALOG -> R.string.dv_analog_name
        NEON -> R.string.dv_neon_name
        EDITORIAL -> R.string.dv_editorial_name
        PILL -> R.string.dv_pill_name
        SPLIT -> R.string.dv_split_name
        MONO -> R.string.dv_mono_name
        else -> R.string.dv_flow_name
    })

    fun desc(ctx: Context, id: String) = ctx.getString(when (id) {
        TALL -> R.string.dv_tall_desc
        GLASS -> R.string.dv_glass_desc
        ANALOG -> R.string.dv_analog_desc
        NEON -> R.string.dv_neon_desc
        EDITORIAL -> R.string.dv_editorial_desc
        PILL -> R.string.dv_pill_desc
        SPLIT -> R.string.dv_split_desc
        MONO -> R.string.dv_mono_desc
        else -> R.string.dv_flow_desc
    })
}

@Keep // entry point SystemUI loads; must not be stripped
@Requires(target = ClockProviderPlugin::class, version = ClockProviderPlugin.VERSION)
class DriftClockProvider : ClockProviderPlugin {
    private lateinit var hostCtx: Context
    private lateinit var pluginCtx: Context

    override fun onCreate(hostCtx: Context, pluginCtx: Context) {
        this.hostCtx = hostCtx
        this.pluginCtx = pluginCtx
    }

    override fun initialize(buffers: ClockMessageBuffers?) {}

    override fun getClocks(): List<ClockMetadata> = DriftClocks.ALL.map { ClockMetadata(it) }

    override fun createClock(ctx: Context, settings: ClockSettings): ClockController {
        val id = settings.clockId ?: DriftClocks.TALL
        require(id in DriftClocks.ALL) { "$id unsupported by Custom clocks" }
        return DriftClockController(ctx, pluginCtx, settings, id)
    }

    override fun getClockPickerConfig(settings: ClockSettings): ClockPickerConfig {
        val id = settings.clockId ?: DriftClocks.TALL
        require(id in DriftClocks.ALL) { "$id unsupported by Custom clocks" }
        return ClockPickerConfig(
            id,
            DriftClocks.name(pluginCtx, id),
            DriftClocks.desc(pluginCtx, id),
            thumbnail(id),
            isReactiveToTone = true,
            axes = DriftClocks.axes(pluginCtx, id).merge(settings.axes),
            presetConfig = null,
        )
    }

    /** Thumbnail = the clock itself, drawn small. */
    private fun thumbnail(id: String): BitmapDrawable {
        val v = DriftClockView(pluginCtx, isLarge = true)
        v.style = DriftClocks.defaults(id)
        v.mainColor = Color.WHITE
        v.accentColor = pluginCtx.getColor(android.R.color.system_accent1_200)
        v.baseSizePx = 120f
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(spec, spec)
        val w = v.measuredWidth.coerceAtLeast(1)
        val h = v.measuredHeight.coerceAtLeast(1)
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return BitmapDrawable(pluginCtx.resources, bmp)
    }
}
