/*
 * SPDX-FileCopyrightText: CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.custom.qs

import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.util.settings.SecureSettings
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object DriftQsStyle {
    var classic by mutableStateOf(true)
        internal set
    var tileHaptic by mutableStateOf(true)
        internal set
    var tileAnimStyle by mutableIntStateOf(0)
        internal set
    var mediaSquiggly by mutableStateOf(true)
        internal set
    var tileShape by mutableIntStateOf(0)
        internal set
    var columns by mutableIntStateOf(0)
        internal set
    /** 0 = Classic (default), 1 = HyperOS, 2 = Liquid Glass, 3 = Elixir Pastel */
    var panelStyle by mutableIntStateOf(0)
        internal set
}

@SysUISingleton
class DriftQsStyleRepository
@Inject
constructor(
    @Main private val mainHandler: Handler,
    private val secureSettings: SecureSettings,
) {
    companion object {
        private const val TAG = "DriftQsStyle"
        const val KEY_CLASSIC = "custom_qs_classic"
        const val KEY_TILE_HAPTIC = "custom_qs_tile_haptic"
        const val KEY_TILE_ANIM_STYLE = "custom_qs_tile_anim_style"
        const val KEY_MEDIA_SQUIGGLY = "custom_qs_media_squiggly"
        const val KEY_TILE_SHAPE = "custom_qs_tile_shape"
        const val KEY_COLUMNS = "custom_qs_columns"
        const val KEY_PANEL_STYLE = "custom_qs_panel_style"
    }

    private val _classic = MutableStateFlow(readBool(KEY_CLASSIC, true))
    val classic: StateFlow<Boolean> = _classic.asStateFlow()

    private val _columns = MutableStateFlow(readInt(KEY_COLUMNS, 0))
    val columns: StateFlow<Int> = _columns.asStateFlow()

    private fun readBool(key: String, default: Boolean): Boolean =
        try {
            secureSettings.getIntForUser(key, if (default) 1 else 0, UserHandle.USER_CURRENT) == 1
        } catch (e: Exception) {
            default
        }

    private fun readInt(key: String, default: Int): Int =
        try {
            secureSettings.getIntForUser(key, default, UserHandle.USER_CURRENT)
        } catch (e: Exception) {
            default
        }

    private fun update() {
        val c = readBool(KEY_CLASSIC, true)
        _classic.value = c
        DriftQsStyle.classic = c
        DriftQsStyle.tileHaptic = readBool(KEY_TILE_HAPTIC, true)
        DriftQsStyle.tileAnimStyle = readInt(KEY_TILE_ANIM_STYLE, 0)
        DriftQsStyle.mediaSquiggly = readBool(KEY_MEDIA_SQUIGGLY, true)
        DriftQsStyle.tileShape = readInt(KEY_TILE_SHAPE, 0)
        val cols = readInt(KEY_COLUMNS, 0)
        _columns.value = cols
        DriftQsStyle.columns = cols
        DriftQsStyle.panelStyle = readInt(KEY_PANEL_STYLE, 0).coerceIn(0, 3)
    }

    init {
        update()
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                update()
            }
        }
        listOf(
            KEY_CLASSIC,
            KEY_TILE_HAPTIC,
            KEY_TILE_ANIM_STYLE,
            KEY_MEDIA_SQUIGGLY,
            KEY_TILE_SHAPE,
            KEY_COLUMNS,
            KEY_PANEL_STYLE,
        ).forEach { key ->
            try {
                secureSettings.registerContentObserverForUserSync(
                    key,
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
            } catch (e: Exception) {
                Log.w(TAG, "couldn't watch $key", e)
            }
        }
    }
}
