package com.android.internal.display;

public final class AodTimeoutSettings {
    public static final String KEY = "doze_always_on_timeout";

    private AodTimeoutSettings() {}

    public static boolean isSupportedDuration(int durationMillis) {
        return switch (durationMillis) {
            case 0, 10_000, 30_000, 60_000, 120_000, 300_000 -> true;
            default -> false;
        };
    }
}
