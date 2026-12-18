package com.k90.noblur;

import android.graphics.RenderEffect;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * K90 透明系统界面 — 把系统界面(com.android.systemui)与系统框架(android)里的模糊渲染强制归零
 *
 * 已确认（HyperCeiler OS4 玻璃研究）：HyperOS 4 控制中心的“玻璃/模糊”是 SystemUI 内
 * HWUI 原生玻璃(setMiGlass / MiGlassBlur) + View blur mode + 合成器模糊多层叠加，
 * 不是单一 RenderEffect。这里把所有已知入口全部清零：
 *  - RenderEffect.createBlurEffect -> 半径 0
 *  - SurfaceControl$Transaction 模糊家族 -> 0
 *  - View 的 miGlass / miBackgroundBlur / blurMode 等隐藏入口 -> 参数清零
 *  - RenderNode 的 setMiGlass / setRenderEffect -> 清零
 *  - BackgroundBlurDrawable / LayoutParams.setBlurBehindRadius -> 0
 * 每个 hook 独立 try/catch，方法不存在则静默跳过。
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "K90NoBlur";
    private static final String SYSTEMUI = "com.android.systemui";

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!SYSTEMUI.equals(lpparam.packageName) && !"android".equals(lpparam.packageName)) return;
        log("loading in " + lpparam.packageName);

        // 1) RenderEffect.createBlurEffect(...) -> 半径 0
        try {
            XposedBridge.hookAllMethods(RenderEffect.class, "createBlurEffect", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof Float) param.args[i] = 0f;
                    }
                }
            });
            log("hooked RenderEffect.createBlurEffect");
        } catch (Throwable t) {
            log("hook RenderEffect failed: " + t);
        }

        // 2) SurfaceControl.Transaction 模糊家族
        Class<?> tx = findClassSafe("android.view.SurfaceControl$Transaction", lpparam.classLoader);
        if (tx != null) {
            hookZero(tx, new String[]{
                "setBackgroundBlurRadius", "setBlurRadius", "setBlurMode", "setBlur",
                "setMiGlassBlurRadius", "setMiBackgroundBlurRadius", "setMiBackgroundBlurMode",
                "setMiSelfBlurType", "setMiViewBlurMode", "setPassWindowBlurEnabled"
            });
        }

        // 3) View 的 HyperOS 玻璃/模糊入口
        Class<?> view = findClassSafe("android.view.View", lpparam.classLoader);
        if (view != null) {
            hookZero(view, new String[]{
                "setMiGlass", "setMiBackgroundBlurRadius", "setMiGlassBlurRadius",
                "setMiViewMaterialType", "setMiBackgroundBlurMode", "setMiSelfBlurType",
                "setMiViewBlurMode", "setViewBlurMode", "setBgBlurMode", "setBgBlurRadius",
                "setBgBlurType", "setSelfBlur", "setSelfBlurExtend", "setPassWindowBlurEnabled",
                "setRenderEffect"
            });
        }

        // 4) RenderNode 的原生玻璃/模糊
        Class<?> rn = findClassSafe("android.graphics.RenderNode", lpparam.classLoader);
        if (rn != null) {
            hookZero(rn, new String[]{"setMiGlass", "setRenderEffect", "setBackgroundBlurRadius", "setBlurRadius"});
        }

        // 5) BackgroundBlurDrawable
        Class<?> bbd = findClassSafe("android.graphics.drawable.BackgroundBlurDrawable", lpparam.classLoader);
        if (bbd != null) hookZero(bbd, new String[]{"setBlurRadius"});

        // 6) LayoutParams.setBlurBehindRadius
        Class<?> lp = findClassSafe("android.view.WindowManager$LayoutParams", lpparam.classLoader);
        if (lp != null) hookZero(lp, new String[]{"setBlurBehindRadius"});

        log("all hooks installed");
    }

    private static void hookZero(Class<?> cls, String[] names) {
        for (String name : names) {
            try {
                XposedBridge.hookAllMethods(cls, name, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        for (int i = 0; i < param.args.length; i++) {
                            Object a = param.args[i];
                            if (a instanceof Float) param.args[i] = 0f;
                            else if (a instanceof Integer) param.args[i] = 0;
                            else if (a instanceof Boolean) param.args[i] = false;
                            else if (a instanceof float[]) param.args[i] = new float[42];
                            else if (a instanceof RenderEffect) param.args[i] = null;
                        }
                    }
                });
                log("hooked " + cls.getSimpleName() + "." + name);
            } catch (Throwable t) {
                // 方法不存在 -> 静默跳过
            }
        }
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
