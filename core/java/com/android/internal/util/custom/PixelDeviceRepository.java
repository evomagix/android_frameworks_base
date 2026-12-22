package com.android.internal.util.custom;

import android.content.Context;
import android.os.Build;

import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PixelDeviceRepository {
    public static final Set<String> DEFAULT_PP_TARGETS = Collections.emptySet();
    public static final List<String> PICKER_ORDER = Collections.emptyList();
    public static final Map<String, String> DEVICE_MODEL_MAP = new LinkedHashMap<>();

    public static final class PixelProfile {
        public String brand = "";
        public String model = "";
        public String codename = "";
        public String product = "";
        public String device = "";
        public String fingerprint = "";
        public String securityPatch = "";
        public boolean isCanary = false;
        public String releaseDate = "";
    }

    private PixelDeviceRepository() {}

    public static String getDefaultPhoneCodename() {
        return Build.DEVICE;
    }

    public static boolean isValidFingerprint(String fp) {
        return fp != null && !fp.isEmpty();
    }

    public static List<PixelProfile> getProfiles(Context context, boolean forceRefresh) {
        return Collections.emptyList();
    }

    public static String getDefaultPifCodename(List<PixelProfile> profiles) {
        return Build.DEVICE;
    }

    public static int getInitialSdkInt(String device) {
        return Build.VERSION.SDK_INT;
    }

    public static JSONObject profileConfig(JSONObject existing, PixelProfile profile) {
        return existing != null ? existing : new JSONObject();
    }
}
