package io.github.endercat.freesize;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    private static final String TAG = "FreeSize";

    @Override
    public void initZygote(StartupParam startupParam) {
        XposedBridge.log(TAG + ": zygote initialized");
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log(TAG + ": loaded " + lpparam.packageName);
    }
}

