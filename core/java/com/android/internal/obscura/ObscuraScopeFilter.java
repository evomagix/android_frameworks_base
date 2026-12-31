/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.obscura;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight Contact Scopes and Storage Scopes cursor filter for Obscura.
 * Filters ContactsContract and MediaStore queries per calling package without
 * revoking runtime permissions or forking MediaProvider/ContactsProvider APEXes.
 *
 * @hide
 */
public final class ObscuraScopeFilter {

    public static final String KEY_CONTACT_SCOPES = "obscura_contact_scopes";
    public static final String KEY_STORAGE_SCOPES = "obscura_storage_scopes";

    private static final String AUTH_CONTACTS = "com.android.contacts";
    private static final String AUTH_CONTACTS_LEGACY = "contacts";
    private static final String AUTH_MEDIA = "media";

    private static final Object sLock = new Object();
    private static String sCachedContactRaw;
    private static Map<String, ContactScopeRule> sCachedContactMap = Collections.emptyMap();
    private static String sCachedStorageRaw;
    private static Map<String, StorageScopeRule> sCachedStorageMap = Collections.emptyMap();

    private static final ThreadLocal<Boolean> sInFilter = new ThreadLocal<>();

    private ObscuraScopeFilter() {}

    private static final class ContactScopeRule {
        final boolean enabled;
        final Set<String> ids;
        final Set<String> names;

        ContactScopeRule(boolean enabled, Set<String> ids, Set<String> names) {
            this.enabled = enabled;
            this.ids = ids;
            this.names = names;
        }
    }

    private static final class StorageScopeRule {
        final boolean enabled;
        final Set<String> folders;

        StorageScopeRule(boolean enabled, Set<String> folders) {
            this.enabled = enabled;
            this.folders = folders;
        }
    }

    @Nullable
    public static Cursor filterCursor(@Nullable Context context, @Nullable Uri uri,
            @Nullable Cursor cursor) {
        if (context == null || uri == null || cursor == null) return cursor;
        if (Process.myUid() < Process.FIRST_APPLICATION_UID) return cursor;
        if (Boolean.TRUE.equals(sInFilter.get())) return cursor;

        final String authority = uri.getAuthority();
        if (authority == null) return cursor;

        final boolean isContacts = AUTH_CONTACTS.equals(authority)
                || AUTH_CONTACTS_LEGACY.equals(authority);
        final boolean isMedia = AUTH_MEDIA.equals(authority);
        if (!isContacts && !isMedia) return cursor;

        final String pkg = context.getOpPackageName();
        if (isExemptPackage(pkg)) return cursor;

        sInFilter.set(Boolean.TRUE);
        try {
            final ContentResolver cr = context.getContentResolver();
            if (cr == null) return cursor;
            if (isContacts) {
                final ContactScopeRule rule = getContactRule(cr, pkg);
                if (rule == null || !rule.enabled) return cursor;
                return applyContactScope(cursor, uri, rule);
            } else {
                final StorageScopeRule rule = getStorageRule(cr, pkg);
                if (rule == null || !rule.enabled) return cursor;
                return applyStorageScope(cursor, rule);
            }
        } catch (Throwable ignored) {
            return cursor;
        } finally {
            sInFilter.set(Boolean.FALSE);
        }
    }

