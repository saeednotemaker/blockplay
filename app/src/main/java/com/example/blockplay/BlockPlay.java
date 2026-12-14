package com.example.blockplay;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class BlockPlay implements IXposedHookLoadPackage {
    private static final String VENDING = "com.android.vending";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if ("android".equals(lp.packageName) || VENDING.equals(lp.packageName)) return;

        // bindService: billing, licensing, Play Core
        hook(lp, "android.app.ContextImpl", "bindServiceCommon", false);
        // startService
        hook(lp, "android.app.ContextImpl", "startServiceCommon", null);
        // opening the Play Store page (market:// or play.google.com)
        hook(lp, "android.app.Instrumentation", "execStartActivity", null);
    }

    private void hook(final XC_LoadPackage.LoadPackageParam lp, String className,
                      final String method, final Object blockedResult) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, lp.classLoader);
            int hooks = XposedBridge.hookAllMethods(cls, method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    for (Object a : p.args) {
                        if (a instanceof Intent && targetsPlay((Intent) a)) {
                            XposedBridge.log("BlockPlay: blocked " + method
                                    + " in " + lp.packageName + ": " + a);
                            p.setResult(blockedResult);
                            return;
                        }
                    }
                }
            }).size();
            XposedBridge.log("BlockPlay: " + hooks + " " + method
                    + " hook(s) in " + lp.packageName);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static boolean targetsPlay(Intent i) {
        if (VENDING.equals(i.getPackage())) return true;
        ComponentName c = i.getComponent();
        if (c != null && VENDING.equals(c.getPackageName())) return true;
        Uri u = i.getData();
        return u != null && ("market".equals(u.getScheme())
                || "play.google.com".equals(u.getHost()));
    }
}
