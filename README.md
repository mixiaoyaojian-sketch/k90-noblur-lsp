# K90 透明系统界面（LSPosed 模块）

效果：hook 系统界面（com.android.systemui）进程里的模糊渲染入口，把模糊半径强制设 0，
控制中心/通知栏不再有毛玻璃模糊（透明化），游戏里下拉不再掉 GPU 帧。

## 原理
HyperOS 4 的模糊是 SystemUI 进程内渲染的（设置层的 disable_window_blurs /
bionic_material_supported 已实测压不住）。本模块 hook 4 个入口，均在 com.android.systemui 作用域内：
1. RenderEffect.createBlurEffect —— 半径 0
2. SurfaceControl.Transaction.setBackgroundBlurRadius —— 0
3. BackgroundBlurDrawable.setBlurRadius —— 0
4. WindowManager.LayoutParams.setBlurBehindRadius —— 0
每项独立 try/catch，互不影响。

## 编译（GitHub Actions，全程不用电脑）
1. 在 GitHub 新建仓库（如 k90-noblur-lsp），把本目录所有文件上传（网页 Add file→Upload files 即可，注意保留目录结构；.github 目录也要传）。
2. 仓库 → Actions → “Build APK” → Run workflow；等 3~5 分钟。
3. 在该次运行的 Artifacts 里下载 `K90NoBlur-debug-apk`，解压得到 app-debug.apk。
（或者本地有 Android Studio / gradle + JDK17 + Android SDK 也可以直接 `gradle assembleDebug`）

## 安装（手机端）

> 作用域：**必须同时勾选 系统界面 (com.android.systemui) 和 系统框架 (android)**，改完用 k90-shade-fix 的「软重启(保root)」生效（临时root 不能硬重启）。
1. 安装 app-debug.apk
2. LSPosed 管理器 → 模块 → 启用「K90 透明系统界面」→ 作用域勾选 **系统界面 (com.android.systemui)**
3. 软重启/重启 SystemUI（可用 k90-shade-fix 模块 WebUI 的「软重启(保root)」按钮）
4. 拉下控制中心验证：毛玻璃模糊应消失

## 日志
LSPosed 日志里过滤 TAG `K90NoBlur`，能看到各项 hook 是否安装成功。

## 一加 Ace 5 / ColorOS 兼容（v1.6）

同一 APK 通用：LSPosed 作用域同样勾 **系统界面 + 系统框架**。
- 通用 AOSP 层 hook（RenderEffect / BackgroundBlurDrawable / SurfaceControl / LayoutParams / RenderNode 半径 clamp）在 ColorOS 上同样生效
- 检测到 ColorOS/OxygenOS（ro.build.version.oplusrom）时，模块会在 SystemUI 加载时尝试写入 `debug.systemui.gaussblur_level=3`（ColorOS 纯色无模糊档，参考 matte / NukeColoros 方案）；若因权限写不进，用 root 直接执行：
  ```sh
  setprop debug.systemui.gaussblur_level 3
  pkill -f com.android.systemui   # 或软重启
  ```
- 若想保留玻璃感，同样可用 `persist.sys.k90_noblur_radius` 调模糊半径档位（默认 0）
