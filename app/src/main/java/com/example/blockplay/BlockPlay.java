package com.example.blockplay;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageItemInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class BlockPlay implements IXposedHookLoadPackage {
    private static final List<String> HIDDEN = Arrays.asList(
            "com.android.vending",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.gm",
            "com.google.android.play.games");

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        if ("android".equals(lp.packageName) || HIDDEN.contains(lp.packageName)) return;
        ClassLoader cl = lp.classLoader;

        // bind / start / open
        blockIntent(cl, "android.app.ContextImpl", "bindServiceCommon", false);
        blockIntent(cl, "android.app.ContextImpl", "startServiceCommon", null);
        blockIntent(cl, "android.app.Instrumentation", "execStartActivity", null);

        String pm = "android.app.ApplicationPackageManager";

        // "is it installed?"
        XC_MethodHook notFound = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Object a = p.args[0];
                if (a == null) return;
                String name = a instanceof String ? (String) a
                        : a.getClass().getName().endsWith("VersionedPackage")
                        ? (String) XposedHelpers.callMethod(a, "getPackageName") : null;
                if (name != null && HIDDEN.contains(name))
                    p.setThrowable(new PackageManager.NameNotFoundException(name));
            }
        };
        for (String m : new String[]{"getPackageInfo", "getApplicationInfo", "getPackageUid"})
            hook(cl, pm, m, notFound);

        // lists and resolving
        XC_MethodHook filter = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object r = p.getResult();
                if (r instanceof ResolveInfo) {
                    if (isHidden(r)) p.setResult(null);
                } else if (r instanceof List) {
                    List<Object> out = new ArrayList<>();
                    for (Object o : (List<?>) r)
                        if (!isHidden(o)) out.add(o);
                    p.setResult(out);
                }
            }
        };
        for (String m : new String[]{"getInstalledPackages", "getInstalledApplications",
                "queryIntentActivities", "queryIntentServices",
                "resolveActivity", "resolveService"})
            hook(cl, pm, m, filter);

        // installer source
        XC_MethodHook noInstaller = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (HIDDEN.contains(p.getResult())) p.setResult(null);
            }
        };
        hook(cl, pm, "getInstallerPackageName", noInstaller);
        hook(cl, "android.content.pm.InstallSourceInfo", "getInstallingPackageName", noInstaller);
        hook(cl, "android.content.pm.InstallSourceInfo", "getInitiatingPackageName", noInstaller);

        // Google (Gmail) accounts
        XC_MethodHook noAccounts = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object r = p.getResult();
                if (r == null || !r.getClass().isArray()) return;
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < Array.getLength(r); i++) {
                    Object acc = Array.get(r, i);
                    if (!"com.google".equals(XposedHelpers.getObjectField(acc, "type")))
                        out.add(acc);
                }
                Object copy = Array.newInstance(r.getClass().getComponentType(), out.size());
                for (int i = 0; i < out.size(); i++) Array.set(copy, i, out.get(i));
                p.setResult(copy);
            }
        };
        for (String m : new String[]{"getAccounts", "getAccountsByType",
                "getAccountsByTypeForPackage"})
            hook(cl, "android.accounts.AccountManager", m, noAccounts);
    }

    private void hook(ClassLoader cl, String className, String method, XC_MethodHook h) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass(className, cl), method, h);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void blockIntent(ClassLoader cl, String className, final String method,
                             final Object result) {
        hook(cl, className, method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                for (Object a : p.args) {
                    if (a instanceof Intent && targetsHidden((Intent) a)) {
                        XposedBridge.log("BlockPlay: blocked " + method + " " + a);
                        p.setResult(result);
                        return;
                    }
                }
            }
        });
    }

    private static boolean isHidden(Object o) {
        if (o instanceof PackageInfo) return HIDDEN.contains(((PackageInfo) o).packageName);
        if (o instanceof PackageItemInfo) return HIDDEN.contains(((PackageItemInfo) o).packageName);
        if (o instanceof ResolveInfo) {
            ResolveInfo r = (ResolveInfo) o;
            return isHidden(r.activityInfo) || isHidden(r.serviceInfo);
        }
        return false;
    }

    private static boolean targetsHidden(Intent i) {
        if (HIDDEN.contains(i.getPackage())) return true;
        ComponentName c = i.getComponent();
        if (c != null && HIDDEN.contains(c.getPackageName())) return true;
        Uri u = i.getData();
        return u != null && ("market".equals(u.getScheme())
                || "play.google.com".equals(u.getHost()));
    }
}
