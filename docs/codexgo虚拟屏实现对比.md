# CodexGo（ai.sol.next / Sol Next）虚拟屏实现 vs VDisp v2 对比

- 日期：2026-12-28
- 材料：用户上传的 `arm64-1109-1110.snd.gz`（216MB）**全为 0（传输损坏）**，无法解析；改用设备上的实时源码快照 `/sdcard/CodexGo/codex-go-source-v0.3.8-build.1093.tar.gz`（v0.3.8 / build 1093）。
- 仓库：`chongyangzhang92-hub/codex-go`（`visit_web` 访问 GitHub 超时，未在线核对版本）。
- 源码体积：虚拟屏相关 Kotlin 约 3.3 万行（SolVirtualDisplay 4.5k、SolDualDisplayDriver 9.2k、SolMultiVirtualScreenPool 6.1k、SolBgShellService 4.9k、SolShellUiTree 0.9k、SolGpuVirtualDisplayTee 1k 等），是完整的"AI 手机"系统。VDisp v2 自研 daemon+app 合计约 4.3k 行 Java。

## 1. 总体架构对比

| 维度 | CodexGo（ai.sol.next） | VDisp v2（我们） |
|---|---|---|
| shell 进程 | `SolBgHelperMain`：`CLASSPATH=<apk> app_process /system/bin --nice-name=ai.sol.next:helper ... <pkg> <uid> <certSha256>`，uid 2000 | `Daemon`：`CLASSPATH=/data/local/tmp/vdisp.dex app_process /system/bin com.vdisp.Daemon`，uid 2000 |
| 拉起方式 | 通过 Shizuku（`SolShizukuBootstrapService` 在 uid2000 启动脚本）或无线调试配对脚本 `usb-start.sh` 拉起，**无需 PC** | Operit 的 Android system shell（builtin_1）执行 `deploy_and_start.sh`；依赖 Operit 环境（我们的目标本来就在 Operit 里） |
| 绑定/鉴权 | 助手读取 stdin 的一次性 nonce，`IActivityManager.getContentProviderExternal(authority).call("attach")` 把 Binder 交给 App；校验 APK 证书 pin + allowedUid；`onTransact` 再验 calling uid | daemon 广播 + `ContentResolver.call("com.vdisp.app.bridge")` 把 Binder 推给 App（校验 calling uid=2000），App 也可 TCP `rehandshake`；无 nonce/证书 pin |
| App↔daemon 接口 | AIDL `ISolBgShell`（40+ 方法：建屏/换 Surface/启动应用/输入/读树/节点动作/音频/保活…） | Binder `VdIpc` 6 事务（ping/attachSurface/detach/sendMotion/exec/attachOwner）+ TCP 18500 + HTTP 18502 |
| 生命周期 | 双向监听：helper 监听 App，App 也监听 helper；可重连、dormant 重投递 | `linkToDeath`：owner 死 5s 后自动退出；daemon 重启 App 自动重连/re-attach |
| 多屏 | `SolMultiVirtualScreenPool` 最多 6 个虚拟屏（手机模式） | 单虚拟屏（可外部 destroy/create 重建） |
| 音频 | `VirtualScreenAudio` / 通话音频 | 无 |

## 2. 虚拟屏创建参数（差距最大的一块）

