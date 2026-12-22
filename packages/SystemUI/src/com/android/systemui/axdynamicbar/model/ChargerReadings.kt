package com.android.systemui.axdynamicbar.model

import kotlin.math.abs

data class ChargerReadings(
    val currentMa: Float?,
    val voltageV: Float?,
    val temperatureC: Float?,
) {
    val powerW: Float? =
        if (currentMa != null && voltageV != null) currentMa / 1000f * voltageV else null

    companion object {
        fun fromBattery(current: Int?, voltage: Int?, temperature: Int?): ChargerReadings {
            val rawMa = current?.takeIf { it != Int.MIN_VALUE && it != 0 }?.let {
                val absVal = abs(it).toFloat()
                if (absVal > 20_000f) absVal / 1000f else absVal
            }
            val volts = voltage?.takeIf { it > 0 }?.let {
                if (it > 100_000) it / 1_000_000f else it / 1000f
            }
            val tempC = temperature?.takeIf { it > 0 }?.let { it / 10f }
            return ChargerReadings(
                currentMa = rawMa,
                voltageV = volts,
                temperatureC = tempC,
            )
        }
    }
}
