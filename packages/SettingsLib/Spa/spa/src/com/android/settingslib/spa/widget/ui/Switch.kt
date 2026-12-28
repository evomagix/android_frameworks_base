/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.settingslib.spa.widget.ui

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.framework.compose.contentDescription
import com.android.settingslib.spa.framework.theme.isSpaExpressiveEnabled
import com.android.settingslib.spa.framework.util.wrapOnSwitchWithLog
import java.io.File
import java.util.concurrent.Executors

private object SpaSwitchThumbStore {
    var icon: ImageBitmap? by mutableStateOf(null)
    var isPreset: Boolean by mutableStateOf(false)
    private var started = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            val cr = context.applicationContext.contentResolver
            val obs = object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) = reload(cr)
            }
            cr.registerContentObserver(
                Settings.Secure.getUriFor("mist_switch_thumb_icon_enabled"), false, obs
            )
            cr.registerContentObserver(
                Settings.Secure.getUriFor("mist_switch_thumb_icon_path"), false, obs
            )
            reload(cr)
        }
    }

    private fun reload(cr: ContentResolver) {
        ioExecutor.execute {
            val enabled = Settings.Secure.getInt(cr, "mist_switch_thumb_icon_enabled", 0) == 1
            val path = if (enabled) Settings.Secure.getString(cr, "mist_switch_thumb_icon_path") else null
            var loaded: ImageBitmap? = null
            var preset = false
            if (!path.isNullOrBlank()) {
                runCatching {
                    val file = File(path)
                    if (file.isFile) {
                        val bmp = BitmapFactory.decodeFile(file.path)
                        if (bmp != null) {
                            loaded = bmp.asImageBitmap()
                            preset = file.name.startsWith("preset_")
                        }
                    }
                }
            }
            mainHandler.post {
                icon = loaded
                isPreset = preset
            }
        }
    }
}

@Composable
internal fun SettingsSwitch(
    checked: Boolean?,
    changeable: () -> Boolean,
    contentDescription: String? = null,
    onCheckedChange: ((newChecked: Boolean) -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val context = LocalContext.current
    SpaSwitchThumbStore.ensureStarted(context)
    val customThumb = SpaSwitchThumbStore.icon
    val customIsPreset = SpaSwitchThumbStore.isPreset
    if (checked != null) {
        Switch(
            checked = checked,
            onCheckedChange = wrapOnSwitchWithLog(onCheckedChange),
            modifier = Modifier.contentDescription(contentDescription),
            enabled = changeable(),
            interactionSource = interactionSource,
            thumbContent =
                if (checked && customThumb != null) {
                    {
                        val tint = LocalContentColor.current
                        Image(
                            bitmap = customThumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            colorFilter = if (customIsPreset) ColorFilter.tint(tint) else null,
                            modifier = Modifier
                                .size(if (customIsPreset) SwitchDefaults.IconSize else 20.dp)
                                .clip(CircleShape),
                        )
                    }
                } else if (isSpaExpressiveEnabled) {
                    if (checked) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(SwitchDefaults.IconSize),
                            )
                        }
                    } else {
                        {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = null,
                                modifier = Modifier.size(SwitchDefaults.IconSize),
                            )
                        }
                    }
                } else null)
    } else {
        Switch(
            checked = false,
            onCheckedChange = null,
            enabled = false,
            interactionSource = interactionSource,
            thumbContent =
            if (isSpaExpressiveEnabled) {
                {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(SwitchDefaults.IconSize),
                    )
                }
            } else null
        )
    }
}
