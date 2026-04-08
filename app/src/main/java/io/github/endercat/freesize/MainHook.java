package io.github.endercat.freesize;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    @Override
    public void initZygote(StartupParam startupParam) {
        FreeSizeLog.i("initZygote modulePath=" + startupParam.modulePath
                + " startsSystemServer=" + startupParam.startsSystemServer);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if ("android".equals(lpparam.packageName)) {
            FreeSizeLog.i("handleLoadPackage package=" + lpparam.packageName
                    + " process=" + lpparam.processName
                    + " classLoader=" + lpparam.classLoader);
            try {
                FreeSizeSystemServer.install(lpparam.classLoader);
            } catch (Throwable throwable) {
                FreeSizeLog.e("system_server install failed", throwable);
                throw throwable;
            }
            return;
        }
        if ("com.android.systemui".equals(lpparam.packageName)) {
            FreeSizeLog.i("handleLoadPackage package=" + lpparam.packageName
                    + " process=" + lpparam.processName
                    + " classLoader=" + lpparam.classLoader);
            try {
                FreeSizeSystemUi.install(lpparam.classLoader);
            } catch (Throwable throwable) {
                FreeSizeLog.e("systemui install failed", throwable);
                throw throwable;
            }
            return;
        }
    }
}
