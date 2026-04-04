package io.github.endercat.freesize;

import android.content.ContentValues;

public final class ModuleConfig {
    public final boolean enabled;
    public final float topRatio;

    public ModuleConfig(boolean enabled, float topRatio) {
        this.enabled = enabled;
        this.topRatio = clampRatio(topRatio);
    }

    public static ModuleConfig defaultConfig() {
        return new ModuleConfig(ConfigContract.DEFAULT_ENABLED, ConfigContract.DEFAULT_TOP_RATIO);
    }

    public static float clampRatio(float ratio) {
        if (Float.isNaN(ratio) || Float.isInfinite(ratio)) {
            return ConfigContract.DEFAULT_TOP_RATIO;
        }
        if (ratio < 0f) {
            return 0f;
        }
        if (ratio > 0.9f) {
            return 0.9f;
        }
        return ratio;
    }

    public int topInsetPx(int fullHeight) {
        if (!enabled || fullHeight <= 1) {
            return 0;
        }
        int inset = Math.round(fullHeight * topRatio);
        if (inset < 0) {
            return 0;
        }
        if (inset >= fullHeight) {
            return fullHeight - 1;
        }
        return inset;
    }

    public ContentValues toContentValues() {
        ContentValues values = new ContentValues();
        values.put(ConfigContract.COLUMN_ENABLED, enabled ? 1 : 0);
        values.put(ConfigContract.COLUMN_TOP_RATIO, topRatio);
        return values;
    }

    @Override
    public String toString() {
        return "ModuleConfig{enabled=" + enabled + ", topRatio=" + topRatio + "}";
    }
}
