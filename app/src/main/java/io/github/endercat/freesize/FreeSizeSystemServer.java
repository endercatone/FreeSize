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
import android.graphics.Region;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.WindowInsets;
import android.view.WindowManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class FreeSizeSystemServer {
    private static final long TOP_ACTIVITY_REFRESH_DELAY_MS = 300L;
    private static final int MAX_DELAYED_TOP_ACTIVITY_REFRESH_ATTEMPTS = 6;
    private static final int UNKNOWN_STATUS_BAR_HEIGHT = Integer.MIN_VALUE;
    private static final int TYPE_STATUS_BAR_PANEL = 2014;
    private static final int TYPE_STATUS_BAR_SUB_PANEL = 2017;
    private static final int TYPE_NOTIFICATION_SHADE = 2040;
    private static final int TYPE_STATUS_BAR_ADDITIONAL = 2041;
    private static final int SYNTHETIC_STATUS_BAR_SOURCE_INDEX = 2047;
    private static final int UNKNOWN_SYNTHETIC_STATUS_BAR_SOURCE_ID = Integer.MIN_VALUE;
    private static volatile ModuleConfig sGlobalConfig = ModuleConfig.defaultConfig();
    private static volatile ModuleConfig sConfig = ModuleConfig.defaultConfig();
    private static volatile List<AppRule> sAppRules = Collections.emptyList();
    private static volatile String sActivePackageName = "";
    private static volatile Object sWindowManagerService;
    private static volatile boolean sInstalled;
    private static volatile boolean sObserverRegistered;
    private static volatile boolean sStartupReceiverRegistered;
    private static final AtomicInteger sTopActivityRefreshGeneration = new AtomicInteger();
    private static volatile boolean sLastAppliedEnabled = ConfigContract.DEFAULT_ENABLED;
    private static volatile Handler sMainHandler;
    private static volatile Method sWmDisplayCutoutComputeSafeInsetsMethod;
    private static volatile int sStatusBarHeightPortrait = UNKNOWN_STATUS_BAR_HEIGHT;
    private static volatile int sStatusBarHeightLandscape = UNKNOWN_STATUS_BAR_HEIGHT;
    private static volatile int sSyntheticStatusBarSourceId =
            UNKNOWN_SYNTHETIC_STATUS_BAR_SOURCE_ID;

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
            hookActivityTaskManagerService(classLoader);
        } catch (Throwable throwable) {
            FreeSizeLog.e("hookActivityTaskManagerService failed", throwable);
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
                    syncConfigAndActiveState(context, "window_manager_service_created");
                } catch (Throwable throwable) {
                    FreeSizeLog.e("WindowManagerService constructor hook failed", throwable);
                }
            }
        });
    }

    private static void hookActivityTaskManagerService(ClassLoader classLoader) {
        boolean hooked = false;
        hooked |= hookResumedActivityMethods(classLoader);
        hooked |= hookDisplayFocusedApp(classLoader);
        hooked |= hookActivityRecordResume(classLoader);
        if (!hooked) {
            FreeSizeLog.w("missing foreground activity tracking hooks");
        }
    }

    private static boolean hookResumedActivityMethods(ClassLoader classLoader) {
        Class<?> activityTaskManagerServiceClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityTaskManagerService", classLoader);
        boolean hooked = false;
        for (Method method : activityTaskManagerServiceClass.getDeclaredMethods()) {
            if (!"setResumedActivityUncheckLocked".equals(method.getName())) {
                continue;
            }
            Class<?>[] parameterTypes = method.getParameterTypes();
            if (parameterTypes.length < 1) {
                continue;
            }
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object activityRecord = param.args.length > 0 ? param.args[0] : null;
                        String reason = param.args.length > 1 ? String.valueOf(param.args[1]) : "unknown";
                        handleTopActivityChanged(activityRecord, "atms:" + reason);
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("setResumedActivityUncheckLocked hook failed", throwable);
                    }
                }
            });
            hooked = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        if (!hooked) {
            FreeSizeLog.w("missing ActivityTaskManagerService.setResumedActivityUncheckLocked");
        }
        return hooked;
    }

    private static boolean hookDisplayFocusedApp(ClassLoader classLoader) {
        Class<?> displayContentClass = XposedHelpers.findClass(
                "com.android.server.wm.DisplayContent", classLoader);
        boolean hooked = false;
        for (Method method : displayContentClass.getDeclaredMethods()) {
            if (!"setFocusedApp".equals(method.getName())) {
                continue;
            }
            if (method.getParameterTypes().length < 1) {
                continue;
            }
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!isDefaultDisplay(param.thisObject)) {
                            return;
                        }
                        Object activityRecord = param.args.length > 0 ? param.args[0] : null;
                        handleTopActivityChanged(activityRecord, "display_focus");
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("setFocusedApp hook failed", throwable);
                    }
                }
            });
            hooked = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        return hooked;
    }

    private static boolean hookActivityRecordResume(ClassLoader classLoader) {
        Class<?> activityRecordClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityRecord", classLoader);
        Method method = findDeclaredMethod(activityRecordClass, "completeResumeLocked", 0);
        if (method == null) {
            FreeSizeLog.w("missing ActivityRecord.completeResumeLocked");
            return false;
        }
        method.setAccessible(true);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    handleTopActivityChanged(param.thisObject, "activity_complete_resume");
                } catch (Throwable throwable) {
                    FreeSizeLog.e("completeResumeLocked hook failed", throwable);
                }
            }
        });
        FreeSizeLog.i("hooked " + describeMethod(method));
        return true;
    }

    private static void hookWindowState(ClassLoader classLoader) {
        Class<?> windowStateClass = XposedHelpers.findClass(
                "com.android.server.wm.WindowState", classLoader);
        boolean hookedInsetsState = false;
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
                        if (!isDefaultDisplayWindow(param.thisObject)) {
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
                        if (shouldAdjustExcludedWindow(param.thisObject)) {
                            adjustExcludedWindowInsetsState(param.thisObject, clonedInsetsState);
                            XposedHelpers.callMethod(
                                    clonedInsetsState,
                                    "setDisplayCutout",
                                    new DisplayCutout.Builder().build());
                            param.setResult(clonedInsetsState);
                            return;
                        }
                        augmentFauxStatusBarInsetsState(param.thisObject, clonedInsetsState);
                        param.setResult(clonedInsetsState);
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("getInsetsState hook failed", throwable);
                    }
                }
            });
            hookedInsetsState = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        if (!hookedInsetsState) {
            FreeSizeLog.w("missing WindowState.getInsetsState overload");
        }

        hookTouchableRegionMethod(windowStateClass, "getTouchableRegion", false);
        hookTouchableRegionMethod(windowStateClass, "getEffectiveTouchableRegion", false);
        hookTouchableRegionMethod(windowStateClass, "getSurfaceTouchableRegion", true);
        hookSetFramesMethod(windowStateClass);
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
                        if (!isDefaultDisplay(param.thisObject)) {
                            return;
                        }
                        Object displayInfo = XposedHelpers.getObjectField(param.thisObject, "mDisplayInfo");
                        if (displayInfo == null) {
                            return;
                        }
                        boolean shouldPushOverride = applyDisplayInfoPolicyFromBaseDisplay(
                                param.thisObject, displayInfo);
                        if (!shouldPushOverride && !sConfig.enabled && sLastAppliedEnabled) {
                            shouldPushOverride = true;
                        }
                        if (!shouldPushOverride) {
                            return;
                        }
                        pushDisplayOverride(param.thisObject, displayInfo);
                        sLastAppliedEnabled = sConfig.enabled;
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
                        applyDisplayInfoPolicyFromBaseDisplay(param.thisObject, displayInfo);
                        normalizeConfiguration(configuration, displayInfo);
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
                    if (!isDefaultLogicalDisplay(param.thisObject)) {
                        return;
                    }
                    ModuleConfig config = sConfig;
                    if (!config.enabled || !config.isCropMode()) {
                        return;
                    }
                    Rect currentDisplayRect = (Rect) XposedHelpers.getObjectField(
                            param.args[1], "mCurrentDisplayRect");
                    Rect currentLayerStackRect = (Rect) XposedHelpers.getObjectField(
                            param.args[1], "mCurrentLayerStackRect");
                    if (currentDisplayRect == null || currentLayerStackRect == null) {
                        FreeSizeLog.w("configureDisplayLocked"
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
                            FreeSizeLog.w("configureDisplayLocked"
                                    + " unexpected orientation=" + currentOrientation);
                            return;
                    }
                    if (adjustedDisplayRect.equals(currentDisplayRect)) {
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
        return applyLogicalCropForPhysicalTop(displayInfo, referenceHeight, physicalTopInset);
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
        return applyLogicalCropForPhysicalTop(
                displayInfo, baseDisplayHeight, physicalTopInset);
    }

    private static boolean applyDisplayInfoPolicyFromBaseDisplay(
            Object displayContent, Object displayInfo) {
        ModuleConfig config = sConfig;
        boolean changed = false;
        if (config.enabled && config.isCropMode()) {
            changed = applyLogicalCropFromBaseDisplay(displayContent, displayInfo) > 0;
        }
        return syncDisplayCutoutForCurrentRotation(displayContent, displayInfo) || changed;
    }

    private static boolean syncDisplayCutoutForCurrentRotation(
            Object displayContent, Object displayInfo) {
        try {
            int rotation = XposedHelpers.getIntField(displayInfo, "rotation");
            Object wmDisplayCutout = XposedHelpers.callMethod(
                    displayContent, "calculateDisplayCutoutForRotation", rotation);
            DisplayCutout targetCutout = unwrapWmDisplayCutout(wmDisplayCutout);
            if (targetCutout == null && wmDisplayCutout instanceof DisplayCutout) {
                targetCutout = (DisplayCutout) wmDisplayCutout;
            }
            DisplayCutout currentCutout = readDisplayCutout(displayInfo);
            if (Objects.equals(currentCutout, targetCutout)) {
                return false;
            }
            writeDisplayCutout(displayInfo, targetCutout);
            return true;
        } catch (Throwable throwable) {
            FreeSizeLog.e("syncDisplayCutoutForCurrentRotation failed", throwable);
            return false;
        }
    }

    private static DisplayCutout buildPhysicalTopCutout(
            int logicalWidth, int logicalHeight, int rotation, int safeInset) {
        int inset = Math.max(1, safeInset);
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
        int statusBarHeight = getStatusBarHeightForRotation(rotation);
        int safeInset = physicalTopInset + Math.max(0, statusBarHeight);

        boolean rotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        int displayWidth = rotated ? naturalHeight : naturalWidth;
        int displayHeight = rotated ? naturalWidth : naturalHeight;
        DisplayCutout baseCutout = unwrapWmDisplayCutout(baseWmDisplayCutout);
        DisplayCutout fauxCutout = buildPhysicalTopCutout(
                displayWidth, displayHeight, rotation, safeInset);
        DisplayCutout mergedCutout = mergeDisplayCutout(baseCutout, fauxCutout);
        if (mergedCutout == null) {
            return baseWmDisplayCutout;
        }

        if (returnType == DisplayCutout.class
                || DisplayCutout.class.isAssignableFrom(returnType)
                || baseWmDisplayCutout instanceof DisplayCutout) {
            return mergedCutout;
        }

        Method computeSafeInsetsMethod = getWmDisplayCutoutComputeSafeInsetsMethod(
                displayContent.getClass().getClassLoader());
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
        if (displayCutout == null) {
            return null;
        }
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

    private static boolean shouldAdjustExcludedWindow(Object windowState) {
        return shouldExcludeWindowFromFauxCutout(windowState) && !isKeyguardLocked();
    }

    private static void hookTouchableRegionMethod(
            Class<?> windowStateClass, String methodName, boolean surfaceRelative) {
        boolean hooked = false;
        for (Method method : windowStateClass.getDeclaredMethods()) {
            if (!methodName.equals(method.getName())) {
                continue;
            }
            Class<?>[] parameterTypes = method.getParameterTypes();
            if (parameterTypes.length < 1 || parameterTypes[0] != Region.class) {
                continue;
            }
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!shouldBlockTouchesInFauxCutout(param.thisObject)) {
                            return;
                        }
                        if (surfaceRelative && param.args.length > 1
                                && param.args[1] instanceof WindowManager.LayoutParams attrs
                                && (attrs.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0) {
                            return;
                        }
                        Region region = (Region) param.args[0];
                        subtractFauxCutoutRegion(param.thisObject, region, surfaceRelative);
                    } catch (Throwable throwable) {
                        FreeSizeLog.e(methodName + " hook failed", throwable);
                    }
                }
            });
            hooked = true;
            FreeSizeLog.i("hooked " + describeMethod(method));
        }
        if (!hooked) {
            FreeSizeLog.w("missing WindowState." + methodName + " overload");
        }
    }

    private static void hookSetFramesMethod(Class<?> windowStateClass) {
        Method method = findDeclaredMethod(windowStateClass, "setFrames", 3);
        if (method == null) {
            FreeSizeLog.w("missing WindowState.setFrames");
            return;
        }
        method.setAccessible(true);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        ModuleConfig config = sConfig;
                        if (!config.enabled || !config.isCutoutMode()) {
                            return;
                    }
                        if (!shouldAdjustExcludedWindow(param.thisObject)
                                || !isDefaultDisplayWindow(param.thisObject)) {
                            return;
                        }
                        adjustExcludedClientWindowFrames(param.thisObject, param.args[0]);
                    } catch (Throwable throwable) {
                        FreeSizeLog.e("setFrames hook failed", throwable);
                    }
                }
        });
        FreeSizeLog.i("hooked " + describeMethod(method));
    }

    private static boolean shouldBlockTouchesInFauxCutout(Object windowState) {
        return sConfig.enabled && sConfig.isCutoutMode() && isDefaultDisplayWindow(windowState);
    }

    private static boolean isDefaultDisplayWindow(Object windowState) {
        try {
            Object displayContent = XposedHelpers.callMethod(windowState, "getDisplayContent");
            return isDefaultDisplay(displayContent);
        } catch (Throwable throwable) {
            FreeSizeLog.e("isDefaultDisplayWindow failed", throwable);
            return false;
        }
    }

    private static void adjustExcludedWindowInsetsState(Object windowState, Object insetsState)
            throws Throwable {
        if (!shouldAdjustExcludedWindow(windowState)) {
            return;
        }
        Rect displayFrame = buildFullDisplayFrame(windowState);
        if (displayFrame.isEmpty()) {
            return;
        }
        if (!shouldAdjustExcludedWindow(windowState)) {
            return;
        }
        int inset = getPhysicalTopInsetForWindow(windowState);
        if (inset <= 0) {
            return;
        }
        int rotation = getWindowRotation(windowState);
        Rect beforeDisplayFrame = new Rect(displayFrame);
        if (shouldInsetExcludedWindowFrame(windowState)) {
            insetRectForPhysicalTop(displayFrame, rotation, inset);
        }
        XposedHelpers.callMethod(insetsState, "setDisplayFrame", displayFrame);
        XposedHelpers.callMethod(
                insetsState,
                "setDisplayCutout",
                new DisplayCutout.Builder().build());
    }

    private static void augmentFauxStatusBarInsetsState(Object windowState, Object insetsState)
            throws Throwable {
        int inset = getFauxStatusBarInsetForWindow(windowState);
        if (inset <= 0) {
            return;
        }
        Rect frame = buildPhysicalTopInsetRect(windowState, inset);
        if (frame == null || frame.isEmpty()) {
            return;
        }
        int sourceId = getSyntheticStatusBarSourceId(windowState.getClass().getClassLoader());
        boolean visible = isStatusBarVisible(insetsState);
        Object source = XposedHelpers.callMethod(
                insetsState, "getOrCreateSource", sourceId, WindowInsets.Type.statusBars());
        XposedHelpers.callMethod(source, "setFrame", frame);
        XposedHelpers.callMethod(source, "setVisibleFrame", frame);
        XposedHelpers.callMethod(source, "setVisible", visible);
    }

    private static void adjustExcludedClientWindowFrames(Object windowState, Object clientWindowFrames)
            throws Throwable {
        if (clientWindowFrames == null) {
            return;
        }
        int inset = getPhysicalTopInsetForWindow(windowState);
        if (inset <= 0) {
            return;
        }
        int rotation = getWindowRotation(windowState);
        Rect displayFrame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "displayFrame");
        Rect parentFrame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "parentFrame");
        Rect frame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "frame");
        Rect fullDisplayFrame = buildFullDisplayFrame(windowState);
        if (!fullDisplayFrame.isEmpty()) {
            displayFrame.set(fullDisplayFrame);
            parentFrame.set(fullDisplayFrame);
            if (shouldInsetExcludedWindowFrame(windowState)) {
                insetRectForPhysicalTop(displayFrame, rotation, inset);
                insetRectForPhysicalTop(parentFrame, rotation, inset);
            }
        }
        if (shouldInsetExcludedWindowFrame(windowState)) {
            frame.set(fullDisplayFrame);
            insetRectForPhysicalTop(frame, rotation, inset);
        } else {
            layoutStatusBarFrame(frame, displayFrame, fullDisplayFrame, rotation);
        }
    }

    private static void subtractFauxCutoutRegion(
            Object windowState, Region region, boolean surfaceRelative) {
        Rect blockedRect = buildPhysicalTopBlockedRect(windowState);
        if (blockedRect == null || blockedRect.isEmpty()) {
            return;
        }
        if (surfaceRelative) {
            Rect frame = (Rect) XposedHelpers.callMethod(windowState, "getFrame");
            blockedRect.offset(-frame.left, -frame.top);
        }
        region.op(new Region(blockedRect), Region.Op.DIFFERENCE);
    }

    private static Rect buildPhysicalTopBlockedRect(Object windowState) {
        try {
            Object displayInfo = XposedHelpers.callMethod(windowState, "getDisplayInfo");
            if (displayInfo == null) {
                return null;
            }
            int logicalWidth = XposedHelpers.getIntField(displayInfo, "logicalWidth");
            int logicalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
            int rotation = XposedHelpers.getIntField(displayInfo, "rotation");
            int inset = getPhysicalTopInsetForWindow(windowState);
            if (logicalWidth <= 0 || logicalHeight <= 0 || inset <= 0) {
                return null;
            }
            return buildPhysicalTopInsetRect(logicalWidth, logicalHeight, rotation, inset);
        } catch (Throwable throwable) {
            FreeSizeLog.e("buildPhysicalTopBlockedRect failed", throwable);
            return null;
        }
    }

    private static Rect buildPhysicalTopInsetRect(Object windowState, int inset) {
        try {
            Object displayInfo = XposedHelpers.callMethod(windowState, "getDisplayInfo");
            if (displayInfo == null) {
                return null;
            }
            int logicalWidth = XposedHelpers.getIntField(displayInfo, "logicalWidth");
            int logicalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
            int rotation = XposedHelpers.getIntField(displayInfo, "rotation");
            return buildPhysicalTopInsetRect(logicalWidth, logicalHeight, rotation, inset);
        } catch (Throwable throwable) {
            FreeSizeLog.e("buildPhysicalTopInsetRect failed", throwable);
            return null;
        }
    }

    private static Rect buildPhysicalTopInsetRect(
            int logicalWidth, int logicalHeight, int rotation, int inset) {
        if (logicalWidth <= 0 || logicalHeight <= 0 || inset <= 0) {
            return null;
        }
        inset = Math.min(inset, Math.max(logicalWidth, logicalHeight));
        switch (rotation) {
            case Surface.ROTATION_0:
                return new Rect(0, 0, logicalWidth, Math.min(logicalHeight, inset));
            case Surface.ROTATION_90:
                return new Rect(0, 0, Math.min(logicalWidth, inset), logicalHeight);
            case Surface.ROTATION_180:
                return new Rect(
                        0,
                        Math.max(0, logicalHeight - inset),
                        logicalWidth,
                        logicalHeight);
            case Surface.ROTATION_270:
                return new Rect(
                        Math.max(0, logicalWidth - inset),
                        0,
                        logicalWidth,
                        logicalHeight);
            default:
                return null;
        }
    }

    private static int getWindowRotation(Object windowState) {
        Object displayInfo = XposedHelpers.callMethod(windowState, "getDisplayInfo");
        return XposedHelpers.getIntField(displayInfo, "rotation");
    }

    private static int getPhysicalTopInsetForWindow(Object windowState) {
        try {
            Object displayContent = XposedHelpers.callMethod(windowState, "getDisplayContent");
            int baseDisplayHeight = XposedHelpers.getIntField(displayContent, "mBaseDisplayHeight");
            if (baseDisplayHeight > 0) {
                return sConfig.topInsetPx(baseDisplayHeight);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object displayInfo = XposedHelpers.callMethod(windowState, "getDisplayInfo");
            int logicalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
            return sConfig.topInsetPx(logicalHeight);
        } catch (Throwable throwable) {
            FreeSizeLog.e("getPhysicalTopInsetForWindow failed", throwable);
            return 0;
        }
    }

    private static int getFauxStatusBarInsetForWindow(Object windowState) {
        int inset = getPhysicalTopInsetForWindow(windowState);
        if (inset <= 0) {
            return 0;
        }
        return inset + Math.max(0, getStatusBarHeightForRotation(getWindowRotation(windowState)));
    }

    private static Rect buildFullDisplayFrame(Object windowState) {
        try {
            Object displayInfo = XposedHelpers.callMethod(windowState, "getDisplayInfo");
            if (displayInfo == null) {
                return new Rect();
            }
            int logicalWidth = XposedHelpers.getIntField(displayInfo, "logicalWidth");
            int logicalHeight = XposedHelpers.getIntField(displayInfo, "logicalHeight");
            return new Rect(0, 0, logicalWidth, logicalHeight);
        } catch (Throwable throwable) {
            FreeSizeLog.e("buildFullDisplayFrame failed", throwable);
            return new Rect();
        }
    }

    private static void insetRectForPhysicalTop(Rect rect, int rotation, int inset) {
        switch (rotation) {
            case Surface.ROTATION_0:
                rect.top = Math.min(rect.bottom, rect.top + inset);
                break;
            case Surface.ROTATION_90:
                rect.left = Math.min(rect.right, rect.left + inset);
                break;
            case Surface.ROTATION_180:
                rect.bottom = Math.max(rect.top, rect.bottom - inset);
                break;
            case Surface.ROTATION_270:
                rect.right = Math.max(rect.left, rect.right - inset);
                break;
            default:
                break;
        }
    }

    private static void offsetRectForPhysicalTop(Rect rect, int rotation, int inset) {
        switch (rotation) {
            case Surface.ROTATION_0:
                rect.offset(0, inset);
                break;
            case Surface.ROTATION_90:
                rect.offset(inset, 0);
                break;
            case Surface.ROTATION_180:
                rect.offset(0, -inset);
                break;
            case Surface.ROTATION_270:
                rect.offset(-inset, 0);
                break;
            default:
                break;
        }
    }

    private static void layoutStatusBarFrame(
            Rect frame, Rect safeDisplayFrame, Rect fullDisplayFrame, int rotation) {
        int thickness = Math.max(1, getStatusBarHeightForRotation(rotation));
        switch (rotation) {
            case Surface.ROTATION_0:
                frame.set(
                        safeDisplayFrame.left,
                        fullDisplayFrame.top,
                        safeDisplayFrame.right,
                        Math.min(fullDisplayFrame.bottom, fullDisplayFrame.top + thickness));
                break;
            case Surface.ROTATION_90:
                frame.set(
                        safeDisplayFrame.left,
                        fullDisplayFrame.top,
                        safeDisplayFrame.right,
                        Math.min(fullDisplayFrame.bottom, fullDisplayFrame.top + thickness));
                break;
            case Surface.ROTATION_180:
                frame.set(
                        safeDisplayFrame.left,
                        fullDisplayFrame.top,
                        safeDisplayFrame.right,
                        Math.min(fullDisplayFrame.bottom, fullDisplayFrame.top + thickness));
                break;
            case Surface.ROTATION_270:
                frame.set(
                        safeDisplayFrame.left,
                        fullDisplayFrame.top,
                        safeDisplayFrame.right,
                        Math.min(fullDisplayFrame.bottom, fullDisplayFrame.top + thickness));
                break;
            default:
                break;
        }
    }

    private static int getStatusBarHeightForRotation(int rotation) {
        Context context = getSystemContext();
        if (context == null) {
            return 0;
        }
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

    private static boolean isStatusBarVisible(Object insetsState) {
        try {
            int sourceSize = (int) XposedHelpers.callMethod(insetsState, "sourceSize");
            boolean foundStatusBarSource = false;
            boolean visible = false;
            for (int index = sourceSize - 1; index >= 0; index--) {
                Object source = XposedHelpers.callMethod(insetsState, "sourceAt", index);
                if (source == null) {
                    continue;
                }
                int type = (int) XposedHelpers.callMethod(source, "getType");
                if (type != WindowInsets.Type.statusBars()) {
                    continue;
                }
                foundStatusBarSource = true;
                visible |= (boolean) XposedHelpers.callMethod(source, "isVisible");
            }
            return foundStatusBarSource ? visible : true;
        } catch (Throwable throwable) {
            FreeSizeLog.e("isStatusBarVisible failed", throwable);
            return true;
        }
    }

    private static boolean shouldInsetExcludedWindowFrame(Object windowState) {
        int baseType;
        try {
            baseType = (int) XposedHelpers.callMethod(windowState, "getBaseType");
        } catch (Throwable throwable) {
            Object attrs = XposedHelpers.getObjectField(windowState, "mAttrs");
            baseType = XposedHelpers.getIntField(attrs, "type");
        }
        return baseType == TYPE_NOTIFICATION_SHADE;
    }

    private static boolean isKeyguardLocked() {
        Object windowManagerService = sWindowManagerService;
        if (windowManagerService == null) {
            return false;
        }
        try {
            return (boolean) XposedHelpers.callMethod(windowManagerService, "isKeyguardLocked");
        } catch (Throwable throwable) {
            FreeSizeLog.e("isKeyguardLocked failed", throwable);
            return false;
        }
    }

    private static Context getSystemContext() {
        Object windowManagerService = sWindowManagerService;
        if (windowManagerService == null) {
            return null;
        }
        try {
            return (Context) XposedHelpers.getObjectField(windowManagerService, "mContext");
        } catch (Throwable throwable) {
            FreeSizeLog.e("getSystemContext failed", throwable);
            return null;
        }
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
        Handler handler = getMainHandler();
        context.getContentResolver().registerContentObserver(
                ConfigContract.BASE_URI,
                true,
                new ContentObserver(handler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        onChange(selfChange, ConfigContract.BASE_URI);
                    }

                    @Override
                    public void onChange(boolean selfChange, android.net.Uri uri) {
                        FreeSizeLog.i("config observer onChange selfChange=" + selfChange
                                + " uri=" + uri);
                        syncConfigAndActiveState(context, "observer:" + uri);
                    }
                });
        FreeSizeLog.i("registerConfigObserver package=" + context.getPackageName()
                + " uri=" + ConfigContract.BASE_URI);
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
        Handler handler = getMainHandler();
        context.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context receiverContext, Intent intent) {
                        String action = intent != null ? intent.getAction() : null;
                        FreeSizeLog.i("startup receiver action=" + action
                                + " package=" + receiverContext.getPackageName());
                        syncConfigAndActiveState(receiverContext, "broadcast:" + action);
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
            sGlobalConfig = ModuleConfigResolver.query(context);
            sAppRules = ModuleConfigResolver.queryAppRules(context);
            FreeSizeLog.i("reloadConfig package=" + context.getPackageName()
                    + " globalConfig=" + sGlobalConfig
                    + " appRuleCount=" + sAppRules.size());
        } catch (Throwable throwable) {
            sConfig = ModuleConfig.defaultConfig();
            sActivePackageName = "";
            sGlobalConfig = ModuleConfig.defaultConfig();
            sAppRules = Collections.emptyList();
            sLastAppliedEnabled = ConfigContract.DEFAULT_ENABLED;
            FreeSizeLog.e("reloadConfig failed package=" + context.getPackageName()
                    + " fallback=" + sGlobalConfig, throwable);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void syncConfigAndActiveState(Context context, String reason) {
        reloadConfig(context);
        boolean configChanged = refreshActiveConfigForTopActivity(context, reason);
        if (configChanged) {
            reconfigureDefaultDisplay();
        }
    }

    private static void handleTopActivityChanged(Object activityRecord, String reason) {
        Context context = getSystemContext();
        if (context == null) {
            FreeSizeLog.w("handleTopActivityChanged skipped reason=" + reason + " context=null");
            return;
        }
        if (isActivityTypeRecents(activityRecord)) {
            cancelDelayedTopActivityRefresh();
            FreeSizeLog.i("handleTopActivityChanged ignore reason=" + reason
                    + " activity=" + describeActivityRecordShallow(activityRecord));
            return;
        }
        if (shouldDelayOverviewDetection(activityRecord)) {
            FreeSizeLog.i("handleTopActivityChanged delay reason=" + reason
                    + " activity=" + describeActivityRecordShallow(activityRecord));
            scheduleDelayedTopActivityRefresh(context, reason);
            return;
        }
        cancelDelayedTopActivityRefresh();
        String normalizedPackageName = readActivityRecordPackageName(activityRecord);
        if (normalizedPackageName.isEmpty()) {
            normalizedPackageName = resolveTopActivityPackageName();
        }
        if (applyActiveConfigForPackage(context, normalizedPackageName, "resumed:" + reason)) {
            reconfigureDefaultDisplay();
        }
    }

    private static boolean refreshActiveConfigForTopActivity(Context context, String reason) {
        Object topActivityRecord = resolveTopActivityRecord();
        if (isActivityTypeRecents(topActivityRecord)) {
            cancelDelayedTopActivityRefresh();
            if (sActivePackageName.isEmpty()) {
                return applyActiveConfigForPackage(context, "", "refresh_global:" + reason);
            }
            FreeSizeLog.i("refreshActiveConfigForTopActivity ignore reason=" + reason
                    + " activity=" + describeActivityRecordShallow(topActivityRecord));
            return false;
        }
        if (shouldDelayOverviewDetection(topActivityRecord)) {
            FreeSizeLog.i("refreshActiveConfigForTopActivity delay reason=" + reason
                    + " activity=" + describeActivityRecordShallow(topActivityRecord));
            scheduleDelayedTopActivityRefresh(context, reason);
            return false;
        }
        cancelDelayedTopActivityRefresh();
        String packageName = readActivityRecordPackageName(topActivityRecord);
        if (packageName.isEmpty()) {
            packageName = resolveTopActivityPackageName();
        }
        return applyActiveConfigForPackage(context, packageName, "refresh:" + reason);
    }

    private static void cancelDelayedTopActivityRefresh() {
        sTopActivityRefreshGeneration.incrementAndGet();
    }

    private static void scheduleDelayedTopActivityRefresh(Context context, String reason) {
        if (context == null) {
            return;
        }
        int generation = sTopActivityRefreshGeneration.incrementAndGet();
        FreeSizeLog.i("scheduleDelayedTopActivityRefresh reason=" + reason
                + " generation=" + generation
                + " delayMs=" + TOP_ACTIVITY_REFRESH_DELAY_MS);
        postDelayedTopActivityRefresh(context, reason, generation, 1);
    }

    private static void postDelayedTopActivityRefresh(
            Context context, String reason, int generation, int attempt) {
        getMainHandler().postDelayed(() -> {
            if (generation != sTopActivityRefreshGeneration.get()) {
                return;
            }
            Object topActivityRecord = resolveTopActivityRecord();
            if (isActivityTypeRecents(topActivityRecord)) {
                FreeSizeLog.i("delayedTopActivityRefresh ignore reason=" + reason
                        + " attempt=" + attempt
                        + " activity=" + describeActivityRecordShallow(topActivityRecord));
                if (attempt < MAX_DELAYED_TOP_ACTIVITY_REFRESH_ATTEMPTS) {
                    postDelayedTopActivityRefresh(context, reason, generation, attempt + 1);
                }
                return;
            }
            if (shouldDelayOverviewDetection(topActivityRecord)
                    && isOverviewRecentsActivity(topActivityRecord)) {
                FreeSizeLog.i("delayedTopActivityRefresh ignore reason=" + reason
                        + " attempt=" + attempt
                        + " activity=" + describeActivityRecord(topActivityRecord));
                if (attempt < MAX_DELAYED_TOP_ACTIVITY_REFRESH_ATTEMPTS) {
                    postDelayedTopActivityRefresh(context, reason, generation, attempt + 1);
                }
                return;
            }
            cancelDelayedTopActivityRefresh();
            String packageName = readActivityRecordPackageName(topActivityRecord);
            if (packageName.isEmpty()) {
                packageName = resolveTopActivityPackageName();
            }
            if (applyActiveConfigForPackage(
                    context, packageName, "delayed:" + reason + "#" + attempt)) {
                reconfigureDefaultDisplay();
            }
        }, TOP_ACTIVITY_REFRESH_DELAY_MS);
    }

    private static boolean applyActiveConfigForPackage(
            Context context, String packageName, String reason) {
        String normalizedPackageName = packageName != null ? packageName.trim() : "";
        ModuleConfig previousConfig = sConfig;
        String previousPackageName = sActivePackageName;
        ModuleConfig resolvedConfig = resolveConfigForPackage(normalizedPackageName);
        boolean packageChanged = !Objects.equals(previousPackageName, normalizedPackageName);
        boolean configChanged = !Objects.equals(previousConfig, resolvedConfig);
        if (!packageChanged && !configChanged) {
            return false;
        }
        sActivePackageName = normalizedPackageName;
        sConfig = resolvedConfig;
        FreeSizeLog.i("applyActiveConfigForPackage reason=" + reason
                + " package=" + previousPackageName + "->" + normalizedPackageName
                + " config=" + previousConfig + "->" + resolvedConfig
                + " packageChanged=" + packageChanged
                + " configChanged=" + configChanged);
        return configChanged;
    }

    private static ModuleConfig resolveConfigForPackage(String packageName) {
        for (AppRule appRule : sAppRules) {
            if (appRule.packageName.equals(packageName)) {
                return appRule.config;
            }
        }
        return sGlobalConfig;
    }

    private static String resolveTopActivityPackageName() {
        return readActivityRecordPackageName(resolveTopActivityRecord());
    }

    private static Object resolveTopActivityRecord() {
        Object windowManagerService = sWindowManagerService;
        if (windowManagerService == null) {
            return null;
        }
        try {
            Object globalLock = XposedHelpers.getObjectField(windowManagerService, "mGlobalLock");
            synchronized (globalLock) {
                Object atmService = XposedHelpers.getObjectField(windowManagerService, "mAtmService");
                Object rootWindowContainer = XposedHelpers.getObjectField(
                        atmService, "mRootWindowContainer");
                Object topResumedActivity = XposedHelpers.callMethod(
                        rootWindowContainer, "getTopResumedActivity");
                if (topResumedActivity == null) {
                    topResumedActivity = XposedHelpers.callMethod(
                            rootWindowContainer, "topRunningActivity");
                }
                return topResumedActivity;
            }
        } catch (Throwable throwable) {
            FreeSizeLog.e("resolveTopActivityRecord failed", throwable);
            return null;
        }
    }

    private static String readActivityRecordPackageName(Object activityRecord) {
        if (activityRecord == null) {
            return "";
        }
        try {
            Object value = XposedHelpers.getObjectField(activityRecord, "packageName");
            if (value != null) {
                String packageName = String.valueOf(value).trim();
                if (!packageName.isEmpty()) {
                    return packageName;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object info = XposedHelpers.getObjectField(activityRecord, "info");
            if (info != null) {
                Object applicationInfo = XposedHelpers.getObjectField(info, "applicationInfo");
                if (applicationInfo != null) {
                    Object packageName = XposedHelpers.getObjectField(applicationInfo, "packageName");
                    if (packageName != null && !String.valueOf(packageName).trim().isEmpty()) {
                        return String.valueOf(packageName).trim();
                    }
                }
                Object packageName = XposedHelpers.getObjectField(info, "packageName");
                if (packageName != null && !String.valueOf(packageName).trim().isEmpty()) {
                    return String.valueOf(packageName).trim();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object activityComponent = XposedHelpers.getObjectField(activityRecord, "mActivityComponent");
            if (activityComponent != null) {
                Object packageName = XposedHelpers.callMethod(activityComponent, "getPackageName");
                if (packageName != null && !String.valueOf(packageName).trim().isEmpty()) {
                    return String.valueOf(packageName).trim();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object packageName = XposedHelpers.callMethod(activityRecord, "getPackageName");
            if (packageName != null && !String.valueOf(packageName).trim().isEmpty()) {
                return String.valueOf(packageName).trim();
            }
        } catch (Throwable ignored) {
        }
        FreeSizeLog.w("readActivityRecordPackageName empty activityRecord="
                + activityRecord.getClass().getName());
        return "";
    }

    private static boolean shouldIgnoreModeSwitchForActivity(Object activityRecord) {
        if (activityRecord == null) {
            return false;
        }
        return isOverviewRecentsActivity(activityRecord);
    }

    private static boolean shouldDelayOverviewDetection(Object activityRecord) {
        if (activityRecord == null || !isActivityTypeHome(activityRecord)) {
            return false;
        }
        String packageName = readActivityRecordPackageName(activityRecord);
        if (packageName.isEmpty()) {
            return false;
        }
        String recentsPackageName = readRecentsComponentPackageName(activityRecord);
        return !recentsPackageName.isEmpty()
                && packageName.equals(recentsPackageName)
                && isRecentsComponentHomeActivity(activityRecord);
    }

    private static String describeActivityRecord(Object activityRecord) {
        if (activityRecord == null) {
            return "null";
        }
        String packageName = readActivityRecordPackageName(activityRecord);
        boolean isHome = isActivityTypeHome(activityRecord);
        boolean isRecents = isActivityTypeRecents(activityRecord);
        boolean isOverview = isOverviewRecentsActivity(activityRecord);
        return "{class=" + activityRecord.getClass().getName()
                + ", package=" + packageName
                + ", overview=" + isOverview
                + ", home=" + isHome
                + ", recents=" + isRecents
                + "}";
    }

    private static boolean isOverviewRecentsActivity(Object activityRecord) {
        if (activityRecord == null) {
            return false;
        }
        if (isActivityTypeRecents(activityRecord)) {
            return true;
        }
        if (!shouldDelayOverviewDetection(activityRecord)) {
            return false;
        }
        boolean hasVisibleTask = hasVisibleNonHomeTaskOnDefaultDisplay(activityRecord);
        if (hasVisibleTask) {
            FreeSizeLog.i("detected overview home activity=" + describeActivityRecordShallow(activityRecord));
        }
        return hasVisibleTask;
    }

    private static boolean isRecentsComponentHomeActivity(Object activityRecord) {
        Object atmService = resolveAtmService(activityRecord);
        if (atmService == null) {
            return false;
        }
        try {
            Object recentTasks = XposedHelpers.callMethod(atmService, "getRecentTasks");
            int userId = XposedHelpers.getIntField(activityRecord, "mUserId");
            return (boolean) XposedHelpers.callMethod(
                    recentTasks, "isRecentsComponentHomeActivity", userId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readRecentsComponentPackageName(Object activityRecord) {
        Object atmService = resolveAtmService(activityRecord);
        if (atmService == null) {
            return "";
        }
        try {
            Object recentTasks = XposedHelpers.callMethod(atmService, "getRecentTasks");
            Object recentsComponent = XposedHelpers.callMethod(recentTasks, "getRecentsComponent");
            if (recentsComponent == null) {
                return "";
            }
            Object packageName = XposedHelpers.callMethod(recentsComponent, "getPackageName");
            return packageName != null ? String.valueOf(packageName).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Object resolveAtmService(Object activityRecord) {
        try {
            Object atmService = XposedHelpers.getObjectField(activityRecord, "mAtmService");
            if (atmService != null) {
                return atmService;
            }
        } catch (Throwable ignored) {
        }
        Object windowManagerService = sWindowManagerService;
        if (windowManagerService == null) {
            return null;
        }
        try {
            return XposedHelpers.getObjectField(windowManagerService, "mAtmService");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasVisibleNonHomeTaskOnDefaultDisplay(Object activityRecord) {
        try {
            Object displayContent = XposedHelpers.callMethod(activityRecord, "getDisplayContent");
            if (displayContent == null || !isDefaultDisplay(displayContent)) {
                return false;
            }
            Object taskDisplayArea = XposedHelpers.callMethod(displayContent, "getDefaultTaskDisplayArea");
            if (taskDisplayArea == null) {
                return false;
            }
            int childCount = (int) XposedHelpers.callMethod(taskDisplayArea, "getChildCount");
            for (int i = childCount - 1; i >= 0; i--) {
                Object child = XposedHelpers.callMethod(taskDisplayArea, "getChildAt", i);
                Object task = child;
                try {
                    Object asTask = XposedHelpers.callMethod(child, "asTask");
                    if (asTask != null) {
                        task = asTask;
                    }
                } catch (Throwable ignored) {
                }
                if (task == null || isFloatingTask(task)) {
                    continue;
                }
                Object visibleActivity = XposedHelpers.callMethod(task, "getTopRealVisibleActivity");
                if (visibleActivity == null || visibleActivity == activityRecord) {
                    continue;
                }
                if (isActivityTypeHome(visibleActivity) || isActivityTypeRecents(visibleActivity)) {
                    continue;
                }
                return true;
            }
        } catch (Throwable throwable) {
            FreeSizeLog.e("hasVisibleNonHomeTaskOnDefaultDisplay failed", throwable);
        }
        return false;
    }

    private static boolean isFloatingTask(Object task) {
        try {
            Object windowConfiguration = XposedHelpers.callMethod(task, "getWindowConfiguration");
            return windowConfiguration != null
                    && (boolean) XposedHelpers.callMethod(windowConfiguration, "tasksAreFloating");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String describeActivityRecordShallow(Object activityRecord) {
        if (activityRecord == null) {
            return "null";
        }
        return "{class=" + activityRecord.getClass().getName()
                + ", package=" + readActivityRecordPackageName(activityRecord)
                + ", home=" + isActivityTypeHome(activityRecord)
                + ", recents=" + isActivityTypeRecents(activityRecord)
                + "}";
    }

    private static boolean isActivityTypeHome(Object activityRecord) {
        try {
            return (boolean) XposedHelpers.callMethod(activityRecord, "isActivityTypeHome");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isActivityTypeRecents(Object activityRecord) {
        try {
            return (boolean) XposedHelpers.callMethod(activityRecord, "isActivityTypeRecents");
        } catch (Throwable ignored) {
            return false;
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

    private static Handler getMainHandler() {
        Handler handler = sMainHandler;
        if (handler != null) {
            return handler;
        }
        handler = new Handler(Looper.getMainLooper());
        sMainHandler = handler;
        return handler;
    }

    private static Method getWmDisplayCutoutComputeSafeInsetsMethod(ClassLoader classLoader)
            throws NoSuchMethodException {
        Method method = sWmDisplayCutoutComputeSafeInsetsMethod;
        if (method != null) {
            return method;
        }
        Class<?> wmDisplayCutoutClass = XposedHelpers.findClass(
                "com.android.server.wm.utils.WmDisplayCutout", classLoader);
        method = wmDisplayCutoutClass.getDeclaredMethod(
                "computeSafeInsets", DisplayCutout.class, int.class, int.class);
        method.setAccessible(true);
        sWmDisplayCutoutComputeSafeInsetsMethod = method;
        return method;
    }

    private static int getSyntheticStatusBarSourceId(ClassLoader classLoader) throws Throwable {
        int cached = sSyntheticStatusBarSourceId;
        if (cached != UNKNOWN_SYNTHETIC_STATUS_BAR_SOURCE_ID) {
            return cached;
        }
        Class<?> insetsSourceClass = XposedHelpers.findClass("android.view.InsetsSource", classLoader);
        Method createIdMethod = findCompatibleMethod(
                insetsSourceClass, "createId", Object.class, int.class, int.class);
        if (createIdMethod == null) {
            throw new NoSuchMethodException("InsetsSource.createId");
        }
        int sourceId = (int) createIdMethod.invoke(
                null, null, SYNTHETIC_STATUS_BAR_SOURCE_INDEX, WindowInsets.Type.statusBars());
        sSyntheticStatusBarSourceId = sourceId;
        return sourceId;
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

    private static String describeInsetsState(Object insetsState) {
        if (insetsState == null) {
            return "null";
        }
        try {
            Rect displayFrame = (Rect) XposedHelpers.callMethod(insetsState, "getDisplayFrame");
            DisplayCutout cutout = (DisplayCutout) XposedHelpers.callMethod(insetsState, "getDisplayCutout");
            return "{displayFrame=" + describeRect(displayFrame)
                    + ", cutout=" + describeDisplayCutout(cutout)
                    + "}";
        } catch (Throwable throwable) {
            return "{error=" + throwable.getClass().getSimpleName() + "}";
        }
    }

    private static String describeWindowState(Object windowState) {
        if (windowState == null) {
            return "null";
        }
        try {
            Object attrs = XposedHelpers.getObjectField(windowState, "mAttrs");
            int type = XposedHelpers.getIntField(attrs, "type");
            int flags = XposedHelpers.getIntField(attrs, "flags");
            boolean visible = (boolean) XposedHelpers.callMethod(windowState, "isVisible");
            boolean drawn = (boolean) XposedHelpers.callMethod(windowState, "isDrawn");
            String name = String.valueOf(XposedHelpers.callMethod(windowState, "getName"));
            return "{name=" + name
                    + ", type=" + type
                    + ", flags=0x" + Integer.toHexString(flags)
                    + ", visible=" + visible
                    + ", drawn=" + drawn
                    + "}";
        } catch (Throwable throwable) {
            return "{error=" + throwable.getClass().getSimpleName() + "}";
        }
    }

    private static String describeOptionalWindow(Object windowState) {
        if (windowState == null) {
            return "null";
        }
        return describeWindowState(windowState) + " " + describeWindowFrames(windowState);
    }

    private static String describeClientWindowFrames(Object clientWindowFrames) {
        if (clientWindowFrames == null) {
            return "null";
        }
        try {
            Rect frame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "frame");
            Rect displayFrame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "displayFrame");
            Rect parentFrame = (Rect) XposedHelpers.getObjectField(clientWindowFrames, "parentFrame");
            return "{frame=" + describeRect(frame)
                    + ", displayFrame=" + describeRect(displayFrame)
                    + ", parentFrame=" + describeRect(parentFrame)
                    + "}";
        } catch (Throwable throwable) {
            return "{error=" + throwable.getClass().getSimpleName() + "}";
        }
    }

    private static String describeWindowFrames(Object windowState) {
        if (windowState == null) {
            return "null";
        }
        try {
            Rect frame = (Rect) XposedHelpers.callMethod(windowState, "getFrame");
            Object windowFrames = XposedHelpers.getObjectField(windowState, "mWindowFrames");
            Rect displayFrame = (Rect) XposedHelpers.getObjectField(windowFrames, "mDisplayFrame");
            Rect parentFrame = (Rect) XposedHelpers.getObjectField(windowFrames, "mParentFrame");
            return "{frame=" + describeRect(frame)
                    + ", displayFrame=" + describeRect(displayFrame)
                    + ", parentFrame=" + describeRect(parentFrame)
                    + "}";
        } catch (Throwable throwable) {
            return "{error=" + throwable.getClass().getSimpleName() + "}";
        }
    }

    private static String describeDisplayFrames(Object displayFrames) {
        if (displayFrames == null) {
            return "null";
        }
        try {
            Rect unrestricted = (Rect) XposedHelpers.getObjectField(displayFrames, "mUnrestricted");
            Rect safe = (Rect) XposedHelpers.getObjectField(displayFrames, "mDisplayCutoutSafe");
            Object insetsState = XposedHelpers.getObjectField(displayFrames, "mInsetsState");
            return "{unrestricted=" + describeRect(unrestricted)
                    + ", safe=" + describeRect(safe)
                    + ", insets=" + describeInsetsState(insetsState)
                    + "}";
        } catch (Throwable throwable) {
            return "{error=" + throwable.getClass().getSimpleName() + "}";
        }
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
