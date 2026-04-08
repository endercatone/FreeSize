package io.github.endercat.freesize;

import android.net.Uri;

public final class ConfigContract {
    public static final String AUTHORITY = "io.github.endercat.freesize.config";
    public static final Uri BASE_URI = Uri.parse("content://" + AUTHORITY);
    public static final String PATH_SETTINGS = "settings";
    public static final String PATH_APP_RULES = "app_rules";
    public static final String PATH_ACTIVE_SETTINGS = "active_settings";
    public static final Uri CONTENT_URI = BASE_URI.buildUpon().appendPath(PATH_SETTINGS).build();
    public static final Uri APP_RULES_URI = BASE_URI.buildUpon().appendPath(PATH_APP_RULES).build();
    public static final Uri ACTIVE_SETTINGS_URI = BASE_URI.buildUpon()
            .appendPath(PATH_ACTIVE_SETTINGS)
            .build();
    public static final String PREFS_NAME = "freesize_config";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_TOP_RATIO = "top_ratio";
    public static final String KEY_MODE = "mode";
    public static final String KEY_APP_RULES_JSON = "app_rules_json";
    public static final String KEY_ACTIVE_PACKAGE_NAME = "active_package_name";
    public static final String KEY_ACTIVE_ENABLED = "active_enabled";
    public static final String KEY_ACTIVE_TOP_RATIO = "active_top_ratio";
    public static final String KEY_ACTIVE_MODE = "active_mode";
    public static final String COLUMN_ENABLED = "enabled";
    public static final String COLUMN_TOP_RATIO = "top_ratio";
    public static final String COLUMN_MODE = "mode";
    public static final String COLUMN_PACKAGE_NAME = "package_name";
    public static final String COLUMN_ACTIVE_PACKAGE_NAME = "active_package_name";
    public static final boolean DEFAULT_ENABLED = false;
    public static final float DEFAULT_TOP_RATIO = 0.18f;
    public static final int MODE_CROP = 0;
    public static final int MODE_CUTOUT = 1;
    public static final int DEFAULT_MODE = MODE_CROP;

    private ConfigContract() {
    }

    public static Uri appRuleUri(String packageName) {
        return APP_RULES_URI.buildUpon().appendPath(packageName).build();
    }
}
