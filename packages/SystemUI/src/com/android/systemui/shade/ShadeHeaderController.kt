/*
 * Copyright (C) 2021 The Android Open Source Project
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

package com.android.systemui.shade

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.IdRes
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Insets
import android.os.Bundle
import android.os.Trace
import android.os.Trace.TRACE_TAG_APP
import android.provider.AlarmClock
import android.view.DisplayCutout
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.constraintlayout.motion.widget.MotionLayout
import androidx.core.view.doOnLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.app.animation.Interpolators
import com.android.app.displaylib.PerDisplayRepository
import com.android.compose.theme.PlatformTheme
import com.android.keyguard.AlphaOptimizedLinearLayout
import com.android.systemui.Dumpable
import com.android.systemui.Flags.notificationShadeBlur
import com.android.systemui.animation.ShadeInterpolation
import com.android.systemui.battery.BatteryMeterView.MODE_ESTIMATE
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.demomode.DemoMode
import com.android.systemui.demomode.DemoModeController
import com.android.systemui.display.dagger.SystemUIDisplaySubcomponent
import com.android.systemui.dump.DumpManager
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.qs.ChipVisibilityListener
import com.android.systemui.qs.HeaderPrivacyIconsController
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeHeaderController.Companion.HEADER_TRANSITION_ID
import com.android.systemui.shade.ShadeHeaderController.Companion.LARGE_SCREEN_HEADER_CONSTRAINT
import com.android.systemui.shade.ShadeHeaderController.Companion.LARGE_SCREEN_HEADER_TRANSITION_ID
import com.android.systemui.shade.ShadeHeaderController.Companion.QQS_HEADER_CONSTRAINT
import com.android.systemui.shade.ShadeHeaderController.Companion.QS_HEADER_CONSTRAINT
import com.android.systemui.shade.ShadeViewProviderModule.Companion.SHADE_HEADER
import com.android.systemui.shade.carrier.ShadeCarrierGroup
import com.android.systemui.shade.carrier.ShadeCarrierGroupController
import com.android.systemui.shade.data.repository.ShadeDisplaysRepository
import com.android.systemui.statusbar.phone.StatusBarLocation
import com.android.systemui.statusbar.phone.StatusIconContainer
import com.android.systemui.statusbar.phone.StatusOverlayHoverListenerFactory
import com.android.systemui.statusbar.phone.domain.interactor.IsAreaDark
import com.android.systemui.statusbar.phone.ui.StatusBarIconController
import com.android.systemui.statusbar.phone.ui.TintedIconManager
import com.android.systemui.statusbar.pipeline.battery.ui.composable.BatteryWithPercent
import com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel
import com.android.systemui.statusbar.pipeline.shared.ui.view.SystemStatusIconsLayoutHelper
import com.android.systemui.statusbar.policy.Clock
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.NextAlarmController
import com.android.systemui.statusbar.policy.VariableDateView
import com.android.systemui.statusbar.policy.VariableDateViewController
import com.android.systemui.util.ViewController
import dagger.Lazy
import java.io.PrintWriter
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Controller for QS header.
 *
 * [header] is a [MotionLayout] that has two transitions:
 * * [HEADER_TRANSITION_ID]: [QQS_HEADER_CONSTRAINT] <-> [QS_HEADER_CONSTRAINT] for portrait
 *   handheld device configuration.
 * * [LARGE_SCREEN_HEADER_TRANSITION_ID]: [LARGE_SCREEN_HEADER_CONSTRAINT] for all other
 *   configurations
 */
