package de.robv.android.xposed;

import java.util.Collections;
import java.util.Set;

public final class XSharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {}
    public boolean makeWorldReadable() { return false; }
    public boolean hasFileChanged() { return false; }
    public void reload() {}
    public boolean getBoolean(String key, boolean defValue) { return defValue; }
    public Set<String> getStringSet(String key, Set<String> defValues) { return Collections.emptySet(); }
}
