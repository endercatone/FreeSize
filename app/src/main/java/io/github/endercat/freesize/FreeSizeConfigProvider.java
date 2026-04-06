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
    private static final UriMatcher URI_MATCHER = buildMatcher();

    private static UriMatcher buildMatcher() {
        UriMatcher matcher = new UriMatcher(UriMatcher.NO_MATCH);
        matcher.addURI(ConfigContract.AUTHORITY, ConfigContract.PATH_SETTINGS, MATCH_SETTINGS);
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
        if (URI_MATCHER.match(uri) != MATCH_SETTINGS || getContext() == null) {
            FreeSizeLog.w("provider query rejected uri=" + uri);
            return null;
        }
        ModuleConfig config = ModuleConfigStore.readLocal(getContext());
        FreeSizeLog.i("provider query callerUid=" + Binder.getCallingUid()
                + " uri=" + uri
                + " config=" + config);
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

    @Override
    public String getType(Uri uri) {
        if (URI_MATCHER.match(uri) == MATCH_SETTINGS) {
            return "vnd.android.cursor.item/vnd." + ConfigContract.AUTHORITY + ".settings";
        }
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        if (URI_MATCHER.match(uri) != MATCH_SETTINGS || getContext() == null || values == null) {
            FreeSizeLog.w("provider update rejected uri=" + uri + " values=" + values);
            return 0;
        }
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
        ModuleConfigStore.writeLocal(getContext(), updated);
        getContext().getContentResolver().notifyChange(uri, null);
        return 1;
    }
}
