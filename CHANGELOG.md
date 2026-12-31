# Changelog

本项目用 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

## [3.3.0] — 2026-12-31

### 界面
- **控制台重做**：顶部状态卡直接显示 daemon / 悬浮窗权限 / 虚拟屏 / 小窗 / Shizuku 状态与下一步动作；
  去掉 ①–⑨ 编号按钮，按「虚拟屏 → 内容 → 接口 → 日志」分组，主操作为黑底白字，其余为细边框按钮。
- 三种尺寸改为「主屏 / 副屏 / 1.5K」分段选择，下方显示当前预设的宽高与 dpi，再点「创建虚拟屏」。
- 日志可一键清空；新日志只在日志框内滚到底部，不再抢焦点带动外层页面滚动。
- 界面不含渐变、阴影卡片或宣传文案。

### 兼容性
- **DSH 0.3.0 适配**：`vdisp-dsh` 与 dsh-go 插件 `local-vdisp` 的 `engines.dsh` 改为
  `>=0.2.1-rc.2 <0.3.0-0 || >=0.3.0-alpha.1 <0.4.0-0`，可在 DSH 0.3.0（本机在 0.3.0-rc.2 验证）加载；
  工具注册、系统提示章节、附件返回与执行上下文接口均已对照 0.3.0 源码确认。
- 两个插件均在本机 DSH 0.3.0-rc.2 profile 中实际安装加载成功；本机 profile 保留 `local-vdisp` 3.3.0，
  避免与 `vdisp-dsh` 重复注册同名 `vd_*` 工具。
- 两个插件版本号同步 3.3.0；启动提示文案改为新控制台按钮名。

### 版本 / 发布
- 版本号统一升至 **3.3.0**（App `versionCode 9`、Operit 插件、dsh-go / DSH 插件）；成品整理到 `成品/v3.3.0/`。

## [3.2.6] — 2026-12-31

### 修复
- **`vd_text` 中文输入失败**：
  - daemon → App 的 shell 广播（`UI_SET_TEXT`、`SHOW_OVERLAY` 等）补上 `FLAG_RECEIVER_INCLUDE_BACKGROUND (0x01000000)`：
    App 在后台时不再被系统按 `Background execution not allowed` 静默丢弃
    （之前回退广播被跳过，直接落到 `input text`，中文失败）。
  - `text` 回退分支加日志：`text fallback -> accessibility broadcast ok` / `failed: <err>`；
    无障碍服务启用后 daemon 的 `text` 返回 `method:"accessibility"`（ACTION_SET_TEXT，支持中文）。
- **dex 默认使用 APK 携带的**：插件自动拉起 daemon 时改为从已安装 APK 的 `assets/vdisp.dex`、
  `assets/vdisp_start.sh` 解出（`pm path com.vdisp.app` + `unzip -p`）到 `/data/local/tmp/`，
  不再从 `/sdcard` 候选目录复制旧 dex（旧候选会覆盖修复后的 dex）。
  - Operit 插件（`vdisp_tools.js`）、dsh-go（`vdisp-dshgo`）、DSH（`vdisp-dsh`）同步。

### 文档
- 给 AI 的手册（Operit 插件描述、manifest、dsh-go / DSH system prompt）补充：
  特定情况下可直接走 HTTP 接口——`POST http://127.0.0.1:18502/cmd`（`Content-Type: application/json`），
  JSON body 必须带固定 64 位 key（或请求头 `X-VDisp-Key`），无 key 返回 401；key 已直接写进手册。
- daemon 启动流程说明同步为「启动脚本与 dex 随 APK 分发」。

### 版本 / 发布
- 版本号统一升至 **3.2.6**（App `versionCode 8`、Operit 插件、dsh-go / DSH 插件）；成品整理到 `成品/v3.2.6/`。

## [3.2.5] — 2026-12-31

