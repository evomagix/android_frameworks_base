/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.wallpapers

import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.res.Resources
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.settings.UserTracker
import java.io.IOException
import java.util.concurrent.Executor
import javax.inject.Inject

/** Sets the default lock screen wallpaper, as the platform only ever shows the home one. */
@SysUISingleton
class DefaultWallpaperPair
@Inject
constructor(
    @Application private val context: Context,
    private val userTracker: UserTracker,
    @Background private val executor: Executor,
) : CoreStartable {

    override fun start() {
        userTracker.addCallback(
            object : UserTracker.Callback {
                override fun onUserChanged(newUser: Int, userContext: Context) = set(newUser)
            },
            executor,
        )
        executor.execute { set(userTracker.userId) }
    }

    private fun set(user: Int) {
        val setUp =
            Settings.Secure.getIntForUser(
                context.contentResolver,
                Settings.Secure.USER_SETUP_COMPLETE,
                0,
                user,
            )
        if (setUp != 0) return
        val userContext = context.createContextAsUser(UserHandle.of(user), 0)
        val wm = userContext.getSystemService(WallpaperManager::class.java) ?: return
        if (wm.getWallpaperId(FLAG_LOCK) >= 0 || wm.wallpaperInfo != null) return
        try {
            val lockResId = context.resources.getIdentifier(
                "default_lock_wallpaper", "drawable", "android"
            )
            if (lockResId == 0) return
            val picture = context.resources.openRawResource(lockResId)
            picture.use { wm.setStream(it, null, false, FLAG_LOCK) }
            // The theme's colours come from the wallpaper set last, which is to be this one.
            WallpaperManager.openDefaultWallpaper(userContext, FLAG_SYSTEM)?.use {
                wm.setStream(it, null, false, FLAG_SYSTEM)
            }
        } catch (e: Resources.NotFoundException) {
            // This device has no default lock screen wallpaper.
        } catch (e: IOException) {
            Log.w(TAG, "Cannot set the default wallpapers", e)
        }
    }

    private companion object {
        const val TAG = "DefaultWallpaperPair"
    }
}
