/*
 * SPDX-FileCopyrightText: 2026 GrapheneOS
 * SPDX-FileCopyrightText: 2026 VoltageOS
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.clipboard;

import static android.content.Context.DEVICE_ID_INVALID;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.UidObserver;
import android.content.ClipDescription;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManagerInternal;
import android.os.Binder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.server.LocalServices;
import com.android.server.clipboard.ClipboardService.Clipboard;
import com.android.server.pm.pkg.PackageStateInternal;
import com.android.server.pm.pkg.PackageUserStateInternal;

/**
 * Applies the per-app clipboard read setting and tracks trusted paste authorization grants.
 */
final class ClipboardAccess {
    private static final String TAG = "ClipboardAccess";

    static final String SETTING_DEFAULT_PASTE_ONLY = "custom_secure_paste_default";
    static final String SETTING_BLOCKED_NOTIFY = "custom_secure_paste_notify";
    static final String SETTING_ALLOWED_PKGS = "custom_secure_paste_allowed_pkgs";
    static final String SETTING_BLOCKED_PKGS = "custom_secure_paste_blocked_pkgs";
    static final String SETTING_MUTED_PKGS = "custom_secure_paste_muted_pkgs";

    private static final long PASTE_GRANT_DISPATCH_TIMEOUT_MILLIS = 5000L;
    private static final long PASTE_GRANT_READ_WINDOW_MILLIS = 1000L;

    private final Context mContext;
    private final ClipboardService mService;
    private final PackageManagerInternal mPmi;
    private final Object mLock;

    @GuardedBy("mLock")
    private final SparseArray<PasteGrantRecord> mPasteGrantsByUid = new SparseArray<>();

    ClipboardAccess(@NonNull Context context, @NonNull ClipboardService service,
            @NonNull Object lock) {
        mContext = context;
        mService = service;
        mLock = lock;
        mPmi = LocalServices.getService(PackageManagerInternal.class);
        registerUidObserver();
    }

    void createPasteGrantForDevice(int intendingUid, int requestedDeviceId) {
        final int intendingUserId = UserHandle.getUserId(intendingUid);
        final int intendingDeviceId = mService.getIntendingDeviceId(
                requestedDeviceId, intendingUid);
        if (intendingDeviceId == DEVICE_ID_INVALID) {
            Slog.i(TAG, "createPasteGrantForDevice: invalid deviceId for uid:" + intendingUid
                    + " deviceId:" + requestedDeviceId);
            return;
        }

        synchronized (mLock) {
            final Clipboard clipboard = mService.getClipboardLocked(intendingUserId,
                    intendingDeviceId);
            if (clipboard == null) {
                return;
            }

            final long elapsedRealtime = SystemClock.elapsedRealtime();
            final PasteGrantRecord record = new PasteGrantRecord(intendingDeviceId,
                    clipboard.primaryClipGeneration,
                    elapsedRealtime + PASTE_GRANT_DISPATCH_TIMEOUT_MILLIS);
            mPasteGrantsByUid.put(intendingUid, record);
        }
    }

    private void removePasteGrantForUid(int intendingUid) {
        synchronized (mLock) {
            mPasteGrantsByUid.remove(intendingUid);
        }
    }

    enum PayloadReadAccess {
        DENIED,
        CLIP_OWNER,
        PERSISTENT_APP_SETTING,
        PASTE_GRANT,
    }

    @GuardedBy("mLock")
    PayloadReadAccess getPayloadReadAccessLocked(boolean readAllowedForPackage, int intendingUid,
            int intendingUserId, int intendingDeviceId) {
        final Clipboard clipboard = mService.getClipboardLocked(intendingUserId,
                intendingDeviceId);
        if (clipboard != null && clipboard.primaryClip != null
                && clipboard.primaryClipUid == intendingUid) {
            return PayloadReadAccess.CLIP_OWNER;
        }
        if (clipboardReadAllowedByPasteGrantLocked(
                intendingUid, intendingUserId, intendingDeviceId)) {
            return PayloadReadAccess.PASTE_GRANT;
        }
        return readAllowedForPackage
                ? PayloadReadAccess.PERSISTENT_APP_SETTING
                : PayloadReadAccess.DENIED;
    }

