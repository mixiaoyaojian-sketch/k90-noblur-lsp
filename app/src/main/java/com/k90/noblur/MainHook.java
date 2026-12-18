package com.k90.noblur;

import android.graphics.RenderEffect;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 透明系统界面 v1.11
 *  - K90 (HyperOS 4): 保留 MiGlass 玻璃 + 一点磨砂(半径 cap, 默认 8)，去掉图标/玻璃投影
 *  - 一加 Ace 5 (ColorOS): 通用 hook + ColorOS posteffect 模糊体系(ContinuousBlurDrawable 等)处理
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "K90NoBlur";
    private static final String SYSTEMUI = "com.android.systemui";
    private static final String LAUNCHER = "com.miui.home";
    private static int CAP = 8;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        final String pkg = lpparam.packageName;
        if (!SYSTEMUI.equals(pkg) && !"android".equals(pkg) && !LAUNCHER.equals(pkg)) return;
        CAP = readConfig();
        log("loading in " + pkg + " (glass radius cap=" + CAP + ")");

        // ===== 关玻璃折射(拖影来源)，只保留纯模糊 =====
        final boolean keepGlass = keepGlass();
        if (!keepGlass) {
            Class<?> v = findClassSafe("android.view.View", lpparam.classLoader);
            if (v != null) hookGlassZero(v);
            Class<?> r = findClassSafe("android.graphics.RenderNode", lpparam.classLoader);
            if (r != null) hookGlassZero(r);
        }

        // ===== 去掉投影/阴影（图标阴影、玻璃阴影）=====
        try {
            XposedBridge.hookAllMethods(RenderEffect.class, "createDropShadowEffect", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof Float) param.args[i] = 0f;
                    }
                }
            });
            log("hooked RenderEffect.createDropShadowEffect (shadow -> 0)");
        } catch (Throwable t) {
            log("hook createDropShadowEffect failed: " + t);
        }

        // ===== ColorOS / 一加 Ace 5 检测 =====
        boolean isOplus = false;
        try {
            String oplus = getProp("ro.build.version.oplusrom", "");
            String oplusDisp = getProp("ro.build.version.oplusrom.display", "");
            isOplus = (oplus != null && !oplus.isEmpty()) || (oplusDisp != null && !oplusDisp.isEmpty());
            if (isOplus) {
                setProp("debug.systemui.gaussblur_level", "3");
                log("coloros/oxygenos detected: gaussblur_level -> 3");
            }
        } catch (Throwable t) {
            log("coloros detect/set failed: " + t);
        }
        if (isOplus) {
            colorosHooks(lpparam);
        }

        // ===== 通用 AOSP 模糊半径 clamp =====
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

        Class<?> tx = findClassSafe("android.view.SurfaceControl$Transaction", lpparam.classLoader);
        if (tx != null) clampRadius(tx, new String[]{
            "setBackgroundBlurRadius", "setBlurRadius", "setMiGlassBlurRadius", "setMiBackgroundBlurRadius"
        });

        Class<?> view = findClassSafe("android.view.View", lpparam.classLoader);
        if (view != null) clampRadius(view, new String[]{
            "setMiGlassBlurRadius", "setMiBackgroundBlurRadius", "setBgBlurRadius"
        });

        Class<?> rn = findClassSafe("android.graphics.RenderNode", lpparam.classLoader);
        if (rn != null) clampRadius(rn, new String[]{"setBackgroundBlurRadius", "setBlurRadius"});

        Class<?> bbd = findClassSafe("android.graphics.drawable.BackgroundBlurDrawable", lpparam.classLoader);
        if (bbd != null) clampRadius(bbd, new String[]{"setBlurRadius"});

        Class<?> lp = findClassSafe("android.view.WindowManager$LayoutParams", lpparam.classLoader);
        if (lp != null) clampRadius(lp, new String[]{"setBlurBehindRadius"});

        log("all hooks installed (glass kept, radius cap=" + CAP + ")");
    }

    // ================= ColorOS 专属 =================
    private static void colorosHooks(final XC_LoadPackage.LoadPackageParam lpparam) {
        // 1) 把 Oplus 模糊 Drawable 的 draw 变成空操作（模糊不再画出来）
        String[] blurDrawables = {
            "com.oplus.posteffect.drawable.ContinuousBlurDrawable",
            "com.oplus.posteffect.drawable.BlurDrawable",
            "com.oplus.posteffect.drawable.AutoBlurDrawable",
            "com.oplus.posteffect.drawable.BlendWallpaperBlurDrawable",
            "com.oplus.posteffect.drawable.BlurDrawableFactory"
        };
        for (String cn : blurDrawables) {
            Class<?> c = findClassSafe(cn, lpparam.classLoader);
            if (c == null) continue;
            try {
                XposedBridge.hookAllMethods(c, "draw", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
                log("coloros: noop draw -> " + c.getSimpleName());
            } catch (Throwable t) {
                log("coloros: hook draw failed " + cn + ": " + t);
            }
        }
        // 1b) ViewBlurProxy：ColorOS 所有视图模糊的开关/强度入口
        try {
            Class<?> vbp = findClassSafe("com.oplusos.systemui.common.blurability.ViewBlurProxy", lpparam.classLoader);
            if (vbp != null) {
                XposedBridge.hookAllMethods(vbp, "setBlurEnabled", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        for (int i = 0; i < param.args.length; i++)
                            if (param.args[i] instanceof Boolean) param.args[i] = false;
                    }
                });
                XposedBridge.hookAllMethods(vbp, "getBlurEnabled", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) { param.setResult(false); }
                });
                for (String m : new String[]{"setBlurAmount", "setContrastBlurAmount"}) {
                    XposedBridge.hookAllMethods(vbp, m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            for (int i = 0; i < param.args.length; i++)
                                if (param.args[i] instanceof Float) param.args[i] = 0f;
                        }
                    });
                }
                for (String m : new String[]{"applyBlurConfig", "applyConfigToPlatformBlur", "applyConfigToStaticBlur",
                        "applyConfigToMotionBlur", "applyConfigToBlendWallpaper", "applyWindowBgBlur"}) {
                    XposedBridge.hookAllMethods(vbp, m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) { param.setResult(null); }
                    });
                }
                log("coloros: ViewBlurProxy blur disabled");
            } else {
                log("coloros: ViewBlurProxy not found");
            }
        } catch (Throwable t) {
            log("coloros: ViewBlurProxy hook failed: " + t);
        }
        // 1c) DefaultBlurChoreographer / WindowRootViewBlurInteractor
        try {
            Class<?> c = findClassSafe("com.android.systemui.window.ui.DefaultBlurChoreographer", lpparam.classLoader);
            if (c != null) {
                XposedBridge.hookAllMethods(c, "applyBlur", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) { param.setResult(null); }
                });
                log("coloros: DefaultBlurChoreographer.applyBlur -> noop");
            }
        } catch (Throwable t) {}
        try {
            Class<?> c = findClassSafe("com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor", lpparam.classLoader);
            if (c != null) {
                XposedBridge.hookAllMethods(c, "requestBlurForShade", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) { param.setResult(null); }
                });
                XposedBridge.hookAllMethods(c, "isBlurCurrentlySupported", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) { param.setResult(false); }
                });
                log("coloros: WindowRootViewBlurInteractor blur -> off");
            }
        } catch (Throwable t) {}
        // 1d) BlurDrawableManager.addBlurDrawable -> noop
        try {
            Class<?> c = findClassSafe("com.oplus.posteffect.manager.BlurDrawableManager", lpparam.classLoader);
            if (c != null) {
                XposedBridge.hookAllMethods(c, "addBlurDrawable", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) { param.setResult(null); }
                });
                log("coloros: BlurDrawableManager.addBlurDrawable -> noop");
            }
        } catch (Throwable t) {}

        // 2) 打印关键类方法名供下一步精确 hook
        String[] dump = {
            "com.oplus.posteffect.Blur",
            "com.oplus.posteffect.manager.BlurDrawableManager",
            "com.oplus.posteffect.drawable.BlurDrawableFactory",
            "com.oplusos.systemui.common.blurability.ViewBlurProxy",
            "com.oplus.systemui.panelanimation.platformblur.PlatformBlurManagerImpl",
            "com.oplus.systemui.notification.blur.NotificationPlatFormBlurParamsManager",
            "com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor",
            "com.android.systemui.window.ui.DefaultBlurChoreographer"
        };
        for (String cn : dump) {
            try {
                Class<?> c = findClassSafe(cn, lpparam.classLoader);
                if (c == null) { log("coloros: class not found " + cn); continue; }
                StringBuilder sb = new StringBuilder();
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    sb.append(m.getName()).append('/');
                }
                log("coloros: methods " + c.getSimpleName() + " = " + sb);
            } catch (Throwable t) {
                log("coloros: dump failed " + cn + ": " + t);
            }
        }
        // 3) Application.onCreate 时把活动模糊总开关关掉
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
    }

    private static void hookGlassZero(Class<?> cls) {
        try {
            XposedBridge.hookAllMethods(cls, "setMiGlass", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof float[]) param.args[i] = new float[42];
                    }
                }
            });
            log("glass disabled: " + cls.getSimpleName() + ".setMiGlass -> zeros");
        } catch (Throwable ignored) {}
    }

    private static boolean keepGlass() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String s = (String) sp.getMethod("get", String.class, String.class).invoke(null, "persist.sys.k90_noblur_glass", "0");
            return "1".equals(s.trim());
        } catch (Throwable ignored) {}
        return false;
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

    private static int readConfig() {
        int v = 8;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String s = (String) sp.getMethod("get", String.class, String.class)
                    .invoke(null, "persist.sys.k90_noblur_radius", "8");
            v = Integer.parseInt(s.trim());
        } catch (Throwable ignored) {}
        if (v < 0) v = 0;
        if (v > 200) v = 200;
        return v;
    }

    private static String getProp(String name, String def) throws Throwable {
        Class<?> sp = Class.forName("android.os.SystemProperties");
        return (String) sp.getMethod("get", String.class, String.class).invoke(null, name, def);
    }

    private static void setProp(String name, String value) throws Throwable {
        Class<?> sp = Class.forName("android.os.SystemProperties");
        sp.getMethod("set", String.class, String.class).invoke(null, name, value);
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
