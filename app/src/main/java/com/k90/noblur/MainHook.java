package com.k90.noblur;

import android.graphics.RenderEffect;
import android.view.View;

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

        // ===== ColorOS / 一加 检测：直接完全跳过（零 hook）=====
        try {
            String oplus = getProp("ro.build.version.oplusrom", "");
            String oplusDisp = getProp("ro.build.version.oplusrom.display", "");
            if ((oplus != null && !oplus.isEmpty()) || (oplusDisp != null && !oplusDisp.isEmpty())) {
                log("coloros/oxygenos detected: v1.23 minimal hook (setBlurAmount->0 + small-view opaque bg)");
                colorosSafeHook(lpparam);
                return;
            }
        } catch (Throwable t) {
            log("coloros detect failed: " + t);
        }

        // ===== 关玻璃折射(拖影来源)，只保留纯模糊 =====
        // ===== 玻璃处理：K90 全清(去折射拖影)；其它 HyperOS 仅清折射项(保留高级材质玻璃，减轻重影) =====
        final boolean keepGlass = keepGlass();
        Class<?> gv = findClassSafe("android.view.View", lpparam.classLoader);
        if (gv != null) hookGlassZero(gv, keepGlass);
        Class<?> gr = findClassSafe("android.graphics.RenderNode", lpparam.classLoader);
        if (gr != null) hookGlassZero(gr, keepGlass);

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
    // ===== v1.21：setBlurAmount->0（v1.16 已验证不崩）+ 给关联 View 铺不透明背景 =====
    private static final java.util.WeakHashMap<Object, Boolean> K90_OPAQUE_DONE = new java.util.WeakHashMap<>();

    private static void colorosSafeHook(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> vbp = findClassSafe("com.oplusos.systemui.common.blurability.ViewBlurProxy", lpparam.classLoader);
            if (vbp == null) { log("coloros-safe: ViewBlurProxy not found"); return; }
            XposedBridge.hookAllMethods(vbp, "setBlurAmount", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (isSlider(param.thisObject)) return; // 滑块类保持原样
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof Float) param.args[i] = 0f;
                    }
                    applyOpaque(param.thisObject);
                }
            });
            XposedBridge.hookAllMethods(vbp, "setContrastBlurAmount", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (isSlider(param.thisObject)) return;
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof Float) param.args[i] = 0f;
                    }
                }
            });
            log("coloros-safe v1.25: setBlurAmount -> 0 (sliders keep original blur) + opaque background");
        } catch (Throwable t) {
            log("coloros-safe hook failed: " + t);
        }
    }

    private static int[] getViewSize(Object proxy) {
        try {
            Object view = XposedHelpers.callMethod(proxy, "getView");
            if (view == null) return null;
            int w = (Integer) XposedHelpers.callMethod(view, "getWidth");
            int h = (Integer) XposedHelpers.callMethod(view, "getHeight");
            if (w <= 0 || h <= 0) return null;
            return new int[]{w, h};
        } catch (Throwable t) { return null; }
    }

    private static int getScreenWidth() {
        try {
            Class<?> resCls = Class.forName("android.content.res.Resources");
            Object res = XposedHelpers.callStaticMethod(resCls, "getSystem");
            Object dm = XposedHelpers.callMethod(res, "getDisplayMetrics");
            int sw = XposedHelpers.getIntField(dm, "widthPixels");
            if (sw > 0) return sw;
        } catch (Throwable ignored) {}
        return 1080;
    }

    private static int getScreenHeight() {
        try {
            Class<?> resCls = Class.forName("android.content.res.Resources");
            Object res = XposedHelpers.callStaticMethod(resCls, "getSystem");
            Object dm = XposedHelpers.callMethod(res, "getDisplayMetrics");
            int sh = XposedHelpers.getIntField(dm, "heightPixels");
            if (sh > 0) return sh;
        } catch (Throwable ignored) {}
        return 2400;
    }

    private static boolean isSlider(Object proxy) {
        int[] sz = getViewSize(proxy);
        if (sz == null) return false;
        int w = sz[0], h = sz[1];
        return h > w || w < getScreenWidth() / 4;
    }

    private static void applyOpaque(Object proxy) {
        try {
            if (proxy == null) return;
            synchronized (K90_OPAQUE_DONE) {
                if (K90_OPAQUE_DONE.containsKey(proxy)) return;
            }
            Object view = XposedHelpers.callMethod(proxy, "getView");
            if (view == null) return;
            int w = (Integer) XposedHelpers.callMethod(view, "getWidth");
            int h = (Integer) XposedHelpers.callMethod(view, "getHeight");
            if (w <= 0 || h <= 0) return; // 还没布局好，下次重试
            int sw = 1080, sh = 2400;
            try {
                Class<?> resCls = Class.forName("android.content.res.Resources");
                Object res = XposedHelpers.callStaticMethod(resCls, "getSystem");
                Object dm = XposedHelpers.callMethod(res, "getDisplayMetrics");
                sw = XposedHelpers.getIntField(dm, "widthPixels");
                sh = XposedHelpers.getIntField(dm, "heightPixels");
                if (sw <= 0 || sh <= 0) { sw = w; sh = h; }
            } catch (Throwable ignored) {}
            long area = (long) w * h;
            long screenArea = (long) sw * sh;
            if (area > screenArea * 6 / 10) {
                log("applyOpaque: skip big view " + w + "x" + h);
                return;
            }
            if (h > w || w < sw / 4) {
                log("applyOpaque: skip slider view " + w + "x" + h);
                synchronized (K90_OPAQUE_DONE) { K90_OPAQUE_DONE.put(proxy, Boolean.TRUE); }
                return;
            }
            XposedHelpers.callMethod(view, "setBackgroundColor", 0xFF1F1F1F);
            synchronized (K90_OPAQUE_DONE) { K90_OPAQUE_DONE.put(proxy, Boolean.TRUE); }
            log("applyOpaque: painted " + w + "x" + h);
        } catch (Throwable t) {
            log("applyOpaque failed: " + t);
        }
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

    private static void hookGlassZero(Class<?> cls, final boolean keepGlass) {
        try {
            XposedBridge.hookAllMethods(cls, "setMiGlass", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof float[]) {
                            float[] src = (float[]) param.args[i];
                            float[] arr = new float[src.length];
                            if (keepGlass) {
                                // 其它 HyperOS：保留玻璃颜色/高光，仅清折射相关项（减轻重影）
                                System.arraycopy(src, 0, arr, 0, src.length);
                                int[] refr = {17, 23, 24, 32};
                                for (int k = 0; k < refr.length; k++) {
                                    if (refr[k] < arr.length) arr[refr[k]] = 0f;
                                }
                            }
                            // !keepGlass (K90)：全 0（去折射拖影）
                            param.args[i] = arr;
                        }
                    }
                }
            });
            log("glass hook on " + cls.getSimpleName() + " keepGlass=" + keepGlass);
        } catch (Throwable ignored) {}
    }

    private static boolean keepGlass() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = sp.getMethod("get", String.class, String.class);
            String s = (String) get.invoke(null, "persist.sys.k90_noblur_glass", "");
            s = (s == null) ? "" : s.trim();
            if ("1".equals(s)) return true;
            if ("0".equals(s)) return false;
            // 未设置：K90(annibale) 默认关折射去拖影；其它 HyperOS 机型默认保留玻璃（高级材质）
            String dev = (String) get.invoke(null, "ro.product.name", "");
            if (dev == null) dev = "";
            return !"annibale".equals(dev) && !dev.toLowerCase().contains("k90");
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isSliderView(Object obj) {
        try {
            if (!(obj instanceof View)) return false;
            View v = (View) obj;
            int w = v.getWidth();
            int h = v.getHeight();
            if (w <= 0 || h <= 0) return false;
            int sw = getScreenWidth();
            int sh = getScreenHeight();
            if ((long) w * h * 5L >= (long) sw * sh) return false; // 大容器不算滑块
            return h > w || w < sw / 4;
        } catch (Throwable t) { return false; }
    }

    private static void clampRadius(Class<?> cls, String[] names) {
        for (String name : names) {
            try {
                XposedBridge.hookAllMethods(cls, name, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isSliderView(param.thisObject)) return; // 滑块保持原半径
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
        int v = defaultRadius();
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = sp.getMethod("get", String.class, String.class);
            String s = (String) get.invoke(null, "persist.sys.k90_noblur_radius", "");
            if (s != null && s.trim().length() > 0) {
                v = Integer.parseInt(s.trim());
            } else {
                try {
                    sp.getMethod("set", String.class, String.class).invoke(null, "persist.sys.k90_noblur_radius", String.valueOf(v));
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        if (v < 0) v = 0;
        if (v > 200) v = 200;
        return v;
    }

    private static int defaultRadius() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String dev = (String) sp.getMethod("get", String.class, String.class).invoke(null, "ro.product.name", "");
            if (dev == null) dev = "";
            return 8;
        } catch (Throwable ignored) {}
        return 8;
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
