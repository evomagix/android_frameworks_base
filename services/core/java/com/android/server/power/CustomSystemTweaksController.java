package com.android.server.power;

import android.app.AlarmManager;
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
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TetheringManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.util.Slog;
import android.view.KeyEvent;
import android.view.WindowManager;

import com.android.internal.util.ScreenshotHelper;

public final class CustomSystemTweaksController {
    private static final String TAG = "CustomSystemTweaks";

    public static final String KEY_USB_LOCK = "custom_usb_block_locked";
    public static final String KEY_BT_TIMEOUT = "custom_bt_off_timeout_min";
    public static final String KEY_WIFI_TIMEOUT = "custom_wifi_off_timeout_min";
    public static final String KEY_HOTSPOT_TIMEOUT = "custom_hotspot_off_timeout_min";
    public static final String KEY_AUTO_REBOOT_HOURS = "custom_auto_reboot_hours";
    public static final String KEY_AGGRESSIVE_DOZE = "custom_aggressive_doze";
    public static final String KEY_LOCK_POWER_MENU = "custom_lockscreen_block_power";
    public static final String KEY_POCKET_MODE = "custom_pocket_mode";
    public static final String KEY_CLIPBOARD_AUTO_CLEAR = "custom_clipboard_auto_clear_sec";
    public static final String KEY_FLIP_TO_DND = "custom_flip_to_dnd";
    public static final String KEY_ADAPTIVE_PLAYBACK = "custom_adaptive_playback_enabled";
    public static final String KEY_ADAPTIVE_PLAYBACK_TIMEOUT = "custom_adaptive_playback_timeout_sec";
    public static final String KEY_FLASH_ON_CALL_MODE = "custom_flash_on_call_mode";
    public static final String KEY_FLASH_ON_CALL_IGNORE_DND = "custom_flash_on_call_ignore_dnd";
    public static final String KEY_FLASH_ON_CALL_RATE = "custom_flash_on_call_rate";
    public static final String KEY_SHAKE_GESTURE_ACTION = "custom_shake_gesture_action";

    private static final long POCKET_CHECK_TIMEOUT_MS = 600L;
    private static final long FLIP_DND_CONFIRM_MS = 1200L;
    private static final long FLASH_MAX_DURATION_MS = 60_000L;
    private static final float SHAKE_ACCEL_THRESHOLD = 22.0f;
    private static final long SHAKE_SPIKE_MIN_GAP_MS = 120L;
    private static final long SHAKE_WINDOW_MS = 600L;
    private static final long SHAKE_COOLDOWN_MS = 1500L;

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
    private boolean mShakeListenerActive;
    private int mShakeAction;
    private long mLastShakeSpikeMs;
    private long mLastShakeTriggerMs;
    private boolean mShakeTorchOn;
    private ClipboardManager mClipboardManager;

    private boolean mAdaptivePaused;
    private final Runnable mAdaptiveResetTask = () -> mAdaptivePaused = false;

    private CameraManager mCameraManager;
    private String mRearCameraId;
    private boolean mFlashBlinking;
    private boolean mFlashTorchOn;
    private long mFlashHalfPeriodMs = 250L;
    private final Runnable mFlashBlinkTask = new Runnable() {
        @Override
        public void run() {
            if (!mFlashBlinking) return;
            mFlashTorchOn = !mFlashTorchOn;
            setRearTorch(mFlashTorchOn);
            mHandler.postDelayed(this, mFlashHalfPeriodMs);
        }
    };
    private final Runnable mFlashStopSafetyTask = this::stopFlashOnCall;

    private final Runnable mFlipEnterDndTask = this::enterFlipDnd;

    private void enterFlipDnd() {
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
    }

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

