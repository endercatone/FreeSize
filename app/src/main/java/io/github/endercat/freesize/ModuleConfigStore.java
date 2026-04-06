package io.github.endercat.freesize;

import android.content.Context;
import android.content.SharedPreferences;

public final class ModuleConfigStore {
    private ModuleConfigStore() {
    }

    public static ModuleConfig readLocal(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(
                ConfigContract.PREFS_NAME, Context.MODE_PRIVATE);
        boolean enabled = preferences.getBoolean(
                ConfigContract.KEY_ENABLED, ConfigContract.DEFAULT_ENABLED);
        float ratio = preferences.getFloat(
                ConfigContract.KEY_TOP_RATIO, ConfigContract.DEFAULT_TOP_RATIO);
        int mode = preferences.getInt(
                ConfigContract.KEY_MODE, ConfigContract.DEFAULT_MODE);
        ModuleConfig config = new ModuleConfig(enabled, ratio, mode);
        FreeSizeLog.d("readLocal package=" + context.getPackageName() + " config=" + config);
        return config;
    }

    public static void writeLocal(Context context, ModuleConfig config) {
        SharedPreferences preferences = context.getSharedPreferences(
                ConfigContract.PREFS_NAME, Context.MODE_PRIVATE);
        preferences.edit()
                .putBoolean(ConfigContract.KEY_ENABLED, config.enabled)
                .putFloat(ConfigContract.KEY_TOP_RATIO, config.topRatio)
                .putInt(ConfigContract.KEY_MODE, config.mode)
                .apply();
        FreeSizeLog.i("writeLocal package=" + context.getPackageName() + " config=" + config);
    }
}
