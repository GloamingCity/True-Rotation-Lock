package io.github.hyperos.truerotationlock;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Module configuration storage and zero-deprecation IPC bridge to system_server.
 *
 * Uses standard MODE_PRIVATE SharedPreferences locally and synchronizes live with
 * RotationLockHook inside system_server via a secured SettingsProvider bridge call
 * (avoiding legacy XSharedPreferences / MODE_WORLD_READABLE deprecation warnings).
 */
public final class Prefs {
    public static final String PACKAGE_NAME = "io.github.hyperos.truerotationlock";
    public static final String PREFS_NAME = "settings";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_INCLUDE_ALL_SENSOR = "include_all_sensor";
    public static final String KEY_BLACKLIST = "blacklist";
    public static final String KEY_UPDATED_AT = "updated_at";

    // IPC bridge constants (shared with RotationLockHook in system_server)
    public static final String BRIDGE_AUTHORITY = "settings";
    public static final Uri BRIDGE_URI = Uri.parse("content://settings/system");
    public static final String BRIDGE_METHOD = "io.github.hyperos.truerotationlock.BRIDGE";
    public static final String ACTION_PING = "ping";
    public static final String ACTION_PUSH = "push";
    public static final String EXTRA_ACTIVE = "active";
    public static final String EXTRA_ENABLED = "enabled";
    public static final String EXTRA_INCLUDE_ALL_SENSOR = "include_all_sensor";
    public static final String EXTRA_BLACKLIST = "blacklist";
    public static final String EXTRA_UPDATED_AT = "updated_at";
    public static final String SETTINGS_GLOBAL_KEY = "true_rotation_lock_config_v1";

    private Prefs() {}

    public static final class Holder {
        public final SharedPreferences prefs;
        public final boolean xposedActive;

        public Holder(SharedPreferences prefs, boolean xposedActive) {
            this.prefs = prefs;
            this.xposedActive = xposedActive;
        }
    }

    public static Holder open(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (sp.getLong(KEY_UPDATED_AT, 0L) == 0L
                && (sp.contains(KEY_BLACKLIST)
                || sp.contains(KEY_ENABLED)
                || sp.contains(KEY_INCLUDE_ALL_SENSOR))) {
            sp.edit().putLong(KEY_UPDATED_AT, System.currentTimeMillis()).apply();
        }
        boolean active = syncOnStartup(context, sp);
        return new Holder(sp, active);
    }

    public static boolean isEnabled(SharedPreferences sp) {
        return sp.getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context context, SharedPreferences sp, boolean enabled) {
        long now = System.currentTimeMillis();
        sp.edit()
                .putBoolean(KEY_ENABLED, enabled)
                .putLong(KEY_UPDATED_AT, now)
                .apply();
        pushToSystem(context, sp);
    }

    public static boolean isIncludeAllSensor(SharedPreferences sp) {
        return sp.getBoolean(KEY_INCLUDE_ALL_SENSOR, false);
    }

    public static void setIncludeAllSensor(Context context, SharedPreferences sp, boolean include) {
        long now = System.currentTimeMillis();
        sp.edit()
                .putBoolean(KEY_INCLUDE_ALL_SENSOR, include)
                .putLong(KEY_UPDATED_AT, now)
                .apply();
        pushToSystem(context, sp);
    }

    public static Set<String> getBlacklist(SharedPreferences sp) {
        Set<String> raw = sp.getStringSet(KEY_BLACKLIST, Collections.emptySet());
        return raw == null ? new HashSet<>() : new HashSet<>(raw);
    }

    public static void setBlacklist(Context context, SharedPreferences sp, Set<String> packages) {
        long now = System.currentTimeMillis();
        sp.edit()
                .putStringSet(KEY_BLACKLIST, new HashSet<>(packages))
                .putLong(KEY_UPDATED_AT, now)
                .apply();
        pushToSystem(context, sp);
    }

    private static Bundle buildConfigBundle(SharedPreferences sp) {
        Bundle b = new Bundle();
        b.putBoolean(EXTRA_ENABLED, isEnabled(sp));
        b.putBoolean(EXTRA_INCLUDE_ALL_SENSOR, isIncludeAllSensor(sp));
        b.putStringArrayList(EXTRA_BLACKLIST, new ArrayList<>(getBlacklist(sp)));
        b.putLong(EXTRA_UPDATED_AT, sp.getLong(KEY_UPDATED_AT, 0L));
        return b;
    }

    private static boolean syncOnStartup(Context context, SharedPreferences sp) {
        try {
            Bundle reply = context.getContentResolver().call(
                    BRIDGE_URI, BRIDGE_METHOD, ACTION_PING, buildConfigBundle(sp));
            if (reply == null || !reply.getBoolean(EXTRA_ACTIVE, false)) {
                return false;
            }
            long remoteUpdated = reply.getLong(EXTRA_UPDATED_AT, 0L);
            long localUpdated = sp.getLong(KEY_UPDATED_AT, 0L);
            if (remoteUpdated > localUpdated) {
                ArrayList<String> remoteBl = reply.getStringArrayList(EXTRA_BLACKLIST);
                Set<String> blSet = remoteBl == null ? new HashSet<>() : new HashSet<>(remoteBl);
                sp.edit()
                        .putBoolean(KEY_ENABLED, reply.getBoolean(EXTRA_ENABLED, true))
                        .putBoolean(EXTRA_INCLUDE_ALL_SENSOR,
                                reply.getBoolean(EXTRA_INCLUDE_ALL_SENSOR, false))
                        .putStringSet(KEY_BLACKLIST, blSet)
                        .putLong(KEY_UPDATED_AT, remoteUpdated)
                        .apply();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean pushToSystem(Context context, SharedPreferences sp) {
        try {
            Bundle reply = context.getContentResolver().call(
                    BRIDGE_URI, BRIDGE_METHOD, ACTION_PUSH, buildConfigBundle(sp));
            return reply != null && reply.getBoolean(EXTRA_ACTIVE, false);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