    @GuardedBy("mLock")
    private boolean clipboardReadAllowedByPasteGrantLocked(int intendingUid, int intendingUserId,
            int intendingDeviceId) {
        final PasteGrantRecord record = mPasteGrantsByUid.get(intendingUid);
        if (record == null || !record.isForDevice(intendingDeviceId)) {
            return false;
        }

        final Clipboard clipboard = mService.getClipboardLocked(intendingUserId,
                intendingDeviceId);
        if (clipboard == null
                || !record.isValidFor(clipboard, SystemClock.elapsedRealtime())) {
            mPasteGrantsByUid.remove(intendingUid);
            return false;
        }
        return true;
    }

    @GuardedBy("mLock")
    void activatePasteGrantOnPrimaryClipReadLocked(int intendingUid, @NonNull Clipboard clipboard) {
        final long elapsedRealtime = SystemClock.elapsedRealtime();
        final PasteGrantRecord record = mPasteGrantsByUid.get(intendingUid);
        if (record != null && record.isForClipboard(clipboard)) {
            record.startReadWindow(elapsedRealtime);
        }
    }

    @GuardedBy("mLock")
    @Nullable
    ClipDescription getPrimaryClipDescriptionLocked(boolean readAllowedForPackage,
            int intendingUid, int intendingUserId, int intendingDeviceId) {
        final PayloadReadAccess access = getPayloadReadAccessLocked(readAllowedForPackage,
                intendingUid, intendingUserId, intendingDeviceId);
        final Clipboard clipboard = mService.getClipboardLocked(intendingUserId,
                intendingDeviceId);
        final ClipDescription description = clipboard != null && clipboard.primaryClip != null
                ? clipboard.primaryClip.getDescription() : null;
        if (description == null || access != PayloadReadAccess.DENIED) {
            return description;
        }

        final String[] mimeTypes = new String[description.getMimeTypeCount()];
        for (int i = 0; i < mimeTypes.length; i++) {
            mimeTypes[i] = description.getMimeType(i);
        }
        final ClipDescription descriptionWithoutLabel = new ClipDescription(null, mimeTypes);
        descriptionWithoutLabel.setTimestamp(description.getTimestamp());
        descriptionWithoutLabel.setIsStyledText(description.isStyledText());
        return descriptionWithoutLabel;
    }

    @GuardedBy("mLock")
    boolean hasClipboardTextLocked(boolean readAllowedForPackage, int intendingUid,
            int intendingUserId, int intendingDeviceId) {
        final PayloadReadAccess access = getPayloadReadAccessLocked(readAllowedForPackage,
                intendingUid, intendingUserId, intendingDeviceId);
        final Clipboard clipboard = mService.getClipboardLocked(intendingUserId,
                intendingDeviceId);
        if (clipboard == null || clipboard.primaryClip == null) {
            return false;
        }
        if (access == PayloadReadAccess.DENIED) {
            return true;
        }
        final CharSequence text = clipboard.primaryClip.getItemAt(0).getText();
        return text != null && text.length() > 0;
    }

    boolean clipboardReadAllowedForPackage(String packageName, int intendingUid,
            int intendingUserId, boolean isDefaultIme) {
        return getClipboardReadPolicyForPackage(packageName, intendingUid, intendingUserId,
                isDefaultIme).readAllowed;
    }

