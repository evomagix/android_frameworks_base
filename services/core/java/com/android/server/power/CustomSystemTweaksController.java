package com.android.server.power;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.TetheringManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.util.Slog;

public final class CustomSystemTweaksController {
    private static final String TAG = "CustomSystemTweaks";

    public static final String KEY_USB_LOCK = "custom_usb_block_locked";
    public static final String KEY_BT_TIMEOUT = "custom_bt_off_timeout_min";
    public static final String KEY_HOTSPOT_TIMEOUT = "custom_hotspot_off_timeout_min";
    public static final String KEY_AGGRESSIVE_DOZE = "custom_aggressive_doze";
    public static final String KEY_LOCK_POWER_MENU = "custom_lockscreen_block_power";
    public static final String KEY_POCKET_MODE = "custom_pocket_mode";
    public static final String KEY_CLIPBOARD_AUTO_CLEAR = "custom_clipboard_auto_clear_sec";
    public static final String KEY_FLIP_TO_DND = "custom_flip_to_dnd";

    private static final long POCKET_CHECK_TIMEOUT_MS = 600L;
    private static final long FLIP_DND_CONFIRM_MS = 1200L;

    private final Context mContext;
    private final Context mAttributedContext;
    private final Handler mHandler;
    private String mSavedUsbConfig;
    private SensorManager mSensorManager;
    private Sensor mProximitySensor;
    private Sensor mAccelSensor;
    private boolean mPocketCheckActive;
    private boolean mFlipListenerActive;
    private boolean mFlipFaceDownPending;
    private boolean mFlipDndActive;
    private int mFlipPrevFilter = NotificationManager.INTERRUPTION_FILTER_ALL;
    private ClipboardManager mClipboardManager;

    private final Runnable mFlipEnterDndTask = () -> {
        mFlipFaceDownPending = false;
        if (mFlipDndActive || isInCall()) return;
        try {
            NotificationManager nm = mContext.getSystemService(NotificationManager.class);
            if (nm == null) return;
            int cur = nm.getCurrentInterruptionFilter();
            if (cur == NotificationManager.INTERRUPTION_FILTER_ALL) {
                mFlipPrevFilter = cur;
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                mFlipDndActive = true;
                Vibrator vib = mContext.getSystemService(Vibrator.class);
                if (vib != null && vib.hasVibrator()) {
                    vib.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
                }
                Slog.i(TAG, "Flip-to-Shhh activated DND");
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Flip-to-Shhh failed", t);
        }
    };

    private final SensorEventListener mFlipListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event == null || event.values == null || event.values.length < 3) return;
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            boolean faceDownFlat = z < -8.5f && Math.abs(x) < 2.8f && Math.abs(y) < 2.8f;
            if (faceDownFlat) {
                if (!mFlipDndActive && !mFlipFaceDownPending) {
                    mFlipFaceDownPending = true;
                    mHandler.postDelayed(mFlipEnterDndTask, FLIP_DND_CONFIRM_MS);
                }
            } else if (z > -5.5f) {
                if (mFlipFaceDownPending) {
                    mFlipFaceDownPending = false;
                    mHandler.removeCallbacks(mFlipEnterDndTask);
                }
                if (mFlipDndActive) {
                    restoreFlipDnd();
                }
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private final Runnable mClipboardClearTask = () -> {
        try {
            if (mClipboardManager != null && mClipboardManager.hasPrimaryClip()) {
                mClipboardManager.clearPrimaryClip();
                Slog.i(TAG, "Auto-cleared clipboard for privacy");
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Clipboard auto-clear failed", t);
        }
    };

    private final Runnable mPocketTimeoutTask = this::stopPocketCheck;

    private final SensorEventListener mPocketListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!mPocketCheckActive || event == null || event.values == null
                    || event.values.length == 0) {
                return;
            }
            float distance = event.values[0];
            float threshold = mProximitySensor != null
                    ? Math.min(mProximitySensor.getMaximumRange(), 5.0f)
                    : 5.0f;
            stopPocketCheck();
            if (distance >= 0f && distance < threshold) {
                KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
                PowerManager pm = mContext.getSystemService(PowerManager.class);
                if (km != null && km.isKeyguardLocked() && pm != null && pm.isInteractive()
                        && !isInCall()) {
                    Slog.i(TAG, "Pocket detected on locked wake (dist=" + distance
                            + "), putting device back to sleep");
                    pm.goToSleep(SystemClock.uptimeMillis(),
                            PowerManager.GO_TO_SLEEP_REASON_APPLICATION, 0);
                }
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private final Runnable mBtTimeoutTask = () -> {
        try {
            BluetoothAdapter adapter = getBluetoothAdapter();
            if (adapter != null && adapter.isEnabled()) {
                int state = adapter.getConnectionState();
                if (state == BluetoothAdapter.STATE_DISCONNECTED) {
                    Slog.i(TAG, "Auto-disabling idle Bluetooth");
                    adapter.disable();
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Bluetooth auto-disable failed", t);
        }
    };

    private final Runnable mHotspotTimeoutTask;

    public CustomSystemTweaksController(Context context) {
        mContext = context;
        mAttributedContext = context.createAttributionContext(TAG);
        mHandler = new Handler(Looper.getMainLooper());
        mHotspotTimeoutTask = () -> {
            try {
                TetheringManager tm = mContext.getSystemService(TetheringManager.class);
                if (tm != null) {
                    tm.stopTethering(TetheringManager.TETHERING_WIFI);
                    Slog.i(TAG, "Auto-disabling idle Hotspot");
                }
            } catch (Throwable t) {
                Slog.w(TAG, "Hotspot stop failed", t);
            }
        };
    }

    private BluetoothAdapter getBluetoothAdapter() {
        BluetoothManager bm = mAttributedContext.getSystemService(BluetoothManager.class);
        return bm != null ? bm.getAdapter() : null;
    }

    public void systemReady() {
        ContentResolver cr = mContext.getContentResolver();
        ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                scheduleBtTimeout();
                updateFlipToDndRegistration();
            }
        };
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_BT_TIMEOUT), false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_FLIP_TO_DND), false, observer, UserHandle.USER_ALL);
        updateFlipToDndRegistration();

