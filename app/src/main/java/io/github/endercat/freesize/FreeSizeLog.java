package io.github.endercat.freesize;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;

public final class FreeSizeLog {
    private static final String TAG = "FreeSize";

    private FreeSizeLog() {
    }

    public static void d(String message) {
        Log.d(TAG, message);
        logToXposed("D", message, null);
    }

    public static void i(String message) {
        Log.i(TAG, message);
        logToXposed("I", message, null);
    }

    public static void w(String message) {
        Log.w(TAG, message);
        logToXposed("W", message, null);
    }

    public static void e(String message, Throwable throwable) {
        Log.e(TAG, message, throwable);
        logToXposed("E", message, throwable);
    }

    private static void logToXposed(String level, String message, Throwable throwable) {
        try {
            XposedBridge.log(TAG + "/" + level + ": " + message);
            if (throwable != null) {
                XposedBridge.log(throwable);
            }
        } catch (NoClassDefFoundError ignored) {
        } catch (Throwable ignored) {
        }
    }
}
