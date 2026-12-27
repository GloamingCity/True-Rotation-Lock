package io.github.hyperos.truerotationlock;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class Prefs {
    public static final String PACKAGE_NAME = "io.github.hyperos.truerotationlock";
    public static final String PREFS_NAME = "settings";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_INCLUDE_ALL_SENSOR = "include_all_sensor";
    public static final String KEY_BLACKLIST = "blacklist";

    private Prefs() {}

    public static final class Holder {
        public final SharedPreferences prefs;
        public final boolean xposedActive;

        public Holder(SharedPreferences prefs, boolean xposedActive) {
            this.prefs = prefs;
            this.xposedActive = xposedActive;
        }
    }

    @SuppressLint("WorldReadableFiles")
    @SuppressWarnings("deprecation")
    public static Holder open(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
            return new Holder(sp, true);
        } catch (SecurityException ignored) {
            SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return new Holder(sp, false);
        }
    }

    public static boolean isEnabled(SharedPreferences sp) {
        return sp.getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(SharedPreferences sp, boolean enabled) {
        sp.edit().putBoolean(KEY_ENABLED, enabled).commit();
    }

    public static boolean isIncludeAllSensor(SharedPreferences sp) {
        return sp.getBoolean(KEY_INCLUDE_ALL_SENSOR, false);
    }

    public static void setIncludeAllSensor(SharedPreferences sp, boolean include) {
        sp.edit().putBoolean(KEY_INCLUDE_ALL_SENSOR, include).commit();
    }

    public static Set<String> getBlacklist(SharedPreferences sp) {
        Set<String> raw = sp.getStringSet(KEY_BLACKLIST, Collections.emptySet());
        return raw == null ? new HashSet<>() : new HashSet<>(raw);
    }

    public static void setBlacklist(SharedPreferences sp, Set<String> packages) {
        sp.edit().putStringSet(KEY_BLACKLIST, new HashSet<>(packages)).commit();
    }
}
