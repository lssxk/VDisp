# Changelog

本项目用 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

## [3.0.0] — 2026-12-30

首个开源版本（即内部 v3 的最终形态）。

### 新增
- **悬浮小窗三态 UI**：展开 → mini → 胶囊（280ms 过渡）；暗色玻璃卡片；可拖动/缩放；窄窗口自动紧凑。
- **横屏自适应**：虚拟屏旋转时小窗按逻辑纵横比重排，`TextureView` 矩阵转正画面，触控坐标补偿。
- **flags 阶梯**：虚拟屏创建 flags 五级降档（遇 SecurityException 自动退档）；
  不设 `STEAL_TOP_FOCUS_DISABLED`（避免 Android 15–17 横屏应用卡在 4:3）。
  创建后设置原生刷新率、fullscreen 窗口模式、IME HIDE、锁定密度。
- **App 选择**：控制台可直接从已安装 App 列表选一个启动到虚拟屏。
- **接口开关**：控制台 Switch 控制 HTTP 18502 是否暴露（关 → 403）。
- **Shizuku 支持**：接入 Shizuku API 13.0.0（MIT），控制台可自己以 shell 身份启动 daemon；
  `autostart` 也会自动尝试。
- **daemon 打进 APK assets**：App 释放 `vdisp.dex` + `vdisp_start.sh` 到 `/data/local/tmp` 并启动，
  不再依赖任何 `/sdcard` 固定目录，换设备可用。
- **Python 客户端 `tools/vd.py`** 与 `tools/deploy_and_start.sh`。

### 修复
- `TextureView` 尺寸变化后 `defaultBufferSize` 被重置导致的画面 1:1 裁剪（在 `onSurfaceTextureSizeChanged` 重新设置）。
- 展开态纵横比失真（边距计算）。
- 外屏预设 dpi=180 在 attach 时被旧 dpi 覆盖而重建（`setVirtualSize` 4 参重载同步 vdpi）。
- **⑦ 关闭小窗关不掉虚拟屏**（三处）：同一 task 两个 MainActivity 实例各建一个 OverlayWindow → 加 `sActive` 单实例接管；
  ⑦ 从未向 daemon 发 `destroy` → 现在发 `{"cmd":"destroy"}`；
  statePoller 的 `!hasSurface` 会自动重建虚拟屏 → 改为 `!hasSurface && id >= 0`。
- 物理屏几何在折叠屏上读取不可靠 → 改用 daemon `state` 返回的物理屏信息。
- 控制台小屏不可滚动 → 外层包 `ScrollView`。

### 许可说明更正
- 明确了 CodexGo（Apache-2.0）的借用范围：部分小窗常量（玻璃色板、44dp 顶栏、96dp mini、
  280ms + cubic-bezier(0.22,1,0.36,1)）与 flags 阶梯思路；未复制源码。
  附 `licenses/Apache-2.0.txt` 并在三个源文件头标注出处。

### 已知限制
- 物理屏旋转后自适应 ≤1.5s 延迟（轮询）；
- 预设尺寸（1080×2400@480 / 422×682@180）为常量；
- 需 Shizuku/兼容服务或 adb 才能起 daemon（shell 身份）。

## [2.0.0] — 2026-12-28（内部）

- Binder 握手 + `linkToDeath` 自动退出；GPU 直通 `SurfaceView`（零拷贝）；
  `ShellUiAutomation` 读控件树 / `captureDisplay` 截图；逐事件触控；TCP 18500 + HTTP 18502；
  Operit ToolPkg 插件 12 个 `vd_*` 工具。

## [0.1.0] — 2026-12-25（内部）

- 最初的 M1~M3：daemon + ImageReader 抓帧 + TCP JSON 协议 + 缩略验证。
