package com.android.server.power;

import android.os.PowerManagerInternal;

import android.app.ActivityTaskManager;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.power.Mode;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.Slog;

import com.android.server.LocalServices;

public final class AppThermalProfileController {
    private static final String TAG = "AppThermalProfile";
    public static final String KEY_THERMAL_PROFILES = "custom_thermal_profiles";

    public static final int PROFILE_BALANCED = 0;
    public static final int PROFILE_SAVER = 1;
    public static final int PROFILE_PERFORMANCE = 2;
    public static final int PROFILE_GAMING = 3;

    private final Context mContext;
    private final Handler mHandler;
    private final ArrayMap<String, Integer> mProfiles = new ArrayMap<>();
    private PowerManagerInternal mPowerInternal;
    private String mCurrentPackage = "";
    private int mActiveProfile = PROFILE_BALANCED;

    public AppThermalProfileController(Context context) {
        mContext = context;
        mHandler = new Handler(Looper.getMainLooper());
    }

    public void systemReady() {
        mPowerInternal = LocalServices.getService(PowerManagerInternal.class);
        ContentResolver cr = mContext.getContentResolver();
        cr.registerContentObserver(
                Settings.Secure.getUriFor(KEY_THERMAL_PROFILES),
                false,
                new ContentObserver(mHandler) {
                    @Override
                    public void onChange(boolean selfChange, Uri uri) {
                        reloadProfiles();
                        applyForPackage(mCurrentPackage);
                    }
                },
                UserHandle.USER_ALL);
        reloadProfiles();

        try {
            ActivityTaskManager.getService().registerTaskStackListener(new TaskStackListener() {
                @Override
                public void onTaskMovedToFront(android.app.ActivityManager.RunningTaskInfo taskInfo) {
                    ComponentName top = taskInfo != null ? taskInfo.topActivity : null;
                    String pkg = top != null ? top.getPackageName() : "";
                    mHandler.post(() -> applyForPackage(pkg));
                }
            });
        } catch (Exception e) {
            Slog.w(TAG, "Failed to register TaskStackListener", e);
        }
    }

    private void reloadProfiles() {
        synchronized (mProfiles) {
            mProfiles.clear();
            String raw = Settings.Secure.getStringForUser(
                    mContext.getContentResolver(), KEY_THERMAL_PROFILES, UserHandle.USER_CURRENT);
            if (TextUtils.isEmpty(raw)) return;
            for (String entry : raw.split("\\|")) {
                int sep = entry.lastIndexOf(':');
                if (sep > 0 && sep < entry.length() - 1) {
                    String pkg = entry.substring(0, sep);
                    try {
                        int mode = Integer.parseInt(entry.substring(sep + 1));
                        if (mode != PROFILE_BALANCED) {
                            mProfiles.put(pkg, mode);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
    }

    private void applyForPackage(String pkg) {
        mCurrentPackage = pkg != null ? pkg : "";
        int desired;
        synchronized (mProfiles) {
            desired = mProfiles.getOrDefault(mCurrentPackage, PROFILE_BALANCED);
        }
        if (desired == mActiveProfile || mPowerInternal == null) return;

        // Resetear estados previos
        mPowerInternal.setPowerMode(Mode.LOW_POWER, false);
        mPowerInternal.setPowerMode(Mode.FIXED_PERFORMANCE, false);
        mPowerInternal.setPowerMode(Mode.GAME, false);

        switch (desired) {
            case PROFILE_SAVER:
                mPowerInternal.setPowerMode(Mode.LOW_POWER, true);
                break;
            case PROFILE_PERFORMANCE:
                mPowerInternal.setPowerMode(Mode.FIXED_PERFORMANCE, true);
                break;
            case PROFILE_GAMING:
                mPowerInternal.setPowerMode(Mode.FIXED_PERFORMANCE, true);
                mPowerInternal.setPowerMode(Mode.GAME, true);
                break;
            default:
                break;
        }
        mActiveProfile = desired;
    }
}