### 新增
- **无障碍输入通道**：daemon 的 shell UiAutomation 不可用（被占用/连接失败）时，`text` 命令依次回退：
  UiAutomation → App 无障碍服务（`VdAccessibilityService`，ACTION_SET_TEXT，支持中文）→ `input text`（仅 ASCII）。
  - 新增 `app/src/com/vdisp/app/VdAccessibilityService.java`（`getWindowsOnAllDisplays` → `findFocus(FOCUS_INPUT)` → `ACTION_SET_TEXT`）；
  - Manifest 声明无障碍服务；daemon 经 shell 广播 `com.vdisp.app.UI_SET_TEXT` 唤醒（`VdIpc.ACTION_UI_SET_TEXT`、`VdBridgeReceiver`；`VdBridgeProvider` 的 `setText` 备用）；
  - `res/xml/accessibility_service_config.xml` 去掉 `flagRequestAccessibilityButton` —— 不再在屏幕上显示无障碍悬浮按钮；
  - `tools/deploy_and_start.sh` 新增 `a11y` 子命令：`cmd appops set <pkg> ACCESS_RESTRICTED_SETTINGS allow`
    + 合并写 `enabled_accessibility_services` + `accessibility_enabled 1`（参考 CodexGo `SolRomAdapter` 的做法；被 ROM 拦截则提示手动开启）；
    顺带把脚本里的 `nohup` 启动改成 `setsid`。

### 整理 / 发布
- 版本号统一升至 **3.2.5**（App `versionCode 7`、Operit 插件、dsh-go / DSH 插件）。
- 成品整理到 `成品/v3.2.5/`；仓库同步到项目根目录。

## [3.2.4] — 2026-12-31

### 文档 / 说明
- 插件说明新增「daemon 启动流程（固定，禁止自行探索）」：先用 `vd_state` 探测 daemon 是否在运行；
  未运行（unreachable）→ 直接执行启动脚本，不要扫描文件系统 / 遍历 `/proc` / 翻源码。
  启动脚本随 APK 分发：APK 内相对位置 `assets/vdisp_start.sh`（部署后 `/data/local/tmp/vdisp_start.sh`）；
  `setsid sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &`
  启动后等 1–2 秒重试 `vd_state`。
  Operit 插件（`vdisp_tools.js` / `manifest.json`）、dsh-go、DSH 插件说明均已同步；版本号 3.2.4。

## [3.2.3] — 2026-12-31

### 修复
- **daemon 自动拉起误判 already-running（pid 被系统复用）**：`/data/local/tmp/vdisp.pid` 会在 daemon 退出/重启手机后残留，
  旧 pid 被无关进程（如 `com.vivo.musicwidgetmix`）占用时，只看 `/proc/<pid>` 存在会误判为 daemon 在跑 →
  跳过启动 → 5 秒后 `vd_*` 报 `daemon unreachable`。
  - Operit 插件（`plugin/packages/vdisp_tools.js`）：already-running 判定改为同时校验
    `/proc/<pid>/cmdline` 是 `com.vdisp.Daemon`（不是就按过期 pid 重新启动）；
    并且 already-running 判定通过但 ping 5s 仍不通时，强制重启 daemon 一次（先按身份 kill 旧实例再启动）。
  - `tools/deploy_and_start.sh`（及成品副本）：`stop` / `status` / already-running 判断都改用 `is_daemon_pid()`
    校验 cmdline；`stop` 后删除 pid 文件。
  - dsh-go 插件 `vdisp-dshgo/`、DSH 插件 `vdisp-dsh/`：`kill $(cat vdisp.pid)` 前校验 cmdline，
    避免 pid 被复用时误杀无关进程；`trySpawnStart` 也补上按身份结束旧 daemon。
  - App「①b 启动 daemon（Shizuku）」：启动前按 cmdline 身份校验结束旧 daemon，避免端口被旧实例占用。
- 版本号统一升至 **3.2.3**（App `versionCode 5`、Operit 插件、dsh-go / DSH 插件）。

### 文档 / 说明
- 插件说明补充「手动启动 daemon 必须用 `setsid` 脱离当前 shell 会话」：
  普通 `nohup ... &` 在 android_shell（每次命令结束会回收进程组）里 daemon 会被回收、活不下来；
  `setsid sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &` 才能稳定存活。
  Operit / DSH / dsh-go 插件的说明与 hint 命令、README、docs/build.md 均已同步（launch 命令 nohup → setsid）。

