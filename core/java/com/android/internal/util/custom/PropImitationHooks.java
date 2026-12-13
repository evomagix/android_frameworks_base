/*
 * SPDX-FileCopyrightText: CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.util.custom;

import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;

public final class PropImitationHooks {

    private static final String TAG = "PropImitationHooks";
    private static final String PACKAGE_GMS = "com.google.android.gms";
    private static final String PACKAGE_FINSKY = "com.android.vending";
    private static final String PROCESS_UNSTABLE = "com.google.android.gms.unstable";
    private static final String DEFAULT_PIF_FILE = "/product/etc/pif.json";

    private static volatile boolean sIsGmsUnstable = false;

    private PropImitationHooks() {}

    public static void setProps(Context context) {
        try {
            if (context == null) return;

            final String packageName = context.getPackageName();
            final ContentResolver cr = context.getContentResolver();
            if (cr == null) return;
            // Google Photos unlimited original quality backup spoof (Pixel XL)
            if ("com.google.android.apps.photos".equals(packageName)
                    && Settings.Secure.getInt(cr, "custom_photos_spoof", 0) == 1) {
                Build.setSpoofedField("BRAND", "google");
                Build.setSpoofedField("MANUFACTURER", "Google");
                Build.setSpoofedField("DEVICE", "marlin");
                Build.setSpoofedField("PRODUCT", "marlin");
                Build.setSpoofedField("MODEL", "Pixel XL");
                Build.setSpoofedField("FINGERPRINT", "google/marlin/marlin:10/QP1A.191005.007.A3/5972272:user/release-keys");
                return;
            }

            // High FPS unlock in popular games (ASUS ROG Phone 8 Pro)
            if (isSpoofedGame(packageName)
                    && Settings.Secure.getInt(cr, "custom_games_spoof", 0) == 1) {
                Build.setSpoofedField("BRAND", "asus");
                Build.setSpoofedField("MANUFACTURER", "asus");
                Build.setSpoofedField("DEVICE", "AI2401");
                Build.setSpoofedField("PRODUCT", "WW_AI2401");
                Build.setSpoofedField("MODEL", "ASUS_AI2401_A");
                return;
            }

            if (!PACKAGE_GMS.equals(packageName) && !PACKAGE_FINSKY.equals(packageName)) {
                return;
            }


            final boolean enabled = Settings.Secure.getInt(cr, "custom_pif_enabled", 1) == 1;
            if (!enabled) {
                return;
            }

            final String processName = Application.getProcessName();
            if (PROCESS_UNSTABLE.equals(processName)) {
                sIsGmsUnstable = true;
            }

            String jsonStr = Settings.Secure.getString(cr, "custom_pif_json");
            if (TextUtils.isEmpty(jsonStr)) {
                jsonStr = readDefaultPifFile();
            }
            if (TextUtils.isEmpty(jsonStr)) {
                return;
            }

            applyPifJson(jsonStr, processName);
        } catch (Throwable t) {
            Log.e(TAG, "Error in setProps", t);
        }
    }

    private static String readDefaultPifFile() {
        try {
            File file = new File(DEFAULT_PIF_FILE);
            if (file.exists() && file.canRead()) {
                return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static void applyPifJson(String jsonStr, String processName) {
        try {
            JSONObject json = new JSONObject(jsonStr);
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object val = json.get(key);
                if (val == null || JSONObject.NULL.equals(val)) continue;

                String upperKey = key.toUpperCase();
                switch (upperKey) {
                    case "FINGERPRINT":
                        Build.setSpoofedField("FINGERPRINT", String.valueOf(val));
                        parseFingerprintParts(String.valueOf(val));
                        break;
                    case "MANUFACTURER":
                    case "MODEL":
                    case "BRAND":
                    case "PRODUCT":
                    case "DEVICE":
                    case "ID":
                    case "TAGS":
                    case "TYPE":
                        Build.setSpoofedField(upperKey, String.valueOf(val));
                        break;
                    case "RELEASE":
                    case "INCREMENTAL":
                    case "SECURITY_PATCH":
                        Build.setSpoofedVersionField(upperKey, String.valueOf(val));
                        break;
                    case "FIRST_API_LEVEL":
                    case "DEVICE_INITIAL_SDK_INT":
                        try {
                            int sdk = Integer.parseInt(String.valueOf(val));
                            Build.setSpoofedInitialSdk(sdk);
                        } catch (NumberFormatException ignored) { }
                        break;
                    default:
                        break;
                }
            }
            Log.i(TAG, "Applied PIF props for " + processName);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to parse custom_pif_json", e);
        }
    }

    private static void parseFingerprintParts(String fp) {
        try {
            String[] sections = fp.split(":");
            if (sections.length != 3) return;
            String[] part1 = sections[0].split("/");
            String[] part2 = sections[1].split("/");
            String[] part3 = sections[2].split("/");
            if (part1.length == 3) {
                Build.setSpoofedField("BRAND", part1[0]);
                Build.setSpoofedField("PRODUCT", part1[1]);
                Build.setSpoofedField("DEVICE", part1[2]);
            }
            if (part2.length == 3) {
                Build.setSpoofedVersionField("RELEASE", part2[0]);
                Build.setSpoofedField("ID", part2[1]);
                Build.setSpoofedVersionField("INCREMENTAL", part2[2]);
            }
            if (part3.length == 2) {
                Build.setSpoofedField("TYPE", part3[0]);
                Build.setSpoofedField("TAGS", part3[1]);
            }
        } catch (Throwable ignored) { }
    }

    private static boolean isSpoofedGame(String pkg) {
        return "com.tencent.ig".equals(pkg)
                || "com.pubg.imobile".equals(pkg)
                || "com.pubg.krmobile".equals(pkg)
                || "com.activision.callofduty.shooter".equals(pkg)
                || "com.garena.game.codm".equals(pkg)
                || "com.mobile.legends".equals(pkg)
                || "com.dts.freefireth".equals(pkg)
                || "com.dts.freefiremax".equals(pkg)
                || "com.miHoYo.GenshinImpact".equals(pkg)
                || "com.HoYoverse.hkrpgoversea".equals(pkg)
                || "com.epicgames.fortnite".equals(pkg)
                || "com.ea.gp.fifamobile".equals(pkg);
    }

    public static void onEngineGetCertificateChain() {
        if (sIsGmsUnstable) {
            Log.i(TAG, "Blocking hardware attestation for DroidGuard");
            throw new UnsupportedOperationException();
        }
    }
}
