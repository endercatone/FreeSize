package io.github.endercat.freesize;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.database.ContentObserver;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.WindowManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class FreeSizeSystemServer {
    private static final int TYPE_STATUS_BAR_PANEL = 2014;
    private static final int TYPE_STATUS_BAR_SUB_PANEL = 2017;
    private static final int TYPE_NOTIFICATION_SHADE = 2040;
    private static final int TYPE_STATUS_BAR_ADDITIONAL = 2041;
    private static volatile ModuleConfig sConfig = ModuleConfig.defaultConfig();
    private static volatile Object sWindowManagerService;
    private static volatile boolean sInstalled;
    private static volatile boolean sObserverRegistered;
    private static volatile boolean sStartupReceiverRegistered;
    private static final AtomicInteger sUpdateDisplayCallCount = new AtomicInteger();
    private static final AtomicInteger sComputeConfigCallCount = new AtomicInteger();
    private static final AtomicInteger sProjectionCallCount = new AtomicInteger();
    private static final AtomicInteger sCutoutCalcCallCount = new AtomicInteger();
    private static volatile boolean sLastAppliedEnabled = ConfigContract.DEFAULT_ENABLED;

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
            hookWindowState(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookWindowState failed", throwable);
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

    private static void hookWindowState(ClassLoader classLoader) {
        Class<?> windowStateClass = XposedHelpers.findClass(
                "com.android.server.wm.WindowState", classLoader);
        boolean hooked = false;
        for (Method method : windowStateClass.getDeclaredMethods()) {
            if (!"getInsetsState".equals(method.getName())) {
                continue;
            }
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ModuleConfig config = sConfig;
                        if (!config.enabled || !config.isCutoutMode()) {
                            return;
                        }
                        if (!shouldExcludeWindowFromFauxCutout(param.thisObject)) {
                            return;
                        }
                        Object insetsState = param.getResult();
                        if (insetsState == null) {
                            return;
                        }
                        Object clonedInsetsState = cloneInsetsState(insetsState);
                        if (clonedInsetsState == null) {
                            return;
                        }
                        XposedHelpers.callMethod(
                                clonedInsetsState,
                                "setDisplayCutout",
                                new DisplayCutout.Builder().build());
                        param.setResult(clonedInsetsState);
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("getInsetsState hook failed", throwable);
                    }
                }
            });
            hooked = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        if (!hooked) {
            FreeSizeLog.w("missing WindowState.getInsetsState overload");
        }
    }

    private static void hookDisplayContent(ClassLoader classLoader) {
        Class<?> displayContentClass = XposedHelpers.findClass(
                "com.android.server.wm.DisplayContent", classLoader);
        logDeclaredMethods(displayContentClass, "updateDisplayAndOrientation");
        logDeclaredMethods(displayContentClass, "computeScreenConfiguration");
        logDeclaredMethods(displayContentClass, "onDisplayInfoChanged");
        logDeclaredMethods(displayContentClass, "calculateDisplayCutoutForRotation");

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
                        boolean shouldPushOverride = applyDisplayInfoPolicyFromBaseDisplay(
                                param.thisObject, displayInfo);
                        if (!shouldPushOverride && !sConfig.enabled && sLastAppliedEnabled) {
                            shouldPushOverride = true;
                        }
                        if (!shouldPushOverride) {
                            if (shouldLogCall(count)) {
                                FreeSizeLog.i("onDisplayInfoChanged#" + count
                                        + " skip config=" + sConfig);
                            }
                            return;
                        }
                        pushDisplayOverride(param.thisObject, displayInfo);
                        sLastAppliedEnabled = sConfig.enabled;
                        FreeSizeLog.i("onDisplayInfoChanged#" + count
                                + " applied mode=" + sConfig.mode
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

        Method calculateDisplayCutoutForRotationMethod = findDeclaredMethod(
                displayContentClass, "calculateDisplayCutoutForRotation", 1);
        if (calculateDisplayCutoutForRotationMethod != null) {
            calculateDisplayCutoutForRotationMethod.setAccessible(true);
            XposedBridge.hookMethod(calculateDisplayCutoutForRotationMethod, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int count = sCutoutCalcCallCount.incrementAndGet();
                        if (!isDefaultDisplay(param.thisObject)) {
                            return;
                        }
                        ModuleConfig config = sConfig;
                        if (!config.enabled || !config.isCutoutMode()) {
                            return;
                        }
                        Method method = (Method) param.method;
                        int rotation = (int) param.args[0];
                        Object overriddenCutout = buildFauxWmDisplayCutoutForRotation(
                                param.thisObject, rotation, param.getResult(), method.getReturnType());
                        if (overriddenCutout == null) {
                            return;
                        }
                        param.setResult(overriddenCutout);
                        if (shouldLogCall(count)) {
                            FreeSizeLog.i("calculateDisplayCutoutForRotation#" + count
                                    + " rotation=" + rotation
                                    + " result=" + describeWmDisplayCutout(overriddenCutout)
                                    + " config=" + config);
                        }
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("calculateDisplayCutoutForRotation hook failed", throwable);
                    }
                }
            });
            FreeSizeLog.i("hooked " + describeMethod(calculateDisplayCutoutForRotationMethod));
        } else {
            FreeSizeLog.w("missing DisplayContent.calculateDisplayCutoutForRotation");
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
                        if (applyDisplayInfoPolicyFromBaseDisplay(param.thisObject, displayInfo)) {
                            FreeSizeLog.i("computeScreenConfiguration#" + count
                                    + " applied mode=" + sConfig.mode
                                    + " displayInfo=" + describeDisplayInfo(displayInfo));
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
                    if (!config.enabled || !config.isCropMode()) {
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
        if (!config.enabled || !config.isCropMode()) {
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
        if (!config.enabled || !config.isCropMode()) {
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

    private static boolean applyDisplayInfoPolicyFromBaseDisplay(
            Object displayContent, Object displayInfo) {
        ModuleConfig config = sConfig;
        return config.enabled
                && config.isCropMode()
                && applyLogicalCropFromBaseDisplay(displayContent, displayInfo) > 0;
    }

    private static DisplayCutout buildPhysicalTopCutout(
            int logicalWidth, int logicalHeight, int rotation, int physicalTopInset) {
        int inset = Math.max(1, physicalTopInset);
        DisplayCutout.Builder builder = new DisplayCutout.Builder();
        switch (rotation) {
            case Surface.ROTATION_0:
                builder.setSafeInsets(Insets.of(0, inset, 0, 0));
                builder.setBoundingRectTop(new Rect(0, 0, logicalWidth, inset));
                break;
            case Surface.ROTATION_90:
                builder.setSafeInsets(Insets.of(inset, 0, 0, 0));
                builder.setBoundingRectLeft(new Rect(0, 0, inset, logicalHeight));
                break;
            case Surface.ROTATION_180:
                builder.setSafeInsets(Insets.of(0, 0, 0, inset));
                builder.setBoundingRectBottom(new Rect(
                        0, Math.max(0, logicalHeight - inset), logicalWidth, logicalHeight));
                break;
            case Surface.ROTATION_270:
                builder.setSafeInsets(Insets.of(0, 0, inset, 0));
                builder.setBoundingRectRight(new Rect(
                        Math.max(0, logicalWidth - inset), 0, logicalWidth, logicalHeight));
                break;
            default:
                return null;
        }
        return builder.build();
    }

    private static Object buildFauxWmDisplayCutoutForRotation(
            Object displayContent,
            int rotation,
            Object baseWmDisplayCutout,
            Class<?> returnType) throws Throwable {
        int naturalWidth = XposedHelpers.getIntField(displayContent, "mBaseDisplayWidth");
        int naturalHeight = XposedHelpers.getIntField(displayContent, "mBaseDisplayHeight");
        if (naturalWidth <= 0 || naturalHeight <= 0) {
            Object displayInfo = XposedHelpers.getObjectField(displayContent, "mDisplayInfo");
            if (displayInfo == null) {
                return baseWmDisplayCutout;
            }
            naturalWidth = XposedHelpers.getIntField(displayInfo, "logicalWidth");
            naturalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
            if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                int swap = naturalWidth;
                naturalWidth = naturalHeight;
                naturalHeight = swap;
            }
        }

        int physicalTopInset = sConfig.topInsetPx(naturalHeight);
        if (physicalTopInset <= 0) {
            return baseWmDisplayCutout;
        }

        boolean rotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        int displayWidth = rotated ? naturalHeight : naturalWidth;
        int displayHeight = rotated ? naturalWidth : naturalHeight;
        DisplayCutout baseCutout = unwrapWmDisplayCutout(baseWmDisplayCutout);
        DisplayCutout fauxCutout = buildPhysicalTopCutout(
                displayWidth, displayHeight, rotation, physicalTopInset);
        DisplayCutout mergedCutout = mergeDisplayCutout(baseCutout, fauxCutout);
        if (mergedCutout == null) {
            return baseWmDisplayCutout;
        }

        if (returnType == DisplayCutout.class
                || DisplayCutout.class.isAssignableFrom(returnType)
                || baseWmDisplayCutout instanceof DisplayCutout) {
            return mergedCutout;
        }

        ClassLoader classLoader = displayContent.getClass().getClassLoader();
        Class<?> wmDisplayCutoutClass = XposedHelpers.findClass(
                "com.android.server.wm.utils.WmDisplayCutout", classLoader);
        Method computeSafeInsetsMethod = wmDisplayCutoutClass.getDeclaredMethod(
                "computeSafeInsets", DisplayCutout.class, int.class, int.class);
        computeSafeInsetsMethod.setAccessible(true);
        return computeSafeInsetsMethod.invoke(null, mergedCutout, displayWidth, displayHeight);
    }

    private static DisplayCutout mergeDisplayCutout(DisplayCutout base, DisplayCutout overlay) {
        if (overlay == null) {
            return base;
        }
        if (base == null) {
            return overlay;
        }
        DisplayCutout.Builder builder = new DisplayCutout.Builder();
        builder.setSafeInsets(Insets.of(
                Math.max(base.getSafeInsetLeft(), overlay.getSafeInsetLeft()),
                Math.max(base.getSafeInsetTop(), overlay.getSafeInsetTop()),
                Math.max(base.getSafeInsetRight(), overlay.getSafeInsetRight()),
                Math.max(base.getSafeInsetBottom(), overlay.getSafeInsetBottom())));
        builder.setWaterfallInsets(Insets.max(
                base.getWaterfallInsets(), overlay.getWaterfallInsets()));

        Rect left = unionRect(base.getBoundingRectLeft(), overlay.getBoundingRectLeft());
        Rect top = unionRect(base.getBoundingRectTop(), overlay.getBoundingRectTop());
        Rect right = unionRect(base.getBoundingRectRight(), overlay.getBoundingRectRight());
        Rect bottom = unionRect(base.getBoundingRectBottom(), overlay.getBoundingRectBottom());
        if (left != null) {
            builder.setBoundingRectLeft(left);
        }
        if (top != null) {
            builder.setBoundingRectTop(top);
        }
        if (right != null) {
            builder.setBoundingRectRight(right);
        }
        if (bottom != null) {
            builder.setBoundingRectBottom(bottom);
        }
        return builder.build();
    }

    private static Rect unionRect(Rect first, Rect second) {
        boolean firstEmpty = first == null || first.isEmpty();
        boolean secondEmpty = second == null || second.isEmpty();
        if (firstEmpty && secondEmpty) {
            return null;
        }
        if (firstEmpty) {
            return new Rect(second);
        }
        if (secondEmpty) {
            return new Rect(first);
        }
        Rect union = new Rect(first);
        union.union(second);
        return union;
    }

    private static DisplayCutout readDisplayCutout(Object displayInfo) {
        try {
            Field field = displayInfo.getClass().getDeclaredField("displayCutout");
            field.setAccessible(true);
            return unwrapDisplayCutout(field.get(displayInfo));
        } catch (Throwable throwable) {
            FreeSizeLog.e("readDisplayCutout failed", throwable);
            return null;
        }
    }

    private static DisplayCutout unwrapWmDisplayCutout(Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof DisplayCutout displayCutout) {
            return displayCutout;
        }
        Method getter = findCompatibleMethod(rawValue.getClass(), "getDisplayCutout");
        if (getter != null) {
            try {
                Object value = getter.invoke(rawValue);
                if (value instanceof DisplayCutout displayCutout) {
                    return displayCutout;
                }
            } catch (Throwable throwable) {
                FreeSizeLog.e("unwrapWmDisplayCutout failed", throwable);
            }
        }
        return null;
    }

    private static void writeDisplayCutout(Object displayInfo, DisplayCutout displayCutout) {
        try {
            Field field = displayInfo.getClass().getDeclaredField("displayCutout");
            field.setAccessible(true);
            field.set(displayInfo, adaptDisplayCutoutValue(field.getType(), displayCutout));
        } catch (Throwable throwable) {
            FreeSizeLog.e("writeDisplayCutout failed", throwable);
        }
    }

    private static Object adaptDisplayCutoutValue(Class<?> fieldType, DisplayCutout displayCutout)
            throws Throwable {
        if (fieldType.isInstance(displayCutout) || fieldType == Object.class) {
            return displayCutout;
        }
        Constructor<?> directConstructor = findConstructor(fieldType, DisplayCutout.class);
        if (directConstructor != null) {
            return directConstructor.newInstance(displayCutout);
        }
        Constructor<?> emptyConstructor = findConstructor(fieldType);
        if (emptyConstructor != null) {
            Object wrapper = emptyConstructor.newInstance();
            Method setter = findCompatibleMethod(fieldType, "set", DisplayCutout.class);
            if (setter != null) {
                setter.invoke(wrapper, displayCutout);
                return wrapper;
            }
        }
        throw new IllegalStateException("Unsupported displayCutout field type " + fieldType);
    }

    private static DisplayCutout unwrapDisplayCutout(Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof DisplayCutout displayCutout) {
            return displayCutout;
        }
        Method getter = findCompatibleMethod(rawValue.getClass(), "get");
        if (getter == null) {
            getter = findCompatibleMethod(rawValue.getClass(), "getDisplayCutout");
        }
        if (getter != null) {
            try {
                Object value = getter.invoke(rawValue);
                if (value instanceof DisplayCutout displayCutout) {
                    return displayCutout;
                }
            } catch (Throwable throwable) {
                FreeSizeLog.e("unwrapDisplayCutout getter failed", throwable);
            }
        }
        return null;
    }

    private static Constructor<?> findConstructor(Class<?> clazz, Class<?>... parameterTypes) {
        try {
            Constructor<?> constructor = clazz.getDeclaredConstructor(parameterTypes);
            constructor.setAccessible(true);
            return constructor;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static boolean shouldExcludeWindowFromFauxCutout(Object windowState) {
        int baseType;
        try {
            baseType = (int) XposedHelpers.callMethod(windowState, "getBaseType");
        } catch (Throwable throwable) {
            Object attrs = XposedHelpers.getObjectField(windowState, "mAttrs");
            baseType = XposedHelpers.getIntField(attrs, "type");
        }
        return baseType == WindowManager.LayoutParams.TYPE_STATUS_BAR
                || baseType == TYPE_NOTIFICATION_SHADE
                || baseType == TYPE_STATUS_BAR_ADDITIONAL
                || baseType == TYPE_STATUS_BAR_PANEL
                || baseType == TYPE_STATUS_BAR_SUB_PANEL;
    }

    private static Object cloneInsetsState(Object insetsState) throws Throwable {
        Constructor<?> constructor = findConstructor(insetsState.getClass(), insetsState.getClass());
        if (constructor != null) {
            return constructor.newInstance(insetsState);
        }
        constructor = findConstructor(insetsState.getClass(), insetsState.getClass(), boolean.class);
        if (constructor != null) {
            return constructor.newInstance(insetsState, true);
        }
        return null;
    }

    private static Method findCompatibleMethod(Class<?> clazz, String name, Class<?>... parameterTypes) {
        try {
            Method method = clazz.getDeclaredMethod(name, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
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
        DisplayCutout displayCutout = readDisplayCutout(displayInfo);
        return "{" +
                "logical=" + XposedHelpers.getIntField(displayInfo, "logicalWidth")
                + "x" + XposedHelpers.getIntField(displayInfo, "logicalHeight")
                + ", app=" + XposedHelpers.getIntField(displayInfo, "appWidth")
                + "x" + XposedHelpers.getIntField(displayInfo, "appHeight")
                + ", rotation=" + XposedHelpers.getIntField(displayInfo, "rotation")
                + ", density=" + XposedHelpers.getIntField(displayInfo, "logicalDensityDpi")
                + ", cutout=" + describeDisplayCutout(displayCutout)
                + "}";
    }

    private static String describeDisplayCutout(DisplayCutout displayCutout) {
        if (displayCutout == null) {
            return "null";
        }
        return displayCutout.getSafeInsetLeft()
                + "/" + displayCutout.getSafeInsetTop()
                + "/" + displayCutout.getSafeInsetRight()
                + "/" + displayCutout.getSafeInsetBottom();
    }

    private static String describeWmDisplayCutout(Object wmDisplayCutout) {
        return describeDisplayCutout(unwrapWmDisplayCutout(wmDisplayCutout));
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
