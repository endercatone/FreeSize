package io.github.endercat.freesize;

import android.content.ContentValues;

import java.util.Objects;

public final class ModuleConfig {
    public final boolean enabled;
    public final float topRatio;
    public final int mode;

    public ModuleConfig(boolean enabled, float topRatio, int mode) {
        this.enabled = enabled;
        this.topRatio = clampRatio(topRatio);
        this.mode = clampMode(mode);
    }

    public static ModuleConfig defaultConfig() {
        return new ModuleConfig(
                ConfigContract.DEFAULT_ENABLED,
                ConfigContract.DEFAULT_TOP_RATIO,
                ConfigContract.DEFAULT_MODE);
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

    public static int clampMode(int mode) {
        if (mode != ConfigContract.MODE_CROP && mode != ConfigContract.MODE_CUTOUT) {
            return ConfigContract.DEFAULT_MODE;
        }
        return mode;
    }

    public boolean isCropMode() {
        return mode == ConfigContract.MODE_CROP;
    }

    public boolean isCutoutMode() {
        return mode == ConfigContract.MODE_CUTOUT;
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
        values.put(ConfigContract.COLUMN_MODE, mode);
        return values;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ModuleConfig config)) {
            return false;
        }
        return enabled == config.enabled
                && Float.compare(topRatio, config.topRatio) == 0
                && mode == config.mode;
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, topRatio, mode);
    }

    @Override
    public String toString() {
        return "ModuleConfig{enabled=" + enabled
                + ", topRatio=" + topRatio
                + ", mode=" + mode
                + "}";
    }
}