    private final SensorEventListener mShakeListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (mShakeAction <= 0 || event == null || event.values == null
                    || event.values.length < 3) {
                return;
            }
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            double magnitude = Math.sqrt(x * x + y * y + z * z);
            if (magnitude <= SHAKE_ACCEL_THRESHOLD) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - mLastShakeTriggerMs < SHAKE_COOLDOWN_MS) {
                return;
            }
            if (mLastShakeSpikeMs > 0L) {
                long delta = now - mLastShakeSpikeMs;
                if (delta < SHAKE_SPIKE_MIN_GAP_MS) {
                    return;
                }
                if (delta <= SHAKE_WINDOW_MS) {
                    mLastShakeSpikeMs = 0L;
                    mLastShakeTriggerMs = now;
                    triggerShakeAction(mShakeAction);
                    return;
                }
            }
            mLastShakeSpikeMs = now;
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

    private final Runnable mWifiTimeoutTask;
    private final AlarmManager.OnAlarmListener mAutoRebootListener;
    private final Runnable mHotspotTimeoutTask;

    public CustomSystemTweaksController(Context context) {
        mContext = context;
        mAttributedContext = context.createAttributionContext(TAG);
        mHandler = new Handler(Looper.getMainLooper());
        mWifiTimeoutTask = () -> {
            try {
                WifiManager wm = mContext.getSystemService(WifiManager.class);
                if (wm != null && wm.isWifiEnabled() && !isWifiConnected()) {
                    Slog.i(TAG, "Auto-disabling idle disconnected Wi-Fi");
                    wm.setWifiEnabled(false);
                }
            } catch (Throwable t) {
                Slog.w(TAG, "Wi-Fi auto-disable failed", t);
            }
        };
        mAutoRebootListener = () -> {
            try {
                int hours = Settings.Secure.getIntForUser(
                        mContext.getContentResolver(), KEY_AUTO_REBOOT_HOURS, 0,
                        UserHandle.USER_CURRENT);
                if (hours <= 0) return;
                KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
                if (km != null && km.isDeviceLocked() && !isInCall()) {
                    PowerManager pm = mContext.getSystemService(PowerManager.class);
                    if (pm != null) {
                        Slog.i(TAG, "Auto-Reboot BFU triggered after " + hours + "h locked");
                        pm.reboot("auto_reboot_bfu");
                    }
                }
            } catch (Throwable t) {
                Slog.w(TAG, "Auto-Reboot BFU failed", t);
            }
        };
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
                scheduleWifiTimeout();
                updateAutoRebootAlarm();
                updateFlipToDndRegistration();
                updateShakeGestureRegistration();
            }
        };
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_BT_TIMEOUT), false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_WIFI_TIMEOUT), false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_AUTO_REBOOT_HOURS), false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_FLIP_TO_DND), false, observer, UserHandle.USER_ALL);
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_SHAKE_GESTURE_ACTION), false, observer, UserHandle.USER_ALL);
        scheduleWifiTimeout();
        updateFlipToDndRegistration();
        updateShakeGestureRegistration();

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
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        filter.addAction("android.net.wifi.WIFI_AP_STATE_CHANGED");
        filter.addAction("android.media.VOLUME_CHANGED_ACTION");
        filter.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED);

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
                    case WifiManager.WIFI_STATE_CHANGED_ACTION:
                    case WifiManager.NETWORK_STATE_CHANGED_ACTION:
                        scheduleWifiTimeout();
                        break;
                    case "android.net.wifi.WIFI_AP_STATE_CHANGED":
                        scheduleHotspotTimeout();
                        break;
                    case "android.media.VOLUME_CHANGED_ACTION":
                        handleVolumeChanged(intent);
                        break;
                    case TelephonyManager.ACTION_PHONE_STATE_CHANGED:
                        handlePhoneStateChanged(intent);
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
                    // Use 1s hardware FIFO batching to minimize CHRE/CPU wakeups (YAAP battery hygiene)
                    mFlipListenerActive = mSensorManager.registerListener(
                            mFlipListener,
                            mAccelSensor,
                            SensorManager.SENSOR_DELAY_NORMAL,
                            1_000_000,
                            mHandler);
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

    private void updateShakeGestureRegistration() {
        int action = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_SHAKE_GESTURE_ACTION, 0,
                UserHandle.USER_CURRENT);
        mShakeAction = action;
        if (action > 0 && !mShakeListenerActive) {
            if (mSensorManager == null) {
                mSensorManager = mContext.getSystemService(SensorManager.class);
            }
            if (mSensorManager != null) {
                if (mAccelSensor == null) {
                    mAccelSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                }
                if (mAccelSensor != null) {
                    mShakeListenerActive = mSensorManager.registerListener(
                            mShakeListener,
                            mAccelSensor,
                            SensorManager.SENSOR_DELAY_UI,
                            mHandler);
                }
            }
        } else if (action <= 0 && mShakeListenerActive) {
            if (mSensorManager != null) {
                try {
                    mSensorManager.unregisterListener(mShakeListener);
                } catch (Throwable ignored) {
                }
            }
            mShakeListenerActive = false;
            mLastShakeSpikeMs = 0L;
        }
    }

    private void triggerShakeAction(int action) {
        try {
            Vibrator vib = mContext.getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Throwable ignored) {
        }
        try {
            switch (action) {
                case 1:
                    stopFlashOnCall();
                    mShakeTorchOn = !mShakeTorchOn;
                    setRearTorch(mShakeTorchOn);
                    Slog.i(TAG, "Shake gesture toggled flashlight=" + mShakeTorchOn);
                    break;
                case 2: {
                    Intent camIntent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                    camIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    mContext.startActivityAsUser(camIntent, UserHandle.CURRENT);
                    Slog.i(TAG, "Shake gesture launched camera");
                    break;
                }
                case 3:
                    new ScreenshotHelper(mContext).takeScreenshot(
                            WindowManager.ScreenshotSource.SCREENSHOT_OTHER, mHandler, null);
                    Slog.i(TAG, "Shake gesture triggered screenshot");
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Shake gesture action " + action + " failed", t);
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

        // 3. Auto-Reboot BFU al quedar bloqueado por inactividad
        scheduleAutoRebootAlarm();
    }

    private void handleUnlock() {
        cancelAutoRebootAlarm();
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

    private boolean isWifiConnected() {
        try {
            ConnectivityManager cm = mContext.getSystemService(ConnectivityManager.class);
            if (cm == null) return false;
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void scheduleWifiTimeout() {
        mHandler.removeCallbacks(mWifiTimeoutTask);
        int mins = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_WIFI_TIMEOUT, 0, UserHandle.USER_CURRENT);
        if (mins <= 0) return;

        WifiManager wm = mContext.getSystemService(WifiManager.class);
        if (wm != null && wm.isWifiEnabled() && !isWifiConnected()) {
            mHandler.postDelayed(mWifiTimeoutTask, mins * 60_000L);
        }
    }

    private void updateAutoRebootAlarm() {
        KeyguardManager km = mContext.getSystemService(KeyguardManager.class);
        if (km != null && km.isDeviceLocked()) {
            scheduleAutoRebootAlarm();
        } else {
            cancelAutoRebootAlarm();
        }
    }

    private void scheduleAutoRebootAlarm() {
        cancelAutoRebootAlarm();
        int hours = Settings.Secure.getIntForUser(
                mContext.getContentResolver(), KEY_AUTO_REBOOT_HOURS, 0, UserHandle.USER_CURRENT);
        if (hours <= 0) return;
        AlarmManager am = mContext.getSystemService(AlarmManager.class);
        if (am != null) {
            long triggerAt = SystemClock.elapsedRealtime() + (hours * 3_600_000L);
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt,
                    "CustomAutoRebootBFU", mHandler::post, mAutoRebootListener);
        }
    }

    private void cancelAutoRebootAlarm() {
        AlarmManager am = mContext.getSystemService(AlarmManager.class);
        if (am != null) {
            am.cancel(mAutoRebootListener);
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

    private void handleVolumeChanged(Intent intent) {
        int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
        if (streamType != AudioManager.STREAM_MUSIC) return;
        ContentResolver cr = mContext.getContentResolver();
        if (Settings.Secure.getIntForUser(cr, KEY_ADAPTIVE_PLAYBACK, 0, UserHandle.USER_CURRENT) != 1) {
            mAdaptivePaused = false;
            mHandler.removeCallbacks(mAdaptiveResetTask);
            return;
        }
        AudioManager am = mContext.getSystemService(AudioManager.class);
        if (am == null) return;
        int vol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
        if (vol == 0) {
            if (am.isMusicActive() && !mAdaptivePaused) {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE);
                mAdaptivePaused = true;
                int timeoutSec = Settings.Secure.getIntForUser(
                        cr, KEY_ADAPTIVE_PLAYBACK_TIMEOUT, 30, UserHandle.USER_CURRENT);
                mHandler.removeCallbacks(mAdaptiveResetTask);
                if (timeoutSec > 0) {
                    mHandler.postDelayed(mAdaptiveResetTask, timeoutSec * 1000L);
                }
                Slog.i(TAG, "Adaptive playback paused media (timeout=" + timeoutSec + "s)");
            }
        } else if (vol > 0 && mAdaptivePaused) {
            mAdaptivePaused = false;
            mHandler.removeCallbacks(mAdaptiveResetTask);
            dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY);
            Slog.i(TAG, "Adaptive playback resumed media");
        }
    }

    private static void dispatchMediaKey(AudioManager am, int keyCode) {
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    private void handlePhoneStateChanged(Intent intent) {
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        if (!TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            stopFlashOnCall();
            return;
        }
        ContentResolver cr = mContext.getContentResolver();
        int mode = Settings.Secure.getIntForUser(
                cr, KEY_FLASH_ON_CALL_MODE, 0, UserHandle.USER_CURRENT);
        if (mode == 0) return;

        boolean ignoreDnd = Settings.Secure.getIntForUser(
                cr, KEY_FLASH_ON_CALL_IGNORE_DND, 0, UserHandle.USER_CURRENT) == 1;
        if (!ignoreDnd) {
            NotificationManager nm = mContext.getSystemService(NotificationManager.class);
            if (nm != null && nm.getCurrentInterruptionFilter()
                    != NotificationManager.INTERRUPTION_FILTER_ALL) {
                return;
            }
        }

        AudioManager am = mContext.getSystemService(AudioManager.class);
        int ringerMode = am != null ? am.getRingerModeInternal() : AudioManager.RINGER_MODE_NORMAL;
        boolean match = (mode == 3)
                || (mode == 1 && ringerMode == AudioManager.RINGER_MODE_NORMAL)
                || (mode == 2 && ringerMode != AudioManager.RINGER_MODE_NORMAL);
        if (!match) return;

        int rateHz = Settings.Secure.getIntForUser(
                cr, KEY_FLASH_ON_CALL_RATE, 2, UserHandle.USER_CURRENT);
        rateHz = Math.max(1, Math.min(5, rateHz));
        mFlashHalfPeriodMs = Math.max(100L, 500L / rateHz);

        if (resolveRearCameraId() == null) return;
        stopFlashOnCall();
        mFlashBlinking = true;
        mFlashTorchOn = false;
        mHandler.post(mFlashBlinkTask);
        mHandler.postDelayed(mFlashStopSafetyTask, FLASH_MAX_DURATION_MS);
    }

    private void stopFlashOnCall() {
        mHandler.removeCallbacks(mFlashBlinkTask);
        mHandler.removeCallbacks(mFlashStopSafetyTask);
        if (mFlashBlinking || mFlashTorchOn) {
            mFlashBlinking = false;
            mFlashTorchOn = false;
            setRearTorch(false);
        }
    }

    private String resolveRearCameraId() {
        if (mRearCameraId != null) return mRearCameraId;
        try {
            if (mCameraManager == null) {
                mCameraManager = mContext.getSystemService(CameraManager.class);
            }
            if (mCameraManager == null) return null;
            for (String id : mCameraManager.getCameraIdList()) {
                CameraCharacteristics cc = mCameraManager.getCameraCharacteristics(id);
                Boolean flash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash) && facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    mRearCameraId = id;
                    return id;
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Unable to locate rear flash camera", t);
        }
        return null;
    }

    private void setRearTorch(boolean enabled) {
        try {
            String id = resolveRearCameraId();
            if (id != null && mCameraManager != null) {
                mCameraManager.setTorchMode(id, enabled);
            }
        } catch (Throwable ignored) {
        }
    }
}
