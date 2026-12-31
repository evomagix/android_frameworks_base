/*
 * Copyright (C) 2025-2026 AxionOS
 * Copyright (C) 2026 Evolution-X
 * Copyright (C) 2026 CustomOS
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
package com.android.server.spoof;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.security.pif.PlayIntegritySpoofService;
import android.security.trickystore.TrickyStoreService;
import android.text.TextUtils;
import android.util.Slog;

import com.android.internal.os.BackgroundThread;
import com.android.server.SystemService;
import com.android.server.pm.AppsFilterBase;
import com.android.server.security.rkp.DuckRkpManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class AxSpoofManagerService extends SystemService {
    private static final String TAG = "AxSpoofManager";

    private static final String VENDING_PACKAGE = "com.android.vending";
    private static final String DROIDGUARD_PROCESS = "com.google.android.gms.unstable";
    private static final String PHOTOS_PACKAGE = "com.google.android.apps.photos";
    private static final String WALLET_PACKAGE = "com.google.android.apps.walletnfcrel";
    private static final String NETFLIX_PACKAGE = "com.netflix.mediaclient";

    // Default Pixel Beta profile seeded once on a fresh flash so Basic + Device
    // Integrity works out of the box before the user fetches a newer Canary/Beta profile.
    private static final String DEFAULT_PIF_JSON = "{\n"
            + "  \"MANUFACTURER\": \"Google\",\n"
            + "  \"MODEL\": \"Pixel 9 Pro XL\",\n"
            + "  \"BRAND\": \"google\",\n"
            + "  \"PRODUCT\": \"komodo_beta\",\n"
            + "  \"DEVICE\": \"komodo\",\n"
            + "  \"FINGERPRINT\": \"google/komodo_beta/komodo:16/BP41.250822.010/14056002:user/release-keys\",\n"
            + "  \"SECURITY_PATCH\": \"2026-09-05\",\n"
            + "  \"DEVICE_INITIAL_SDK_INT\": \"34\",\n"
            + "  \"spoofBuild\": true,\n"
            + "  \"spoofProps\": true,\n"
            + "  \"spoofVendingBuild\": true,\n"
            + "  \"spoofVendingSdk\": false,\n"
            + "  \"spoofProvider\": false,\n"
            + "  \"spoofSignature\": false\n"
            + "}";

    private static final String[] WATCHED_KEYS = {
            Settings.Secure.SPOOF_PIF_CONFIG,
            Settings.Secure.SPOOF_PIF_PHOTOS,
            Settings.Secure.SPOOF_NETFLIX,
            Settings.Secure.SPOOF_GAMEPROPS_CONFIG,
            Settings.Secure.SPOOF_TRICKYSTORE_ENABLED,
            Settings.Secure.SPOOF_TRICKYSTORE_AUTO_TARGET,
            Settings.Secure.SPOOF_TRICKYSTORE_TARGET,
            Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX,
            Settings.Secure.SPOOF_TRICKYSTORE_PATCH,
            Settings.Secure.SPOOF_DUCK_RKP_ENABLED,
            Settings.Secure.SPOOF_TENSOR_TARGETS,
            Settings.Secure.SPOOF_BANKING_AUTO_HIDE,
            Settings.Secure.CUSTOM_SANDBOX_HIDE_RULES,
    };

    // Known banking, fintech, and e-government keywords/prefixes for automatic
    // Hide Dev/ADB + Hide A11y protection when SPOOF_BANKING_AUTO_HIDE is enabled.
    private static final Set<String> BANKING_PACKAGES = Set.of(
            "com.bbva.bbvacontigo",
            "es.bancosantander.apps",
            "es.lacaixa.mobile.android.newwapicon",
            "com.imaginbank.app",
            "www.ingdirect.nativeframe",
            "net.inverline.bancosabadell.officelocator.android",
            "es.openbank.mobile",
            "com.bankinter.launcher",
            "es.evobanco.bancamovil",
            "es.ibercaja.ibercajaapp",
            "es.unicaja.univia",
            "es.kutxabank.android",
            "es.abanca.bancamovil",
            "es.cajamar.wefferent",
            "com.revolut.revolut",
            "de.number26.android",
            "com.transferwise.android",
            "de.traderepublic.app",
            "com.myinvestor.app",
            "com.paypal.android.p2pmobile",
            "com.google.android.apps.walletnfcrel",
            "com.google.android.apps.nbu.paisa.user",
            "es.gob.clave",
            "es.gob.carpeta",
            "es.dgt.midgt",
            "es.aeat.app",
            "com.mercadopago.wallet",
            "com.nu.production",
            "com.chase.sig.android",
            "com.infonow.bofa",
            "com.citi.citimobile",
            "uk.co.hsbc.hsbcukmobilebanking",
            "com.barclays.android.barclaysmobilebanking",
            "co.uk.getmondo",
            "com.starlingbank.android",
            "com.bunq.android",
            "com.binance.dev",
            "com.coinbase.android",
            "com.kraken.invest.app"
    );

    private static final String[] BANKING_KEYWORDS = {
            "bank", "banco", "banca", "caja", "bbva", "santander", "caixabank",
            "sabadell", "revolut", "fintech", "wallet", "bizum", "paypal", "pay."
    };

    private final ContentResolver mResolver;
    private final Map<String, String> mCache = new ConcurrentHashMap<>();
    private final AxSpoofManagerInternal mLocalService = new LocalService();
    private volatile Set<String> mTargetPackages = Set.of();

    private ContentObserver mObserver;
    private BroadcastReceiver mPackageReceiver;
    private DuckRkpManager mDuckRkp;
    private volatile boolean mReady;
    private volatile boolean mTrickyStoreEnabled = true;
    private volatile int mUserId = UserHandle.USER_SYSTEM;

    public AxSpoofManagerService(Context context) {
        super(context);
        mResolver = context.getContentResolver();
    }

    @Override
    public void onStart() {
        publishLocalService(AxSpoofManagerInternal.class, mLocalService);
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_ACTIVITY_MANAGER_READY) {
            systemReady();
        }
    }

    @Override
    public void onUserSwitching(TargetUser from, TargetUser to) {
        final int userId = to.getUserIdentifier();
        BackgroundThread.getHandler().post(() -> {
            mUserId = userId;
            refreshAll();
            PlayIntegritySpoofService.invalidate();
            maybeSeedDefaultTargets(false);
            Slog.i(TAG, "Spoof config reloaded for user " + userId);
            restartPifTargets();
            restartPhotos();
        });
    }

    private void systemReady() {
        if (mReady) {
            return;
        }
        mUserId = ActivityManager.getCurrentUser();
        mDuckRkp = new DuckRkpManager(getContext(), BackgroundThread.getHandler(), () -> {
            refreshKey(Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX);
            maybeSeedDefaultTargets(false);
            restartPifTargets();
        });
        refreshAll();
        registerObserver();
        registerPackageReceiver();
        mReady = true;
        maybeSeedDefaultPif();
        maybeSeedDefaultTargets(false);
        pruneExpiredTensorTargets();
        Slog.i(TAG, "AxSpoofManager ready");
    }

    private void registerObserver() {
        if (mObserver != null) {
            return;
        }
        mObserver = new ContentObserver(BackgroundThread.getHandler()) {
            @Override
            public void onChange(boolean selfChange, Uri uri, int userId) {
                if (uri == null) {
                    return;
                }
                if (userId != UserHandle.USER_ALL && userId != mUserId) {
                    return;
                }
                String key = uri.getLastPathSegment();
                if (key == null) {
                    return;
                }
                refreshKey(key);
                Slog.i(TAG, "Spoof config refreshed: " + key);
                if (Settings.Secure.SPOOF_PIF_CONFIG.equals(key)) {
                    PlayIntegritySpoofService.invalidate();
                    restartPifTargets();
                } else if (Settings.Secure.SPOOF_PIF_PHOTOS.equals(key)) {
                    restartPhotos();
                } else if (Settings.Secure.SPOOF_NETFLIX.equals(key)) {
                    restartPackage(NETFLIX_PACKAGE);
                } else if (Settings.Secure.SPOOF_TRICKYSTORE_ENABLED.equals(key)) {
                    if (mDuckRkp != null) mDuckRkp.onSettingsChanged(true);
                    restartPifTargets();
                } else if (Settings.Secure.SPOOF_DUCK_RKP_ENABLED.equals(key)) {
                    if (mDuckRkp != null) mDuckRkp.onSettingsChanged(false);
                    restartPifTargets();
                } else if (Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX.equals(key)) {
                    if (mDuckRkp != null) mDuckRkp.onSettingsChanged(false);
                    maybeSeedDefaultTargets(true);
                    restartPifTargets();
                } else if (Settings.Secure.SPOOF_TRICKYSTORE_TARGET.equals(key)
                        || Settings.Secure.SPOOF_TRICKYSTORE_PATCH.equals(key)) {
                    restartPifTargets();
                } else if (Settings.Secure.SPOOF_TENSOR_TARGETS.equals(key)) {
                    scheduleTensorExpiryCheck();
                }
            }
        };
        for (String key : WATCHED_KEYS) {
            mResolver.registerContentObserver(
                    Settings.Secure.getUriFor(key), false, mObserver, UserHandle.USER_ALL);
        }
    }

    private void registerPackageReceiver() {
        if (mPackageReceiver != null) {
            return;
        }
        mPackageReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) {
                    return;
                }
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    return;
                }
                Uri data = intent.getData();
                if (data == null) return;
                String pkg = data.getSchemeSpecificPart();
                if (TextUtils.isEmpty(pkg)) return;
                BackgroundThread.getHandler().post(() -> handleNewPackageInstalled(pkg));
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        filter.addDataScheme("package");
        getContext().registerReceiverAsUser(
                mPackageReceiver, UserHandle.ALL, filter, null, BackgroundThread.getHandler());
    }

    private void handleNewPackageInstalled(String pkg) {
        try {
            PackageManager pm = getContext().getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfoAsUser(pkg, 0, mUserId);
            boolean isSystem = (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (isSystem) return;

            // 1. TrickyStore Auto-Target for newly installed user apps
            if (isSecureEnabled(Settings.Secure.SPOOF_TRICKYSTORE_AUTO_TARGET, false)
                    && !TrickyStoreService.XPOSED_PACKAGES.contains(pkg)
                    && !TrickyStoreService.AUTO_TARGET_EXCLUDED_PACKAGES.contains(pkg)) {
                autoAddTrickyStoreTarget(pkg);
            }

            // 2. Banking/Fintech Auto-Hide (Hide Dev/ADB + Hide A11y)
            if (isSecureEnabled(Settings.Secure.SPOOF_BANKING_AUTO_HIDE, false)
                    && isLikelyBankingPackage(pkg)) {
                addToPipeSetting(Settings.Secure.SPOOF_HIDE_DEV_APPS, pkg);
                addToPipeSetting(Settings.Secure.SPOOF_HIDE_A11Y_APPS, pkg);
                Slog.i(TAG, "Auto-protected newly installed banking app: " + pkg);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Failed handling new package " + pkg, t);
        }
    }

    private void autoAddTrickyStoreTarget(String pkg) {
        String raw = readSetting(Settings.Secure.SPOOF_TRICKYSTORE_TARGET);
        if (raw == null) raw = "";
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            // JSON array format — skip mutating to avoid breaking user's custom JSON
            return;
        }
        for (String line : trimmed.split("\n")) {
            String clean = line.trim();
            if (clean.endsWith("!") || clean.endsWith("?") || clean.endsWith("-")) {
                clean = clean.substring(0, clean.length() - 1).trim();
            }
            if (pkg.equals(clean)) {
                return;
            }
        }
        String updated = trimmed.isEmpty() ? pkg : (trimmed + "\n" + pkg);
        Settings.Secure.putStringForUser(
                mResolver, Settings.Secure.SPOOF_TRICKYSTORE_TARGET, updated, mUserId);
        refreshKey(Settings.Secure.SPOOF_TRICKYSTORE_TARGET);
        Slog.i(TAG, "Auto-targeted newly installed app in TrickyStore: " + pkg);
    }

    private static boolean isLikelyBankingPackage(String pkg) {
        if (BANKING_PACKAGES.contains(pkg)) return true;
        String lower = pkg.toLowerCase(Locale.US);
        for (String kw : BANKING_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private void addToPipeSetting(String key, String pkg) {
        String raw = readSetting(key);
        Set<String> set = new LinkedHashSet<>();
        if (!TextUtils.isEmpty(raw)) {
            for (String item : raw.split("\\|")) {
                String t = item.trim();
                if (!t.isEmpty()) set.add(t);
            }
        }
        if (set.add(pkg)) {
            Settings.Secure.putStringForUser(
                    mResolver, key, String.join("|", set), mUserId);
        }
    }

    private boolean isSecureEnabled(String key, boolean defaultValue) {
        String val = getCached(key);
        if (val == null || val.isEmpty()) return defaultValue;
        return !"0".equals(val) && !"false".equalsIgnoreCase(val);
    }

    private void refreshAll() {
        for (String key : WATCHED_KEYS) {
            refreshKey(key);
        }
    }

    private void refreshKey(String key) {
        String value = readSetting(key);
        if (value == null) {
            mCache.remove(key);
        } else {
            mCache.put(key, value);
        }
        if (Settings.Secure.SPOOF_TRICKYSTORE_ENABLED.equals(key)) {
            mTrickyStoreEnabled = value == null || value.isEmpty()
                    || (!"0".equals(value) && !"false".equalsIgnoreCase(value));
        } else if (Settings.Secure.SPOOF_TRICKYSTORE_TARGET.equals(key)) {
            mTargetPackages = parseTargetPackageNames(value);
        } else if (Settings.Secure.CUSTOM_SANDBOX_HIDE_RULES.equals(key)) {
            AppsFilterBase.updateSandboxHideRules(value);
        }
    }

    private static Set<String> parseTargetPackageNames(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Set.of();
        Set<String> pkgs = new HashSet<>();
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject obj = arr.optJSONObject(i);
                    if (obj != null) {
                        String pkg = obj.optString("package", "").trim();
                        if (!pkg.isEmpty()) pkgs.add(pkg);
                    }
                }
            } catch (Exception ignored) {
            }
            return pkgs;
        }
        for (String line : trimmed.split("\n")) {
            String clean = line.trim();
            if (clean.isEmpty() || clean.startsWith("#")) continue;
            if (clean.endsWith("-")) continue; // explicitly skipped
            if (clean.endsWith("!") || clean.endsWith("?")) {
                clean = clean.substring(0, clean.length() - 1).trim();
            }
            if (!clean.isEmpty()) pkgs.add(clean);
        }
        return pkgs;
    }

    /** Restricts keybox binder reads to system/root/shell or packages on the target list. */
    private boolean canReadTrickyStoreKeybox() {
        int uid = Binder.getCallingUid();
        int appId = UserHandle.getAppId(uid);
        if (appId < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        Set<String> targets = mTargetPackages;
        if (targets.isEmpty()) {
            return false;
        }
        long token = Binder.clearCallingIdentity();
        try {
            PackageManager pm = getContext().getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs == null) return false;
            for (String p : pkgs) {
                if (targets.contains(p)) return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private final Runnable mPruneTensorRunnable = this::pruneExpiredTensorTargets;

    private void scheduleTensorExpiryCheck() {
        BackgroundThread.getHandler().removeCallbacks(mPruneTensorRunnable);
        String raw = getCached(Settings.Secure.SPOOF_TENSOR_TARGETS);
        if (TextUtils.isEmpty(raw)) return;
        long now = System.currentTimeMillis();
        long earliest = Long.MAX_VALUE;
        for (String token : raw.split("[\\n,|]+")) {
            int sep = token.indexOf(':');
            if (sep > 0) {
                try {
                    long exp = Long.parseLong(token.substring(sep + 1).trim());
                    if (exp > 0 && exp < earliest) {
                        earliest = exp;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (earliest != Long.MAX_VALUE) {
            long delay = Math.max(1000L, earliest - now + 500L);
            BackgroundThread.getHandler().postDelayed(mPruneTensorRunnable, delay);
        }
    }

    private void pruneExpiredTensorTargets() {
        String raw = readSetting(Settings.Secure.SPOOF_TENSOR_TARGETS);
        if (TextUtils.isEmpty(raw)) return;
        long now = System.currentTimeMillis();
        List<String> kept = new ArrayList<>();
        List<String> expiredPkgs = new ArrayList<>();
        for (String token : raw.split("[\\n,|]+")) {
            String entry = token.trim();
            if (entry.isEmpty()) continue;
            int sep = entry.indexOf(':');
            if (sep > 0) {
                String pkg = entry.substring(0, sep).trim();
                long exp = 0L;
                try {
                    exp = Long.parseLong(entry.substring(sep + 1).trim());
                } catch (NumberFormatException ignored) {
                }
                if (exp > 0 && now >= exp) {
                    expiredPkgs.add(pkg);
                    continue;
                }
            }
            kept.add(entry);
        }
        if (!expiredPkgs.isEmpty()) {
            String updated = String.join("\n", kept);
            Settings.Secure.putStringForUser(
                    mResolver, Settings.Secure.SPOOF_TENSOR_TARGETS, updated, mUserId);
            refreshKey(Settings.Secure.SPOOF_TENSOR_TARGETS);
            for (String pkg : expiredPkgs) {
                restartPackage(pkg);
            }
            Slog.i(TAG, "Expired timed Tensor spoof for: " + expiredPkgs);
        }
        scheduleTensorExpiryCheck();
    }

    private String getCached(String key) {
        return mReady ? mCache.get(key) : readSetting(key);
    }

    private String readSetting(String key) {
        final int userId = mReady ? mUserId : UserHandle.USER_CURRENT;
        return Settings.Secure.getStringForUser(mResolver, key, userId);
    }

    /**
     * Seeds {@link TrickyStoreService#DEFAULT_TARGET_LIST} into the target setting
     * the first time a keybox is present and the target setting has never been
     * written.
     */
    private void maybeSeedDefaultTargets(boolean restartGms) {
        try {
            String keybox = mDuckRkp != null
                    ? mDuckRkp.getKeybox()
                    : readSetting(Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX);
            if (TextUtils.isEmpty(keybox)) {
                return;
            }
            String target = readSetting(Settings.Secure.SPOOF_TRICKYSTORE_TARGET);
            if (!TextUtils.isEmpty(target)) {
                return;
            }

            Settings.Secure.putStringForUser(
                    mResolver,
                    Settings.Secure.SPOOF_TRICKYSTORE_TARGET,
                    TrickyStoreService.DEFAULT_TARGET_LIST,
                    mUserId);
            refreshKey(Settings.Secure.SPOOF_TRICKYSTORE_TARGET);
            Slog.i(TAG, "Seeded default TrickyStore targets after keybox load (user "
                    + mUserId + ")");

            if (restartGms) {
                restartPifTargets();
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to seed default TrickyStore targets", t);
        }
    }

    private void maybeSeedDefaultPif() {
        try {
            String pif = readSetting(Settings.Secure.SPOOF_PIF_CONFIG);
            if (pif != null) {
                return;
            }
            Settings.Secure.putStringForUser(
                    mResolver,
                    Settings.Secure.SPOOF_PIF_CONFIG,
                    DEFAULT_PIF_JSON,
                    mUserId);
            refreshKey(Settings.Secure.SPOOF_PIF_CONFIG);
            Slog.i(TAG, "Seeded default Pixel Beta PIF profile for fresh install (user "
                    + mUserId + ")");
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to seed default PIF profile", t);
        }
    }

    /** Restarts DroidGuard, Play Store, and Wallet so they pick up new PIF/TrickyStore config. */
    private void restartPifTargets() {
        try {
            ActivityManager am = getContext().getSystemService(ActivityManager.class);
            if (am == null) {
                return;
            }
            am.forceStopPackageAsUser(VENDING_PACKAGE, mUserId);
            am.forceStopPackageAsUser(WALLET_PACKAGE, mUserId);
            killProcesses(am, DROIDGUARD_PROCESS, false);
            killProcesses(am, VENDING_PACKAGE, false);
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to restart PIF target processes", t);
        }
    }

    private void restartPackage(String pkg) {
        try {
            ActivityManager am = getContext().getSystemService(ActivityManager.class);
            if (am != null) {
                am.forceStopPackageAsUser(pkg, mUserId);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to restart " + pkg, t);
        }
    }

    /** Restarts Google Photos so it picks up a new Photos spoofing state. */
    private void restartPhotos() {
        try {
            ActivityManager am = getContext().getSystemService(ActivityManager.class);
            if (am == null) {
                return;
            }
            killProcesses(am, PHOTOS_PACKAGE, true);
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to restart Photos", t);
        }
    }

    private void killProcesses(ActivityManager am, String name, boolean includeSubProcesses) {
        List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
        if (procs == null) {
            return;
        }
        for (ActivityManager.RunningAppProcessInfo proc : procs) {
            if (proc.processName == null) {
                continue;
            }
            boolean matches = name.equals(proc.processName)
                    || (includeSubProcesses && proc.processName.startsWith(name + ":"));
            if (!matches || UserHandle.getUserId(proc.uid) != mUserId) {
                continue;
            }
            Slog.i(TAG, "Killing spoof target process " + proc.processName
                    + " (pid=" + proc.pid + ")");
            Process.killProcess(proc.pid);
        }
    }

    private final class LocalService implements AxSpoofManagerInternal {
        @Override
        public String getPifConfig() {
            return getCached(Settings.Secure.SPOOF_PIF_CONFIG);
        }

        @Override
        public String getPifSpoofPhotos() {
            return getCached(Settings.Secure.SPOOF_PIF_PHOTOS);
        }

        @Override
        public String getGamePropsConfig() {
            return getCached(Settings.Secure.SPOOF_GAMEPROPS_CONFIG);
        }

        @Override
        public String getTrickyStoreTarget() {
            if (!mTrickyStoreEnabled) return null;
            return getCached(Settings.Secure.SPOOF_TRICKYSTORE_TARGET);
        }

        @Override
        public String getTrickyStoreKeyBox() {
            if (!mTrickyStoreEnabled) return null;
            if (!canReadTrickyStoreKeybox()) return null;
            DuckRkpManager duck = mDuckRkp;
            if (duck != null) {
                return duck.getKeybox();
            }
            return getCached(Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX);
        }

        @Override
        public String getTrickyStorePatch() {
            if (!mTrickyStoreEnabled) return null;
            return getCached(Settings.Secure.SPOOF_TRICKYSTORE_PATCH);
        }

        @Override
        public String getTensorTargets() {
            return getCached(Settings.Secure.SPOOF_TENSOR_TARGETS);
        }

        @Override
        public void setTrickyStoreKeyBox(String keybox) {
            DuckRkpManager duck = mDuckRkp;
            if (duck != null) {
                duck.setImportedKeybox(keybox);
            } else {
                Settings.Secure.putStringForUser(
                        mResolver, Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX, keybox, mUserId);
            }
            refreshKey(Settings.Secure.SPOOF_TRICKYSTORE_KEYBOX);
        }

        @Override
        public Bundle getDuckRkpState() {
            DuckRkpManager duck = mDuckRkp;
            return duck != null ? duck.getState() : new Bundle();
        }

        @Override
        public void setDuckRkpEnabled(boolean enabled) {
            DuckRkpManager duck = mDuckRkp;
            if (duck != null) {
                duck.setEnabled(enabled);
            }
        }

        @Override
        public void provisionDuckRkp() {
            DuckRkpManager duck = mDuckRkp;
            if (duck != null) {
                duck.provision();
            }
        }
    }
}
