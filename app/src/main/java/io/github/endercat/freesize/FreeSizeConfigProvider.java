package io.github.endercat.freesize;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.os.Binder;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

public final class FreeSizeConfigProvider extends ContentProvider {
    private static final int MATCH_SETTINGS = 1;
    private static final int MATCH_APP_RULES = 2;
    private static final int MATCH_APP_RULE = 3;
    private static final int MATCH_ACTIVE_SETTINGS = 4;
    private static final UriMatcher URI_MATCHER = buildMatcher();

    private static UriMatcher buildMatcher() {
        UriMatcher matcher = new UriMatcher(UriMatcher.NO_MATCH);
        matcher.addURI(ConfigContract.AUTHORITY, ConfigContract.PATH_SETTINGS, MATCH_SETTINGS);
        matcher.addURI(ConfigContract.AUTHORITY, ConfigContract.PATH_APP_RULES, MATCH_APP_RULES);
        matcher.addURI(ConfigContract.AUTHORITY, ConfigContract.PATH_APP_RULES + "/*", MATCH_APP_RULE);
        matcher.addURI(
                ConfigContract.AUTHORITY, ConfigContract.PATH_ACTIVE_SETTINGS, MATCH_ACTIVE_SETTINGS);
        return matcher;
    }

    @Override
    public boolean onCreate() {
        FreeSizeLog.i("provider onCreate package="
                + (getContext() != null ? getContext().getPackageName() : "null"));
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if (getContext() == null) {
            FreeSizeLog.w("provider query rejected uri=" + uri);
            return null;
        }
        int match = URI_MATCHER.match(uri);
        FreeSizeLog.i("provider query callerUid=" + Binder.getCallingUid() + " uri=" + uri);
        if (match == MATCH_SETTINGS) {
            return buildSettingsCursor(ModuleConfigStore.readGlobalConfig(getContext()));
        }
        if (match == MATCH_APP_RULES) {
            return buildAppRulesCursor(ModuleConfigStore.readAppRules(getContext()), null);
        }
        if (match == MATCH_APP_RULE) {
            return buildAppRulesCursor(
                    ModuleConfigStore.readAppRules(getContext()), uri.getLastPathSegment());
        }
        if (match == MATCH_ACTIVE_SETTINGS) {
            return buildActiveSettingsCursor(ModuleConfigStore.readActiveConfigState(getContext()));
        }
        FreeSizeLog.w("provider query rejected uri=" + uri);
        return null;
    }

    @Override
    public String getType(Uri uri) {
        int match = URI_MATCHER.match(uri);
        if (match == MATCH_SETTINGS) {
            return "vnd.android.cursor.item/vnd." + ConfigContract.AUTHORITY + ".settings";
        }
        if (match == MATCH_APP_RULES || match == MATCH_APP_RULE) {
            return "vnd.android.cursor.item/vnd." + ConfigContract.AUTHORITY + ".app_rule";
        }
        if (match == MATCH_ACTIVE_SETTINGS) {
            return "vnd.android.cursor.item/vnd." + ConfigContract.AUTHORITY + ".active_settings";
        }
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        if (URI_MATCHER.match(uri) == MATCH_APP_RULES && getContext() != null && values != null) {
            AppRule appRule = readAppRule(uri, values);
            ModuleConfigStore.upsertAppRule(getContext(), appRule);
            Uri resultUri = ConfigContract.appRuleUri(appRule.packageName);
            getContext().getContentResolver().notifyChange(resultUri, null);
            getContext().getContentResolver().notifyChange(ConfigContract.APP_RULES_URI, null);
            getContext().getContentResolver().notifyChange(ConfigContract.BASE_URI, null);
            return resultUri;
        }
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        if (getContext() == null) {
            return 0;
        }
        if (URI_MATCHER.match(uri) != MATCH_APP_RULE) {
            return 0;
        }
        String packageName = uri.getLastPathSegment();
        if (packageName == null || !ModuleConfigStore.deleteAppRule(getContext(), packageName)) {
            return 0;
        }
        getContext().getContentResolver().notifyChange(uri, null);
        getContext().getContentResolver().notifyChange(ConfigContract.APP_RULES_URI, null);
        getContext().getContentResolver().notifyChange(ConfigContract.BASE_URI, null);
        return 1;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        if (getContext() == null || values == null) {
            FreeSizeLog.w("provider update rejected uri=" + uri + " values=" + values);
            return 0;
        }
        int match = URI_MATCHER.match(uri);
        if (match == MATCH_SETTINGS) {
            return updateSettings(uri, values);
        }
        if (match == MATCH_APP_RULES || match == MATCH_APP_RULE) {
            AppRule appRule = readAppRule(uri, values);
            ModuleConfigStore.upsertAppRule(getContext(), appRule);
            Uri resultUri = ConfigContract.appRuleUri(appRule.packageName);
            getContext().getContentResolver().notifyChange(resultUri, null);
            getContext().getContentResolver().notifyChange(ConfigContract.APP_RULES_URI, null);
            getContext().getContentResolver().notifyChange(ConfigContract.BASE_URI, null);
            return 1;
        }
        if (match == MATCH_ACTIVE_SETTINGS) {
            ActiveConfigState current = ModuleConfigStore.readActiveConfigState(getContext());
            String packageName = values.containsKey(ConfigContract.COLUMN_ACTIVE_PACKAGE_NAME)
                    ? values.getAsString(ConfigContract.COLUMN_ACTIVE_PACKAGE_NAME)
                    : current.packageName;
            boolean enabled = values.containsKey(ConfigContract.COLUMN_ENABLED)
                    ? values.getAsInteger(ConfigContract.COLUMN_ENABLED) != 0
                    : current.config.enabled;
            float ratio = values.containsKey(ConfigContract.COLUMN_TOP_RATIO)
                    ? values.getAsFloat(ConfigContract.COLUMN_TOP_RATIO)
                    : current.config.topRatio;
            int mode = values.containsKey(ConfigContract.COLUMN_MODE)
                    ? values.getAsInteger(ConfigContract.COLUMN_MODE)
                    : current.config.mode;
            ActiveConfigState updated = new ActiveConfigState(
                    packageName, new ModuleConfig(enabled, ratio, mode));
            ModuleConfigStore.writeActiveConfigState(getContext(), updated);
            getContext().getContentResolver().notifyChange(uri, null);
            getContext().getContentResolver().notifyChange(ConfigContract.BASE_URI, null);
            return 1;
        }
        FreeSizeLog.w("provider update rejected uri=" + uri + " values=" + values);
        return 0;
    }

