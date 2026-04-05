package io.github.endercat.freesize;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class FreeSizeSystemServer {
    private static volatile ModuleConfig sConfig = ModuleConfig.defaultConfig();
    private static volatile Object sWindowManagerService;
    private static volatile boolean sInstalled;
    private static volatile boolean sObserverRegistered;
    private static volatile boolean sStartupReceiverRegistered;
    private static final AtomicInteger sUpdateDisplayCallCount = new AtomicInteger();
    private static final AtomicInteger sComputeConfigCallCount = new AtomicInteger();
    private static final AtomicInteger sProjectionCallCount = new AtomicInteger();

    private FreeSizeSystemServer() {
    }

    public static synchronized void install(ClassLoader classLoader) {
        if (sInstalled) {
            FreeSizeLog.w("install skipped classLoader=" + classLoader);
            return;
        }
        sInstalled = true;
        FreeSizeLog.i("install start classLoader=" + classLoader);
        try {
            hookWindowManagerService(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookWindowManagerService failed", throwable);
        }
        try {
            hookDisplayContent(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookDisplayContent failed", throwable);
        }
        try {
            hookLogicalDisplay(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookLogicalDisplay failed", throwable);
        }
        FreeSizeLog.i("install finished");
    }

    private static void hookWindowManagerService(ClassLoader classLoader) {
        Class<?> windowManagerServiceClass = XposedHelpers.findClass(
                "com.android.server.wm.WindowManagerService", classLoader);
        FreeSizeLog.i("hook WindowManagerService constructors class=" + windowManagerServiceClass);
        XposedBridge.hookAllConstructors(windowManagerServiceClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    sWindowManagerService = param.thisObject;
                    Context context = (Context) XposedHelpers.getObjectField(
                            param.thisObject, "mContext");
                    FreeSizeLog.i("WindowManagerService constructed context="
                            + context.getPackageName()
                            + " service=" + param.thisObject.getClass().getName());
                    registerStartupReceiver(context);
                    registerConfigObserver(context);
                } catch (Throwable throwable) {
                    FreeSizeLog.e("WindowManagerService constructor hook failed", throwable);
                }
            }
        });
    }

    private static void hookDisplayContent(ClassLoader classLoader) {
        Class<?> displayContentClass = XposedHelpers.findClass(
                "com.android.server.wm.DisplayContent", classLoader);
        logDeclaredMethods(displayContentClass, "updateDisplayAndOrientation");
        logDeclaredMethods(displayContentClass, "computeScreenConfiguration");
        logDeclaredMethods(displayContentClass, "onDisplayInfoChanged");

        Method onDisplayInfoChangedMethod = findDeclaredMethod(
                displayContentClass, "onDisplayInfoChanged", 0);
        if (onDisplayInfoChangedMethod != null) {
            onDisplayInfoChangedMethod.setAccessible(true);
            XposedBridge.hookMethod(onDisplayInfoChangedMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        int count = sUpdateDisplayCallCount.incrementAndGet();
                        if (!isDefaultDisplay(param.thisObject)) {
                            return;
                        }
                        Object displayInfo = XposedHelpers.getObjectField(param.thisObject, "mDisplayInfo");
                        if (displayInfo == null) {
                            return;
                        }
                        if (shouldLogCall(count)) {
                            FreeSizeLog.i("onDisplayInfoChanged#" + count
                                    + " before displayInfo=" + describeDisplayInfo(displayInfo)
                                    + " config=" + sConfig);
                        }
                        int cropDelta = applyLogicalCropFromBaseDisplay(param.thisObject, displayInfo);
                        if (cropDelta <= 0) {
                            if (shouldLogCall(count)) {
                                FreeSizeLog.i("onDisplayInfoChanged#" + count
                                        + " skip cropDelta=0 config=" + sConfig);
                            }
                            return;
                        }
                        pushDisplayOverride(param.thisObject, displayInfo);
                        FreeSizeLog.i("onDisplayInfoChanged#" + count
                                + " applied cropDelta=" + cropDelta
                                + " displayInfo=" + describeDisplayInfo(displayInfo));
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("onDisplayInfoChanged hook failed", throwable);
                    }
                }
            });
            FreeSizeLog.i("hooked " + describeMethod(onDisplayInfoChangedMethod));
        } else {
            FreeSizeLog.w("missing DisplayContent.onDisplayInfoChanged");
        }

        boolean hookedComputeScreenConfiguration = false;
        for (Method method : displayContentClass.getDeclaredMethods()) {
            if (!"computeScreenConfiguration".equals(method.getName())) {
                continue;
            }
            Class<?>[] parameterTypes = method.getParameterTypes();
            if (parameterTypes.length < 1 || parameterTypes[0] != Configuration.class) {
                continue;
            }
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int count = sComputeConfigCallCount.incrementAndGet();
                        if (!isDefaultDisplay(param.thisObject)) {
                            return;
                        }
                        Configuration configuration = (Configuration) param.args[0];
                        if (configuration == null) {
                            return;
                        }
                        Object displayInfo = param.getResult();
                        if (displayInfo == null) {
                            displayInfo = XposedHelpers.getObjectField(param.thisObject, "mDisplayInfo");
                        }
                        if (displayInfo == null) {
                            return;
                        }
                        if (shouldLogCall(count)) {
                            FreeSizeLog.i("computeScreenConfiguration#" + count
                                    + " method=" + describeMethod(method)
                                    + " before displayInfo=" + describeDisplayInfo(displayInfo)
                                    + " wmConfig=" + describeConfiguration(configuration)
                                    + " config=" + sConfig);
                        }
                        if (param.getResult() != null) {
                            int cropDelta = applyLogicalCrop(displayInfo);
                            if (cropDelta > 0) {
                                FreeSizeLog.i("computeScreenConfiguration#" + count
                                        + " cropped return cropDelta=" + cropDelta
                                        + " displayInfo=" + describeDisplayInfo(displayInfo));
                            }
                        }
                        normalizeConfiguration(configuration, displayInfo);
                        if (shouldLogCall(count) || sConfig.enabled) {
                            FreeSizeLog.i("computeScreenConfiguration#" + count
                                    + " after displayInfo=" + describeDisplayInfo(displayInfo)
                                    + " wmConfig=" + describeConfiguration(configuration));
                        }
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("computeScreenConfiguration hook failed", throwable);
                    }
                }
            });
            hookedComputeScreenConfiguration = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        if (!hookedComputeScreenConfiguration) {
            FreeSizeLog.w("missing DisplayContent.computeScreenConfiguration overload");
        }
    }

    private static void hookLogicalDisplay(ClassLoader classLoader) {
        Class<?> logicalDisplayClass = XposedHelpers.findClass(
                "com.android.server.display.LogicalDisplay", classLoader);
        logDeclaredMethods(logicalDisplayClass, "configureDisplayLocked");
        Method configureDisplayLockedMethod = findDeclaredMethod(
                logicalDisplayClass, "configureDisplayLocked", 3);
        if (configureDisplayLockedMethod == null) {
            FreeSizeLog.w("missing LogicalDisplay.configureDisplayLocked");
            return;
        }
        configureDisplayLockedMethod.setAccessible(true);
        XposedBridge.hookMethod(configureDisplayLockedMethod, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    int count = sProjectionCallCount.incrementAndGet();
                    if (!isDefaultLogicalDisplay(param.thisObject)) {
                        return;
                    }
                    ModuleConfig config = sConfig;
                    if (!config.enabled) {
                        if (shouldLogCall(count)) {
                            FreeSizeLog.i("configureDisplayLocked#" + count
                                    + " skip config=" + config);
                        }
                        return;
                    }
                    Rect currentDisplayRect = (Rect) XposedHelpers.getObjectField(
                            param.args[1], "mCurrentDisplayRect");
                    Rect currentLayerStackRect = (Rect) XposedHelpers.getObjectField(
                            param.args[1], "mCurrentLayerStackRect");
                    if (currentDisplayRect == null || currentLayerStackRect == null) {
                        FreeSizeLog.w("configureDisplayLocked#" + count
                                + " missing rects displayRect=" + currentDisplayRect
                                + " layerRect=" + currentLayerStackRect);
                        return;
                    }
                    int currentOrientation = XposedHelpers.getIntField(
                            param.args[1], "mCurrentOrientation");
                    Object deviceInfo = XposedHelpers.callMethod(
                            param.args[1], "getDisplayDeviceInfoLocked");
                    boolean rotated = currentOrientation == Surface.ROTATION_90
                            || currentOrientation == Surface.ROTATION_270;
                    int physicalWidth = rotated
                            ? XposedHelpers.getIntField(deviceInfo, "height")
                            : XposedHelpers.getIntField(deviceInfo, "width");
                    int physicalHeight = rotated
                            ? XposedHelpers.getIntField(deviceInfo, "width")
                            : XposedHelpers.getIntField(deviceInfo, "height");
                    Rect adjustedDisplayRect = new Rect(currentDisplayRect);
                    switch (currentOrientation) {
                        case Surface.ROTATION_0:
                            adjustedDisplayRect.offsetTo(
                                    currentDisplayRect.left,
                                    physicalHeight - currentDisplayRect.height());
                            break;
                        case Surface.ROTATION_90:
                            adjustedDisplayRect.offsetTo(
                                    physicalWidth - currentDisplayRect.width(),
                                    currentDisplayRect.top);
                            break;
                        case Surface.ROTATION_180:
                            adjustedDisplayRect.offsetTo(currentDisplayRect.left, 0);
                            break;
                        case Surface.ROTATION_270:
                            adjustedDisplayRect.offsetTo(0, currentDisplayRect.top);
                            break;
                        default:
                            FreeSizeLog.w("configureDisplayLocked#" + count
                                    + " unexpected orientation=" + currentOrientation);
                            return;
                    }
                    if (adjustedDisplayRect.equals(currentDisplayRect)) {
                        if (shouldLogCall(count)) {
                            FreeSizeLog.i("configureDisplayLocked#" + count
                                    + " unchanged current=" + describeRect(currentDisplayRect)
                                    + " physicalWidth=" + physicalWidth
                                    + " physicalHeight=" + physicalHeight
                                    + " orientation=" + currentOrientation);
                        }
                        return;
                    }
                    XposedHelpers.callMethod(
                            param.args[1],
                            "setProjectionLocked",
                            param.args[0],
                            currentOrientation,
                            new Rect(currentLayerStackRect),
                            adjustedDisplayRect);
                    Point displayPosition = (Point) XposedHelpers.getObjectField(
                            param.thisObject, "mDisplayPosition");
                    displayPosition.set(adjustedDisplayRect.left, adjustedDisplayRect.top);
                    FreeSizeLog.i("configureDisplayLocked#" + count
                            + " current=" + describeRect(currentDisplayRect)
                            + " adjusted=" + describeRect(adjustedDisplayRect)
                            + " layer=" + describeRect(currentLayerStackRect)
                            + " physicalWidth=" + physicalWidth
                            + " physicalHeight=" + physicalHeight
                            + " orientation=" + currentOrientation);
                } catch (Throwable throwable) {
                    FreeSizeLog.e("configureDisplayLocked hook failed", throwable);
                }
            }
        });

        FreeSizeLog.i("hooked " + describeMethod(configureDisplayLockedMethod));
    }

    private static boolean isDefaultDisplay(Object displayContent) {
        return XposedHelpers.getIntField(displayContent, "mDisplayId") == Display.DEFAULT_DISPLAY;
    }

    private static boolean isDefaultLogicalDisplay(Object logicalDisplay) {
        return (int) XposedHelpers.callMethod(logicalDisplay, "getDisplayIdLocked")
                == Display.DEFAULT_DISPLAY;
    }

    private static int applyLogicalCrop(Object displayInfo) {
        ModuleConfig config = sConfig;
        if (!config.enabled) {
            return 0;
        }
        int referenceHeight = Math.max(
                XposedHelpers.getIntField(displayInfo, "logicalWidth"),
                XposedHelpers.getIntField(displayInfo, "logicalHeight"));
        int physicalTopInset = config.topInsetPx(referenceHeight);
        int cropDelta = applyLogicalCropForPhysicalTop(displayInfo, referenceHeight, physicalTopInset);
        if (cropDelta > 0) {
            FreeSizeLog.d("applyLogicalCrop referenceHeight=" + referenceHeight
                    + " physicalTopInset=" + physicalTopInset
                    + " cropDelta=" + cropDelta
                    + " result=" + describeDisplayInfo(displayInfo));
        }
        return cropDelta;
    }

    private static int applyLogicalCropFromBaseDisplay(Object displayContent, Object displayInfo) {
        ModuleConfig config = sConfig;
        if (!config.enabled) {
            return 0;
        }
        int baseDisplayHeight = XposedHelpers.getIntField(displayContent, "mBaseDisplayHeight");
        if (baseDisplayHeight <= 1) {
            return applyLogicalCrop(displayInfo);
        }
        int physicalTopInset = config.topInsetPx(baseDisplayHeight);
        int cropDelta = applyLogicalCropForPhysicalTop(
                displayInfo, baseDisplayHeight, physicalTopInset);
        if (cropDelta > 0) {
            FreeSizeLog.d("applyLogicalCropFromBaseDisplay baseDisplayHeight=" + baseDisplayHeight
                    + " physicalTopInset=" + physicalTopInset
                    + " cropDelta=" + cropDelta
                    + " result=" + describeDisplayInfo(displayInfo));
        }
        return cropDelta;
    }

    private static int applyLogicalCropForPhysicalTop(
            Object displayInfo, int referenceHeight, int physicalTopInset) {
        if (referenceHeight <= 1 || physicalTopInset <= 0) {
            return 0;
        }
        int rotation = XposedHelpers.getIntField(displayInfo, "rotation");
        boolean cropWidth = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        int targetSize = Math.max(1, referenceHeight - physicalTopInset);
        int currentSize = cropWidth
                ? XposedHelpers.getIntField(displayInfo, "logicalWidth")
                : XposedHelpers.getIntField(displayInfo, "logicalHeight");
        int cropDelta = currentSize - targetSize;
        if (cropDelta <= 0) {
            return 0;
        }
        if (cropWidth) {
            shrinkDisplayInfoWidth(displayInfo, cropDelta);
        } else {
            shrinkDisplayInfoHeight(displayInfo, cropDelta);
        }
        return cropDelta;
    }

    private static void shrinkDisplayInfoWidth(Object displayInfo, int cropDelta) {
        XposedHelpers.setIntField(
                displayInfo,
                "logicalWidth",
                Math.max(1, XposedHelpers.getIntField(displayInfo, "logicalWidth") - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "appWidth",
                Math.max(1, XposedHelpers.getIntField(displayInfo, "appWidth") - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "smallestNominalAppWidth",
                Math.max(
                        1,
                        XposedHelpers.getIntField(displayInfo, "smallestNominalAppWidth")
                                - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "largestNominalAppWidth",
                Math.max(
                        1,
                        XposedHelpers.getIntField(displayInfo, "largestNominalAppWidth")
                                - cropDelta));
    }

    private static void shrinkDisplayInfoHeight(Object displayInfo, int cropDelta) {
        XposedHelpers.setIntField(
                displayInfo,
                "logicalHeight",
                Math.max(1, XposedHelpers.getIntField(displayInfo, "logicalHeight") - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "appHeight",
                Math.max(1, XposedHelpers.getIntField(displayInfo, "appHeight") - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "smallestNominalAppHeight",
                Math.max(
                        1,
                        XposedHelpers.getIntField(displayInfo, "smallestNominalAppHeight")
                                - cropDelta));
        XposedHelpers.setIntField(
                displayInfo,
                "largestNominalAppHeight",
                Math.max(
                        1,
                        XposedHelpers.getIntField(displayInfo, "largestNominalAppHeight")
                                - cropDelta));
    }

    private static void normalizeConfiguration(Configuration configuration, Object displayInfo) {
        Object windowConfiguration = XposedHelpers.getObjectField(
                configuration, "windowConfiguration");
        int logicalWidth = XposedHelpers.getIntField(displayInfo, "logicalWidth");
        int logicalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
        int appWidth = XposedHelpers.getIntField(displayInfo, "appWidth");
        int appHeight = XposedHelpers.getIntField(displayInfo, "appHeight");
        int logicalDensityDpi = XposedHelpers.getIntField(displayInfo, "logicalDensityDpi");

        Rect bounds = new Rect(0, 0, logicalWidth, logicalHeight);
        XposedHelpers.callMethod(windowConfiguration, "setBounds", bounds);
        XposedHelpers.callMethod(windowConfiguration, "setMaxBounds", bounds);

        Rect appBounds = (Rect) XposedHelpers.callMethod(windowConfiguration, "getAppBounds");
        int appLeft = appBounds != null ? appBounds.left : 0;
        int appTop = appBounds != null ? appBounds.top : 0;
        XposedHelpers.callMethod(
                windowConfiguration,
                "setAppBounds",
                appLeft,
                appTop,
                appLeft + appWidth,
                appTop + appHeight);

        float density = logicalDensityDpi / (float) DisplayMetrics.DENSITY_DEFAULT;
        configuration.screenWidthDp = Math.max(1, Math.round(appWidth / density));
        configuration.screenHeightDp = Math.max(1, Math.round(appHeight / density));
        configuration.orientation = logicalWidth <= logicalHeight
                ? Configuration.ORIENTATION_PORTRAIT
                : Configuration.ORIENTATION_LANDSCAPE;
    }

    private static void pushDisplayOverride(Object displayContent, Object displayInfo) {
        Object windowManagerService = XposedHelpers.getObjectField(displayContent, "mWmService");
        Object displayManagerInternal = XposedHelpers.getObjectField(
                windowManagerService, "mDisplayManagerInternal");
        int displayId = XposedHelpers.getIntField(displayContent, "mDisplayId");
        FreeSizeLog.i("pushDisplayOverride displayId=" + displayId
                + " displayInfo=" + describeDisplayInfo(displayInfo));
        XposedHelpers.callMethod(
                displayManagerInternal,
                "setDisplayInfoOverrideFromWindowManager",
                displayId,
                displayInfo);
    }

    private static void registerConfigObserver(Context context) {
        if (sObserverRegistered) {
            FreeSizeLog.w("registerConfigObserver skipped package=" + context.getPackageName());
            return;
        }
        sObserverRegistered = true;
        Handler handler = new Handler(Looper.getMainLooper());
        context.getContentResolver().registerContentObserver(
                ConfigContract.CONTENT_URI,
                false,
                new ContentObserver(handler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        onChange(selfChange, ConfigContract.CONTENT_URI);
                    }

                    @Override
                    public void onChange(boolean selfChange, android.net.Uri uri) {
                        FreeSizeLog.i("config observer onChange selfChange=" + selfChange
                                + " uri=" + uri);
                        reloadConfig(context);
                        reconfigureDefaultDisplay();
                    }
                });
        FreeSizeLog.i("registerConfigObserver package=" + context.getPackageName()
                + " uri=" + ConfigContract.CONTENT_URI);
    }

    private static void registerStartupReceiver(Context context) {
        if (sStartupReceiverRegistered) {
            FreeSizeLog.w("registerStartupReceiver skipped package=" + context.getPackageName());
            return;
        }
        sStartupReceiverRegistered = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BOOT_COMPLETED);
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        Handler handler = new Handler(Looper.getMainLooper());
        context.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context receiverContext, Intent intent) {
                        String action = intent != null ? intent.getAction() : null;
                        FreeSizeLog.i("startup receiver action=" + action
                                + " package=" + receiverContext.getPackageName());
                        reloadConfig(receiverContext);
                        reconfigureDefaultDisplay();
                    }
                },
                filter,
                null,
                handler);
        FreeSizeLog.i("registerStartupReceiver package=" + context.getPackageName()
                + " actions=" + Intent.ACTION_BOOT_COMPLETED + "," + Intent.ACTION_USER_UNLOCKED);
    }

    private static void reloadConfig(Context context) {
        long token = Binder.clearCallingIdentity();
        try {
            sConfig = ModuleConfigResolver.query(context);
            FreeSizeLog.i("reloadConfig package=" + context.getPackageName()
                    + " config=" + sConfig);
        } catch (Throwable throwable) {
            sConfig = ModuleConfig.defaultConfig();
            FreeSizeLog.e("reloadConfig failed package=" + context.getPackageName()
                    + " fallback=" + sConfig, throwable);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void reconfigureDefaultDisplay() {
        Object windowManagerService = sWindowManagerService;
        if (windowManagerService == null) {
            FreeSizeLog.w("reconfigureDefaultDisplay skipped service=null");
            return;
        }
        Object globalLock = XposedHelpers.getObjectField(windowManagerService, "mGlobalLock");
        synchronized (globalLock) {
            Object displayContent = XposedHelpers.callMethod(
                    windowManagerService, "getDefaultDisplayContentLocked");
            if (displayContent != null) {
                FreeSizeLog.i("reconfigureDefaultDisplay displayContent="
                        + displayContent.getClass().getName());
                XposedHelpers.callMethod(displayContent, "reconfigureDisplayLocked");
            } else {
                FreeSizeLog.w("reconfigureDefaultDisplay displayContent=null");
            }
        }
    }

    private static boolean shouldLogCall(int count) {
        return count <= 5 || count % 20 == 0;
    }

    private static Method findDeclaredMethod(Class<?> clazz, String name, int parameterCount) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (name.equals(method.getName()) && method.getParameterTypes().length == parameterCount) {
                return method;
            }
        }
        return null;
    }

    private static void logDeclaredMethods(Class<?> clazz, String methodName) {
        StringBuilder builder = new StringBuilder();
        int count = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            if (!methodName.equals(method.getName())) {
                continue;
            }
            if (count > 0) {
                builder.append(" | ");
            }
            builder.append(describeMethod(method));
            count++;
        }
        if (count == 0) {
            FreeSizeLog.w("method not found " + clazz.getName() + "#" + methodName);
            return;
        }
        FreeSizeLog.i("methods " + clazz.getName() + "#" + methodName + " -> " + builder);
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

    private static String describeDisplayInfo(Object displayInfo) {
        return "{" +
                "logical=" + XposedHelpers.getIntField(displayInfo, "logicalWidth")
                + "x" + XposedHelpers.getIntField(displayInfo, "logicalHeight")
                + ", app=" + XposedHelpers.getIntField(displayInfo, "appWidth")
                + "x" + XposedHelpers.getIntField(displayInfo, "appHeight")
                + ", rotation=" + XposedHelpers.getIntField(displayInfo, "rotation")
                + ", density=" + XposedHelpers.getIntField(displayInfo, "logicalDensityDpi")
                + "}";
    }

    private static String describeConfiguration(Configuration configuration) {
        Object windowConfiguration = XposedHelpers.getObjectField(
                configuration, "windowConfiguration");
        Rect bounds = (Rect) XposedHelpers.callMethod(windowConfiguration, "getBounds");
        Rect appBounds = (Rect) XposedHelpers.callMethod(windowConfiguration, "getAppBounds");
        return "{bounds=" + describeRect(bounds)
                + ", appBounds=" + describeRect(appBounds)
                + ", screenDp=" + configuration.screenWidthDp + "x" + configuration.screenHeightDp
                + ", orientation=" + configuration.orientation
                + "}";
    }

    private static String describeRect(Rect rect) {
        if (rect == null) {
            return "null";
        }
        return rect.left + "," + rect.top + "-" + rect.right + "," + rect.bottom
                + "(" + rect.width() + "x" + rect.height() + ")";
    }
}