        mClipboardManager = mContext.getSystemService(ClipboardManager.class);
        if (mClipboardManager != null) {
            mClipboardManager.addPrimaryClipChangedListener(() -> {
                mHandler.removeCallbacks(mClipboardClearTask);
                int sec = Settings.Secure.getIntForUser(
                        mContext.getContentResolver(), KEY_CLIPBOARD_AUTO_CLEAR, 0,
                        UserHandle.USER_CURRENT);
                if (sec > 0 && mClipboardManager.hasPrimaryClip()) {
                    mHandler.postDelayed(mClipboardClearTask, sec * 1000L);
                }
            });
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction("android.net.wifi.WIFI_AP_STATE_CHANGED");

        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (action == null) return;

                switch (action) {
                    case Intent.ACTION_SCREEN_ON:
                        handleScreenOn();
                        break;
                    case Intent.ACTION_SCREEN_OFF:
                        stopPocketCheck();
                        handleScreenOff();
                        break;
                    case Intent.ACTION_USER_PRESENT:
                        stopPocketCheck();
                        handleUnlock();
                        break;
                    case BluetoothAdapter.ACTION_STATE_CHANGED:
                    case BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED:
                        scheduleBtTimeout();
                        break;
                    case "android.net.wifi.WIFI_AP_STATE_CHANGED":
                        scheduleHotspotTimeout();
                        break;
                }
            }
        }, filter, null, mHandler);
    }

    private boolean isInCall() {
        try {
            TelecomManager tm = mContext.getSystemService(TelecomManager.class);
            return tm != null && (tm.isInCall() || tm.isRinging());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void handleScreenOn() {
        ContentResolver cr = mContext.getContentResolver();
        if (Settings.Secure.getIntForUser(cr, KEY_POCKET_MODE, 0, UserHandle.USER_CURRENT) != 1) {
            return;
        }
        KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
        if (km == null || !km.isKeyguardLocked() || isInCall()) {
            return;
        }
        if (mSensorManager == null) {
            mSensorManager = mContext.getSystemService(SensorManager.class);
        }
        if (mSensorManager == null) {
            return;
        }
        if (mProximitySensor == null) {
            mProximitySensor = mSensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        }
        if (mProximitySensor == null) {
            return;
        }
        stopPocketCheck();
        mPocketCheckActive = true;
        mSensorManager.registerListener(
                mPocketListener, mProximitySensor, SensorManager.SENSOR_DELAY_FASTEST, mHandler);
        mHandler.postDelayed(mPocketTimeoutTask, POCKET_CHECK_TIMEOUT_MS);
    }

    private void stopPocketCheck() {
        mHandler.removeCallbacks(mPocketTimeoutTask);
        if (mPocketCheckActive && mSensorManager != null) {
            try {
                mSensorManager.unregisterListener(mPocketListener);
            } catch (Throwable ignored) {
            }
        }
        mPocketCheckActive = false;
    }

    private void updateFlipToDndRegistration() {
        boolean enabled = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_FLIP_TO_DND, 0, UserHandle.USER_CURRENT) == 1;
        if (enabled && !mFlipListenerActive) {
            if (mSensorManager == null) {
                mSensorManager = mContext.getSystemService(SensorManager.class);
            }
            if (mSensorManager != null) {
                if (mAccelSensor == null) {
                    mAccelSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                }
                if (mAccelSensor != null) {
                    mFlipListenerActive = mSensorManager.registerListener(
                            mFlipListener, mAccelSensor, SensorManager.SENSOR_DELAY_NORMAL, mHandler);
                }
            }
        } else if (!enabled && mFlipListenerActive) {
            mHandler.removeCallbacks(mFlipEnterDndTask);
            mFlipFaceDownPending = false;
            if (mSensorManager != null) {
                try {
                    mSensorManager.unregisterListener(mFlipListener);
                } catch (Throwable ignored) {
                }
            }
            mFlipListenerActive = false;
            if (mFlipDndActive) {
                restoreFlipDnd();
            }
        }
    }

    private void restoreFlipDnd() {
        mFlipDndActive = false;
        try {
            NotificationManager nm = mContext.getSystemService(NotificationManager.class);
            if (nm != null && nm.getCurrentInterruptionFilter()
                    == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
                nm.setInterruptionFilter(mFlipPrevFilter);
                Slog.i(TAG, "Flip-to-Shhh restored interruption filter");
            }
        } catch (Throwable ignored) {
        }
    }

    private void handleScreenOff() {
        ContentResolver cr = mContext.getContentResolver();
        int userId = UserHandle.USER_CURRENT;

        // 1. Bloquear datos USB al bloquear pantalla (guardando la configuración previa)
        if (Settings.Secure.getIntForUser(cr, KEY_USB_LOCK, 0, userId) == 1) {
            try {
                String current = SystemProperties.get("persist.sys.usb.config", "");
                if (current != null && !current.isEmpty() && !"none".equals(current)) {
                    mSavedUsbConfig = current;
                }
                SystemProperties.set("persist.sys.usb.config", "none");
            } catch (Throwable ignored) {
            }
        }

        // 2. Doze agresivo al apagar pantalla
        if (Settings.Secure.getIntForUser(cr, KEY_AGGRESSIVE_DOZE, 0, userId) == 1) {
            mHandler.postDelayed(() -> {
                KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
                if (km != null && km.isDeviceLocked()) {
                    try {
                        Runtime.getRuntime().exec(new String[]{"cmd", "deviceidle", "force-idle"});
                    } catch (Throwable ignored) {
                    }
                }
            }, 15_000L);
        }
    }

    private void handleUnlock() {
        ContentResolver cr = mContext.getContentResolver();
        if (Settings.Secure.getIntForUser(cr, KEY_USB_LOCK, 0, UserHandle.USER_CURRENT) == 1) {
            try {
                boolean adbEnabled = Settings.Global.getInt(
                        cr, Settings.Global.ADB_ENABLED, 0) == 1;
                String target = mSavedUsbConfig;
                if (target == null || target.isEmpty() || "none".equals(target)) {
                    target = adbEnabled ? "mtp,adb" : "mtp";
                } else if (!adbEnabled && target.contains("adb")) {
                    // Never re-enable ADB if user has USB debugging disabled
                    String[] parts = target.split(",");
                    StringBuilder filtered = new StringBuilder();
                    for (String part : parts) {
                        if (!"adb".equals(part.trim()) && !part.trim().isEmpty()) {
                            if (filtered.length() > 0) filtered.append(',');
                            filtered.append(part.trim());
                        }
                    }
                    target = filtered.length() > 0 ? filtered.toString() : "mtp";
                }
                SystemProperties.set("persist.sys.usb.config", target);
            } catch (Throwable ignored) {
            }
        }
    }

    private void scheduleBtTimeout() {
        mHandler.removeCallbacks(mBtTimeoutTask);
        int mins = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_BT_TIMEOUT, 0, UserHandle.USER_CURRENT);
        if (mins <= 0) return;

        BluetoothAdapter adapter = getBluetoothAdapter();
        if (adapter != null && adapter.isEnabled()
                && adapter.getConnectionState() == BluetoothAdapter.STATE_DISCONNECTED) {
            mHandler.postDelayed(mBtTimeoutTask, mins * 60_000L);
        }
    }

    private void scheduleHotspotTimeout() {
        mHandler.removeCallbacks(mHotspotTimeoutTask);
        int mins = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_HOTSPOT_TIMEOUT, 0, UserHandle.USER_CURRENT);
        if (mins > 0) {
            mHandler.postDelayed(mHotspotTimeoutTask, mins * 60_000L);
        }
    }
}
