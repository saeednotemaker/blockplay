package com.example.blockplay;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageItemInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class BlockPlay implements IXposedHookLoadPackage {

    /** Packages to hide. */
    private static final List<String> HIDDEN = Arrays.asList(
            "com.android.vending",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.gm",
            "com.google.android.play.games");

    /**
     * Apps to hide FROM (per-app mode, like HMA).
     * Empty list = hide from every app except EXEMPT.
     * Example: Arrays.asList("com.example.someapp")
     */
    private static final List<String> TARGETS = Collections.emptyList();

    /** Never hook these (system stability + the module itself). */
    private static final List<String> EXEMPT = Arrays.asList(
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.shell",
            "com.example.blockplay");

    private static final String PM = "android.app.ApplicationPackageManager";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        String me = lp.packageName;
        if (EXEMPT.contains(me) || HIDDEN.contains(me)) return;
        if (!TARGETS.isEmpty() && !TARGETS.contains(me)) return;
        ClassLoader cl = lp.classLoader;

        // ---- bind / start / open ----
        blockIntent(cl, "android.app.ContextImpl", "bindServiceCommon", false);
        blockIntent(cl, "android.app.ContextImpl", "startServiceCommon", null);
        blockIntent(cl, "android.app.Instrumentation", "execStartActivity", null);

        // ---- "is it installed?" -> NameNotFoundException ----
        XC_MethodHook notFound = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args == null || p.args.length == 0) return;
                String name = pkgOf(p.args[0]);
                if (name != null && HIDDEN.contains(name))
                    p.setThrowable(new PackageManager.NameNotFoundException(name));
            }
        };
        for (String m : new String[]{
                "getPackageInfo", "getPackageInfoAsUser",
                "getApplicationInfo", "getApplicationInfoAsUser",
                "getPackageUid", "getPackageUidAsUser", "getPackageGids",
                "getActivityInfo", "getServiceInfo", "getReceiverInfo", "getProviderInfo",
                "getInstallSourceInfo"})
            hook(cl, PM, m, notFound);

        // ---- enabled-state checks -> IllegalArgumentException ----
        XC_MethodHook unknownPkg = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args == null || p.args.length == 0) return;
                String name = pkgOf(p.args[0]);
                if (name != null && HIDDEN.contains(name))
                    p.setThrowable(new IllegalArgumentException("Unknown package: " + name));
            }
        };
        for (String m : new String[]{"getComponentEnabledSetting", "getApplicationEnabledSetting"})
            hook(cl, PM, m, unknownPkg);

        // ---- launch intents -> null ----
        XC_MethodHook nullLaunch = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args == null || p.args.length == 0) return;
                String name = pkgOf(p.args[0]);
                if (name != null && HIDDEN.contains(name)) p.setResult(null);
            }
        };
        for (String m : new String[]{"getLaunchIntentForPackage", "getLeanbackLaunchIntentForPackage"})
            hook(cl, PM, m, nullLaunch);

        // ---- lists and resolving ----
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
        for (String m : new String[]{
                "getInstalledPackages", "getInstalledPackagesAsUser",
                "getInstalledApplications", "getInstalledApplicationsAsUser",
                "getPackagesHoldingPermissions",
                "queryIntentActivities", "queryIntentActivitiesAsUser",
                "queryIntentActivityOptions",
                "queryIntentServices", "queryIntentServicesAsUser",
                "queryIntentContentProviders", "queryBroadcastReceivers",
                "resolveActivity", "resolveService"})
            hook(cl, PM, m, filter);

        // ---- installer source ----
        XC_MethodHook noInstaller = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (HIDDEN.contains(p.getResult())) p.setResult(null);
            }
        };
        hook(cl, PM, "getInstallerPackageName", noInstaller);
        hook(cl, "android.content.pm.InstallSourceInfo", "getInstallingPackageName", noInstaller);
        hook(cl, "android.content.pm.InstallSourceInfo", "getInitiatingPackageName", noInstaller);
        hook(cl, "android.content.pm.InstallSourceInfo", "getOriginatingPackageName", noInstaller);

        // ---- Google accounts + authenticators ----
        XC_MethodHook noAccounts = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object r = p.getResult();
                if (r == null || !r.getClass().isArray()) return;
                try {
                    List<Object> out = new ArrayList<>();
                    for (int i = 0; i < Array.getLength(r); i++) {
                        Object item = Array.get(r, i);
                        if (!"com.google".equals(XposedHelpers.getObjectField(item, "type")))
                            out.add(item);
                    }
                    Object copy = Array.newInstance(r.getClass().getComponentType(), out.size());
                    for (int i = 0; i < out.size(); i++) Array.set(copy, i, out.get(i));
                    p.setResult(copy);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        for (String m : new String[]{"getAccounts", "getAccountsByType",
                "getAccountsByTypeForPackage", "getAuthenticatorTypes"})
            hook(cl, "android.accounts.AccountManager", m, noAccounts);
    }

    // ------------------------------------------------------------------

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

    private static String pkgOf(Object a) {
        if (a == null) return null;
        if (a instanceof String) return (String) a;
        if (a instanceof ComponentName) return ((ComponentName) a).getPackageName();
        if (a.getClass().getName().endsWith("VersionedPackage")) {
            try {
                return (String) XposedHelpers.callMethod(a, "getPackageName");
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isHidden(Object o) {
        if (o instanceof PackageInfo) return HIDDEN.contains(((PackageInfo) o).packageName);
        if (o instanceof PackageItemInfo) return HIDDEN.contains(((PackageItemInfo) o).packageName);
        if (o instanceof ResolveInfo) {
            ResolveInfo r = (ResolveInfo) o;
            return isHidden(r.activityInfo) || isHidden(r.serviceInfo) || isHidden(r.providerInfo);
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
