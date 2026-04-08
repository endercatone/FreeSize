package io.github.endercat.freesize;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ModuleConfigStore {
    private ModuleConfigStore() {
    }

    public static ModuleConfig readLocal(Context context) {
        return readGlobalConfig(context);
    }

    public static ModuleConfig readGlobalConfig(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(
                ConfigContract.PREFS_NAME, Context.MODE_PRIVATE);
        boolean enabled = preferences.getBoolean(
                ConfigContract.KEY_ENABLED, ConfigContract.DEFAULT_ENABLED);
        float ratio = preferences.getFloat(
                ConfigContract.KEY_TOP_RATIO, ConfigContract.DEFAULT_TOP_RATIO);
        int mode = preferences.getInt(
                ConfigContract.KEY_MODE, ConfigContract.DEFAULT_MODE);
        ModuleConfig config = new ModuleConfig(enabled, ratio, mode);
        FreeSizeLog.d("readGlobalConfig package=" + context.getPackageName() + " config=" + config);
        return config;
    }

    public static void writeLocal(Context context, ModuleConfig config) {
        writeGlobalConfig(context, config);
    }

    public static void writeGlobalConfig(Context context, ModuleConfig config) {
        SharedPreferences preferences = context.getSharedPreferences(
                ConfigContract.PREFS_NAME, Context.MODE_PRIVATE);
        preferences.edit()
                .putBoolean(ConfigContract.KEY_ENABLED, config.enabled)
                .putFloat(ConfigContract.KEY_TOP_RATIO, config.topRatio)
                .putInt(ConfigContract.KEY_MODE, config.mode)
                .apply();
        FreeSizeLog.i("writeGlobalConfig package=" + context.getPackageName() + " config=" + config);
    }

    public static List<AppRule> readAppRules(Context context) {
        SharedPreferences preferences = preferences(context);
        String rawJson = preferences.getString(ConfigContract.KEY_APP_RULES_JSON, "[]");
        ArrayList<AppRule> appRules = new ArrayList<>();
        try {
            JSONArray jsonArray = new JSONArray(rawJson);
            for (int index = 0; index < jsonArray.length(); index++) {
                JSONObject object = jsonArray.optJSONObject(index);
                if (object == null) {
                    continue;
                }
                String packageName = object.optString(ConfigContract.COLUMN_PACKAGE_NAME, "");
                if (packageName.trim().isEmpty()) {
                    continue;
                }
                boolean enabled = object.optBoolean(
                        ConfigContract.COLUMN_ENABLED, ConfigContract.DEFAULT_ENABLED);
                float topRatio = (float) object.optDouble(
                        ConfigContract.COLUMN_TOP_RATIO, ConfigContract.DEFAULT_TOP_RATIO);
                int mode = object.optInt(ConfigContract.COLUMN_MODE, ConfigContract.DEFAULT_MODE);
                appRules.add(new AppRule(packageName, new ModuleConfig(enabled, topRatio, mode)));
            }
        } catch (Throwable throwable) {
            FreeSizeLog.e("readAppRules failed package=" + context.getPackageName(), throwable);
        }
        sortAppRules(appRules);
        FreeSizeLog.d("readAppRules package=" + context.getPackageName() + " count=" + appRules.size());
        return appRules;
    }

    public static void upsertAppRule(Context context, AppRule appRule) {
        ArrayList<AppRule> appRules = new ArrayList<>(readAppRules(context));
        boolean replaced = false;
        for (int index = 0; index < appRules.size(); index++) {
            if (appRules.get(index).packageName.equals(appRule.packageName)) {
                appRules.set(index, appRule);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            appRules.add(appRule);
        }
        writeAppRules(context, appRules);
        FreeSizeLog.i("upsertAppRule package=" + context.getPackageName() + " rule=" + appRule);
    }

    public static boolean deleteAppRule(Context context, String packageName) {
        String normalizedPackageName = AppRule.sanitizePackageName(packageName);
        ArrayList<AppRule> appRules = new ArrayList<>(readAppRules(context));
        boolean removed = appRules.removeIf(rule -> rule.packageName.equals(normalizedPackageName));
        if (removed) {
            writeAppRules(context, appRules);
        }
        FreeSizeLog.i("deleteAppRule package=" + context.getPackageName()
                + " target=" + normalizedPackageName
                + " removed=" + removed);
        return removed;
    }

    public static ActiveConfigState readActiveConfigState(Context context) {
        SharedPreferences preferences = preferences(context);
        String packageName = preferences.getString(ConfigContract.KEY_ACTIVE_PACKAGE_NAME, "");
        boolean enabled = preferences.getBoolean(
                ConfigContract.KEY_ACTIVE_ENABLED, ConfigContract.DEFAULT_ENABLED);
        float ratio = preferences.getFloat(
                ConfigContract.KEY_ACTIVE_TOP_RATIO, ConfigContract.DEFAULT_TOP_RATIO);
        int mode = preferences.getInt(
                ConfigContract.KEY_ACTIVE_MODE, ConfigContract.DEFAULT_MODE);
        ActiveConfigState activeState = new ActiveConfigState(
                packageName, new ModuleConfig(enabled, ratio, mode));
        FreeSizeLog.d("readActiveConfigState package=" + context.getPackageName()
                + " activeState=" + activeState);
        return activeState;
    }

    public static void writeActiveConfigState(Context context, ActiveConfigState activeState) {
        SharedPreferences preferences = preferences(context);
        preferences.edit()
                .putString(ConfigContract.KEY_ACTIVE_PACKAGE_NAME, activeState.packageName)
                .putBoolean(ConfigContract.KEY_ACTIVE_ENABLED, activeState.config.enabled)
                .putFloat(ConfigContract.KEY_ACTIVE_TOP_RATIO, activeState.config.topRatio)
                .putInt(ConfigContract.KEY_ACTIVE_MODE, activeState.config.mode)
                .apply();
        FreeSizeLog.i("writeActiveConfigState package=" + context.getPackageName()
                + " activeState=" + activeState);
    }

    public static ModuleConfigState readState(Context context) {
        return new ModuleConfigState(
                readGlobalConfig(context),
                readAppRules(context),
                readActiveConfigState(context));
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(ConfigContract.PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void writeAppRules(Context context, List<AppRule> appRules) {
        ArrayList<AppRule> sortedRules = new ArrayList<>(appRules);
        sortAppRules(sortedRules);
        JSONArray jsonArray = new JSONArray();
        try {
            for (AppRule appRule : sortedRules) {
                JSONObject object = new JSONObject();
                object.put(ConfigContract.COLUMN_PACKAGE_NAME, appRule.packageName);
                object.put(ConfigContract.COLUMN_ENABLED, appRule.config.enabled);
                object.put(ConfigContract.COLUMN_TOP_RATIO, appRule.config.topRatio);
                object.put(ConfigContract.COLUMN_MODE, appRule.config.mode);
                jsonArray.put(object);
            }
        } catch (Throwable throwable) {
            FreeSizeLog.e("writeAppRules encode failed package=" + context.getPackageName(),
                    throwable);
            return;
        }
        preferences(context).edit()
                .putString(ConfigContract.KEY_APP_RULES_JSON, jsonArray.toString())
                .apply();
        FreeSizeLog.i("writeAppRules package=" + context.getPackageName()
                + " count=" + sortedRules.size());
    }

    private static void sortAppRules(List<AppRule> appRules) {
        appRules.sort(Comparator.comparing(rule -> rule.packageName));
    }
}
