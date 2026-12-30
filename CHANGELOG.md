# Changelog

本项目用 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

## [3.2.0] — 2026-12-30

### 新增
- **三个本机端口统一 key 鉴权**：daemon 的 `18500`（TCP ctrl）、`18501`（TCP frames）、
  `18502`（HTTP）都要求请求带固定 64 位 key（`shared/.../VdIpc.java` 中的 `API_KEY`）。
  - HTTP 18502：`X-VDisp-Key` 请求头，或 JSON body 里的 `key` 字段；不匹配返回 401。
  - TCP 18500：JSON 里的 `key` 字段；不匹配返回 `unauthorized` 并断开。
  - TCP 18501：连上后先发一行 key（原始 key 或 `{"key":"..."}`），不匹配不发帧直接断开。
  - App 的 `DaemonBridge`、`vd.py`、Operit 插件、dsh-go 插件均已同步同一个 key。
- **AI 创建虚拟屏后无需打开 App 也能显示**：daemon 在 `create` 且当前没有 Surface 时，
  给 App 发 `SHOW_OVERLAY` 广播；vivo 等 ROM 会以 `skip for auto start` 拦截后台广播自启动，
  因此进程未活时 daemon 再用 `am start` 拉起透明无界面的 `OverlayStarter`，
  由后台 `OverlayService` 创建 `OverlayWindow` 并把 Surface 挂给虚拟屏（不打开 MainActivity、无前台服务通知）。
  `destroy` 时发 `HIDE_OVERLAY` 收起小窗；新增命令 `show_overlay` / `hide_overlay`。
- **插件自动拉起 daemon**：
  - Operit 插件：`Tools.System.terminal` 以 shell 身份把 `vdisp.dex` / `vdisp_start.sh`
    部署到 `/data/local/tmp` 并 `nohup` 启动（脚本内嵌 base64，dex 从成品目录或仓库复制）。
  - dsh-go 插件（新增 `vdisp-dshgo/`）：注册 12 个 `vd_*` 工具 + 状态条 + 面板；
    daemon 未运行时尝试拉起，失败会返回 `android_shell` 工具命令提示供 AI 执行。

### 变更
- `state` 新增 `keyAuth:true`（插件据此判断 daemon 是否为新版）。
- `vd_overlay` 现在会调用 daemon 的 `show_overlay` / `hide_overlay`。
- **Operit 插件 `vd_create` 默认 1.5K**：不传 `preset` 或 `w/h/dpi` 时默认 1260×2100@560（1.5k 预设），显式传参仍可覆盖。
- 新增 `vdisp-dshgo/` 源码与 `成品/v3.2/` 交付物。

## [3.1.0] — 2026-12-30

### 修复
- **插件无法调用 daemon**（`vd_*` 工具全部报 `TypeError: ... Tools.Network ... httpPost`）：
  Operit ToolPkg API 2.0.x 的网络命名空间是 `Tools.Net`，改为 `Tools.Net.httpPost`（兼容旧名 `Tools.Network` 兜底）。
- **部分横屏应用会变回竖屏**：daemon 新增方向锁定（`orientationLockLoop`）——
  每秒读虚拟屏内栈顶 Activity 的 `requestedOrientation`，映射成旋转值后用
  `cmd window user-rotation -d <id> lock <rotation>` 把虚拟屏旋转固定到应用声明的方向；
  应用改了声明就再转一次，声明不明确（SENSOR/FULL 等）则 `free` 解除。
  `state` 新增 `orientLock`，新增命令 `orientlock`（on/off）可开关。

### 新增
- **尺寸预设 `1.5k`**：1260×2100@560（宽 1260=1.5K 屏宽，比例取 OriginOS 6 默认小窗 3:5）。
  控制台新增按钮「③c 创建虚拟屏（1.5K 1260×2100 · 小窗比例 3:5）」；
  autostart 支持 `--es size 1.5k`；插件 `vd_create` 支持 `preset`（main / secondary / 1.5k）。

### 文档
- `docs/api.md`：`state` 补 `orientLock`、命令表补 `orientlock`、`vd_create` 注明 preset。
- `README.md`：控制台按钮表补 ③c。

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
