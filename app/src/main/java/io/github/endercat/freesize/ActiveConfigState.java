package io.github.endercat.freesize;

import android.content.ContentValues;

public final class ActiveConfigState {
    public final String packageName;
    public final ModuleConfig config;

    public ActiveConfigState(String packageName, ModuleConfig config) {
        this.packageName = packageName != null ? packageName.trim() : "";
        this.config = config != null ? config : ModuleConfig.defaultConfig();
    }

    public static ActiveConfigState defaultState() {
        return new ActiveConfigState("", ModuleConfig.defaultConfig());
    }

    public ContentValues toContentValues() {
        ContentValues values = config.toContentValues();
        values.put(ConfigContract.COLUMN_ACTIVE_PACKAGE_NAME, packageName);
        return values;
    }

    @Override
    public String toString() {
        return "ActiveConfigState{packageName=" + packageName + ", config=" + config + "}";
    }
}
