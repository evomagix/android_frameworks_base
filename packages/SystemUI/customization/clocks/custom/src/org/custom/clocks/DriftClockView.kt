/*
 * SPDX-FileCopyrightText: CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package org.custom.clocks

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.View
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.sin

/** Visual render archetype for a CustomOS lock screen clock. */
enum class DriftMode {
    DIGITAL,
    ANALOG,
    NEON,
    EDITORIAL,
    PILL,
    SPLIT,
    MONO,
}

/** Every knob a Custom clock has. Values come from the Wallpaper & style sliders. */
data class DriftStyle(
    val mode: DriftMode = DriftMode.DIGITAL,
    val weight: Float = 700f,      // 100..1000
    val width: Float = 100f,       // 25..151 (percent)
    val height: Float = 100f,      // 100..200 (percent, vertical stretch)
    val slant: Float = 0f,         // 0..12 (degrees forward)
    val twoTone: Boolean = false,
    val outline: Boolean = false,
    val stacked: Boolean = false,
    val glass: Boolean = false,
    val align: Float = 0f,         // 0 = left, 1 = center, 2 = right
    val date: Boolean = false,
    val line: Boolean = false,
)

/**
 * Draws CustomOS lock screen clocks with Canvas so any combination of archetype, weight, width,
 * height, slant, two-tone, outline, stacked, glass, alignment, date and accent line works cleanly
 * across lockscreen, AOD and Wallpaper & style thumbnails.
 */
class DriftClockView(context: Context, private val isLarge: Boolean) : View(context) {

    var style = DriftStyle()
        set(v) { field = v; applyFont(); requestLayout(); invalidate() }

    var baseSizePx = 200f
        set(v) { field = v; requestLayout(); invalidate() }

    var mainColor = Color.WHITE
        set(v) { field = v; invalidate() }
    var accentColor = Color.WHITE
        set(v) { field = v; invalidate() }

    var dozing = 0f
        set(v) { field = v; invalidate() }

    var timeZone: TimeZone = TimeZone.getDefault()

    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x26FFFFFF
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val analogPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private val tempRect = RectF()
    private val pillRect1 = RectF()
    private val pillRect2 = RectF()
    private val wavePath = Path()
    private var cachedGlassW = -1
    private var cachedGlassH = -1

    private var hours = "12"
    private var minutes = "00"
    private var rawHour12 = 12
    private var rawMinute = 0
    private var dateText = ""
    private var variableFont = false

    init {
        applyFont()
        refreshTime()
    }

