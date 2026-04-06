package io.github.endercat.freesize;

import android.content.Context;
import android.database.Cursor;

public final class ModuleConfigResolver {
    private ModuleConfigResolver() {
    }

    public static ModuleConfig query(Context context) {
        try (Cursor cursor = context.getContentResolver().query(
                ConfigContract.CONTENT_URI, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                ModuleConfig defaultConfig = ModuleConfig.defaultConfig();
                FreeSizeLog.w("resolver query empty package=" + context.getPackageName()
                        + " uri=" + ConfigContract.CONTENT_URI
                        + " fallback=" + defaultConfig);
                return defaultConfig;
            }
            int enabledIndex = cursor.getColumnIndex(ConfigContract.COLUMN_ENABLED);
            int ratioIndex = cursor.getColumnIndex(ConfigContract.COLUMN_TOP_RATIO);
            int modeIndex = cursor.getColumnIndex(ConfigContract.COLUMN_MODE);
            boolean enabled = enabledIndex >= 0 && cursor.getInt(enabledIndex) != 0;
            float ratio = ratioIndex >= 0
                    ? cursor.getFloat(ratioIndex) : ConfigContract.DEFAULT_TOP_RATIO;
            int mode = modeIndex >= 0
                    ? cursor.getInt(modeIndex) : ConfigContract.DEFAULT_MODE;
            ModuleConfig config = new ModuleConfig(enabled, ratio, mode);
            FreeSizeLog.i("resolver query package=" + context.getPackageName()
                    + " uri=" + ConfigContract.CONTENT_URI
                    + " config=" + config);
            return config;
        } catch (Throwable throwable) {
            ModuleConfig defaultConfig = ModuleConfig.defaultConfig();
            FreeSizeLog.e("resolver query failed package=" + context.getPackageName()
                    + " uri=" + ConfigContract.CONTENT_URI
                    + " fallback=" + defaultConfig, throwable);
            return defaultConfig;
        }
    }

    public static void update(Context context, ModuleConfig config) {
        FreeSizeLog.i("resolver update package=" + context.getPackageName()
                + " uri=" + ConfigContract.CONTENT_URI
                + " config=" + config);
        context.getContentResolver().update(
                ConfigContract.CONTENT_URI, config.toContentValues(), null, null);
    }
}
