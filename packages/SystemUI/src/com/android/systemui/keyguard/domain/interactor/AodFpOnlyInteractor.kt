/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.domain.interactor

import android.os.UserHandle
import android.provider.Settings.Secure.DOZE_FP_ONLY
import android.provider.Settings.Secure.DOZE_PICK_UP_GESTURE_AMBIENT_FP_ONLY
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryUdfpsInteractor
import com.android.systemui.user.data.repository.UserRepository
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

@SysUISingleton
class AodFpOnlyInteractor
@Inject
constructor(
    secureSettings: SecureSettings,
    userRepository: UserRepository,
    udfpsInteractor: DeviceEntryUdfpsInteractor,
    keyguardInteractor: KeyguardInteractor,
    @Background backgroundDispatcher: CoroutineDispatcher,
    @Application applicationScope: CoroutineScope,
) {
    private val settings =
        combine(
                userRepository.selectedUserInfo,
                secureSettings
                    .observerFlow(
                        UserHandle.USER_ALL, DOZE_FP_ONLY, DOZE_PICK_UP_GESTURE_AMBIENT_FP_ONLY
                    )
                    .onStart { emit(Unit) },
            ) { user, _ ->
                FingerprintOnlySettings(
                    aod = secureSettings.getIntForUser(DOZE_FP_ONLY, 0, user.id) == 1,
                    pickup =
                        secureSettings.getIntForUser(
                            DOZE_PICK_UP_GESTURE_AMBIENT_FP_ONLY, 0, user.id
                        ) == 1,
                )
            }
            .flowOn(backgroundDispatcher)

    val isActive =
        combine(
                settings,
                udfpsInteractor.isUdfpsSupported,
                udfpsInteractor.isUdfpsEnrolledAndEnabled,
                keyguardInteractor.isDozing,
                keyguardInteractor.isPickupPulse,
            ) { settings, supported, enrolled, dozing, pickupPulse ->
                dozing && supported && (settings.aod || (settings.pickup && pickupPulse && enrolled))
            }
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private data class FingerprintOnlySettings(val aod: Boolean, val pickup: Boolean)
}
