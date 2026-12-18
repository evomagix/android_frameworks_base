/*
 * Copyright (C) 2026 CustomOS Project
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

package com.android.systemui.keyguard.ui.view.layout.sections

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.BatteryManager
import android.provider.Settings
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.Barrier
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.viewmodel.KeyguardSmartspaceViewModel
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.shared.R as sharedR
import java.util.Date
import javax.inject.Inject

@SysUISingleton
class IosKeyguardCapsulesSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    private val keyguardSmartspaceViewModel: KeyguardSmartspaceViewModel,
) : KeyguardSection() {

    private var container: LinearLayout? = null
    private var batteryChip: TextView? = null
    private var alarmChip: TextView? = null
    private var ringerChip: TextView? = null
    private var receiverRegistered = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> updateAlarm()
                AudioManager.RINGER_MODE_CHANGED_ACTION -> updateRinger()
            }
        }
    }

    private fun isEnabled(): Boolean {
        return Settings.Secure.getInt(
            context.contentResolver,
            "ios_keyguard_capsules_enabled",
            1,
        ) == 1
    }

    private fun Int.dp(): Int =
        (this * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun createCapsuleDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20.dp().toFloat()
            setColor(Color.argb(58, 255, 255, 255))
            setStroke(1.dp(), Color.argb(85, 255, 255, 255))
        }
    }

    private fun buildCapsuleView(endMarginDp: Int = 8): TextView {
        return TextView(context).apply {
            background = createCapsuleDrawable()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(12.dp(), 6.dp(), 12.dp(), 6.dp())
            gravity = Gravity.CENTER
            maxLines = 1
            setShadowLayer(2f, 0f, 1f, Color.argb(90, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = endMarginDp.dp()
            }
        }
    }

    override fun addViews(constraintLayout: ConstraintLayout) {
        if (!isEnabled()) return

        val row = LinearLayout(context).apply {
            id = R.id.ios_keyguard_capsules_view
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        batteryChip = buildCapsuleView(endMarginDp = 8).also { row.addView(it) }
        alarmChip = buildCapsuleView(endMarginDp = 8).also { row.addView(it) }
        ringerChip = buildCapsuleView(endMarginDp = 0).apply {
            setOnClickListener { cycleRingerMode() }
        }.also { row.addView(it) }

        constraintLayout.addView(row)
        container = row
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        if (container == null) return

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            }
            val stickyBattery = context.registerReceiver(stateReceiver, filter, Context.RECEIVER_EXPORTED)
            receiverRegistered = true
            stickyBattery?.let { updateBattery(it) }
        }

        updateAlarm()
        updateRinger()
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val icon = if (charging) "⚡" else "🔋"
        batteryChip?.text = "$icon $pct%"
    }

    private fun updateAlarm() {
        val am = context.getSystemService(AlarmManager::class.java)
        val next = am?.nextAlarmClock
        if (next != null) {
            val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
            val formatted = DateFormat.format(pattern, Date(next.triggerTime))
            alarmChip?.text = "⏰ $formatted"
            alarmChip?.visibility = View.VISIBLE
        } else {
            alarmChip?.visibility = View.GONE
        }
    }

    private fun updateRinger() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val label = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "🔕 Silencio"
            AudioManager.RINGER_MODE_VIBRATE -> "📳 Vibrar"
            else -> "🔔 Sonido"
        }
        ringerChip?.text = label
    }

    private fun cycleRingerMode() {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val nextMode = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        try {
            audio.ringerMode = nextMode
            updateRinger()
        } catch (_: SecurityException) {
            // Ignorar si DND restringe el cambio directo
        }
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        if (container == null) return

        val startPadding =
            context.resources.getDimensionPixelSize(clocksR.dimen.clock_padding_start) +
                context.resources.getDimensionPixelSize(clocksR.dimen.status_view_margin_horizontal)

        constraintSet.apply {
            constrainWidth(R.id.ios_keyguard_capsules_view, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.ios_keyguard_capsules_view, ConstraintSet.WRAP_CONTENT)

            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                startPadding,
            )
            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.END,
                if (keyguardSmartspaceViewModel.isFullWidthShade.value) {
                    ConstraintSet.PARENT_ID
                } else {
                    R.id.split_shade_guideline
                },
                ConstraintSet.END,
                startPadding,
            )
            connect(
                R.id.ios_keyguard_capsules_view,
                ConstraintSet.TOP,
                R.id.smart_space_barrier_bottom,
                ConstraintSet.BOTTOM,
                10.dp(),
            )

            createBarrier(
                R.id.smart_space_barrier_bottom,
                Barrier.BOTTOM,
                0,
                *intArrayOf(
                    sharedR.id.bc_smartspace_view,
                    sharedR.id.date_smartspace_view,
                    R.id.keyguard_slice_view,
                    R.id.keyguard_weather_area,
                    R.id.ios_keyguard_capsules_view,
                ),
            )
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(stateReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
        container?.let {
            if (it.parent == constraintLayout) {
                constraintLayout.removeView(it)
            }
        }
        container = null
        batteryChip = null
        alarmChip = null
        ringerChip = null
    }
}