    private static boolean isExemptPackage(@Nullable String pkg) {
        if (TextUtils.isEmpty(pkg)) return true;
        return "android".equals(pkg)
                || "com.android.settings".equals(pkg)
                || "com.customos.settings".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.android.contacts".equals(pkg)
                || "com.customos.contacts".equals(pkg)
                || "com.android.dialer".equals(pkg)
                || "com.customos.dialer".equals(pkg)
                || "com.android.phone".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg)
                || "com.google.android.permissioncontroller".equals(pkg)
                || pkg.startsWith("com.android.providers.")
                || pkg.startsWith("com.google.android.providers.");
    }

    @Nullable
    private static ContactScopeRule getContactRule(@NonNull ContentResolver cr,
            @NonNull String pkg) {
        final String raw = Settings.Global.getString(cr, KEY_CONTACT_SCOPES);
        if (TextUtils.isEmpty(raw)) return null;
        synchronized (sLock) {
            if (!raw.equals(sCachedContactRaw)) {
                sCachedContactRaw = raw;
                sCachedContactMap = parseContactMap(raw);
            }
            return sCachedContactMap.get(pkg);
        }
    }

    @Nullable
    private static StorageScopeRule getStorageRule(@NonNull ContentResolver cr,
            @NonNull String pkg) {
        final String raw = Settings.Global.getString(cr, KEY_STORAGE_SCOPES);
        if (TextUtils.isEmpty(raw)) return null;
        synchronized (sLock) {
            if (!raw.equals(sCachedStorageRaw)) {
                sCachedStorageRaw = raw;
                sCachedStorageMap = parseStorageMap(raw);
            }
            return sCachedStorageMap.get(pkg);
        }
    }

    private static Map<String, ContactScopeRule> parseContactMap(@NonNull String raw) {
        final Map<String, ContactScopeRule> map = new HashMap<>();
        try {
            final JSONObject root = new JSONObject(raw);
            final Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                final String pkg = keys.next();
                final JSONObject obj = root.optJSONObject(pkg);
                if (obj == null) continue;
                final boolean enabled = obj.optBoolean("enabled", false);
                if (!enabled) continue;
                final Set<String> ids = new HashSet<>();
                final JSONArray idsArr = obj.optJSONArray("ids");
                if (idsArr != null) {
                    for (int i = 0; i < idsArr.length(); i++) {
                        final String v = idsArr.optString(i, "").trim();
                        if (!v.isEmpty()) ids.add(v);
                    }
                }
                final Set<String> names = new HashSet<>();
                final JSONArray namesArr = obj.optJSONArray("names");
                if (namesArr != null) {
                    for (int i = 0; i < namesArr.length(); i++) {
                        final String v = namesArr.optString(i, "").trim().toLowerCase(Locale.ROOT);
                        if (!v.isEmpty()) names.add(v);
                    }
                }
                map.put(pkg, new ContactScopeRule(true, ids, names));
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static Map<String, StorageScopeRule> parseStorageMap(@NonNull String raw) {
        final Map<String, StorageScopeRule> map = new HashMap<>();
        try {
            final JSONObject root = new JSONObject(raw);
            final Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                final String pkg = keys.next();
                final JSONObject obj = root.optJSONObject(pkg);
                if (obj == null) continue;
                final boolean enabled = obj.optBoolean("enabled", false);
                if (!enabled) continue;
                final Set<String> folders = new HashSet<>();
                final JSONArray arr = obj.optJSONArray("folders");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        final String norm = normalizeFolder(arr.optString(i, ""));
                        if (!norm.isEmpty()) folders.add(norm);
                    }
                }
                map.put(pkg, new StorageScopeRule(true, folders));
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static String normalizeFolder(@Nullable String path) {
        if (path == null) return "";
        String p = path.trim().replace('\\', '/');
        if (p.startsWith("/storage/emulated/0/")) {
            p = p.substring("/storage/emulated/0/".length());
        } else if (p.startsWith("/sdcard/")) {
            p = p.substring("/sdcard/".length());
        }
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.toLowerCase(Locale.ROOT);
    }

    private static Cursor applyContactScope(@NonNull Cursor source, @NonNull Uri uri,
            @NonNull ContactScopeRule rule) {
        final String[] cols = source.getColumnNames();
        final MatrixCursor filtered = new MatrixCursor(cols != null ? cols : new String[0]);
        if (cols == null || cols.length == 0 || (rule.ids.isEmpty() && rule.names.isEmpty())) {
            source.close();
            return filtered;
        }

        final String path = uri.getPath() != null ? uri.getPath() : "";
        final boolean isTopLevelContacts = path.endsWith("/contacts")
                || path.contains("/contacts/filter");

        final int colContactId = source.getColumnIndex("contact_id");
        final int colId = isTopLevelContacts ? source.getColumnIndex("_id") : -1;
        final int colDisplayName = source.getColumnIndex("display_name");
        final int colDisplayNameAlt = source.getColumnIndex("display_name_alt");

        try {
            if (source.moveToFirst()) {
                do {
                    boolean matched = false;
                    if (colContactId >= 0) {
                        final String cid = safeString(source, colContactId);
                        if (cid != null && rule.ids.contains(cid)) matched = true;
                    }
                    if (!matched && colId >= 0) {
                        final String id = safeString(source, colId);
                        if (id != null && rule.ids.contains(id)) matched = true;
                    }
                    if (!matched && colDisplayName >= 0 && !rule.names.isEmpty()) {
                        final String name = safeString(source, colDisplayName);
                        if (name != null && rule.names.contains(name.trim().toLowerCase(Locale.ROOT))) {
                            matched = true;
                        }
                    }
                    if (!matched && colDisplayNameAlt >= 0 && !rule.names.isEmpty()) {
                        final String nameAlt = safeString(source, colDisplayNameAlt);
                        if (nameAlt != null
                                && rule.names.contains(nameAlt.trim().toLowerCase(Locale.ROOT))) {
                            matched = true;
                        }
                    }
                    if (matched) {
                        copyRow(source, filtered, cols.length);
                    }
                } while (source.moveToNext());
            }
        } finally {
            source.close();
        }
        return filtered;
    }

    private static Cursor applyStorageScope(@NonNull Cursor source,
            @NonNull StorageScopeRule rule) {
        final String[] cols = source.getColumnNames();
        final MatrixCursor filtered = new MatrixCursor(cols != null ? cols : new String[0]);
        if (cols == null || cols.length == 0 || rule.folders.isEmpty()) {
            source.close();
            return filtered;
        }

        final int colData = source.getColumnIndex("_data");
        final int colRelPath = source.getColumnIndex("relative_path");
        final int colBucket = source.getColumnIndex("bucket_display_name");

        try {
            if (source.moveToFirst()) {
                do {
                    if (matchesStorageFolders(source, colData, colRelPath, colBucket, rule.folders)) {
                        copyRow(source, filtered, cols.length);
                    }
                } while (source.moveToNext());
            }
        } finally {
            source.close();
        }
        return filtered;
    }

    private static boolean matchesStorageFolders(@NonNull Cursor c, int colData,
            int colRelPath, int colBucket, @NonNull Set<String> folders) {
        if (colRelPath >= 0) {
            final String rel = normalizeFolder(safeString(c, colRelPath));
            if (!rel.isEmpty() && matchesPrefix(rel, folders)) return true;
        }
        if (colData >= 0) {
            final String data = normalizeFolder(safeString(c, colData));
            if (!data.isEmpty() && matchesPrefix(data, folders)) return true;
        }
        if (colBucket >= 0) {
            final String bucket = normalizeFolder(safeString(c, colBucket));
            if (!bucket.isEmpty()) {
                for (String allowed : folders) {
                    if (bucket.equals(allowed) || allowed.endsWith("/" + bucket)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean matchesPrefix(@NonNull String candidate, @NonNull Set<String> folders) {
        for (String allowed : folders) {
            if (candidate.equals(allowed) || candidate.startsWith(allowed + "/")) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static String safeString(@NonNull Cursor c, int idx) {
        try {
            if (c.isNull(idx)) return null;
            final int type = c.getType(idx);
            if (type == Cursor.FIELD_TYPE_INTEGER) return Long.toString(c.getLong(idx));
            if (type == Cursor.FIELD_TYPE_STRING) return c.getString(idx);
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void copyRow(@NonNull Cursor src, @NonNull MatrixCursor dst, int colCount) {
        final Object[] row = new Object[colCount];
        for (int i = 0; i < colCount; i++) {
            switch (src.getType(i)) {
                case Cursor.FIELD_TYPE_NULL:
                    row[i] = null;
                    break;
                case Cursor.FIELD_TYPE_INTEGER:
                    row[i] = src.getLong(i);
                    break;
                case Cursor.FIELD_TYPE_FLOAT:
                    row[i] = src.getDouble(i);
                    break;
                case Cursor.FIELD_TYPE_STRING:
                    row[i] = src.getString(i);
                    break;
                case Cursor.FIELD_TYPE_BLOB:
                    row[i] = src.getBlob(i);
                    break;
                default:
                    row[i] = null;
                    break;
            }
        }
        dst.addRow(row);
    }
}
