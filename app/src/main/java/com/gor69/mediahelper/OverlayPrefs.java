package com.gor69.mediahelper;

import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 69 mod: the helper's settings with some values replaced for one file.
 * Used when an app sends its own options (for example 69-LoliSnatcher), so its settings
 * don't change what the helper does for the other 69 apps. Read-only.
 */
final class OverlayPrefs implements SharedPreferences {
    private final SharedPreferences base;
    final Map<String, Object> over = new HashMap<>();

    OverlayPrefs(SharedPreferences base) {
        this.base = base;
    }

    OverlayPrefs put(String key, Object value) {
        over.put(key, value);
        return this;
    }

    @Override public Map<String, ?> getAll() {
        Map<String, Object> m = new HashMap<>(base.getAll());
        m.putAll(over);
        return m;
    }

    @Nullable @Override public String getString(String key, @Nullable String def) {
        Object v = over.get(key);
        return v != null ? String.valueOf(v) : base.getString(key, def);
    }

    @Nullable @Override public Set<String> getStringSet(String key, @Nullable Set<String> def) {
        return base.getStringSet(key, def);
    }

    @Override public int getInt(String key, int def) {
        Object v = over.get(key);
        return v instanceof Number ? ((Number) v).intValue() : base.getInt(key, def);
    }

    @Override public long getLong(String key, long def) {
        Object v = over.get(key);
        return v instanceof Number ? ((Number) v).longValue() : base.getLong(key, def);
    }

    @Override public float getFloat(String key, float def) {
        Object v = over.get(key);
        return v instanceof Number ? ((Number) v).floatValue() : base.getFloat(key, def);
    }

    @Override public boolean getBoolean(String key, boolean def) {
        Object v = over.get(key);
        return v instanceof Boolean ? (Boolean) v : base.getBoolean(key, def);
    }

    @Override public boolean contains(String key) {
        return over.containsKey(key) || base.contains(key);
    }

    @Override public Editor edit() {
        return base.edit();
    }

    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        base.registerOnSharedPreferenceChangeListener(l);
    }

    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        base.unregisterOnSharedPreferenceChangeListener(l);
    }
}
