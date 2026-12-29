package com.android.server.power;

import android.os.PowerManagerInternal;

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.GameManager;
import android.app.NotificationManager;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.hardware.power.Mode;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArraySet;
import android.util.Slog;

import com.android.server.LocalServices;

public final class GameModeController {
    private static final String TAG = "CustomGameMode";

    public static final String KEY_ENABLED = "custom_game_mode_enabled";
    public static final String KEY_AUTO_DETECT = "custom_game_mode_auto_detect";
    public static final String KEY_FORCE_ACTIVE = "custom_game_mode_force_active";
    public static final String KEY_PACKAGES = "custom_game_mode_packages";
    public static final String KEY_PERF = "custom_game_mode_perf";
    public static final String KEY_120HZ = "custom_game_mode_120hz";
    public static final String KEY_LOCK_BRIGHTNESS = "custom_game_mode_lock_brightness";
    public static final String KEY_BLOCK_HEADSUP = "custom_game_mode_block_headsup";
    public static final String KEY_DND = "custom_game_mode_dnd";
    public static final String KEY_BLOCK_GESTURES = "custom_game_mode_block_gestures";
    public static final String KEY_BYPASS_CHARGING = "custom_bypass_charging_game";
    public static final String KEY_BYPASS_GAME_ACTIVE = "custom_bypass_charging_game_active";

    private final Context mContext;
    private final Handler mHandler;
    private final ArraySet<String> mManualPackages = new ArraySet<>();

    private PowerManagerInternal mPowerInternal;
    private GameManager mGameManager;
    private NotificationManager mNotificationManager;

    private String mCurrentPkg = "";
    private String mActiveGamePkg = "";
    private boolean mIsActive = false;

    // Estado previo para restaurar al salir del juego
    private int mOrigBrightnessMode = 1;
    private int mOrigHeadsUp = 1;
    private int mOrigInterruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL;
    private float mOrigPeakHz = 120f;
    private float mOrigMinHz = 0f;
    private float mOrigBackLeft = 1.0f;
    private float mOrigBackRight = 1.0f;
    private boolean mHzApplied = false;
    private boolean mBrightnessApplied = false;
    private boolean mHeadsUpApplied = false;
    private boolean mDndApplied = false;
    private boolean mGesturesApplied = false;
    private boolean mBypassApplied = false;

    public GameModeController(Context context) {
        mContext = context;
        mHandler = new Handler(Looper.getMainLooper());
    }