| 项 | CodexGo | VDisp v2 |
|---|---|---|
| 尺寸/dpi 限制 | 宽高 320–4096、dpi 120–840 夹取 | 无夹取 |
| flags | 5 档阶梯：`FULL_A16` → `HYPEROS_NO_STEAL_TRUSTED` → `HYPEROS_SAFE_TRUSTED` → `MINIMAL_TRUSTED` → `UNTRUSTED_FALLBACK`；按小米/华为系调整顺序；任何 `SecurityException` 自动降档重试 | 固定一组：`PUBLIC | OWN_CONTENT_ONLY | TRUSTED(1<<10) | OWN_DISPLAY_GROUP(1<<11) | ALWAYS_UNLOCKED(1<<12) | TOUCH_FEEDBACK_DISABLED(1<<13)`（API33+）；失败回退 `DisplayManagerGlobal` 反射，无降档（注：早期本表把 1<<10..13 误标成 OWN_FOCUS/TOUCH_FEEDBACK_DISABLED/ALWAYS_UNLOCKED/STEAL_TOP_FOCUS_DISABLED，2026-12-29 已按 CodexGo 源码常量修正） |
| 额外 flags | `SUPPORTS_TOUCH | ROTATES_WITH_CONTENT | DESTROY_CONTENT_ON_REMOVAL | TRUSTED | OWN_DISPLAY_GROUP`；Android 17 加 `ALLOWS_CONTENT_MODE_SWITCH`；**刻意不加 `STEAL_TOP_FOCUS_DISABLED`**（其注释称在 Android 15–17 会让横屏游戏卡在 4:3 letterbox） | 缺 `SUPPORTS_TOUCH(1<<6) | ROTATES_WITH_CONTENT(1<<7) | DESTROY_CONTENT_ON_REMOVAL(1<<8)`；v2 本来就没设 `1<<16`(STEAL_TOP_FOCUS_DISABLED)（此前此栏误写成“设置了 1<<13=STEAL_TOP_FOCUS_DISABLED”，实为 TOUCH_FEEDBACK_DISABLED，已修正） |
| 刷新率 | `VirtualDisplayConfig.setRequestedRefreshRate(面板原生 60–144Hz)` | 未设置 |
| 创建后处理 | `setFullscreenWindowingMode(displayId)`；`setForcedDisplayDensityForUser(displayId, dpi, user)` 强制密度防 OEM 覆盖；`DISPLAY_IME_POLICY_HIDE=2`（隔离 IME，虚拟屏操作不抢主屏软键盘，WMS 反射失败回退 `cmd window set-display-ime-policy`） | 均未做 |
| 唤醒 | `IPowerManager.userActivity` 按屏保活 + `DisplayWakeLeases`；系统回调 onPaused/onResumed/onStopped 记录并恢复 | `PowerManager.newWakeLock(int,String,displayId)` 反射；无暂停/恢复回调处理 |
| 健壮性 | Liveness watchdog、Anti-Freeze 三级（唤醒+thaw → 热重绑新 ImageReader Surface → 触发重建恢复）；`replaceDisplaySurface` 热换 Surface；OEM 后台保活 | 仅 App 端 1.5s 轮询 `state` 同步尺寸/重新 attachSurface |
| 创建 API | `displayManager.createVirtualDisplay(VirtualDisplayConfig, handler, callback)`，失败/低版本再试 1 参/旧签名；API<34 用旧签名 | `createVirtualDisplay(VirtualDisplayConfig)` 公开 API 失败（本机 SecurityException）→ 反射 `DisplayManagerGlobal.createVirtualDisplay` |

> 本机验证情况：我们的 daemon 在 vivo OriginOS 上公开 API 报 `packageName must match the calling uid`，反射 `DisplayManagerGlobal` 成功，说明"flag 阶梯"对我们同样有必要（部分 flag 在部分 ROM 上会被拒）。

## 3. 画面链路

