package io.github.endercat.freesize;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Surface;
import android.view.WindowInsets;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class FreeSizeSystemUi {
    private static final String SYSTEM_UI_PACKAGE = "com.android.systemui";
    private static final String STATUS_BAR_PACKAGE_PREFIX = SYSTEM_UI_PACKAGE + ".statusbar.";
    private static final int UNKNOWN_STATUS_BAR_HEIGHT = Integer.MIN_VALUE;
    private static volatile ModuleConfig sConfig = ModuleConfig.defaultConfig();
    private static volatile ClassLoader sClassLoader;
    private static volatile Context sApplicationContext;
    private static volatile boolean sBootstrapInstalled;
    private static volatile boolean sHooksInstalled;
    private static volatile boolean sObserverRegistered;
    private static volatile boolean sStartupReceiverRegistered;
    private static volatile Display sDefaultDisplay;
    private static volatile int sStatusBarHeightPortrait = UNKNOWN_STATUS_BAR_HEIGHT;
    private static volatile int sStatusBarHeightLandscape = UNKNOWN_STATUS_BAR_HEIGHT;
    private static volatile DisplayCutout sLastSanitizedInputCutout;
    private static volatile DisplayCutout sLastSanitizedOutputCutout;
    private static volatile int sLastSanitizedRotation = -1;
    private static volatile int sLastSanitizedDisplayWidth = -1;
    private static volatile int sLastSanitizedDisplayHeight = -1;

    private FreeSizeSystemUi() {
    }

    public static synchronized void install(ClassLoader classLoader) {
        if (sBootstrapInstalled) {
            FreeSizeLog.w("systemui bootstrap skipped classLoader=" + classLoader);
            return;
        }
        sBootstrapInstalled = true;
        sClassLoader = classLoader;
        FreeSizeLog.i("systemui bootstrap start classLoader=" + classLoader);
        try {
            hookSystemUIApplication(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookSystemUIApplication failed", throwable);
        }
        FreeSizeLog.i("systemui bootstrap finished");
    }

    private static synchronized void activateHooks(Context context) {
        if (sHooksInstalled) {
            FreeSizeLog.w("systemui hooks already active package=" + context.getPackageName());
            return;
        }
        ClassLoader classLoader = sClassLoader;
        if (classLoader == null) {
            FreeSizeLog.w("systemui activateHooks skipped classLoader=null");
            return;
        }
        sHooksInstalled = true;
        FreeSizeLog.i("systemui activateHooks start package=" + context.getPackageName()
                + " classLoader=" + classLoader);
        reloadConfig(context);
        registerConfigObserver(context);
        try {
            hookDisplayCutoutApis(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookDisplayCutoutApis failed", throwable);
        }
        try {
            hookPhoneStatusBarView(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookPhoneStatusBarView failed", throwable);
        }
        FreeSizeLog.i("systemui activateHooks finished");
    }

    private static void hookSystemUIApplication(ClassLoader classLoader) {
        Class<?> applicationClass = XposedHelpers.findClass(
                "com.android.systemui.SystemUIApplication", classLoader);
        Method onCreate = findDeclaredMethod(applicationClass, "onCreate", 0);
        if (onCreate == null) {
            FreeSizeLog.w("missing SystemUIApplication.onCreate");
            return;
        }
        onCreate.setAccessible(true);
        XposedBridge.hookMethod(onCreate, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Context context = ((Context) param.thisObject).getApplicationContext();
                sApplicationContext = context;
                registerStartupReceiver(context);
                if (isUserUnlocked(context)) {
                    activateHooks(context);
                } else {
                    FreeSizeLog.i("systemui waiting for unlock package=" + context.getPackageName());
                }
            }
        });
        FreeSizeLog.i("hooked " + describeMethod(onCreate));
    }

    private static void hookDisplayCutoutApis(ClassLoader classLoader) throws NoSuchMethodException {
        Method displayGetCutout = Display.class.getDeclaredMethod("getCutout");
        displayGetCutout.setAccessible(true);
        XposedBridge.hookMethod(displayGetCutout, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.getResult() instanceof DisplayCutout cutout)) {
                    return;
                }
                Context context = sApplicationContext;
                DisplayCutout sanitized = sanitizeStatusBarCutout(context, cutout, false);
                if (sanitized != cutout) {
                    param.setResult(sanitized);
                }
            }
        });
        FreeSizeLog.i("hooked " + describeMethod(displayGetCutout));

        Method windowInsetsGetDisplayCutout = WindowInsets.class.getDeclaredMethod("getDisplayCutout");
        windowInsetsGetDisplayCutout.setAccessible(true);
        XposedBridge.hookMethod(windowInsetsGetDisplayCutout, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.getResult() instanceof DisplayCutout cutout)) {
                    return;
                }
                Context context = sApplicationContext;
                DisplayCutout sanitized = sanitizeStatusBarCutout(context, cutout, false);
                if (sanitized != cutout) {
                    param.setResult(sanitized);
                }
            }
        });
        FreeSizeLog.i("hooked " + describeMethod(windowInsetsGetDisplayCutout));
    }

    private static void hookPhoneStatusBarView(ClassLoader classLoader) {
        Class<?> viewClass = XposedHelpers.findClass(
                "com.android.systemui.statusbar.phone.PhoneStatusBarView", classLoader);
        Method method = findDeclaredMethod(viewClass, "updateDisplayParameters", 0);
        if (method == null) {
            FreeSizeLog.w("missing PhoneStatusBarView.updateDisplayParameters");
            return;
        }
        method.setAccessible(true);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Context context = sApplicationContext;
                if (!isCutoutSanitizationEnabled(context)) {
                    return;
                }
                Object value = XposedHelpers.getObjectField(param.thisObject, "mDisplayCutout");
                if (!(value instanceof DisplayCutout cutout)) {
                    return;
                }
                DisplayCutout sanitized = sanitizeStatusBarCutout(context, cutout, true);
                if (sanitized != cutout) {
                    XposedHelpers.setObjectField(param.thisObject, "mDisplayCutout", sanitized);
                }
            }
        });
        FreeSizeLog.i("hooked " + describeMethod(method));
    }

    private static boolean isCutoutSanitizationEnabled(Context context) {
        ModuleConfig config = sConfig;
        return context != null
                && sHooksInstalled
                && config.enabled
                && config.isCutoutMode();
    }

    private static boolean isStatusBarCall() {
        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
            String className = element.getClassName();
            if (className.startsWith(STATUS_BAR_PACKAGE_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    private static DisplayCutout sanitizeStatusBarCutout(
            Context context, DisplayCutout cutout, boolean trustedStatusBarCall) {
        if (!isCutoutSanitizationEnabled(context) || cutout == null || isEmptyCutout(cutout)) {
            return cutout;
        }
        if (!trustedStatusBarCall && !isStatusBarCall()) {
            return cutout;
        }
        Display display = getDefaultDisplay(context);
        if (display == null) {
            return buildWaterfallOnlyCutout(cutout);
        }
        Point size = new Point();
        display.getRealSize(size);
        int rotation = display.getRotation();
        Rect fauxBounds = getFauxBoundsForRotation(cutout, rotation);
        if (fauxBounds == null || fauxBounds.isEmpty()) {
            return cutout;
        }
        boolean spansShortEdge;
        boolean thickerThanStatusBar;
        int statusBarHeight = getStatusBarHeightForRotation(context, rotation);
        switch (rotation) {
            case Surface.ROTATION_0:
            case Surface.ROTATION_180:
                spansShortEdge = fauxBounds.width() >= size.x - 1;
                thickerThanStatusBar = fauxBounds.height() > statusBarHeight;
                break;
            case Surface.ROTATION_90:
            case Surface.ROTATION_270:
                spansShortEdge = fauxBounds.height() >= size.y - 1;
                thickerThanStatusBar = fauxBounds.width() > statusBarHeight;
                break;
            default:
                return cutout;
        }
        if (!spansShortEdge || !thickerThanStatusBar) {
            return cutout;
        }
        DisplayCutout cachedCutout = getCachedSanitizedCutout(cutout, rotation, size.x, size.y);
        if (cachedCutout != null) {
            return cachedCutout;
        }
        DisplayCutout sanitizedCutout = buildWaterfallOnlyCutout(cutout);
        cacheSanitizedCutout(cutout, sanitizedCutout, rotation, size.x, size.y);
        return sanitizedCutout;
    }

    private static Rect getFauxBoundsForRotation(DisplayCutout cutout, int rotation) {
        return switch (rotation) {
            case Surface.ROTATION_0 -> cutout.getBoundingRectTop();
            case Surface.ROTATION_90 -> cutout.getBoundingRectLeft();
            case Surface.ROTATION_180 -> cutout.getBoundingRectBottom();
            case Surface.ROTATION_270 -> cutout.getBoundingRectRight();
            default -> null;
        };
    }

    private static DisplayCutout buildWaterfallOnlyCutout(DisplayCutout cutout) {
        Insets waterfallInsets = cutout.getWaterfallInsets();
        DisplayCutout.Builder builder = new DisplayCutout.Builder();
        if (!Insets.NONE.equals(waterfallInsets)) {
            builder.setWaterfallInsets(waterfallInsets);
        }
        return builder.build();
    }

    private static boolean isEmptyCutout(DisplayCutout cutout) {
        return cutout.getSafeInsetLeft() == 0
                && cutout.getSafeInsetTop() == 0
                && cutout.getSafeInsetRight() == 0
                && cutout.getSafeInsetBottom() == 0
                && cutout.getBoundingRectLeft().isEmpty()
                && cutout.getBoundingRectTop().isEmpty()
                && cutout.getBoundingRectRight().isEmpty()
                && cutout.getBoundingRectBottom().isEmpty();
    }

    private static Display getDefaultDisplay(Context context) {
        Display display = sDefaultDisplay;
        if (display != null) {
            return display;
        }
        DisplayManager displayManager = context.getSystemService(DisplayManager.class);
        if (displayManager == null) {
            return null;
        }
        display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
        if (display != null) {
            sDefaultDisplay = display;
        }
        return display;
    }

    private static int getStatusBarHeightForRotation(Context context, int rotation) {
        boolean landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        int cachedHeight = landscape ? sStatusBarHeightLandscape : sStatusBarHeightPortrait;
        if (cachedHeight != UNKNOWN_STATUS_BAR_HEIGHT) {
            return cachedHeight;
        }
        String dimenName = landscape ? "status_bar_height_landscape" : "status_bar_height_portrait";
        int resId = context.getResources().getIdentifier(dimenName, "dimen", "android");
        if (resId == 0) {
            resId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        }
        if (resId == 0) {
            return 0;
        }
        int height = context.getResources().getDimensionPixelSize(resId);
        if (landscape) {
            sStatusBarHeightLandscape = height;
        } else {
            sStatusBarHeightPortrait = height;
        }
        return height;
    }

    private static DisplayCutout getCachedSanitizedCutout(
            DisplayCutout inputCutout, int rotation, int displayWidth, int displayHeight) {
        DisplayCutout cachedInputCutout = sLastSanitizedInputCutout;
        if (cachedInputCutout == null) {
            return null;
        }
        if (sLastSanitizedRotation != rotation
                || sLastSanitizedDisplayWidth != displayWidth
                || sLastSanitizedDisplayHeight != displayHeight) {
            return null;
        }
        if (cachedInputCutout == inputCutout || cachedInputCutout.equals(inputCutout)) {
            return sLastSanitizedOutputCutout;
        }
        return null;
    }

    private static void cacheSanitizedCutout(
            DisplayCutout inputCutout, DisplayCutout outputCutout,
            int rotation, int displayWidth, int displayHeight) {
        sLastSanitizedInputCutout = inputCutout;
        sLastSanitizedOutputCutout = outputCutout;
        sLastSanitizedRotation = rotation;
        sLastSanitizedDisplayWidth = displayWidth;
        sLastSanitizedDisplayHeight = displayHeight;
    }

    private static void registerConfigObserver(Context context) {
        if (sObserverRegistered) {
            return;
        }
        sObserverRegistered = true;
        context.getContentResolver().registerContentObserver(
                ConfigContract.BASE_URI,
                true,
                new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean selfChange) {
                        reloadConfig(context);
                    }
                });
        FreeSizeLog.i("systemui registerConfigObserver package=" + context.getPackageName());
    }

    private static void registerStartupReceiver(Context context) {
        if (sStartupReceiverRegistered) {
            return;
        }
        sStartupReceiverRegistered = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BOOT_COMPLETED);
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        context.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context receiverContext, Intent intent) {
                        Context applicationContext = receiverContext.getApplicationContext();
                        String action = intent != null ? intent.getAction() : null;
                        FreeSizeLog.i("systemui startup receiver action=" + action
                                + " unlocked=" + isUserUnlocked(applicationContext));
                        if (isUserUnlocked(applicationContext)) {
                            activateHooks(applicationContext);
                        }
                    }
                },
                filter,
                null,
                new Handler(Looper.getMainLooper()));
        FreeSizeLog.i("systemui registerStartupReceiver package=" + context.getPackageName());
    }

    private static void reloadConfig(Context context) {
        ModuleConfig config = ModuleConfigResolver.query(context);
        sConfig = config;
        FreeSizeLog.i("systemui reloadConfig package=" + context.getPackageName()
                + " config=" + config);
    }

    private static boolean isUserUnlocked(Context context) {
        if (context == null) {
            return false;
        }
        UserManager userManager = context.getSystemService(UserManager.class);
        return userManager == null || userManager.isUserUnlocked();
    }

    private static Method findDeclaredMethod(Class<?> clazz, String name, int parameterCount) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (name.equals(method.getName()) && method.getParameterTypes().length == parameterCount) {
                return method;
            }
        }
        return null;
    }

    private static String describeMethod(Method method) {
        StringBuilder builder = new StringBuilder();
        builder.append(method.getDeclaringClass().getSimpleName())
                .append(".")
                .append(method.getName())
                .append("(");
        Class<?>[] parameterTypes = method.getParameterTypes();
        for (int i = 0; i < parameterTypes.length; i++) {
            if (i > 0) {
                builder.append(",");
            }
            builder.append(parameterTypes[i].getSimpleName());
        }
        builder.append(")->").append(method.getReturnType().getSimpleName());
        return builder.toString();
    }
}
