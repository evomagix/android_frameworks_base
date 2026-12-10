package com.android.systemui.axdynamicbar.ui

import android.content.Context
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.custom.DriftBootTick
import javax.inject.Inject

@SysUISingleton
class AxDynamicBarManager
@Inject
constructor(
    private val viewModel: AxDynamicBarChipViewModel,
    private val expandedPanel: AxDynamicBarExpandedPanel,
    @Application private val context: Context,
) : CoreStartable {

    override fun start() {
        // CustomOS: one subtle tick while the boot animation is loading
        DriftBootTick.onSystemUiStart(context)
        // CustomOS: "Restart SystemUI" button in Custom Enhancements
        com.android.systemui.custom.DriftSystemUiRestart.register(context)
        viewModel.interactor.init()
        expandedPanel.init()
    }
}

