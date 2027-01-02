/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.UserHandle
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.android.systemui.res.R
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/**
 * CustomOS Volume Mixer Pro: adds a compact expandable "App Mixer" button & panel to the
 * Android 17 VolumeDialog, allowing independent per-app volume sliders and mute toggles
 * via AudioManager.getActivePlaybackConfigurations() + PlayerProxy.setVolume().
 */
object CustomVolumeMixerHelper {
    private const val TAG = "CustomVolumeMixer"
    private const val SETTING_KEY = "custom_volume_mixer_pro"

    // Persist last chosen per-UID volume [0f..1f] and mute state across dialog reopenings
    private val uidVolumes = ConcurrentHashMap<Int, Float>()
    private val uidMuted = ConcurrentHashMap<Int, Boolean>()

    private data class ActiveAudioApp(
        val uid: Int,
        val label: CharSequence,
        val icon: Drawable?,
        val configs: List<AudioPlaybackConfiguration>,
    )

    fun isEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Secure.getIntForUser(
                context.contentResolver,
                SETTING_KEY,
                1,
                UserHandle.USER_CURRENT,
            ) == 1
        }.getOrDefault(true)
    }

    fun attach(
        scope: CoroutineScope,
        root: ViewGroup,
        viewModel: VolumeDialogViewModel,
        isVertical: Boolean,
    ) {
        val context = root.context
        if (!isEnabled(context)) return

        val initialApps = queryActiveAudioApps(context)
        if (initialApps.isEmpty()) return

        val bottomContainer =
            root.findViewById<LinearLayout>(R.id.volume_dialog_bottom_section_container) ?: return

        val density = context.resources.displayMetrics.density
        val btnSize = context.resources.getDimensionPixelSize(R.dimen.volume_dialog_button_size)
        val primaryColor =
            com.android.settingslib.Utils.getColorAccentDefaultColor(context)

        val mixerButton =
            ImageButton(context).apply {
                id = View.generateViewId()
                setImageResource(R.drawable.ic_tuner)
                imageTintList = ColorStateList.valueOf(primaryColor)
                setBackgroundResource(R.drawable.ripple_drawable_20dp)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                isSoundEffectsEnabled = false
                val pad = (4 * density).toInt()
                setPadding(pad, pad, pad, pad)
                contentDescription = "App Mixer"
                layoutParams =
                    LinearLayout.LayoutParams(btnSize, btnSize).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = (4 * density).toInt()
                    }
            }

        val mixerPanel = buildMixerPanelContainer(context, density)
        mixerPanel.visibility = View.GONE

        val panelRowsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(panelRowsContainer)
        }

        val header = TextView(context).apply {
            text = "App Mixer"
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        mixerPanel.addView(header)
        mixerPanel.addView(scrollView)

        fun populateRows(apps: List<ActiveAudioApp>) {
            panelRowsContainer.removeAllViews()
            if (apps.isEmpty()) {
                mixerPanel.visibility = View.GONE
                return
            }
            for (app in apps) {
                panelRowsContainer.addView(
                    buildAppRow(context, density, primaryColor, app, viewModel)
                )
            }
        }

        mixerButton.setOnClickListener {
            viewModel.resetDialogTimeout()
            if (mixerPanel.visibility == View.VISIBLE) {
                mixerPanel.visibility = View.GONE
            } else {
                val freshApps = queryActiveAudioApps(context)
                if (freshApps.isNotEmpty()) {
                    populateRows(freshApps)
                    mixerPanel.visibility = View.VISIBLE
                } else {
                    mixerButton.visibility = View.GONE
                    mixerPanel.visibility = View.GONE
                }
            }
        }

        bottomContainer.addView(mixerButton, 0)

        if (root is ConstraintLayout) {
            val lp = ConstraintLayout.LayoutParams(
                (236 * density).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (isVertical) {
                    endToStart = R.id.volume_dialog_background
                    topToTop = R.id.volume_dialog_main_slider_container
                    bottomToBottom = R.id.volume_dialog_main_slider_container
                    marginEnd = (10 * density).toInt()
                } else {
                    topToBottom = R.id.volume_dialog_background
                    startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                    topMargin = (10 * density).toInt()
                }
            }
            root.addView(mixerPanel, lp)
        } else {
            root.addView(mixerPanel)
        }

        scope.launch {
            viewModel.addTouchableBounds(mixerButton, mixerPanel)
        }

        scope.launch {
            try {
                awaitCancellation()
            } finally {
                bottomContainer.removeView(mixerButton)
                root.removeView(mixerPanel)
            }
        }
    }

    private fun buildMixerPanelContainer(context: Context, density: Float): LinearLayout {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f * density
            setColor(0xE8181A20.toInt())
            setStroke((1 * density).toInt().coerceAtLeast(1), 0x33FFFFFF)
        }
        val pad = (14 * density).toInt()
        return LinearLayout(context).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            background = bg
            elevation = 8f * density
            setPadding(pad, pad, pad, pad)
        }
    }

    private fun buildAppRow(
        context: Context,
        density: Float,
        accentColor: Int,
        app: ActiveAudioApp,
        viewModel: VolumeDialogViewModel,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }

        val topLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val iconView = ImageView(context).apply {
            val size = (20 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = (8 * density).toInt()
            }
            if (app.icon != null) {
                setImageDrawable(app.icon)
            } else {
                setImageResource(R.drawable.ic_volume_media)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
            }
        }

        val titleView = TextView(context).apply {
            text = app.label
            textSize = 12f
            setTextColor(0xF0FFFFFF.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val currentVol = uidVolumes[app.uid] ?: 1f
        var isMuted = uidMuted[app.uid] ?: false

        val pctView = TextView(context).apply {
            text = if (isMuted) "0%" else "${(currentVol * 100).toInt()}%"
            textSize = 11f
            setTextColor(0xB3FFFFFF.toInt())
            setPadding((6 * density).toInt(), 0, 0, 0)
        }

        topLine.addView(iconView)
        topLine.addView(titleView)
        topLine.addView(pctView)

        val controlsLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        val seekBar = SeekBar(context).apply {
            max = 100
            progress = if (isMuted) 0 else (currentVol * 100).toInt().coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(accentColor)
            thumbTintList = ColorStateList.valueOf(accentColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val muteBtn = ImageButton(context).apply {
            val size = (32 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = (4 * density).toInt()
            }
            setBackgroundResource(R.drawable.ripple_drawable_20dp)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isSoundEffectsEnabled = false
            setImageResource(if (isMuted) R.drawable.ic_volume_media_mute else R.drawable.ic_volume_media)
            imageTintList = ColorStateList.valueOf(if (isMuted) 0xFFEF5350.toInt() else Color.WHITE)
            contentDescription = if (isMuted) "Unmute" else "Mute"
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                viewModel.resetDialogTimeout()
                val vol = (progress / 100f).coerceIn(0f, 1f)
                uidVolumes[app.uid] = vol
                isMuted = progress == 0
                uidMuted[app.uid] = isMuted
                pctView.text = "$progress%"
                muteBtn.setImageResource(
                    if (isMuted) R.drawable.ic_volume_media_mute else R.drawable.ic_volume_media
                )
                muteBtn.imageTintList = ColorStateList.valueOf(
                    if (isMuted) 0xFFEF5350.toInt() else Color.WHITE
                )
                applyAppVolume(context, app.uid, vol)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                viewModel.resetDialogTimeout()
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                viewModel.resetDialogTimeout()
            }
        })

        muteBtn.setOnClickListener {
            viewModel.resetDialogTimeout()
            isMuted = !isMuted
            uidMuted[app.uid] = isMuted
            val restoreVol = (uidVolumes[app.uid] ?: 1f).coerceAtLeast(0.1f)
            val targetVol = if (isMuted) 0f else restoreVol
            seekBar.progress = (targetVol * 100).toInt().coerceIn(0, 100)
            pctView.text = "${seekBar.progress}%"
            muteBtn.setImageResource(
                if (isMuted) R.drawable.ic_volume_media_mute else R.drawable.ic_volume_media
            )
            muteBtn.imageTintList = ColorStateList.valueOf(
                if (isMuted) 0xFFEF5350.toInt() else Color.WHITE
            )
            applyAppVolume(context, app.uid, targetVol)
        }

        controlsLine.addView(seekBar)
        controlsLine.addView(muteBtn)

        row.addView(topLine)
        row.addView(controlsLine)
        return row
    }

    private fun applyAppVolume(context: Context, uid: Int, volume: Float) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val clamped = volume.coerceIn(0f, 1f)
        runCatching {
            for (apc in am.activePlaybackConfigurations) {
                if (apc.clientUid == uid) {
                    runCatching { apc.playerProxy?.setVolume(clamped) }
                }
            }
        }.onFailure {
            Log.w(TAG, "applyAppVolume failed for uid=$uid", it)
        }
    }

    private fun queryActiveAudioApps(context: Context): List<ActiveAudioApp> {
        val am = context.getSystemService(AudioManager::class.java) ?: return emptyList()
        val pm = context.packageManager
        val configs = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList())
        if (configs.isEmpty()) return emptyList()

        val activeConfigs = configs.filter {
            it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
        }
        val grouped = activeConfigs.groupBy { it.clientUid }
        val result = ArrayList<ActiveAudioApp>(grouped.size)

        for ((uid, list) in grouped) {
            if (uid <= 0) continue
            val pkg = runCatching { pm.getPackagesForUid(uid)?.firstOrNull() }.getOrNull()
            var label: CharSequence = pkg ?: "App ($uid)"
            var icon: Drawable? = null
            if (pkg != null) {
                runCatching {
                    val info = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    label = pm.getApplicationLabel(info)
                    icon = pm.getApplicationIcon(info)
                }
            }
            result.add(ActiveAudioApp(uid = uid, label = label, icon = icon, configs = list))
        }
        return result
    }
}