| 项 | CodexGo | VDisp v2 |
|---|---|---|
| 主显示路径 | **App 进程**创建 `ImageReader(RGBA_8888, 2–4 buffer)` 的 Surface 交给 shell 的 VirtualDisplay；持续抓帧 → `Bitmap`（可复用 staging bitmap，0 GC）→ Compose `liveFrames` 预览（360/540px，20–40fps） | **App 进程** `SurfaceView` 的 Surface 经 Binder 交给 daemon 的 `VirtualDisplay.setSurface` —— **GPU 直通零拷贝**，画面天然 60fps，App 不读帧、不回收 |
| 零拷贝优化 | `SolGpuVirtualDisplayTee`：EGL14 + SurfaceTexture(`GL_TEXTURE_EXTERNAL_OES`) 接收 System 的合成帧（VD 只渲染一次），GLES2 全屏 blit（带 0/90/180/270° 反向旋转、`Surface.setFrameRate`）到 TextureView 预览 Surface（60–120fps，0 CPU copy）；同时按需给 ImageReader 供 AI 取帧；EGL 初始化失败自动回退 ImageReader 帧环 | 不需要（SurfaceView 直接就是 VirtualDisplay 的输出 Surface） |
| AI 截图 | 从 `SolVirtualDisplay` 最新帧取 `withFullFrameSnapshot` → JPEG（编码在 App）；无 `captureDisplay` | daemon `IWindowManager.captureDisplay(displayId)` 按需实时截图（任意 display，全分辨率），JPEG 编码在 daemon |
| 旋转/尺寸 | 跟踪 `Display.getRotation()`，Bitmap 旋转校正 + 输入坐标映射；Dynamic viewport | 虚拟屏尺寸独立；SurfaceView 由 App resize 适配；触控按 SurfaceView 比例缩放映射 |
| 多屏画面 | 每屏独立 ImageReader/Tee + PiP/多屏墙 | 单屏 |

**本质差异**：CodexGo 因为要做端侧视觉/OCR/云手机投屏/录屏，必须持续拿帧，所以走"ImageReader 帧管线 + GPU Tee 预览"；我们只为"给 AI 工具看"服务，所以走"VirtualDisplay 直接输出到 App 的 SurfaceView（零拷贝）+ AI 需要时 captureDisplay 一次"——画面链路更短、CPU/耗电更省、代码量小一个数量级。

## 4. AI 读屏 / 控件树

| 项 | CodexGo | VDisp v2 |
|---|---|---|
| UiAutomation | `SolShellUiTree`：反射 `UiAutomationConnection` + `connect(FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)`，**与我们思路相同** | `ShellUiAutomation`：同样反射连接 + FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES |
| 差异 | 多屏（按 displayId 过滤 0 和虚拟屏）；HandlerThread 死掉自动重连（1.5s 节流）；还提供 TSV 树、`performNodeAction`（按节点 query 执行点击等动作）、`readFocusedInputText`（密码框不读）、`clearFocusedText`、`topPackageOnDisplay` | `windows/dumpTree/screenshot/setText`；有节点预算 truncated；`topPackageOnDisplay` 无（可用 `windows` 替代） |
| 截图 | ImageReader 最新帧（与预览同源） | `captureDisplay` 实时图 |

## 5. 触控与输入

| 项 | CodexGo | VDisp v2 |
|---|---|---|
| 触控协议 | App 端把触控归一化为**指针帧**（pointerIds/x/y 分数/states/seq，oneway `commitMultiTouchFrame`；或 3 指版 `commitTouchFrame`）；shell `DirectTouchSession` 维护多指状态机重建 MotionEvent | App 端直接转发 **MotionEvent Parcel**（`sendMotion` oneway），daemon 直接 `InputManager.injectInputEvent(ev, mode)`；前 6 次有日志 |
| 防呆 | seq 防乱序；最小 tap 脉冲 28ms（30fps 游戏防丢点）；**deadman watchdog**（长时间无新帧自动注入 CANCEL，防卡按）；owner 断连释放触点 | 无 seq/看门狗（owner 死→整个虚拟屏销毁，副作用小）；无最小 tap 脉冲 |
| 注入 | `InputManagerGlobal.injectInputEvent(event, mode[, targetUid])`，`setDisplayId`；**可定向到目标 UID**（`injectInputToUid`），避免抢焦点；支持 `injectPinch`、`injectMultiTouch`（路径时间线一次下发，少 Binder 交互）、`startLiveTouch/updateLiveTouch`（游戏摇杆会话） | `injectInputEvent(ev, mode)` + `setDisplayId`；无 targetUid；无路径/捏合接口 |
| 文字 | UiAutomation `ACTION_SET_TEXT` 优先（零抢焦点）；失败转 ASCII `KeyCharacterMap` 键盘事件 / 剪贴板直连 binder | UiAutomation `ACTION_SET_TEXT` 优先；失败回退 `input text`（仅 ASCII） |
| 按键 | 可定向 UID | 普通注入 |
| 应用启动 | `ActivityOptions.setLaunchDisplayId`（shell 身份 `startActivityAsShell`）优先；回退 `am start --display <id> --windowingMode fullscreen --activity-no-user-action --activity-exclude-from-recents`；额外支持 component/URI/Intent+extras | 仅 `am start --display <id>`（launcher intent 或 component） |

