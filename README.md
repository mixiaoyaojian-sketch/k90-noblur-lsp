# 透明系统界面（K90 / K80至尊 / 一加 Ace 5）— LSPosed 模块

关闭系统界面（SystemUI）的控制中心 / 通知栏毛玻璃模糊，改为透明 / 可控磨砂；兼容 **红米 K90（HyperOS 4 / Android 17）**、**红米 K80 至尊（HyperOS）**、**一加 Ace 5（ColorOS，临时 root 可用）**。
只做参数级的 hook（把模糊半径钳小、把玻璃参数清零/去折射、去投影），不改系统业务代码，方法不存在时自动跳过。

---

## 工作原理

### 一、小米 HyperOS（K90 / K80 至尊）

HyperOS 4 控制中心的“模糊/玻璃”是 **SystemUI 进程内用 HWUI 原生玻璃（MiGlass）+ RenderEffect 模糊 + 合成器背景模糊** 多层叠加渲染的，普通设置（`settings put ...` / `disable_window_blurs` 等）压不住，因此用 LSPosed 在 SystemUI 进程里 hook 这些入口：

| Hook 点 | 处理 | 作用 |
|---|---|---|
| `View.setMiGlass(float[])` / `RenderNode.setMiGlass(float[])` | 按需 | 归零 42 个玻璃浮点参数：K90 默认全清（去折射拖影）；其它 HyperOS 默认保留（“高级材质”的晕影/柔光玻璃正常显示） |
| `RenderEffect.createBlurEffect(...)` | 半径 clamp 到 `CAP` | 限制 Skia 模糊半径，由 `persist.sys.k90_noblur_radius` 控制 |
| `SurfaceControl$Transaction.setBackgroundBlurRadius / setBlurRadius / setMiGlassBlurRadius / setMiBackgroundBlurRadius` | 半径 clamp | 限制合成器背景模糊半径 |
| `View.setMiGlassBlurRadius / setMiBackgroundBlurRadius / setBgBlurRadius` | 半径 clamp | 限制 View 侧玻璃模糊半径 |
| `RenderNode.setBackgroundBlurRadius / setBlurRadius` | 半径 clamp | 限制 RenderNode 模糊半径 |
| `BackgroundBlurDrawable.setBlurRadius` | 半径 clamp | 限制背景模糊 Drawable |
| `WindowManager$LayoutParams.setBlurBehindRadius` | 半径 clamp | 限制窗口后模糊 |
| `RenderEffect.createDropShadowEffect(...)` | 参数清零 | 去掉图标 / 玻璃的投影阴影（同时作用于桌面 `com.miui.home`） |

**关键参数（系统属性，软重启 SystemUI 后生效）**

| 属性 | 说明 | 默认 |
|---|---|---|
| `persist.sys.k90_noblur_radius` | 模糊半径上限 0~200：0 = 纯玻璃/无模糊，8 = 一点磨砂，20+ = 明显模糊 | K90 = **8**；其它 HyperOS = **0**（避免玻璃+模糊叠加重影） |
| `persist.sys.k90_noblur_glass` | 1 = 保留 MiGlass 玻璃参数（高级材质），0 = 清零玻璃/去折射（去拖影） | K90 = **0**；其它 HyperOS = **1** |

属性读取在 SystemUI 加载时进行，修改后需要软重启 / 重启 SystemUI 生效。未设置时模块会自动写入当前机型的默认值。

**作用域（推荐应用）**：系统界面 `com.android.systemui`、系统框架 `android`、桌面 `com.miui.home`（桌面用于去图标投影）

---

### 二、一加 Ace 5（ColorOS）

ColorOS 的模糊不走 AOSP 的 `RenderEffect` / `BackgroundBlurDrawable` 那条链，而是 Oplus 自家的 `com.oplusos.systemui.common.blurability.ViewBlurProxy` + `BlurDrawableManager` / `com.oplus.posteffect.*`（`BlurDrawableManager` 绑定 blur 服务、`ContinuousBlurDrawable` 等 shader 绘制）。经过多轮排查，ColorOS 上最终采用**最小化 hook**（检测到 `ro.build.version.oplusrom` 后只装下面这些，然后直接 return，不装通用 clamp）：

| Hook 点 | 处理 | 作用 |
|---|---|---|
| `ViewBlurProxy.setBlurAmount` / `setContrastBlurAmount` | 浮点参数置 0 | 去掉卡片模糊；**滑块类视图**（高>宽 或 宽<屏宽 1/4，即亮度/音量滑块）跳过、保持原样，否则滑块图形会消失 |
| `ViewBlurProxy.getView()` 返回的 View（`applyOpaque`） | `setBackgroundColor(0xFF1F1F1F)`（仅对一个 proxy 一次） | 给失去模糊背景的卡片铺不透明深色背景；**面积 > 屏幕 60% 的全屏视图跳过**（否则壁纸会变全黑），竖向窄条滑块也跳过 |

- 效果：通知/控制中心卡片不透明、无模糊；亮度/音量滑块正常；游戏内控制中心透明；桌面下拉时的背景模糊保留（与磁贴/滑块共用平台模糊层，强行关掉会破坏 UI）
- 无效/会出问题的尝试（已回退，仅记录）：`ContinuousBlurDrawable.draw` 置空、`ViewBlurProxy.setBlurEnabled/getBlurEnabled` 强制 false、`WindowRootViewBlurInteractor.isBlurCurrentlySupported` 返回 false（导致开不了机）、`applyConfigToPlatformBlur` 置空（导致磁贴/滑块丢背景）、对全屏 view 涂背景（导致壁纸全黑）

---

### 三、其它说明

- 模块只对 `com.android.systemui`、`android`、`com.miui.home` 三个作用域生效；其它应用不受影响
- 所有 hook 都单独 try/catch，方法/类不存在时静默跳过，HyperOS/ColorOS 版本差异不会崩
- 固定签名（仓库内 `keystore.jks`，GitHub Actions `assembleRelease` 构建），可覆盖安装升级
- 构建：推到仓库 main 后 Actions → Build APK → 下载 Artifacts（`K90NoBlur-release-apk`）