    private fun applyFont() {
        val w = style.weight.coerceIn(100f, 1000f)
        val wd = style.width.coerceIn(25f, 151f)
        variableFont = false
        when (style.mode) {
            DriftMode.EDITORIAL -> {
                timePaint.setFontVariationSettings(null)
                timePaint.typeface = Typeface.create(Typeface.SERIF, w.toInt(), false)
                datePaint.typeface = Typeface.create(Typeface.SERIF, 600, false)
            }
            DriftMode.MONO -> {
                timePaint.setFontVariationSettings(null)
                timePaint.typeface = Typeface.create(Typeface.MONOSPACE, w.toInt(), false)
                datePaint.typeface = Typeface.create(Typeface.MONOSPACE, 700, false)
            }
            else -> {
                val flex = File("/system/fonts/RobotoFlex-Regular.ttf")
                val base = if (flex.exists()) runCatching { Typeface.createFromFile(flex) }.getOrNull() else null
                timePaint.typeface = base ?: Typeface.create("sans-serif", Typeface.NORMAL)
                variableFont = base != null && timePaint.setFontVariationSettings("'wght' $w, 'wdth' $wd")
                if (!variableFont) {
                    timePaint.typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), w.toInt(), false)
                }
                datePaint.typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 700, false)
            }
        }
    }

    fun refreshTime() {
        val cal = Calendar.getInstance(timeZone)
        val h24 = DateFormat.is24HourFormat(context)
        val h = cal.get(if (h24) Calendar.HOUR_OF_DAY else Calendar.HOUR).let { if (!h24 && it == 0) 12 else it }
        rawHour12 = cal.get(Calendar.HOUR)
        rawMinute = cal.get(Calendar.MINUTE)
        hours = if (h24) "%02d".format(h) else h.toString()
        minutes = "%02d".format(rawMinute)
        dateText = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
            .apply { timeZone = this@DriftClockView.timeZone }
            .format(Date())
            .uppercase()
        contentDescription = "$hours:$minutes"
        requestLayout()
        invalidate()
    }

    private val isAnalogLarge get() = isLarge && style.mode == DriftMode.ANALOG
    private val isPillLarge get() = isLarge && style.mode == DriftMode.PILL
    private val isSplitLarge get() = isLarge && style.mode == DriftMode.SPLIT
    private val stacked get() = isLarge && (style.stacked || isSplitLarge)
    private val showDate get() = isLarge && style.date
    private val showGlass get() = isLarge && style.glass && dozing < 0.5f && !isAnalogLarge && !isPillLarge
    private val showLine get() = isLarge && style.line && !isAnalogLarge && !isPillLarge && !isSplitLarge

    /** Shrinks the clock so it always fits the space it's given (no clipping, no overlap). */
    private var fit = 1f

    private fun textSize(): Float = baseSizePx * fit
    private fun vScale(): Float = style.height.coerceIn(100f, 200f) / 100f
    private fun hScale(): Float = if (variableFont) 1f else style.width.coerceIn(25f, 151f) / 100f
    private fun pad(): Float = if (showGlass) textSize() * 0.22f else 0f

    private fun lines(): List<Pair<String, Boolean>> =
        if (stacked) listOf(hours to true, minutes to false)
        else listOf("$hours:$minutes" to true)

    private fun lineHeight(): Float = textSize() * 0.80f * vScale()

    private fun neededSize(): Pair<Float, Float> {
        val ts = textSize()
        if (isAnalogLarge) {
            val dial = ts * 2.15f
            val extraDate = if (showDate) ts * 0.34f else 0f
            return dial to (dial + extraDate)
        }
        timePaint.textSize = ts
        timePaint.textScaleX = hScale()
        if (isPillLarge) {
            val pillPadX = ts * 0.26f
            val pillPadY = ts * 0.16f
            val gap = ts * 0.12f
            val w1 = timePaint.measureText(hours) + pillPadX * 2
            val w2 = timePaint.measureText(minutes) + pillPadX * 2
            val pillW = maxOf(w1, w2)
            val pillH = lineHeight() + pillPadY * 2
            val totalW = if (style.stacked) pillW else (pillW * 2 + gap)
            var totalH = if (style.stacked) (pillH * 2 + gap) else pillH
            if (showDate) totalH += ts * 0.34f
            return (totalW + 4f) to (totalH + 4f)
        }
        val textW = lines().maxOf { timePaint.measureText(it.first) } * 1.05f + ts * 0.25f * style.slant / 12f
        val splitLead = if (isSplitLarge) ts * 0.24f else 0f
        var h = lineHeight() * lines().size + (if (stacked) ts * 0.05f else 0f)
        if (showDate) h += ts * 0.32f
        if (showLine) h += ts * 0.16f
        val p = pad()
        return (textW + splitLead + p * 2) to (h + p * 2)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fit = 1f
        val (needW, needH) = neededSize()
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val screen = resources.displayMetrics
        val availW = if (wMode == MeasureSpec.UNSPECIFIED) screen.widthPixels * 0.9f
            else MeasureSpec.getSize(widthMeasureSpec).toFloat()
        var maxH = if (isLarge) screen.heightPixels * 0.30f else Float.MAX_VALUE
        if (hMode != MeasureSpec.UNSPECIFIED) maxH = minOf(maxH, MeasureSpec.getSize(heightMeasureSpec).toFloat())
        fit = minOf(1f, availW * 0.96f / needW, maxH / needH).coerceAtLeast(0.2f)
        val (w, h) = neededSize()
        setMeasuredDimension(resolveSize(w.toInt() + 2, widthMeasureSpec), resolveSize(h.toInt() + 2, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val ts = textSize()
        val ink = blend(mainColor, Color.WHITE, dozing)
        val accent = blend(accentColor, Color.WHITE, dozing)

        when {
            isAnalogLarge -> drawAnalogClock(canvas, ts, ink, accent)
            isPillLarge -> drawPillClock(canvas, ts, ink, accent)
            else -> drawDigitalClock(canvas, ts, ink, accent)
        }
    }

    private fun drawAnalogClock(canvas: Canvas, ts: Float, ink: Int, accent: Int) {
        val dialSize = minOf(width.toFloat(), if (showDate) height - ts * 0.34f else height.toFloat())
        val cx = width * 0.5f
        val cy = dialSize * 0.5f
        val radius = dialSize * 0.46f
        val inAod = dozing > 0.5f

        // Dial surface (translucent frosted fill when awake, pure stroke in AOD for burn-in safety)
        if (!inAod) {
            analogPaint.style = Paint.Style.FILL
            analogPaint.color = 0x4D181720
            canvas.drawCircle(cx, cy, radius, analogPaint)
        }
        analogPaint.style = Paint.Style.STROKE
        analogPaint.strokeWidth = (ts * 0.022f).coerceAtLeast(2f)
        analogPaint.color = if (inAod) 0x88FFFFFF.toInt() else 0x44FFFFFF
        canvas.drawCircle(cx, cy, radius, analogPaint)

        // 12 minimalist hour markers (cardinal 12/3/6/9 accented and slightly longer)
        for (i in 0 until 12) {
            val angleRad = Math.toRadians((i * 30 - 90).toDouble())
            val cardinal = i % 3 == 0
            val innerR = radius * (if (cardinal) 0.78f else 0.85f)
            val outerR = radius * 0.92f
            analogPaint.strokeWidth = (ts * if (cardinal) 0.032f else 0.018f).coerceAtLeast(1.5f)
            analogPaint.color = if (cardinal && style.twoTone && !inAod) accent else ink
            canvas.drawLine(
                cx + (innerR * cos(angleRad)).toFloat(),
                cy + (innerR * sin(angleRad)).toFloat(),
                cx + (outerR * cos(angleRad)).toFloat(),
                cy + (outerR * sin(angleRad)).toFloat(),
                analogPaint,
            )
        }

        // Hour hand
        val hourDeg = ((rawHour12 % 12) + rawMinute / 60f) * 30f - 90f
        val hourRad = Math.toRadians(hourDeg.toDouble())
        analogPaint.strokeWidth = (ts * 0.068f).coerceAtLeast(3f)
        analogPaint.color = ink
        canvas.drawLine(
            cx,
            cy,
            cx + (radius * 0.48f * cos(hourRad)).toFloat(),
            cy + (radius * 0.48f * sin(hourRad)).toFloat(),
            analogPaint,
        )

        // Minute hand
        val minDeg = rawMinute * 6f - 90f
        val minRad = Math.toRadians(minDeg.toDouble())
        analogPaint.strokeWidth = (ts * 0.044f).coerceAtLeast(2.2f)
        analogPaint.color = if (inAod) Color.WHITE else accent
        canvas.drawLine(
            cx,
            cy,
            cx + (radius * 0.72f * cos(minRad)).toFloat(),
            cy + (radius * 0.72f * sin(minRad)).toFloat(),
            analogPaint,
        )

        // Center pivot
        analogPaint.style = Paint.Style.FILL
        analogPaint.color = if (inAod) Color.WHITE else accent
        canvas.drawCircle(cx, cy, (ts * 0.055f).coerceAtLeast(3f), analogPaint)

        if (showDate) {
            datePaint.textSize = ts * 0.16f
            datePaint.letterSpacing = 0.12f
            datePaint.color = if (inAod) Color.WHITE else accent
            val dw = datePaint.measureText(dateText)
            canvas.drawText(dateText, (width - dw) * 0.5f, dialSize + ts * 0.24f, datePaint)
        }
    }

    private fun drawPillClock(canvas: Canvas, ts: Float, ink: Int, accent: Int) {
        val inAod = dozing > 0.5f
        timePaint.clearShadowLayer()
        timePaint.textSize = ts
        timePaint.textScaleX = hScale()
        timePaint.textSkewX = -style.slant.coerceIn(0f, 12f) / 40f

        val pillPadX = ts * 0.26f
        val pillPadY = ts * 0.16f
        val gap = ts * 0.12f
        val w1 = timePaint.measureText(hours) + pillPadX * 2
        val w2 = timePaint.measureText(minutes) + pillPadX * 2
        val pillW = maxOf(w1, w2)
        val pillH = lineHeight() + pillPadY * 2
        val corner = pillH * 0.36f

        val startX = if (style.stacked) (width - pillW) * 0.5f else (width - (pillW * 2 + gap)) * 0.5f
        val topY = 2f

        pillRect1.set(startX, topY, startX + pillW, topY + pillH)
        if (style.stacked) {
            pillRect2.set(startX, topY + pillH + gap, startX + pillW, topY + pillH * 2 + gap)
        } else {
            pillRect2.set(startX + pillW + gap, topY, startX + pillW * 2 + gap, topY + pillH)
        }

        // First pill (Hours): Monet filled container when awake, crisp outline in AOD
        if (!inAod && !style.outline) {
            pillFillPaint.style = Paint.Style.FILL
            pillFillPaint.color = accent
            canvas.drawRoundRect(pillRect1, corner, corner, pillFillPaint)
        } else {
            borderPaint.strokeWidth = (ts * 0.022f).coerceAtLeast(2f)
            borderPaint.color = if (inAod) Color.WHITE else accent
            canvas.drawRoundRect(pillRect1, corner, corner, borderPaint)
        }

        // Second pill (Minutes): Frosted translucent glass surface when awake, outline in AOD
        if (!inAod) {
            pillFillPaint.style = Paint.Style.FILL
            pillFillPaint.color = 0x661C1B22
            canvas.drawRoundRect(pillRect2, corner, corner, pillFillPaint)
        }
        borderPaint.strokeWidth = (ts * 0.018f).coerceAtLeast(1.5f)
        borderPaint.color = if (inAod) 0xAAFFFFFF.toInt() else 0x55FFFFFF
        canvas.drawRoundRect(pillRect2, corner, corner, borderPaint)

        val hourTextColor = when {
            inAod -> Color.WHITE
            style.outline -> accent
            else -> contrastingOnColor(accent)
        }
        val outlineText = style.outline || inAod
        timePaint.style = if (outlineText) Paint.Style.STROKE else Paint.Style.FILL
        timePaint.strokeWidth = ts * 0.024f

        // Draw hours centered inside pill 1
        drawCenteredTextInRect(canvas, hours, pillRect1, hourTextColor, ts)
        // Draw minutes centered inside pill 2
        drawCenteredTextInRect(canvas, minutes, pillRect2, ink, ts)

        if (showDate) {
            val bottom = pillRect2.bottom
            datePaint.textSize = ts * 0.16f
            datePaint.letterSpacing = 0.12f
            datePaint.color = if (inAod) Color.WHITE else accent
            val dw = datePaint.measureText(dateText)
            canvas.drawText(dateText, (width - dw) * 0.5f, bottom + ts * 0.25f, datePaint)
        }
    }

    private fun drawCenteredTextInRect(canvas: Canvas, text: String, rect: RectF, color: Int, ts: Float) {
        timePaint.color = color
        val tw = timePaint.measureText(text)
        val x = rect.centerX() - tw * 0.5f
        val baseline = rect.centerY() + (lineHeight() * 0.38f)
        canvas.save()
        canvas.scale(1f, vScale(), x, baseline)
        canvas.drawText(text, x, baseline, timePaint)
        canvas.restore()
    }

    private fun contrastingOnColor(bg: Int): Int {
        val lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255.0
        return if (lum > 0.58) 0xFF141318.toInt() else Color.WHITE
    }

    private fun drawDigitalClock(canvas: Canvas, ts: Float, ink: Int, accent: Int) {
        val p = pad()
        val inAod = dozing > 0.5f

        if (showGlass) {
            val r = ts * 0.28f
            tempRect.set(0f, 0f, width.toFloat(), height.toFloat())
            if (cachedGlassW != width || cachedGlassH != height) {
                cachedGlassW = width
                cachedGlassH = height
                cardPaint.shader = LinearGradient(
                    width.toFloat(), 0f, 0f, height.toFloat(),
                    0xB8262330.toInt(), 0xB80B0A0D.toInt(), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(tempRect, r, r, cardPaint)
            borderPaint.color = 0x26FFFFFF
            borderPaint.strokeWidth = ts * 0.008f + 1f
            canvas.drawRoundRect(tempRect, r, r, borderPaint)
        }

        timePaint.textSize = ts
        timePaint.textScaleX = hScale()
        timePaint.textSkewX = -style.slant.coerceIn(0f, 12f) / 40f
        val isNeon = style.mode == DriftMode.NEON
        val outline = style.outline || isNeon || inAod
        timePaint.style = if (outline) Paint.Style.STROKE else Paint.Style.FILL
        timePaint.strokeWidth = ts * (if (isNeon) 0.032f else 0.025f)

        if (isNeon && !inAod) {
            timePaint.setShadowLayer(ts * 0.12f, 0f, 0f, accent)
        } else {
            timePaint.clearShadowLayer()
        }

        val splitLead = if (isSplitLarge) ts * 0.24f else 0f
        val inner = width - p * 2 - splitLead
        var y = p
        val startY = y

        lines().forEachIndexed { i, (text, isHours) ->
            val tw = timePaint.measureText(text)
            val x = p + splitLead + when {
                style.align >= 1.5f -> inner - tw
                style.align >= 0.5f -> (inner - tw) / 2f
                else -> 0f
            }
            timePaint.color = if (style.twoTone && (isHours || !stacked)) accent else ink
            canvas.save()
            val baseline = y + lineHeight()
            canvas.scale(1f, vScale(), x, baseline)
            if (!stacked && (style.twoTone || style.mode == DriftMode.MONO)) {
                if (style.mode == DriftMode.MONO && !style.twoTone) {
                    // Technical mono: crisp digits in ink, accented colon separator
                    timePaint.color = ink
                    canvas.drawText(hours, x, baseline, timePaint)
                    val hw = timePaint.measureText(hours)
                    timePaint.color = accent
                    canvas.drawText(":", x + hw, baseline, timePaint)
                    val cw = timePaint.measureText(":")
                    timePaint.color = ink
                    canvas.drawText(minutes, x + hw + cw, baseline, timePaint)
                } else {
                    val head = "$hours:"
                    canvas.drawText(head, x, baseline, timePaint)
                    timePaint.color = ink
                    canvas.drawText(minutes, x + timePaint.measureText(head), baseline, timePaint)
                }
            } else {
                canvas.drawText(text, x, baseline, timePaint)
            }
            canvas.restore()
            y += lineHeight() + if (stacked && i == 0) ts * 0.05f else 0f
        }
        timePaint.clearShadowLayer()

        if (isSplitLarge) {
            val barX = p + ts * 0.08f
            linePaint.color = if (inAod) Color.WHITE else accent
            linePaint.strokeWidth = (ts * 0.055f).coerceAtLeast(3f)
            linePaint.style = Paint.Style.STROKE
            canvas.drawLine(barX, startY + ts * 0.14f, barX, y - ts * 0.04f, linePaint)
        }

        if (showLine) {
            linePaint.color = accent
            linePaint.strokeWidth = ts * 0.06f
            linePaint.style = Paint.Style.STROKE
            wavePath.reset()
            val left = p + ts * 0.05f
            val right = width - p - ts * 0.05f
            val mid = y + ts * 0.08f
            wavePath.moveTo(left, mid + ts * 0.03f)
            wavePath.cubicTo(
                left + (right - left) * 0.3f, mid - ts * 0.06f,
                left + (right - left) * 0.6f, mid + ts * 0.08f,
                right, mid - ts * 0.03f,
            )
            canvas.drawPath(wavePath, linePaint)
            y += ts * 0.16f
        }

        if (showDate) {
            datePaint.textSize = ts * 0.16f
            datePaint.letterSpacing = if (style.mode == DriftMode.EDITORIAL) 0.18f else 0.12f
            datePaint.color = if (inAod) Color.WHITE else accent
            val dw = datePaint.measureText(dateText)
            val x = p + splitLead + when {
                style.align >= 1.5f -> inner - dw
                style.align >= 0.5f -> (inner - dw) / 2f
                else -> ts * 0.03f
            }
            canvas.drawText(dateText, x, y + ts * 0.24f, datePaint)
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * f).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }
}
