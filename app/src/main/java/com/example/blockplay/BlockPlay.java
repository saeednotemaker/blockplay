package com.example.blockplay;

import android.content.ComponentName;
import android.content.Intent;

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

        try {
            Class<?> ctx = XposedHelpers.findClass("android.app.ContextImpl", lp.classLoader);
            int hooks = XposedBridge.hookAllMethods(ctx, "bindServiceCommon", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    for (Object a : p.args) {
                        if (a instanceof Intent && targetsVending((Intent) a)) {
                            XposedBridge.log("BlockPlay: blocked in " + lp.packageName + ": " + a);
                            p.setResult(false);
                            return;
                        }
                    }
                }
            }).size();
            XposedBridge.log("BlockPlay: " + hooks + " hook(s) in " + lp.packageName);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static boolean targetsVending(Intent i) {
        if (VENDING.equals(i.getPackage())) return true;
        ComponentName c = i.getComponent();
        return c != null && VENDING.equals(c.getPackageName());
    }
}
