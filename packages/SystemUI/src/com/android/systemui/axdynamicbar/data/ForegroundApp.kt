package com.android.systemui.axdynamicbar.data

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.view.Display
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal data class ForegroundApp(val packageName: String, val userId: Int)

internal fun observeForegroundApp(displayId: Int? = Display.DEFAULT_DISPLAY) =
    callbackFlow {
            val listener =
                object : TaskStackChangeListener {
                    override fun onTaskStackChanged() {
                        trySend(Unit)
                    }

                    override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
                        trySend(Unit)
                    }

                    override fun onTaskRemoved(taskId: Int) {
                        trySend(Unit)
                    }

                    override fun onActivityUnpinned() {
                        trySend(Unit)
                    }

                    override fun onTaskDisplayChanged(taskId: Int, newDisplayId: Int) {
                        trySend(Unit)
                    }
                }
            val listeners = TaskStackChangeListeners.getInstance()
            listeners.registerTaskStackListener(listener)
            trySend(Unit)
            awaitClose { listeners.unregisterTaskStackListener(listener) }
        }
        .buffer(Channel.CONFLATED)
        .map {
            runCatching {
                    ActivityTaskManager.getService().focusedRootTaskInfo
                        ?.takeIf { displayId == null || it.displayId == displayId }
                        ?.let { task ->
                            task.topActivity?.let {
                                ForegroundApp(it.packageName, task.userId)
                            }
                        }
                }
                .getOrNull()
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