    private int updateSettings(Uri uri, ContentValues values) {
        ModuleConfig current = ModuleConfigStore.readLocal(getContext());
        boolean enabled = values.containsKey(ConfigContract.COLUMN_ENABLED)
                ? values.getAsInteger(ConfigContract.COLUMN_ENABLED) != 0
                : current.enabled;
        float ratio = values.containsKey(ConfigContract.COLUMN_TOP_RATIO)
                ? values.getAsFloat(ConfigContract.COLUMN_TOP_RATIO)
                : current.topRatio;
        int mode = values.containsKey(ConfigContract.COLUMN_MODE)
                ? values.getAsInteger(ConfigContract.COLUMN_MODE)
                : current.mode;
        ModuleConfig updated = new ModuleConfig(enabled, ratio, mode);
        FreeSizeLog.i("provider update callerUid=" + Binder.getCallingUid()
                + " uri=" + uri
                + " current=" + current
                + " updated=" + updated);
        ModuleConfigStore.writeGlobalConfig(getContext(), updated);
        getContext().getContentResolver().notifyChange(uri, null);
        getContext().getContentResolver().notifyChange(ConfigContract.BASE_URI, null);
        return 1;
    }

    private MatrixCursor buildSettingsCursor(ModuleConfig config) {
        MatrixCursor cursor = new MatrixCursor(new String[] {
                ConfigContract.COLUMN_ENABLED,
                ConfigContract.COLUMN_TOP_RATIO,
                ConfigContract.COLUMN_MODE
        });
        cursor.addRow(new Object[] {
                config.enabled ? 1 : 0,
                config.topRatio,
                config.mode
        });
        return cursor;
    }

    private MatrixCursor buildAppRulesCursor(Iterable<AppRule> appRules, String targetPackageName) {
        MatrixCursor cursor = new MatrixCursor(new String[] {
                ConfigContract.COLUMN_PACKAGE_NAME,
                ConfigContract.COLUMN_ENABLED,
                ConfigContract.COLUMN_TOP_RATIO,
                ConfigContract.COLUMN_MODE
        });
        for (AppRule appRule : appRules) {
            if (targetPackageName != null && !appRule.packageName.equals(targetPackageName)) {
                continue;
            }
            cursor.addRow(new Object[] {
                    appRule.packageName,
                    appRule.config.enabled ? 1 : 0,
                    appRule.config.topRatio,
                    appRule.config.mode
            });
        }
        return cursor;
    }

    private MatrixCursor buildActiveSettingsCursor(ActiveConfigState activeState) {
        MatrixCursor cursor = new MatrixCursor(new String[] {
                ConfigContract.COLUMN_ACTIVE_PACKAGE_NAME,
                ConfigContract.COLUMN_ENABLED,
                ConfigContract.COLUMN_TOP_RATIO,
                ConfigContract.COLUMN_MODE
        });
        cursor.addRow(new Object[] {
                activeState.packageName,
                activeState.config.enabled ? 1 : 0,
                activeState.config.topRatio,
                activeState.config.mode
        });
        return cursor;
    }

    private AppRule readAppRule(Uri uri, ContentValues values) {
        String packageName = URI_MATCHER.match(uri) == MATCH_APP_RULE
                ? uri.getLastPathSegment()
                : values.getAsString(ConfigContract.COLUMN_PACKAGE_NAME);
        if (packageName == null) {
            throw new IllegalArgumentException("Missing package name for uri " + uri);
        }
        boolean enabled = values.containsKey(ConfigContract.COLUMN_ENABLED)
                && values.getAsInteger(ConfigContract.COLUMN_ENABLED) != 0;
        float ratio = values.containsKey(ConfigContract.COLUMN_TOP_RATIO)
                ? values.getAsFloat(ConfigContract.COLUMN_TOP_RATIO)
                : ConfigContract.DEFAULT_TOP_RATIO;
        int mode = values.containsKey(ConfigContract.COLUMN_MODE)
                ? values.getAsInteger(ConfigContract.COLUMN_MODE)
                : ConfigContract.DEFAULT_MODE;
        return new AppRule(packageName, new ModuleConfig(enabled, ratio, mode));
    }
}