## 6. 窗口 UI

| 项 | CodexGo | VDisp v2 |
|---|---|---|
| 呈现形态 | 应用内 Compose 画布 + PiP `TextureView` 预览（`SolVirtualPhonePip`）；另有 `TYPE_APPLICATION_OVERLAY` 悬浮"交互 Dock"（`MobileTaskWindow`）作控制面板/分享/语音 | `TYPE_APPLICATION_OVERLAY` 悬浮窗（`OverlayWindow`）：`SurfaceView` 直接显示虚拟屏，官方 WindowChrome 风格 UI（圆角、grip、菜单、最小化停靠/恢复、底角缩放） |
| 拖动/缩放 | Dock 可拖动、多屏切换、停靠 | grip 拖动 + fling、底角缩放、最小化/最大化、状态栏挖孔避让（`getWindowInsets`） |

## 7. 值得借鉴到 VDisp v2 的点（按优先级）

1. **flag 阶梯 + 去掉 `STEAL_TOP_FOCUS_DISABLED`**：v2 原来固定 `TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED`（1<<10..13，本来就没设 1<<16 STEAL_TOP_FOCUS_DISABLED ——早前文档把它误记成 1<<13）；CodexGo 注释称 `1<<16 STEAL_TOP_FOCUS_DISABLED` 在 Android 15–17 会导致横屏游戏无法旋转（固定 4:3 letterbox）；同时建议补 `SUPPORTS_TOUCH | ROTATES_WITH_CONTENT | DESTROY_CONTENT_ON_REMOVAL | TRUSTED | OWN_DISPLAY_GROUP` 并做 SecurityException 降档重试（我们本机就吃过公开 API 被拒的亏）。v3 已按此实现（`VdDisplay.flagLadder`）。
2. **IME 隔离 + 全屏窗口模式 + 强制密度 + 原生刷新率**：`DISPLAY_IME_POLICY_HIDE=2`（虚拟屏不抢主屏输入法，对"在虚拟屏打开任意 App"很关键）、`setFullscreenWindowingMode`、`setForcedDisplayDensityForUser`、`setRequestedRefreshRate`。这正是接下来「App 内选应用启动到虚拟屏」会踩的坑。
3. **启动任意 App 的完整方式**：`ActivityOptions.setLaunchDisplayId`（shell 身份）优先，回退 `am start --display ... --windowingMode fullscreen --activity-no-user-action --activity-exclude-from-recents`。
4. **触控定向 UID 注入**（`injectInputEvent(event, mode, targetUid)`）+ deadman watchdog/最小 tap 脉冲（可选，等遇到手势丢点再加）。
5. **onPaused/onResumed/onStopped 回调 + 热重绑 Surface**：比纯轮询更及时（可选）。
6. **多虚拟屏池 / 任务移回主屏 / 音频**：属于后续扩展，可先不做。
7. **MediaProjection 兜底方案**（无 shell 设备）：我们依赖 Operit 的 system shell，暂不需要。

## 8. 我们保持的不变（相对优势）

- 体量小、可读：Java ~4.3k 行 vs CodexGo 虚拟屏相关 ~3.3 万行。
- 画面零拷贝直通 SurfaceView、AI 截图按需 `captureDisplay`，没有常驻帧管线开销。
- 对 Operit 的三通道接口（Binder / TCP 18500 / HTTP 18502 + 插件）是 CodexGo 没有的。
- 借用 Operit 的 system shell 拉起，不需要用户装 Shizuku 或开无线调试。