@SysUISingleton
class ShadeHeaderController
@Inject
constructor(
    @Named(SHADE_HEADER) private val header: MotionLayout,
    private val statusBarIconController: StatusBarIconController,
    private val tintedIconManagerFactory: TintedIconManager.Factory,
    private val privacyIconsController: HeaderPrivacyIconsController,
    private val perDisplaySubcomponentRepo: PerDisplayRepository<SystemUIDisplaySubcomponent>,
    @ShadeDisplayAware private val configurationController: ConfigurationController,
    @ShadeDisplayAware private val context: Context,
    private val shadeDisplaysRepositoryLazy: Lazy<ShadeDisplaysRepository>,
    private val variableDateViewControllerFactory: VariableDateViewController.Factory,
    private val unifiedBatteryViewModelFactory: BatteryViewModel.BasedOnUserSetting.Factory,
    private val dumpManager: DumpManager,
    private val shadeCarrierGroupControllerBuilder: ShadeCarrierGroupController.Builder,
    private val combinedShadeHeadersConstraintManager: CombinedShadeHeadersConstraintManager,
    private val demoModeController: DemoModeController,
    private val qsBatteryModeController: QsBatteryModeController,
    private val nextAlarmController: NextAlarmController,
    private val activityStarter: ActivityStarter,
    private val statusOverlayHoverListenerFactory: StatusOverlayHoverListenerFactory,
) : ViewController<View>(header), Dumpable {

    private val statusBarContentInsetsProvider
        get() =
            perDisplaySubcomponentRepo[shadeDisplaysRepositoryLazy.get().pendingDisplayId.value]
                ?.statusBarContentInsetsProvider

    companion object {
        const val TRACK_NAME = "ShadeHeaderController"

        /** IDs for transitions and constraints for the [MotionLayout]. */
        @VisibleForTesting internal val HEADER_TRANSITION_ID = R.id.header_transition

        @VisibleForTesting
        internal val LARGE_SCREEN_HEADER_TRANSITION_ID = R.id.large_screen_header_transition
        @VisibleForTesting internal val QQS_HEADER_CONSTRAINT = R.id.qqs_header_constraint
        @VisibleForTesting internal val QS_HEADER_CONSTRAINT = R.id.qs_header_constraint

        @VisibleForTesting
        internal val LARGE_SCREEN_HEADER_CONSTRAINT = R.id.large_screen_header_constraint

        @VisibleForTesting internal val DEFAULT_CLOCK_INTENT = Intent(AlarmClock.ACTION_SHOW_ALARMS)

        private fun Int.stateToString() =
            when (this) {
                QQS_HEADER_CONSTRAINT -> "QQS Header"
                QS_HEADER_CONSTRAINT -> "QS Header"
                LARGE_SCREEN_HEADER_CONSTRAINT -> "Large Screen Header"
                else -> "Unknown state $this"
            }
    }

    var shadeCollapseAction: Runnable? = null

    private lateinit var iconManager: TintedIconManager
    private lateinit var carrierIconSlots: List<String>
    private lateinit var mShadeCarrierGroupController: ShadeCarrierGroupController

    private val clock: Clock = header.requireViewById(R.id.clock)
    private val date: TextView = header.requireViewById(R.id.date)
    private val iconContainer: StatusIconContainer = header.requireViewById(R.id.statusIcons)
    private val mShadeCarrierGroup: ShadeCarrierGroup = header.requireViewById(R.id.carrier_group)
    private val systemIconsHoverContainer: View =
        header.requireViewById(R.id.hover_system_icons_container)

    private var batteryComposeView: ComposeView? = null
    private var dataUsageView: TextView? = null
    private var showHeaderCarrier = true
    private var showHeaderBattery = true
    private var showHeaderDate = true
    private var showHeaderDataUsage = true
    private var lastDataUsageRefreshMs = 0L
    private var headerSettingsObserver: ContentObserver? = null

    private var roundedCorners = 0
    private var cutout: DisplayCutout? = null
    private var lastInsets: WindowInsets? = null
    private var nextAlarmIntent: PendingIntent? = null

    private val showBatteryEstimate = MutableStateFlow(false)

    private var qsDisabled = false
    private var visible = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            updateListeners()
        }

    private var customizing = false
        set(value) {
            if (field != value) {
                field = value
                updateVisibility()
            }
        }

    /**
     * Whether the QQS/QS part of the shade is visible. This is particularly important in
     * Lockscreen, as the shade is visible but QS is not.
     */
    var qsVisible = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            onShadeExpandedChanged()
        }

    /**
     * Whether we are in a configuration with large screen width. In this case, the header is a
     * single line.
     */
    var largeScreenActive = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            onHeaderStateChanged()
        }

    /** Expansion fraction of the QQS/QS shade. This is not the expansion between QQS <-> QS. */
    var shadeExpandedFraction = -1f
        set(value) {
            if (qsVisible && field != value) {
                header.alpha = ShadeInterpolation.getContentAlpha(value)
                field = value
                updateIgnoredSlots()
            }
        }

    /** Expansion fraction of the QQS <-> QS animation. */
    var qsExpandedFraction = -1f
        set(value) {
            if (visible && field != value) {
                field = value
                iconContainer.setQsExpansionTransitioning(value > 0f && value < 1.0f)
                updatePosition()
                updateIgnoredSlots()
            }
        }

    /** Current scroll of QS. */
    var qsScrollY = 0
        set(value) {
            if (field != value) {
                field = value
                updateScrollY()
            }
        }

    private val insetListener =
        View.OnApplyWindowInsetsListener { view, insets ->
            val windowInsets = WindowInsets(insets)
            if (windowInsets != lastInsets) {
                updateConstraintsForInsets(view as MotionLayout, insets)
                lastInsets = windowInsets
                view.onApplyWindowInsets(insets)
            } else {
                insets
            }
        }

    private var singleCarrier = false

    private val demoModeReceiver =
        object : DemoMode {
            override fun demoCommands() = listOf(DemoMode.COMMAND_CLOCK)

            override fun dispatchDemoCommand(command: String, args: Bundle) =
                clock.dispatchDemoCommand(command, args)

            override fun onDemoModeStarted() = clock.onDemoModeStarted()

            override fun onDemoModeFinished() = clock.onDemoModeFinished()
        }

    private val chipVisibilityListener: ChipVisibilityListener =
        object : ChipVisibilityListener {
            override fun onChipVisibilityRefreshed(visible: Boolean) {
                // If the privacy chip is visible, we hide the status icons and battery remaining
                // icon, only in QQS.
                val update =
                    combinedShadeHeadersConstraintManager.privacyChipVisibilityConstraints(visible)
                header.updateAllConstraints(update)
            }
        }

    private val configurationControllerListener =
        object : ConfigurationController.ConfigurationListener {
            override fun onConfigChanged(newConfig: Configuration?) {
                val left =
                    header.resources.getDimensionPixelSize(
                        R.dimen.large_screen_shade_header_left_padding
                    )
                header.setPadding(
                    left,
                    header.paddingTop,
                    header.paddingRight,
                    header.paddingBottom,
                )
                systemIconsHoverContainer.setPaddingRelative(
                    resources.getDimensionPixelSize(
                        R.dimen.hover_system_icons_container_padding_start
                    ),
                    resources.getDimensionPixelSize(
                        R.dimen.hover_system_icons_container_padding_top
                    ),
                    resources.getDimensionPixelSize(
                        R.dimen.hover_system_icons_container_padding_end
                    ),
                    resources.getDimensionPixelSize(
                        R.dimen.hover_system_icons_container_padding_bottom
                    ),
                )
            }

            override fun onDensityOrFontScaleChanged() {
                clock.setTextAppearance(R.style.TextAppearance_QS_Status)
                date.setTextAppearance(R.style.TextAppearance_QS_Status)
                mShadeCarrierGroup.updateTextAppearanceAndTint(
                    R.style.TextAppearance_QS_Status,
                    getFgColor(),
                    getBgColor(),
                )
                loadConstraints()
                header.minHeight =
                    resources.getDimensionPixelSize(R.dimen.large_screen_shade_header_min_height)
                lastInsets?.let { updateConstraintsForInsets(header, it) }
                updateResources()
                updateCarrierGroupPadding()
                statusBarIconController.reloadIconGroupLayoutParams(iconManager)
            }

            override fun onThemeChanged() {
                updateColors()
            }

            override fun onUiModeChanged() {
                updateColors()
            }
        }

    private val nextAlarmCallback =
        NextAlarmController.NextAlarmChangeCallback { nextAlarm ->
            nextAlarmIntent = nextAlarm?.showIntent
        }

    override fun onInit() {
        variableDateViewControllerFactory.create(date as VariableDateView).init()

        val fgColor = getFgColor()
        val bgColor = getBgColor()

        iconManager = tintedIconManagerFactory.create(iconContainer, StatusBarLocation.QS)
        iconManager.setTint(fgColor, bgColor)
        mShadeCarrierGroup.updateTextAppearanceAndTint(
            R.style.TextAppearance_QS_Status,
            fgColor,
            bgColor,
        )

        // Configure the correct margins for the system icon container
        val statusIcons = mView.requireViewById<AlphaOptimizedLinearLayout>(R.id.statusIcons)
        SystemStatusIconsLayoutHelper.configurePaddingForNewStatusBarIcons(statusIcons)

        // Configure the compose battery view
        val batteryView = createBatteryComposeView()
        batteryView.setOnClickListener {
            activityStarter.postStartActivityDismissingKeyguard(
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
                0,
            )
        }
        batteryComposeView = batteryView
        mView.requireViewById<ViewGroup>(R.id.hover_system_icons_container).apply {
            addView(batteryView, -1)
        }

        batteryView.setOnClickListener { launchBatteryActivity() }
        readHeaderSettings()

        carrierIconSlots =
            listOf(
                header.context.getString(com.android.internal.R.string.status_bar_mobile),
                header.context.getString(com.android.internal.R.string.status_bar_stacked_mobile),
            )
        mShadeCarrierGroupController =
            shadeCarrierGroupControllerBuilder.setShadeCarrierGroup(mShadeCarrierGroup).build()

        setupDataUsageView(fgColor)

        privacyIconsController.onParentVisible()
    }

    private fun getBgColor() =
        if (notificationShadeBlur()) {
            header.context.getColor(R.color.shade_header_text_color_bg)
        } else {
            android.graphics.Color.BLACK
        }

    private fun getFgColor() =
        if (notificationShadeBlur()) {
            header.context.getColor(R.color.shade_header_text_color)
        } else {
            android.graphics.Color.WHITE
        }

    private fun createBatteryComposeView(): ComposeView {
        return ComposeView(mView.context).apply {
            setContent {
                PlatformTheme {
                    id = R.id.battery_meter_composable_view
                    val showBatteryEstimate by showBatteryEstimate.collectAsStateWithLifecycle()
                    val dark = isSystemInDarkTheme()
                    val viewModel =
                        rememberViewModel(traceName = "UnifiedBattery") {
                            unifiedBatteryViewModelFactory.create()
                        }
                    BatteryWithPercent(
                        modifier = Modifier.wrapContentSize(),
                        viewModel = viewModel,
                        isDarkProvider = { IsAreaDark { dark } },
                        showPercent = viewModel.isBatteryPercentSettingEnabled,
                        showEstimate = showBatteryEstimate,
                    )
                }
            }
        }
    }

    override fun onViewAttached() {
        privacyIconsController.chipVisibilityListener = chipVisibilityListener
        updateVisibility()
        updateTransition()
        updateCarrierGroupPadding()

        header.setOnApplyWindowInsetsListener(insetListener)

        clock.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val newPivot = if (v.isLayoutRtl) v.width.toFloat() else 0f
            v.pivotX = newPivot
            v.pivotY = v.height.toFloat() / 2
        }
        clock.setOnClickListener { launchClockActivity() }
        date.setOnClickListener { launchCalendarActivity() }

        dumpManager.registerDumpable(this)
        configurationController.addCallback(configurationControllerListener)
        demoModeController.addCallback(demoModeReceiver)
        statusBarIconController.addIconGroup(iconManager)
        nextAlarmController.addCallback(nextAlarmCallback)
        systemIconsHoverContainer.setOnHoverListener(
            statusOverlayHoverListenerFactory.createListener(systemIconsHoverContainer)
        )
        registerHeaderSettingsObserver()
        applyHeaderElementsVisibility()
    }

    override fun onViewDetached() {
        clock.setOnClickListener(null)
        date.setOnClickListener(null)
        privacyIconsController.chipVisibilityListener = null
        dumpManager.unregisterDumpable(this::class.java.simpleName)
        configurationController.removeCallback(configurationControllerListener)
        demoModeController.removeCallback(demoModeReceiver)
        statusBarIconController.removeIconGroup(iconManager)
        nextAlarmController.removeCallback(nextAlarmCallback)
        systemIconsHoverContainer.setOnHoverListener(null)
        headerSettingsObserver?.let {
            context.contentResolver.unregisterContentObserver(it)
            headerSettingsObserver = null
        }
    }

    fun disable(state1: Int, state2: Int, animate: Boolean) {
        val disabled = state2 and StatusBarManager.DISABLE2_QUICK_SETTINGS != 0
        if (disabled == qsDisabled) return
        qsDisabled = disabled
        updateVisibility()
    }

    fun startCustomizingAnimation(show: Boolean, duration: Long) {
        header
            .animate()
            .setDuration(duration)
            .alpha(if (show) 0f else 1f)
            .setInterpolator(if (show) Interpolators.ALPHA_OUT else Interpolators.ALPHA_IN)
            .setListener(CustomizerAnimationListener(show))
            .start()
    }

    private fun launchBatteryActivity() {
        activityStarter.postStartActivityDismissingKeyguard(
            Intent(Intent.ACTION_POWER_USAGE_SUMMARY), 0
        )
    }

    @VisibleForTesting
    internal fun launchClockActivity() {
        if (nextAlarmIntent != null) {
            activityStarter.postStartActivityDismissingKeyguard(nextAlarmIntent)
        } else {
            activityStarter.postStartActivityDismissingKeyguard(DEFAULT_CLOCK_INTENT, 0 /*delay */)
        }
    }

    private fun launchCalendarActivity() {
        val intent =
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
        if (intent.resolveActivity(context.packageManager) != null) {
            activityStarter.postStartActivityDismissingKeyguard(intent, 0 /* delay */)
        }
    }

    private fun loadConstraints() {
        // Use resources.getXml instead of passing the resource id due to bug b/205018300
        header
            .getConstraintSet(QQS_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.qqs_header))
        header
            .getConstraintSet(QS_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.qs_header))
        header
            .getConstraintSet(LARGE_SCREEN_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.large_screen_shade_header))
        applyHeaderElementsVisibility()
    }

    private fun updateColors() {
        val fgColor = getFgColor()
        clock.setTextAppearance(R.style.TextAppearance_QS_Status)
        clock.typeface = android.graphics.Typeface.create(
            clock.typeface, android.graphics.Typeface.BOLD
        )
        clock.letterSpacing = -0.02f
        date.setTextAppearance(R.style.TextAppearance_QS_Status)
        date.alpha = 0.88f
        dataUsageView?.apply {
            setTextAppearance(R.style.TextAppearance_QS_Status)
            setTextColor(fgColor)
            styleEditorialDataPill(this, fgColor)
        }
        mShadeCarrierGroup.updateTextAppearanceAndTint(
            R.style.TextAppearance_QS_Status,
            fgColor,
            getBgColor(),
        )
        iconManager.setTint(fgColor, getBgColor())
    }

    private fun styleEditorialDataPill(tv: TextView, fgColor: Int) {
        val d = context.resources.displayMetrics.density
        val padH = (8f * d).toInt()
        val padV = (2f * d).toInt()
        tv.setPaddingRelative(padH, padV, padH, padV)
        tv.textSize = 11.5f
        val bg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 99f * d
            setColor((fgColor and 0x00FFFFFF) or (0x1F shl 24))
            setStroke((1f * d).toInt().coerceAtLeast(1), (fgColor and 0x00FFFFFF) or (0x33 shl 24))
        }
        tv.background = bg
    }

    private fun updateCarrierGroupPadding() {
        clock.doOnLayout {
            val maxClockWidth =
                (clock.width * resources.getFloat(R.dimen.qqs_expand_clock_scale)).toInt()
            mShadeCarrierGroup.setPaddingRelative(maxClockWidth, 0, 0, 0)
        }
    }

    private fun updateConstraintsForInsets(view: MotionLayout, insets: WindowInsets) {
        val insetsProvider = statusBarContentInsetsProvider ?: return
        val cutout = insets.displayCutout.also { this.cutout = it }

        val sbInsets: Insets = insetsProvider.getStatusBarContentInsetsForCurrentRotation()
        // The shade window already insets its content away from the display cutout (see
        // NotificationInsetsImpl). Translate the status bar content insets into this view's
        // coordinate space so the cutout inset is not applied twice on the cutout side.
        val windowInsets = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val shadeInsetLeft = maxOf(windowInsets.left, cutout?.safeInsetLeft ?: 0)
        val shadeInsetRight = maxOf(windowInsets.right, cutout?.safeInsetRight ?: 0)
        val cutoutLeft = (sbInsets.left - shadeInsetLeft).coerceAtLeast(0)
        val cutoutRight = (sbInsets.right - shadeInsetRight).coerceAtLeast(0)
        val hasCornerCutout: Boolean = insetsProvider.currentRotationHasCornerCutout()
        updateQQSPaddings()
        // Set these guides as the left/right limits for content that lives in the top row, using
        // cutoutLeft and cutoutRight
        var changes =
            combinedShadeHeadersConstraintManager.edgesGuidelinesConstraints(
                if (view.isLayoutRtl) cutoutRight else cutoutLeft,
                header.paddingStart,
                if (view.isLayoutRtl) cutoutLeft else cutoutRight,
                header.paddingEnd,
            )

        if (cutout != null) {
            val topCutout = cutout.boundingRectTop
            if (topCutout.isEmpty || hasCornerCutout) {
                changes += combinedShadeHeadersConstraintManager.emptyCutoutConstraints()
            } else {
                changes +=
                    combinedShadeHeadersConstraintManager.centerCutoutConstraints(
                        view.isLayoutRtl,
                        (view.width - view.paddingLeft - view.paddingRight - topCutout.width()) / 2,
                    )
            }
        } else {
            changes += combinedShadeHeadersConstraintManager.emptyCutoutConstraints()
        }

        view.setPadding(view.paddingLeft, sbInsets.top, view.paddingRight, view.paddingBottom)
        view.updateAllConstraints(changes)
        updateBatteryMode()
    }

    private fun updateBatteryMode() {
        qsBatteryModeController.getBatteryMode(cutout, qsExpandedFraction)?.let {
            showBatteryEstimate.value = it == MODE_ESTIMATE
        }
    }

    private fun updateScrollY() {
        if (!largeScreenActive) {
            header.scrollY = qsScrollY
        }
    }

    private fun onShadeExpandedChanged() {
        if (qsVisible) {
            privacyIconsController.startListening()
            refreshDataUsageAsync()
        } else {
            privacyIconsController.stopListening()
        }
        updateVisibility()
        updatePosition()
    }

    private fun onHeaderStateChanged() {
        updateTransition()
    }

    /**
     * If not using [combinedHeaders] this should only be visible on large screen. Else, it should
     * be visible any time the QQS/QS shade is open.
     */
    private fun updateVisibility() {
        val visibility =
            if (qsDisabled) {
                View.GONE
            } else if (qsVisible && !customizing) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
        if (header.visibility != visibility) {
            header.visibility = visibility
            visible = visibility == View.VISIBLE
        }
    }

    private fun updateTransition() {
        if (largeScreenActive) {
            logInstantEvent("Large screen constraints set")
            header.setTransition(LARGE_SCREEN_HEADER_TRANSITION_ID)
            systemIconsHoverContainer.isClickable = true
            systemIconsHoverContainer.setOnClickListener { shadeCollapseAction?.run() }
        } else {
            logInstantEvent("Small screen constraints set")
            header.setTransition(HEADER_TRANSITION_ID)
            systemIconsHoverContainer.setOnClickListener(null)
            systemIconsHoverContainer.isClickable = false
        }

        lastInsets?.let { updateConstraintsForInsets(header, it) }

        header.jumpToState(header.startState)
        updatePosition()
        updateScrollY()
    }

    private fun updatePosition() {
        if (!largeScreenActive && visible) {
            logInstantEvent("updatePosition: $qsExpandedFraction")
            header.progress = qsExpandedFraction
            updateBatteryMode()
        }
    }

    private fun logInstantEvent(message: String) {
        Trace.instantForTrack(TRACE_TAG_APP, "LargeScreenHeaderController", message)
    }

    private fun updateListeners() {
        mShadeCarrierGroupController.setListening(visible)
        if (visible) {
            singleCarrier = mShadeCarrierGroupController.isSingleCarrier
            updateIgnoredSlots()
            mShadeCarrierGroupController.setOnSingleCarrierChangedListener {
                singleCarrier = it
                updateIgnoredSlots()
            }
        } else {
            mShadeCarrierGroupController.setOnSingleCarrierChangedListener(null)
        }
    }

    private fun updateIgnoredSlots() {
        // switching from QQS to QS state halfway through the transition
        if (singleCarrier || (!largeScreenActive && qsExpandedFraction < 0.5)) {
            iconContainer.removeIgnoredSlots(carrierIconSlots)
        } else {
            iconContainer.addIgnoredSlots(carrierIconSlots)
        }
    }

    private fun updateResources() {
        roundedCorners = resources.getDimensionPixelSize(R.dimen.rounded_corner_content_padding)
        val padding = resources.getDimensionPixelSize(R.dimen.qs_panel_padding)
        header.setPadding(padding, header.paddingTop, padding, header.paddingBottom)
        updateQQSPaddings()
        qsBatteryModeController.updateResources()
    }

    private fun updateQQSPaddings() {
        val clockPaddingStart =
            resources.getDimensionPixelSize(R.dimen.status_bar_left_clock_starting_padding)
        val clockPaddingEnd =
            resources.getDimensionPixelSize(R.dimen.status_bar_left_clock_end_padding)
        clock.setPaddingRelative(
            clockPaddingStart,
            clock.paddingTop,
            clockPaddingEnd,
            clock.paddingBottom,
        )
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("visible: $visible")
        pw.println("shadeExpanded: $qsVisible")
        pw.println("shadeExpandedFraction: $shadeExpandedFraction")
        pw.println("active: $largeScreenActive")
        pw.println("qsExpandedFraction: $qsExpandedFraction")
        pw.println("qsScrollY: $qsScrollY")
        pw.println("currentState: ${header.currentState.stateToString()}")
    }

    private fun MotionLayout.updateConstraints(@IdRes state: Int, update: ConstraintChange) {
        val constraints = getConstraintSet(state)
        constraints.update()
        updateState(state, constraints)
    }

    /**
     * Updates the [ConstraintSet] for the case of combined headers.
     *
     * Only non-`null` changes are applied to reduce the number of rebuilding in the [MotionLayout].
     */
    private fun MotionLayout.updateAllConstraints(updates: ConstraintsChanges) {
        if (updates.qqsConstraintsChanges != null) {
            updateConstraints(QQS_HEADER_CONSTRAINT, updates.qqsConstraintsChanges)
        }
        if (updates.qsConstraintsChanges != null) {
            updateConstraints(QS_HEADER_CONSTRAINT, updates.qsConstraintsChanges)
        }
        if (updates.largeScreenConstraintsChanges != null) {
            updateConstraints(LARGE_SCREEN_HEADER_CONSTRAINT, updates.largeScreenConstraintsChanges)
        }
        applyHeaderElementsVisibility()
    }

    private fun setupDataUsageView(fgColor: Int) {
        if (dataUsageView != null) return
        val tv = header.findViewById<TextView>(R.id.qs_header_data_usage) ?: return
        tv.apply {
            setTextAppearance(R.style.TextAppearance_QS_Status)
            setTextColor(fgColor)
            styleEditorialDataPill(this, fgColor)
            visibility = View.GONE
            setOnClickListener {
                activityStarter.postStartActivityDismissingKeyguard(
                    Intent(android.provider.Settings.ACTION_DATA_USAGE_SETTINGS),
                    0,
                )
            }
        }
        dataUsageView = tv
    }

    private fun refreshDataUsageAsync() {
        val tv = dataUsageView ?: return
        if (!showHeaderDataUsage) {
            applyHeaderElementsVisibility()
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDataUsageRefreshMs < 30_000L && tv.text.isNotEmpty()) {
            applyHeaderElementsVisibility()
            return
        }
        lastDataUsageRefreshMs = now
        val appCtx = context.applicationContext
        java.util.concurrent.Executors.newSingleThreadExecutor().let { exec ->
            exec.execute {
                val label = queryTodayDataUsageLabel(appCtx)
                header.post {
                    if (showHeaderDataUsage && label != null) {
                        tv.text = label
                    } else {
                        tv.text = ""
                    }
                    applyHeaderElementsVisibility()
                }
                exec.shutdown()
            }
        }
    }

    private fun queryTodayDataUsageLabel(ctx: android.content.Context): String? {
        return runCatching {
            val nsm = ctx.getSystemService(android.app.usage.NetworkStatsManager::class.java)
                ?: return null
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val startMs = cal.timeInMillis
            val endMs = System.currentTimeMillis()
            var total = 0L
            runCatching {
                val mobile = nsm.querySummaryForDevice(
                    android.net.ConnectivityManager.TYPE_MOBILE, null, startMs, endMs
                )
                if (mobile != null) total += mobile.rxBytes + mobile.txBytes
            }
            runCatching {
                val wifi = nsm.querySummaryForDevice(
                    android.net.ConnectivityManager.TYPE_WIFI, "", startMs, endMs
                )
                if (wifi != null) total += wifi.rxBytes + wifi.txBytes
            }
            val formatted = android.text.format.Formatter.formatShortFileSize(ctx, total)
            val isEs = java.util.Locale.getDefault().language.startsWith("es")
            if (isEs) "$formatted hoy" else "$formatted today"
        }.getOrNull()
    }

    private fun readHeaderSettings() {
        val cr = context.contentResolver
        showHeaderCarrier = runCatching {
            Settings.Secure.getIntForUser(cr, "custom_qs_header_carrier", 1, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(true)
        showHeaderBattery = runCatching {
            Settings.Secure.getIntForUser(cr, "custom_qs_header_battery", 1, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(true)
        showHeaderDate = runCatching {
            Settings.Secure.getIntForUser(cr, "custom_qs_header_date", 1, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(true)
        showHeaderDataUsage = runCatching {
            Settings.Secure.getIntForUser(cr, "custom_qs_data_usage", 1, UserHandle.USER_CURRENT) == 1
        }.getOrDefault(true)
    }

    private fun registerHeaderSettingsObserver() {
        if (headerSettingsObserver != null) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                readHeaderSettings()
                applyHeaderElementsVisibility()
                if (qsVisible) refreshDataUsageAsync()
            }
        }
        headerSettingsObserver = observer
        val cr = context.contentResolver
        listOf(
            "custom_qs_header_carrier",
            "custom_qs_header_battery",
            "custom_qs_header_date",
            "custom_qs_data_usage",
        ).forEach { key ->
            runCatching {
                cr.registerContentObserver(
                    Settings.Secure.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
            }
        }
    }

    private fun applyHeaderElementsVisibility() {
        val dateVis = if (showHeaderDate) View.VISIBLE else View.INVISIBLE
        val carrierVis = if (showHeaderCarrier) View.VISIBLE else View.INVISIBLE
        val hasDataUsage = showHeaderDataUsage && !dataUsageView?.text.isNullOrEmpty()
        val qsDataVis = if (hasDataUsage) View.VISIBLE else View.GONE
        (header as? androidx.constraintlayout.motion.widget.MotionLayout)?.let { ml ->
            listOf(QQS_HEADER_CONSTRAINT, QS_HEADER_CONSTRAINT, LARGE_SCREEN_HEADER_CONSTRAINT).forEach { setId ->
                ml.getConstraintSet(setId)?.apply {
                    setVisibilityMode(date.id, androidx.constraintlayout.widget.ConstraintSet.VISIBILITY_MODE_IGNORE)
                    setVisibilityMode(mShadeCarrierGroup.id, androidx.constraintlayout.widget.ConstraintSet.VISIBILITY_MODE_IGNORE)
                }
            }
        }
        date.visibility = dateVis
        mShadeCarrierGroup.visibility = carrierVis
        batteryComposeView?.visibility = if (showHeaderBattery) View.VISIBLE else View.GONE

        // Update leading bullet separator if date visibility changed
        dataUsageView?.let { tv ->
            val raw = tv.text?.toString().orEmpty().removePrefix("· ").trim()
            if (raw.isNotEmpty()) {
                val desired = if (showHeaderDate) "· $raw" else raw
                if (tv.text.toString() != desired) tv.text = desired
            }
        }

        listOf(
            QQS_HEADER_CONSTRAINT,
            QS_HEADER_CONSTRAINT,
            LARGE_SCREEN_HEADER_CONSTRAINT,
        ).forEach { stateId ->
            val cs = header.getConstraintSet(stateId) ?: return@forEach
            cs.setVisibility(R.id.date, dateVis)
            cs.setVisibility(R.id.carrier_group, carrierVis)
            if (!showHeaderCarrier) {
                cs.setAlpha(R.id.carrier_group, 0f)
            } else if (stateId != QQS_HEADER_CONSTRAINT) {
                cs.setAlpha(R.id.carrier_group, 1f)
            }
            if (stateId == QS_HEADER_CONSTRAINT) {
                cs.setVisibility(R.id.qs_header_data_usage, qsDataVis)
                cs.setAlpha(R.id.qs_header_data_usage, if (hasDataUsage) 1f else 0f)
            } else {
                cs.setVisibility(R.id.qs_header_data_usage, View.GONE)
                cs.setAlpha(R.id.qs_header_data_usage, 0f)
            }
            header.updateState(stateId, cs)
        }
    }

    @VisibleForTesting internal fun simulateViewDetached() = this.onViewDetached()

    inner class CustomizerAnimationListener(private val enteringCustomizing: Boolean) :
        AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            super.onAnimationEnd(animation)
            header.animate().setListener(null)
            if (enteringCustomizing) {
                customizing = true
            }
        }

        override fun onAnimationStart(animation: Animator) {
            super.onAnimationStart(animation)
            if (!enteringCustomizing) {
                customizing = false
            }
        }
    }
}