    public void systemReady() {
        mPowerInternal = LocalServices.getService(PowerManagerInternal.class);
        mGameManager = mContext.getSystemService(GameManager.class);
        mNotificationManager = mContext.getSystemService(NotificationManager.class);

        ContentResolver cr = mContext.getContentResolver();
        ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                reloadPackages();
                evaluateState(mCurrentPkg);
            }
        };

        String[] keys = {
            KEY_ENABLED, KEY_AUTO_DETECT, KEY_FORCE_ACTIVE, KEY_PACKAGES,
            KEY_PERF, KEY_120HZ, KEY_LOCK_BRIGHTNESS, KEY_BLOCK_HEADSUP,
            KEY_DND, KEY_BLOCK_GESTURES, KEY_BYPASS_CHARGING
        };
        // Clear any stale game-mode bypass state left over from a previous boot
        Settings.Secure.putIntForUser(cr, KEY_BYPASS_GAME_ACTIVE, 0, UserHandle.USER_CURRENT);
        for (String k : keys) {
            cr.registerContentObserver(Settings.Secure.getUriFor(k), false, observer, UserHandle.USER_ALL);
        }
        reloadPackages();

        try {
            ActivityTaskManager.getService().registerTaskStackListener(new TaskStackListener() {
                @Override
                public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) {
                    ComponentName top = taskInfo != null ? taskInfo.topActivity : null;
                    String pkg = top != null ? top.getPackageName() : "";
                    mHandler.post(() -> evaluateState(pkg));
                }
            });
        } catch (Exception e) {
            Slog.w(TAG, "Failed to register TaskStackListener", e);
        }
    }

    private void reloadPackages() {
        synchronized (mManualPackages) {
            mManualPackages.clear();
            String raw = Settings.Secure.getStringForUser(
                    mContext.getContentResolver(), KEY_PACKAGES, UserHandle.USER_CURRENT);
            if (!TextUtils.isEmpty(raw)) {
                for (String pkg : raw.split("\\|")) {
                    if (!TextUtils.isEmpty(pkg)) mManualPackages.add(pkg);
                }
            }
        }
    }

    private boolean isGamePackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) return false;
        synchronized (mManualPackages) {
            if (mManualPackages.contains(pkg)) return true;
        }
        boolean autoDetect = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_AUTO_DETECT, 1, UserHandle.USER_CURRENT) == 1;
        if (!autoDetect) return false;

        try {
            ApplicationInfo info = mContext.getPackageManager().getApplicationInfo(pkg, 0);
            return info.category == ApplicationInfo.CATEGORY_GAME;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    private void evaluateState(String pkg) {
        mCurrentPkg = pkg != null ? pkg : "";
        ContentResolver cr = mContext.getContentResolver();
        int userId = UserHandle.USER_CURRENT;

        boolean enabled = Settings.Secure.getIntForUser(cr, KEY_ENABLED, 1, userId) == 1;
        boolean forced = Settings.Secure.getIntForUser(cr, KEY_FORCE_ACTIVE, 0, userId) == 1;
        boolean shouldActivate = forced || (enabled && isGamePackage(mCurrentPkg));

        if (shouldActivate && !mIsActive) {
            activate(mCurrentPkg);
        } else if (!shouldActivate && mIsActive) {
            deactivate();
        }
    }

    private void activate(String pkg) {
        ContentResolver cr = mContext.getContentResolver();
        int userId = UserHandle.USER_CURRENT;
        mIsActive = true;
        mActiveGamePkg = pkg;

        // Guardar estado previo
        mOrigBrightnessMode = Settings.System.getIntForUser(
                cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC, userId);
        mOrigHeadsUp = Settings.Global.getInt(cr, Settings.Global.HEADS_UP_NOTIFICATIONS_ENABLED, 1);
        mOrigPeakHz = Settings.System.getFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, 120f, userId);
        mOrigMinHz = Settings.System.getFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, 0f, userId);
        mOrigBackLeft = Settings.Secure.getFloatForUser(cr, "back_gesture_inset_scale_left", 1.0f, userId);
        mOrigBackRight = Settings.Secure.getFloatForUser(cr, "back_gesture_inset_scale_right", 1.0f, userId);
        if (mNotificationManager != null) {
            mOrigInterruptionFilter = mNotificationManager.getCurrentInterruptionFilter();
        }

        // 1. Rendimiento + Game API
        if (Settings.Secure.getIntForUser(cr, KEY_PERF, 1, userId) == 1) {
            if (mPowerInternal != null) {
                mPowerInternal.setPowerMode(Mode.GAME, true);
                mPowerInternal.setPowerMode(Mode.FIXED_PERFORMANCE, true);
            }
            if (mGameManager != null && !TextUtils.isEmpty(pkg)) {
                try {
                    mGameManager.setGameMode(pkg, GameManager.GAME_MODE_PERFORMANCE);
                } catch (Throwable ignored) {
                }
            }
        }

        // 2. 120 Hz fijos
        mHzApplied = Settings.Secure.getIntForUser(cr, KEY_120HZ, 1, userId) == 1;
        if (mHzApplied) {
            Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, 120f, userId);
            Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, 120f, userId);
        }

        // 3. Bloquear brillo automático
        mBrightnessApplied = Settings.Secure.getIntForUser(cr, KEY_LOCK_BRIGHTNESS, 1, userId) == 1;
        if (mBrightnessApplied) {
            Settings.System.putIntForUser(
                    cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, userId);
        }

        // 4. Ocultar notificaciones flotantes (Heads-up)
        mHeadsUpApplied = Settings.Secure.getIntForUser(cr, KEY_BLOCK_HEADSUP, 1, userId) == 1;
        if (mHeadsUpApplied) {
            Settings.Global.putInt(cr, Settings.Global.HEADS_UP_NOTIFICATIONS_ENABLED, 0);
        }

        // 5. No Molestar
        mDndApplied = false;
        if (Settings.Secure.getIntForUser(cr, KEY_DND, 0, userId) == 1 && mNotificationManager != null) {
            try {
                mNotificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                mDndApplied = true;
            } catch (Throwable ignored) {
            }
        }

        // 6. Bloquear gestos laterales accidentales
        mGesturesApplied = Settings.Secure.getIntForUser(cr, KEY_BLOCK_GESTURES, 1, userId) == 1;
        if (mGesturesApplied) {
            Settings.Secure.putFloatForUser(cr, "back_gesture_inset_scale_left", 0.0f, userId);
            Settings.Secure.putFloatForUser(cr, "back_gesture_inset_scale_right", 0.0f, userId);
        }

        // 7. Carga directa (Bypass Charging) automática durante juegos
        mBypassApplied = Settings.Secure.getIntForUser(cr, KEY_BYPASS_CHARGING, 0, userId) == 1;
        if (mBypassApplied) {
            Settings.Secure.putIntForUser(cr, KEY_BYPASS_GAME_ACTIVE, 1, userId);
        }
    }

    private void deactivate() {
        ContentResolver cr = mContext.getContentResolver();
        int userId = UserHandle.USER_CURRENT;
        mIsActive = false;

        if (mPowerInternal != null) {
            mPowerInternal.setPowerMode(Mode.GAME, false);
            mPowerInternal.setPowerMode(Mode.FIXED_PERFORMANCE, false);
        }
        if (mGameManager != null && !TextUtils.isEmpty(mActiveGamePkg)) {
            try {
                mGameManager.setGameMode(mActiveGamePkg, GameManager.GAME_MODE_STANDARD);
            } catch (Throwable ignored) {
            }
        }
        mActiveGamePkg = "";

        if (mHzApplied) {
            Settings.System.putFloatForUser(cr, Settings.System.PEAK_REFRESH_RATE, mOrigPeakHz, userId);
            Settings.System.putFloatForUser(cr, Settings.System.MIN_REFRESH_RATE, mOrigMinHz, userId);
            mHzApplied = false;
        }
        if (mBrightnessApplied) {
            Settings.System.putIntForUser(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, mOrigBrightnessMode, userId);
            mBrightnessApplied = false;
        }
        if (mHeadsUpApplied) {
            Settings.Global.putInt(cr, Settings.Global.HEADS_UP_NOTIFICATIONS_ENABLED, mOrigHeadsUp);
            mHeadsUpApplied = false;
        }
        if (mGesturesApplied) {
            Settings.Secure.putFloatForUser(cr, "back_gesture_inset_scale_left", mOrigBackLeft, userId);
            Settings.Secure.putFloatForUser(cr, "back_gesture_inset_scale_right", mOrigBackRight, userId);
            mGesturesApplied = false;
        }
        if (mBypassApplied) {
            Settings.Secure.putIntForUser(cr, KEY_BYPASS_GAME_ACTIVE, 0, userId);
            mBypassApplied = false;
        }

        if (mDndApplied && mNotificationManager != null) {
            try {
                mNotificationManager.setInterruptionFilter(mOrigInterruptionFilter);
            } catch (Throwable ignored) {
            }
            mDndApplied = false;
        }
    }
}
