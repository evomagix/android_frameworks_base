package com.android.providers.settings;

import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.provider.Settings;

import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;

public class SettingsProviderTranslationPermissionTest {
    private final Context mContext = mock(Context.class);
    private final SettingsProvider mProvider = new SettingsProvider() {
        @Override
        public boolean onCreate() {
            return true;
        }
    };

    @Before
    public void setUp() {
        when(mContext.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_DENIED);
        mProvider.attachInfoForTesting(mContext, null);
    }

    @Test
    public void pccTranslationManagerCanToggleUiTranslation() throws Exception {
        grantPermission(Manifest.permission.MANAGE_UI_TRANSLATION);
        for (String operation : new String[] {"INSERT", "UPDATE"}) {
            for (String value : new String[] {"0", "1"}) {
                enforce(Settings.Secure.UI_TRANSLATION_ENABLED, value, operation,
                        Process.FIRST_PCC_UID);
            }
        }
    }

    @Test
    public void pccCallerWithoutTranslationPermissionCannotToggle() {
        assertThrows(SecurityException.class, () -> enforce(
                Settings.Secure.UI_TRANSLATION_ENABLED, "0", "INSERT", Process.FIRST_PCC_UID));
    }

    @Test
    public void translationPermissionDoesNotAllowOtherSecureSettings() {
        grantPermission(Manifest.permission.MANAGE_UI_TRANSLATION);
        assertThrows(SecurityException.class, () -> enforce(
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "1", "INSERT",
                Process.FIRST_PCC_UID));
    }

    @Test
    public void translationPermissionDoesNotAllowInvalidValues() {
        grantPermission(Manifest.permission.MANAGE_UI_TRANSLATION);
        for (String value : new String[] {null, "", "2", "-1"}) {
            assertThrows(SecurityException.class, () -> enforce(
                    Settings.Secure.UI_TRANSLATION_ENABLED, value, "INSERT",
                    Process.FIRST_PCC_UID));
        }
    }

    @Test
    public void translationPermissionDoesNotAllowDeleteOrReset() {
        grantPermission(Manifest.permission.MANAGE_UI_TRANSLATION);
        for (String operation : new String[] {"DELETE", "RESET"}) {
            assertThrows(SecurityException.class, () -> enforce(
                    Settings.Secure.UI_TRANSLATION_ENABLED, "0", operation,
                    Process.FIRST_PCC_UID));
        }
    }

    @Test
    public void nonPccCallerStillRequiresSecureSettingsPermission() {
        grantPermission(Manifest.permission.MANAGE_UI_TRANSLATION);
        assertThrows(SecurityException.class, () -> enforce(
                Settings.Secure.UI_TRANSLATION_ENABLED, "0", "INSERT",
                Process.FIRST_APPLICATION_UID));
    }

    @Test
    public void secureSettingsPermissionRetainsExistingAccess() throws Exception {
        grantPermission(Manifest.permission.WRITE_SECURE_SETTINGS);
        enforce(Settings.Secure.UI_TRANSLATION_ENABLED, "0", "INSERT", Process.FIRST_PCC_UID);
        enforce(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "", "INSERT",
                Process.FIRST_APPLICATION_UID);
        enforce(null, null, "RESET", Process.FIRST_APPLICATION_UID);
    }

    private void grantPermission(String permission) {
        when(mContext.checkCallingOrSelfPermission(permission))
                .thenReturn(PackageManager.PERMISSION_GRANTED);
    }

    private void enforce(String name, String value, String operation, int uid) throws Exception {
        final Field field = SettingsProvider.class.getDeclaredField(
                "MUTATION_OPERATION_" + operation);
        field.setAccessible(true);
        mProvider.enforceSecureSettingWritePermission(name, value, field.getInt(null), uid);
    }
}
