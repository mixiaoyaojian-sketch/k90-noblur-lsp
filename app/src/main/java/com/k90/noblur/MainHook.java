package com.k90.noblur;

import android.graphics.RenderEffect;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * K90 透明系统界面 — 把系统界面（SystemUI）里的模糊渲染强制归零
 *
 * 思路：HyperOS 4 控制中心/通知栏的"模糊"是 SystemUI 进程内渲染的，设置层的
 * disable_window_blurs / bionic_material_supported 都压不住（已实测）。
 * 这里在 com.android.systemui 进程内 hook 三个模糊入口，把半径改成 0：
 *   1. RenderEffect.createBlurEffect(...)         —— Skia/RenderEffect 模糊（ShadeBlurRenderEffect 等）
 *   2. SurfaceControl.Transaction.setBackgroundBlurRadius(...) —— 合成器窗口背景模糊
 *   3. BackgroundBlurDrawable.setBlurRadius(...)  —— 背景模糊 Drawable
 *   4. WindowManager.LayoutParams.setBlurBehindRadius(...) —— 窗口后模糊
 * 每个 hook 都单独 try/catch，某项不存在不影响其它项，也不改业务逻辑。
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "K90NoBlur";
    private static final String SYSTEMUI = "com.android.systemui";

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!SYSTEMUI.equals(lpparam.packageName) && !"android".equals(lpparam.packageName)) return;
        log("loading in " + lpparam.packageName);

        // 1) RenderEffect.createBlurEffect(float, float, TileMode [, RenderEffect]) -> 半径 0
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

        // 2) SurfaceControl.Transaction.setBackgroundBlurRadius(sc, radius) -> 0
        try {
            Class<?> tx = XposedHelpers.findClass("android.view.SurfaceControl$Transaction", lpparam.classLoader);
            XposedBridge.hookAllMethods(tx, "setBackgroundBlurRadius", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 2 && param.args[param.args.length - 1] instanceof Integer) {
                        param.args[param.args.length - 1] = 0;
                    }
                }
            });
            log("hooked SurfaceControl.Transaction.setBackgroundBlurRadius");
        } catch (Throwable t) {
            log("hook setBackgroundBlurRadius failed: " + t);
        }

        // 3) BackgroundBlurDrawable.setBlurRadius(int) -> 0
        try {
            Class<?> bbd = findClassSafe("android.graphics.drawable.BackgroundBlurDrawable", lpparam.classLoader);
            if (bbd != null) {
                XposedBridge.hookAllMethods(bbd, "setBlurRadius", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args.length == 1 && param.args[0] instanceof Integer) {
                            param.args[0] = 0;
                        }
                    }
                });
                log("hooked BackgroundBlurDrawable.setBlurRadius");
            } else {
                log("skip BackgroundBlurDrawable (class not found in this process)");
            }
        } catch (Throwable t) {
            log("hook BackgroundBlurDrawable failed: " + t);
        }

        // 4) WindowManager.LayoutParams.setBlurBehindRadius(int) -> 0
        try {
            Class<?> lp = XposedHelpers.findClass("android.view.WindowManager$LayoutParams", lpparam.classLoader);
            XposedBridge.hookAllMethods(lp, "setBlurBehindRadius", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 1 && param.args[0] instanceof Integer) {
                        param.args[0] = 0;
                    }
                }
            });
            log("hooked LayoutParams.setBlurBehindRadius");
        } catch (Throwable t) {
            log("hook setBlurBehindRadius failed: " + t);
        }

        log("all hooks installed");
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
