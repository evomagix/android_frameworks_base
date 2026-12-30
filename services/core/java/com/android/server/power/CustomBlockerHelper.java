/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.power;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import com.android.internal.os.BackgroundThread;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Lightweight Wakelock Blocker helper for PowerManagerService.
 * Tracks seen partial wakelock tags and blocks user-selected non-critical tags.
 */
final class CustomBlockerHelper {

    static final String KEY_WAKELOCK_BLOCKER_ENABLED = "custom_wakelock_blocker_enabled";
    static final String KEY_BLOCKED_WAKELOCKS = "custom_blocked_wakelocks";
    static final String KEY_SEEN_WAKELOCKS = "custom_seen_wakelocks";

    private static final int MAX_SEEN = 120;
    private static final long FLUSH_INTERVAL_MS = 15_000L;

    private static final Object sLock = new Object();
    private static final LinkedHashSet<String> sSeen = new LinkedHashSet<>();
    private static long sLastFlushMs = 0L;
    private static boolean sDirty = false;

    private static volatile String sCachedBlockedRaw;
    private static volatile Set<String> sCachedBlocked = Collections.emptySet();

    private CustomBlockerHelper() {}

    static boolean isProtectedTag(String tag) {
        if (TextUtils.isEmpty(tag)) return true;
        return tag.startsWith("PowerManagerService")
                || tag.startsWith("ActivityManager")
                || tag.startsWith("WindowManager")
                || tag.startsWith("AudioMix")
                || tag.startsWith("Telecom")
                || tag.startsWith("*alarm*")
                || tag.startsWith("*job*")
                || tag.equals("RILJ")
                || tag.equals("Keyguard");
    }

    static boolean checkAndTrackWakeLock(Context context, String tag) {
        if (context == null || TextUtils.isEmpty(tag) || isProtectedTag(tag)) {
            return false;
        }
        recordSeen(context, tag);
        try {
            final ContentResolver cr = context.getContentResolver();
            if (cr == null) return false;
            if (Settings.Global.getInt(cr, KEY_WAKELOCK_BLOCKER_ENABLED, 0) != 1) {
                return false;
            }
            final String raw = Settings.Global.getString(cr, KEY_BLOCKED_WAKELOCKS);
            if (TextUtils.isEmpty(raw)) return false;
            if (!raw.equals(sCachedBlockedRaw)) {
                final Set<String> next = new HashSet<>();
                for (String item : raw.split("\\|")) {
                    final String t = item.trim();
                    if (!t.isEmpty()) next.add(t);
                }
                sCachedBlocked = next;
                sCachedBlockedRaw = raw;
            }
            return sCachedBlocked.contains(tag);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void recordSeen(Context context, String tag) {
        final String clean = tag.replace("|", "_").trim();
        if (clean.isEmpty()) return;
        final String snapshot;
        synchronized (sLock) {
            if (sSeen.add(clean)) {
                while (sSeen.size() > MAX_SEEN) {
                    sSeen.remove(sSeen.iterator().next());
                }
                sDirty = true;
            }
            final long now = SystemClock.elapsedRealtime();
            if (!sDirty || (now - sLastFlushMs) < FLUSH_INTERVAL_MS) {
                return;
            }
            sLastFlushMs = now;
            sDirty = false;
            snapshot = String.join("|", sSeen);
        }
        final Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        BackgroundThread.getHandler().post(() -> {
            try {
                Settings.Global.putString(appCtx.getContentResolver(), KEY_SEEN_WAKELOCKS, snapshot);
            } catch (Throwable ignored) {
            }
        });
    }
}
