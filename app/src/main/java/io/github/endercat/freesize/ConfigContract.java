package io.github.endercat.freesize;

import android.net.Uri;

public final class ConfigContract {
    public static final String AUTHORITY = "io.github.endercat.freesize.config";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/settings");
    public static final String PATH_SETTINGS = "settings";
    public static final String PREFS_NAME = "freesize_config";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_TOP_RATIO = "top_ratio";
    public static final String KEY_MODE = "mode";
    public static final String COLUMN_ENABLED = "enabled";
    public static final String COLUMN_TOP_RATIO = "top_ratio";
    public static final String COLUMN_MODE = "mode";
    public static final boolean DEFAULT_ENABLED = false;
    public static final float DEFAULT_TOP_RATIO = 0.18f;
    public static final int MODE_CROP = 0;
    public static final int MODE_CUTOUT = 1;
    public static final int DEFAULT_MODE = MODE_CROP;

    private ConfigContract() {
    }
}
