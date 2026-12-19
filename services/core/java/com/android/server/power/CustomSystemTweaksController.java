package com.android.server.power;

import android.app.KeyguardManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.TetheringManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

public final class CustomSystemTweaksController {
    private static final String TAG = "CustomSystemTweaks";

    public static final String KEY_USB_LOCK = "custom_usb_block_locked";
    public static final String KEY_BT_TIMEOUT = "custom_bt_off_timeout_min";
    public static final String KEY_HOTSPOT_TIMEOUT = "custom_hotspot_off_timeout_min";
    public static final String KEY_AGGRESSIVE_DOZE = "custom_aggressive_doze";
    public static final String KEY_LOCK_POWER_MENU = "custom_lockscreen_block_power";

    private final Context mContext;
    private final Context mAttributedContext;
    private final Handler mHandler;
    private String mSavedUsbConfig;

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
            }
        };
        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_BT_TIMEOUT), false, observer, UserHandle.USER_ALL);

        IntentFilter filter = new IntentFilter();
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
                    case Intent.ACTION_SCREEN_OFF:
                        handleScreenOff();
                        break;
                    case Intent.ACTION_USER_PRESENT:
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