    ClipboardReadPolicy getClipboardReadPolicyForPackage(String packageName, int intendingUid,
            int intendingUserId, boolean isDefaultIme) {
        final PackageStateInternal packageState = mPmi.getPackageStateInternal(packageName);
        if (packageState == null
                || packageState.getAppId() != UserHandle.getAppId(intendingUid)) {
            return ClipboardReadPolicy.DENIED;
        }
        final PackageUserStateInternal userState =
                packageState.getUserStateOrDefault(intendingUserId);
        if (!userState.isInstalled() || userState.isHidden()) {
            return ClipboardReadPolicy.DENIED;
        }

        final long token = Binder.clearCallingIdentity();
        try {
            final ContentResolver cr = mContext.getContentResolver();
            // Explicit per-app overrides take precedence (even for system apps)
            final String blockedList = Settings.Secure.getStringForUser(
                    cr, SETTING_BLOCKED_PKGS, intendingUserId);
            final String allowedList = Settings.Secure.getStringForUser(
                    cr, SETTING_ALLOWED_PKGS, intendingUserId);

            final boolean readAllowed;
            if (containsPackage(allowedList, packageName)) {
                readAllowed = true;
            } else if (containsPackage(blockedList, packageName)) {
                readAllowed = false;
            } else if (packageState.isSystem() || isDefaultIme) {
                readAllowed = true;
            } else {
                // Default policy: 0 = allow by default, 1 = paste only for third-party apps
                readAllowed = Settings.Secure.getIntForUser(
                        cr, SETTING_DEFAULT_PASTE_ONLY, 0, intendingUserId) == 0;
            }

            if (readAllowed) {
                return ClipboardReadPolicy.ALLOWED;
            }
            final boolean globalNotify = Settings.Secure.getIntForUser(
                    cr, SETTING_BLOCKED_NOTIFY, 1, intendingUserId) != 0;
            final String mutedList = Settings.Secure.getStringForUser(
                    cr, SETTING_MUTED_PKGS, intendingUserId);
            final boolean showNotify = globalNotify && !containsPackage(mutedList, packageName);
            return new ClipboardReadPolicy(false, showNotify);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean containsPackage(@Nullable String pipeList, @NonNull String pkg) {
        if (pipeList == null || pipeList.isEmpty()) {
            return false;
        }
        int start = 0;
        final int len = pipeList.length();
        final int pkgLen = pkg.length();
        while (start < len) {
            int end = pipeList.indexOf('|', start);
            if (end < 0) end = len;
            if (end - start == pkgLen && pipeList.regionMatches(start, pkg, 0, pkgLen)) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    static final class ClipboardReadPolicy {
        static final ClipboardReadPolicy DENIED = new ClipboardReadPolicy(false, false);
        static final ClipboardReadPolicy ALLOWED = new ClipboardReadPolicy(true, false);

        final boolean readAllowed;
        final boolean showAccessDeniedNotification;

        ClipboardReadPolicy(boolean readAllowed, boolean showAccessDeniedNotification) {
            this.readAllowed = readAllowed;
            this.showAccessDeniedNotification = showAccessDeniedNotification;
        }
    }

    private void registerUidObserver() {
        try {
            ActivityManager.getService().registerUidObserver(new UidObserver() {
                @Override
                public void onUidGone(int uid, boolean disabled) {
                    removePasteGrantForUid(uid);
                }
            }, ActivityManager.UID_OBSERVER_GONE, ActivityManager.PROCESS_STATE_UNKNOWN, null);
        } catch (RemoteException e) {
            // ignored; both services live in system_server
        }
    }

    private static final class PasteGrantRecord {
        private final int mDeviceId;
        private final int mClipGeneration;
        private long mExpiryElapsedRealtime;
        private boolean mReadWindowStarted;

        private PasteGrantRecord(int deviceId, int clipGeneration, long expiryElapsedRealtime) {
            mDeviceId = deviceId;
            mClipGeneration = clipGeneration;
            mExpiryElapsedRealtime = expiryElapsedRealtime;
        }

        private boolean isValidFor(@NonNull Clipboard clipboard, long elapsedRealtime) {
            return isForClipboard(clipboard)
                    && mExpiryElapsedRealtime >= elapsedRealtime;
        }

        private boolean isForClipboard(@NonNull Clipboard clipboard) {
            return isForDevice(clipboard.deviceId)
                    && mClipGeneration == clipboard.primaryClipGeneration;
        }

        private boolean isForDevice(int deviceId) {
            return mDeviceId == deviceId;
        }

        private void startReadWindow(long elapsedRealtime) {
            if (!mReadWindowStarted) {
                mReadWindowStarted = true;
                mExpiryElapsedRealtime = elapsedRealtime + PASTE_GRANT_READ_WINDOW_MILLIS;
            }
        }
    }
}
