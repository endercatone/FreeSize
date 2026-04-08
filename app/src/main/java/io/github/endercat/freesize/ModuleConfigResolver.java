package io.github.endercat.freesize;

import android.content.Context;
import android.database.Cursor;

import java.util.ArrayList;
import java.util.List;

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

    public static List<AppRule> queryAppRules(Context context) {
        ArrayList<AppRule> appRules = new ArrayList<>();
        try (Cursor cursor = context.getContentResolver().query(
                ConfigContract.APP_RULES_URI, null, null, null, null)) {
            if (cursor == null) {
                FreeSizeLog.w("resolver queryAppRules empty package=" + context.getPackageName());
                return appRules;
            }
            int packageIndex = cursor.getColumnIndex(ConfigContract.COLUMN_PACKAGE_NAME);
            int enabledIndex = cursor.getColumnIndex(ConfigContract.COLUMN_ENABLED);
            int ratioIndex = cursor.getColumnIndex(ConfigContract.COLUMN_TOP_RATIO);
            int modeIndex = cursor.getColumnIndex(ConfigContract.COLUMN_MODE);
            while (cursor.moveToNext()) {
                String packageName = packageIndex >= 0 ? cursor.getString(packageIndex) : "";
                if (packageName == null || packageName.trim().isEmpty()) {
                    continue;
                }
                boolean enabled = enabledIndex >= 0 && cursor.getInt(enabledIndex) != 0;
                float ratio = ratioIndex >= 0
                        ? cursor.getFloat(ratioIndex) : ConfigContract.DEFAULT_TOP_RATIO;
                int mode = modeIndex >= 0
                        ? cursor.getInt(modeIndex) : ConfigContract.DEFAULT_MODE;
                appRules.add(new AppRule(packageName, new ModuleConfig(enabled, ratio, mode)));
            }
            FreeSizeLog.i("resolver queryAppRules package=" + context.getPackageName()
                    + " count=" + appRules.size());
            return appRules;
        } catch (Throwable throwable) {
            FreeSizeLog.e("resolver queryAppRules failed package=" + context.getPackageName(),
                    throwable);
            return appRules;
        }
    }

    public static void upsertAppRule(Context context, AppRule appRule) {
        FreeSizeLog.i("resolver upsertAppRule package=" + context.getPackageName()
                + " rule=" + appRule);
        context.getContentResolver().update(
                ConfigContract.appRuleUri(appRule.packageName),
                appRule.toContentValues(),
                null,
                null);
    }

    public static void deleteAppRule(Context context, String packageName) {
        FreeSizeLog.i("resolver deleteAppRule package=" + context.getPackageName()
                + " target=" + packageName);
        context.getContentResolver().delete(
                ConfigContract.appRuleUri(packageName),
                null,
                null);
    }

    public static ActiveConfigState queryActiveConfig(Context context) {
        try (Cursor cursor = context.getContentResolver().query(
                ConfigContract.ACTIVE_SETTINGS_URI, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                FreeSizeLog.w("resolver queryActiveConfig empty package=" + context.getPackageName());
                return null;
            }
            int packageIndex = cursor.getColumnIndex(ConfigContract.COLUMN_ACTIVE_PACKAGE_NAME);
            int enabledIndex = cursor.getColumnIndex(ConfigContract.COLUMN_ENABLED);
            int ratioIndex = cursor.getColumnIndex(ConfigContract.COLUMN_TOP_RATIO);
            int modeIndex = cursor.getColumnIndex(ConfigContract.COLUMN_MODE);
            String packageName = packageIndex >= 0 ? cursor.getString(packageIndex) : "";
            boolean enabled = enabledIndex >= 0 && cursor.getInt(enabledIndex) != 0;
            float ratio = ratioIndex >= 0
                    ? cursor.getFloat(ratioIndex) : ConfigContract.DEFAULT_TOP_RATIO;
            int mode = modeIndex >= 0
                    ? cursor.getInt(modeIndex) : ConfigContract.DEFAULT_MODE;
            ActiveConfigState activeState = new ActiveConfigState(
                    packageName, new ModuleConfig(enabled, ratio, mode));
            FreeSizeLog.i("resolver queryActiveConfig package=" + context.getPackageName()
                    + " activeState=" + activeState);
            return activeState;
        } catch (Throwable throwable) {
            FreeSizeLog.e("resolver queryActiveConfig failed package=" + context.getPackageName(),
                    throwable);
            return null;
        }
    }

    public static void updateActiveConfig(Context context, ActiveConfigState activeState) {
        FreeSizeLog.i("resolver updateActiveConfig package=" + context.getPackageName()
                + " activeState=" + activeState);
        context.getContentResolver().update(
                ConfigContract.ACTIVE_SETTINGS_URI,
                activeState.toContentValues(),
                null,
                null);
    }

}
