package io.github.endercat.freesize;

import android.content.ContentValues;

public final class AppRule {
    public final String packageName;
    public final ModuleConfig config;

    public AppRule(String packageName, ModuleConfig config) {
        this.packageName = sanitizePackageName(packageName);
        this.config = config != null ? config : ModuleConfig.defaultConfig();
    }

    public ContentValues toContentValues() {
        ContentValues values = config.toContentValues();
        values.put(ConfigContract.COLUMN_PACKAGE_NAME, packageName);
        return values;
    }

    public static String sanitizePackageName(String rawPackageName) {
        String packageName = rawPackageName != null ? rawPackageName.trim() : "";
        if (packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        return packageName;
    }

    @Override
    public String toString() {
        return "AppRule{packageName=" + packageName + ", config=" + config + "}";
    }
}