## [3.2.2] — 2026-12-30

### 新增
- **小窗顶栏「关闭虚拟屏」按钮**：展开态顶栏在「实时」胶囊左侧新增关闭按钮，
  点击后摘下 Surface、向 daemon 发 `quit`（销毁虚拟屏并退出 daemon）、收起小窗。
  图标为自绘「门框 + 向右箭头」退出图标。
- **App 图标**：新增 `res/drawable/ic_launcher.png`（圆角方形，四角底图透明），
  Manifest 配置 `android:icon` / `android:roundIcon`。
- 小窗状态调整：紧凑宽度（<210dp）隐藏「实时」与关闭按钮；极窄（<120dp）隐藏副标题；
  展开态最小宽度 160dp → 100dp，最小宽度时顶栏仅剩「状态点 + 虚拟屏 + X」紧挨。
- 版本号统一升至 **3.2.2**（App `versionCode 4`）。
- **dsh-go 插件源码并入仓库**：新增 `vdisp-dshgo/`（`package.json` / `lib/index.js` / `cordis.patch.yml` /
  `assets/vdisp.dex` / `assets/vdisp_start.sh`），版本 3.2.2。

### 修复
- **控制栏启动 daemon 后点「在物理屏 0 显示小窗」出现两个小窗**：daemon 启动时用
  `am start OverlayStarter` 唤起透明入口，会让主界面短暂 `onPause`（`sForeground=false`），
  OverlayStarter 误判主界面不在前台而拉起后台 `OverlayService` 小窗，随后主界面自己再显示
  小窗就会叠加。现在 `isForegroundActive()` 增加 800ms 宽限（透明入口短暂盖住仍视为前台）。
- **控制栏「启动 daemon」不再自动拉起小窗**：daemon 新增 `--no-overlay` 启动参数，
  App 通过 Shizuku 启动 daemon 时带上它，启动时只建虚拟屏、不自动显示小窗；
  其他渠道（插件/脚本）启动 daemon 仍保持默认自动显示小窗。
- **AI 拉起后台小窗后再点「在物理屏 0 显示小窗」出现两个小窗**：`OverlayService.shutdownIfRunning()`
  只在 `MainActivity.onCreate()` 调用，App 进程还活着时回到界面只走 `onResume()`，后台小窗没收掉。
  现在 `onResume()` 与 `doShowOverlay()` 也会收掉后台小窗；并在 `OverlayService.onStartCommand`
  重置 `destroyed`，确保被收起后仍可再次由 AI 拉起。

## [3.2.1] — 2026-12-30

### 修复
- **不打开 App 时小窗不显示**：`requestOverlayShow()` 原先只在 `!ownerAlive` 时才用
  `am start` 拉起透明 `OverlayStarter`；App 进程在后台活着（owner 存活）但没有 Surface 时
  只走广播，又会被 vivo 等 ROM 拦截，小窗永远不出现。
  现在只要当前没有 Surface 就走 `am start` 唤醒。
- daemon 启动时的初始 `create` 也会调用 `requestOverlayShow()`（之前只有 `create` /
  `show_overlay` 命令会），daemon 一启动小窗就自动出来。
- **虚拟屏启动应用落到物理屏**：`launch` / `start` 的 `am start` 增加
  `-f 0x18000000`（NEW_TASK|MULTIPLE_TASK），App 已在别的屏运行时也强制在虚拟屏新开任务
  （此前只把 intent 交给旧实例，"delivered to currently running top-most instance"）。
- **主界面显示「未连接 / 未创建」**：`MainActivity.onResume()` 在 `VdClient` 已连接时
  主动同步 `connected` 与 `state`（监听器是后加的，不会再次收到连接回调）。
- `OverlayStarter` 在主界面处于前台时直接结束，避免和主界面的小窗重复。
- 版本号全部统一为 **3.2.1**：App `versionName`（`versionCode 3`）、
  Operit 插件、dsh-go 插件（`package.json` 与 tgz 文件名）。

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
