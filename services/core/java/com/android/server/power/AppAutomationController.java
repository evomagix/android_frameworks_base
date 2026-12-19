package com.android.server.power;

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.Slog;
import android.view.Surface;

public final class AppAutomationController {
    private static final String TAG = "AppAutomation";
    // Formato: pkg:hz,rot,gray|pkg2:hz,rot,gray
    // hz: 0=default, 60=60Hz, 120=120Hz | rot: 0=default, 1=auto, 2=locked | gray: 0=off, 1=on
    public static final String KEY_APP_AUTOMATION = "custom_app_automation";

    private static final class Rule {
        final int hz;
        final int rotation;
        final boolean grayscale;

        Rule(int hz, int rotation, boolean grayscale) {
            this.hz = hz;
            this.rotation = rotation;
            this.grayscale = grayscale;
        }
    }

    private final Context mContext;
    private final Handler mHandler;
    private final ArrayMap<String, Rule> mRules = new ArrayMap<>();

    private String mCurrentPkg = "";
    private boolean mHasBackup = false;
    private float mOrigPeakHz = 120f;
    private float mOrigMinHz = 0f;
    private int mOrigRotation = 0;
    private int mOrigUserRotation = Surface.ROTATION_0;
    private int mOrigDaltonizerEnabled = 0;
    private int mOrigDaltonizerMode = -1;
    private boolean mAppliedHz = false;
    private boolean mAppliedRotation = false;
    private boolean mAppliedGrayscale = false;

    public AppAutomationController(Context context) {
        mContext = context;
        mHandler = new Handler(Looper.getMainLooper());
    }

    public void systemReady() {
        ContentResolver cr = mContext.getContentResolver();
        cr.registerContentObserver(
                Settings.Secure.getUriFor(KEY_APP_AUTOMATION),
                false,
                new ContentObserver(mHandler) {
                    @Override
                    public void onChange(boolean selfChange, Uri uri) {
                        reloadRules();
                        applyForPackage(mCurrentPkg);
                    }
                },
                UserHandle.USER_ALL);
        reloadRules();

        try {
            ActivityTaskManager.getService().registerTaskStackListener(new TaskStackListener() {
                @Override
                public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) {
                    ComponentName top = taskInfo != null ? taskInfo.topActivity : null;
                    String pkg = top != null ? top.getPackageName() : "";
                    mHandler.post(() -> applyForPackage(pkg));
                }
            });
        } catch (Exception e) {
            Slog.w(TAG, "Failed to register TaskStackListener", e);
        }
    }

    private void reloadRules() {
        synchronized (mRules) {
            mRules.clear();
            String raw = Settings.Secure.getStringForUser(
                    mContext.getContentResolver(), KEY_APP_AUTOMATION, UserHandle.USER_CURRENT);
            if (TextUtils.isEmpty(raw)) return;
            for (String entry : raw.split("\\|")) {
                int sep = entry.lastIndexOf(':');
                if (sep <= 0 || sep >= entry.length() - 1) continue;
                String pkg = entry.substring(0, sep);
                String[] parts = entry.substring(sep + 1).split(",");
                if (parts.length == 3) {
                    try {
                        int hz = Integer.parseInt(parts[0]);
                        int rot = Integer.parseInt(parts[1]);
                        boolean gray = Integer.parseInt(parts[2]) == 1;
                        if (hz != 0 || rot != 0 || gray) {
                            mRules.put(pkg, new Rule(hz, rot, gray));
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
    }

    private void applyForPackage(String pkg) {
        mCurrentPkg = pkg != null ? pkg : "";
        Rule rule;
        synchronized (mRules) {
            rule = mRules.get(mCurrentPkg);
        }
        ContentResolver cr = mContext.getContentResolver();
        int userId = UserHandle.USER_CURRENT;

        if (rule == null) {
            if (mHasBackup) {
                if (mAppliedHz) {
                    Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, mOrigPeakHz, userId);
                    Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, mOrigMinHz, userId);
                    mAppliedHz = false;
                }
                if (mAppliedRotation) {
                    Settings.System.putIntForUser(cr, Settings.System.ACCELEROMETER_ROTATION, mOrigRotation, userId);
                    Settings.System.putIntForUser(cr, Settings.System.USER_ROTATION, mOrigUserRotation, userId);
                    mAppliedRotation = false;
                }
                if (mAppliedGrayscale) {
                    Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED, mOrigDaltonizerEnabled, userId);
                    if (mOrigDaltonizerMode >= 0) {
                        Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER, mOrigDaltonizerMode, userId);
                    }
                    mAppliedGrayscale = false;
                }
                mHasBackup = false;
            }
            return;
        }

        if (!mHasBackup) {
            mOrigPeakHz = Settings.System.getFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, 120f, userId);
            mOrigMinHz = Settings.System.getFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, 0f, userId);
            mOrigRotation = Settings.System.getIntForUser(cr, Settings.System.ACCELEROMETER_ROTATION, 0, userId);
            mOrigUserRotation = Settings.System.getIntForUser(cr, Settings.System.USER_ROTATION, Surface.ROTATION_0, userId);
            mOrigDaltonizerEnabled = Settings.Secure.getIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED, 0, userId);
            mOrigDaltonizerMode = Settings.Secure.getIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER, -1, userId);
            mHasBackup = true;
        }

        // 1. Tasa de refresco
        if (rule.hz == 60) {
            Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, 60f, userId);
            Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, 60f, userId);
            mAppliedHz = true;
        } else if (rule.hz == 120) {
            Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, 120f, userId);
            Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, 120f, userId);
            mAppliedHz = true;
        } else if (mAppliedHz) {
            Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, mOrigPeakHz, userId);
            Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, mOrigMinHz, userId);
            mAppliedHz = false;
        }

        // 2. Rotación (2 = Vertical forzado)
        if (rule.rotation == 1) {
            Settings.System.putIntForUser(cr, Settings.System.ACCELEROMETER_ROTATION, 1, userId);
            mAppliedRotation = true;
        } else if (rule.rotation == 2) {
            Settings.System.putIntForUser(cr, Settings.System.ACCELEROMETER_ROTATION, 0, userId);
            Settings.System.putIntForUser(cr, Settings.System.USER_ROTATION, Surface.ROTATION_0, userId);
            mAppliedRotation = true;
        } else if (mAppliedRotation) {
            Settings.System.putIntForUser(cr, Settings.System.ACCELEROMETER_ROTATION, mOrigRotation, userId);
            Settings.System.putIntForUser(cr, Settings.System.USER_ROTATION, mOrigUserRotation, userId);
            mAppliedRotation = false;
        }

        // 3. Escala de grises (Monocromo = 0)
        if (rule.grayscale) {
            Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER, 0, userId);
            Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED, 1, userId);
            mAppliedGrayscale = true;
        } else if (mAppliedGrayscale) {
            Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER_ENABLED, mOrigDaltonizerEnabled, userId);
            if (mOrigDaltonizerMode >= 0) {
                Settings.Secure.putIntForUser(cr, Settings.Secure.ACCESSIBILITY_DISPLAY_DALTONIZER, mOrigDaltonizerMode, userId);
            }
            mAppliedGrayscale = false;
        }
    }
}
