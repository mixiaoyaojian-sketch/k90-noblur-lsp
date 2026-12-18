package com.k90.noblur;

import android.graphics.RenderEffect;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * K90 透明系统界面 v1.7 — 默认半径 5：保留玻璃材质+一点点磨砂透窗，可用属性调档（0=纯玻璃、20=明显模糊）
 *
 * v1.3 全清零 => 完全透明，但没了玻璃质感。v1.4 改为：
 *  - 不再动 setMiGlass / setMiViewMaterialType / 各种 blurMode（玻璃着色/折射保留）
 *  - 只把模糊半径参数 clamp 到 CAP（默认 20，可用系统属性
 *    persist.sys.k90_noblur_radius 调整，0 = 回到全透明）
 *  - 覆盖 RenderEffect / SurfaceControl.Transaction / View / RenderNode /
 *    BackgroundBlurDrawable / LayoutParams 的半径入口
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "K90NoBlur";
    private static final String SYSTEMUI = "com.android.systemui";
    private static int CAP = 2;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!SYSTEMUI.equals(lpparam.packageName) && !"android".equals(lpparam.packageName)) return;
        CAP = readConfig();
        log("loading in " + lpparam.packageName + " (glass radius cap=" + CAP + ")");

        // OnePlus/ColorOS 兼容：SystemUI 根据 debug.systemui.gaussblur_level 决定模糊档位
        // (3 = 纯色无模糊；参考 matte / NukeColoros 的 ColorOS 方案)
        try {
            String oplus = getProp("ro.build.version.oplusrom", "");
            String oplusDisp = getProp("ro.build.version.oplusrom.display", "");
            if ((oplus != null && !oplus.isEmpty()) || (oplusDisp != null && !oplusDisp.isEmpty())) {
                setProp("debug.systemui.gaussblur_level", "3");
                log("coloros/oxygenos detected: gaussblur_level -> 3");
            }
        } catch (Throwable t) {
            log("coloros gaussblur_level set failed: " + t);
        }
        // ColorOS: Application.onCreate 时把活动模糊总开关关掉
        try {
            XposedHelpers.findAndHookMethod("android.app.Application", lpparam.classLoader, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object app = param.thisObject;
                        Object cr = XposedHelpers.callMethod(app, "getContentResolver");
                        XposedHelpers.callStaticMethod(XposedHelpers.findClass("android.provider.Settings$System", lpparam.classLoader), "putInt", cr, "system_material_blur_enable", 0);
                        log("system_material_blur_enable -> 0");
                    } catch (Throwable t) {
                        log("system_material_blur_enable write failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("hook Application.onCreate failed: " + t);
        }

        // 1) RenderEffect.createBlurEffect(...) -> clamp 半径
        try {
            XposedBridge.hookAllMethods(RenderEffect.class, "createBlurEffect", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof Float) {
                            float f = (Float) param.args[i];
                            if (f > CAP) param.args[i] = (float) CAP;
                        }
                    }
                }
            });
            log("hooked RenderEffect.createBlurEffect (clamp " + CAP + ")");
        } catch (Throwable t) {
            log("hook RenderEffect failed: " + t);
        }

        // 2) SurfaceControl$Transaction 半径入口（保留 mode）
        Class<?> tx = findClassSafe("android.view.SurfaceControl$Transaction", lpparam.classLoader);
        if (tx != null) clampRadius(tx, new String[]{
            "setBackgroundBlurRadius", "setBlurRadius", "setMiGlassBlurRadius", "setMiBackgroundBlurRadius"
        });

        // 3) View 半径入口（保留 setMiGlass / material / blurMode）
        Class<?> view = findClassSafe("android.view.View", lpparam.classLoader);
        if (view != null) clampRadius(view, new String[]{
            "setMiGlassBlurRadius", "setMiBackgroundBlurRadius", "setBgBlurRadius"
        });

        // 4) RenderNode 半径入口（保留 setMiGlass）
        Class<?> rn = findClassSafe("android.graphics.RenderNode", lpparam.classLoader);
        if (rn != null) clampRadius(rn, new String[]{"setBackgroundBlurRadius", "setBlurRadius"});

        // 5) BackgroundBlurDrawable.setBlurRadius
        Class<?> bbd = findClassSafe("android.graphics.drawable.BackgroundBlurDrawable", lpparam.classLoader);
        if (bbd != null) clampRadius(bbd, new String[]{"setBlurRadius"});

        // 6) LayoutParams.setBlurBehindRadius
        Class<?> lp = findClassSafe("android.view.WindowManager$LayoutParams", lpparam.classLoader);
        if (lp != null) clampRadius(lp, new String[]{"setBlurBehindRadius"});

        log("all hooks installed (glass kept, radius cap=" + CAP + ")");
    }

    private static void clampRadius(Class<?> cls, String[] names) {
        for (String name : names) {
            try {
                XposedBridge.hookAllMethods(cls, name, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        for (int i = 0; i < param.args.length; i++) {
                            Object a = param.args[i];
                            if (a instanceof Integer) {
                                int v = (Integer) a;
                                if (v > CAP) param.args[i] = CAP;
                            } else if (a instanceof Float) {
                                float f = (Float) a;
                                if (f > CAP) param.args[i] = (float) CAP;
                            }
                        }
                    }
                });
                log("hooked " + cls.getSimpleName() + "." + name + " (clamp)");
            } catch (Throwable ignored) {}
        }
    }

    private static String getProp(String name, String def) throws Throwable {
        Class<?> sp = Class.forName("android.os.SystemProperties");
        return (String) sp.getMethod("get", String.class, String.class).invoke(null, name, def);
    }

    private static void setProp(String name, String value) throws Throwable {
        Class<?> sp = Class.forName("android.os.SystemProperties");
        sp.getMethod("set", String.class, String.class).invoke(null, name, value);
    }

    private static int readConfig() {
        int v = 2;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String s = (String) sp.getMethod("get", String.class, String.class)
                    .invoke(null, "persist.sys.k90_noblur_radius", "2");
            v = Integer.parseInt(s.trim());
        } catch (Throwable ignored) {}
        if (v < 0) v = 0;
        if (v > 200) v = 200;
        return v;
    }

    private static Class<?> findClassSafe(String name, ClassLoader cl) {
        try { return XposedHelpers.findClass(name, cl); } catch (Throwable ignored) {}
        try { return XposedHelpers.findClass(name, null); } catch (Throwable ignored) {}
        try { return Class.forName(name); } catch (Throwable ignored) {}
        return null;
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }
}
