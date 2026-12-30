# 架构与链路

## 1. 三个进程/组件

```
┌────────────────────────────── Android 系统 ──────────────────────────────┐
│  system_server                                                           │
│    ├─ DisplayManagerService   ← createVirtualDisplay（shell 身份）        │
│    ├─ InputManagerService     ← injectInputEvent(displayId)              │
│    ├─ WindowManagerService    ← captureDisplay / setWindowingMode / IME  │
│    └─ AccessibilityManager    ← UiAutomation（shell 身份）               │
└───────────────▲───────────────────────────────▲────────────────────────┘
                │                               │
┌───────────────┴─────────────┐   Binder   ┌───┴──────────────────────────┐
│ daemon（uid 2000, app_process）│◄──────────►│ App（com.vdisp.app）          │
│  Daemon / VdDisplay          │ 6 个事务   │  MainActivity / OverlayWindow │
│  DisplayInput / ShellUiAutomation│          │  VdClient / WindowChrome      │
│  VdServer / HttpApi          │           │  VdBridgeProvider/Receiver    │
└───┬───────────────┬──────────┘           └───────────────▲──────────────┘
    │ TCP 18500      │ HTTP 18502                          │ ContentProvider.call
    │ JSON line      │ JSON POST /cmd                      │ 或 广播
    ▼                ▼                                      │
  vd.py / 脚本    Operit ToolPkg / dsh-go 插件（12 个 vd_* 工具）━━┘（握手，仅推送 Binder）
```

- **daemon** 以 shell（uid 2000）身份通过 `app_process` 运行，拥有创建 `VirtualDisplay`、
  `injectInputEvent`、`UiAutomation` 等需要的权限。它**不是安装的 App**，是一个 dex。
- **App** 是普通安装的应用：控制台 + 悬浮小窗 + Binder 客户端。
- **插件** 是一层薄封装，把 daemon 的 HTTP 接口包装成 12 个 `vd_*` 工具；
  Operit 版在 `plugin/`，dsh-go 版在 `vdisp-dshgo/`（另带输入框状态条与「虚拟屏」面板）。

## 2. 画面链路（GPU 直通，零拷贝）

```
App: TextureView.onSurfaceTextureAvailable
  → new Surface(surfaceTexture)
  → VdClient.attachSurface(surface, w, h, dpi)   （Binder TX_ATTACH_SURFACE）
  → daemon: VdDisplay.setSurface(surface) 或 create(…, surface)
  → VirtualDisplay 直接把合成帧写进这个 Surface
  → TextureView 显示
```

App 进程**不读帧**，没有 JPEG 编解码、没有中间缓冲；画面天然 60fps。
AI 需要图时再按需 `screenshot`。

`attachSurface` 逻辑：

```java
int cur = display.displayId();
boolean sizeMatches = cur >= 0 && display.width()==w && display.height()==h && display.dpi()==dpi;
if (sizeMatches) display.setSurface(surface);   // 热切换，不重建
else              display.create(w, h, dpi, name, surface);
```

## 3. 触控链路

- **用户触控小窗**：App `TextureView` 的 `MotionEvent` → 按视图坐标映射到虚拟屏逻辑坐标 →
  `VdClient.sendMotion(ev)`（Binder oneway，Parcel 重建）→ daemon `input.send(ev, displayId)`。
- **AI/脚本触控**：`tap/longpress/swipe/key` → daemon `DisplayInput` → `InputManager.injectInputEvent`。
- 两者最终都走 `InputEvent.setDisplayId(displayId)` + `injectInputEvent(event, 0)`。

## 4. 读屏链路

- **`ui_dump`**：shell 身份的 `UiAutomation`（反射 `UiAutomationConnection` 连接，
  `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`）→ `getWindowsOnAllDisplays()` 按 `displayId` 过滤
  → 递归导出节点树（`max_depth` / `max_nodes` 截断；密码框 `text` 置空）。
- **`screenshot`**：API 34+ 用 `IWindowManager.captureDisplay(displayId)`；低版本回退
  `mirrorDisplay` + Surface 截取。结果编码为 JPEG（可设 `max_width` / `quality`）。
- **`text`**：优先 `UiAutomation` 的 `ACTION_SET_TEXT`（任意 Unicode），失败回退 `input text`（ASCII）。

## 5. Binder 协议（`shared/src/com/vdisp/ipc/VdIpc.java`）

手写 Parcel 协议（不用 aidl 工具）：

| 事务 | 签名 | 说明 |
|---|---|---|
| `TX_PING = 1` | `→ int displayId` | 探活 |
| `TX_ATTACH_SURFACE = 2` | `in Surface, int w, int h, int dpi → int displayId` | 挂载/热切换 |
| `TX_DETACH_SURFACE = 3` | `→ int displayId` | 摘掉 Surface，保留虚拟屏 |
| `TX_SEND_MOTION = 4` | `in MotionEvent`（oneway） | 逐事件触控 |
| `TX_EXEC = 5` | `in String json → out String json` | 统一命令入口 |
| `TX_ATTACH_OWNER = 6` | `in IBinder token` | `linkToDeath`，App 死则 daemon 自动退出 |

**握手**：App 无法主动连 daemon 的 Binder，所以 daemon 启动后反复把 `VdServer` 推给 App：

1. 广播 `com.vdisp.app.VD_SERVER_READY`（`IActivityManager.broadcastIntent`，带 endpoint Bundle）；
2. 同时 `ContentResolver.call("content://com.vdisp.app.bridge", "endpoint", …)`（备用）。

App 的 `VdBridgeReceiver` 要求发送方持有 `DUMP` 权限（即 shell/system）；
`VdBridgeProvider.call` 校验 `Binder.getCallingUid() == 2000`。
App 重启后可 TCP 发 `{"cmd":"rehandshake"}` 让 daemon 再推一次。

## 6. 自动退出

- App 传一个 `Binder` token（`TX_ATTACH_OWNER`），daemon `linkToDeath`；
- App 进程死亡 → `ownerAlive=false`，`autoExitWatcher` 每 500ms 检查，超过 `--auto-exit=5000`（默认 5s）
  → 销毁虚拟屏 + `System.exit(0)`；
- `--auto-exit=0` 可关闭自动退出。

## 7. 三条入口共用 `exec(json)`

| 入口 | 绑定 | 用途 |
|---|---|---|
| Binder `TX_EXEC` | App 进程 | 控制台按钮、小窗逻辑 |
| TCP `127.0.0.1:18500`（行 JSON） | 本机 `vd.py` / 脚本 | 兼容 v0.1 |
| HTTP `127.0.0.1:18502`（`POST /cmd`） | Operit 插件 / 任意本机客户端 | AI 工具 |

全部只监听 `127.0.0.1`。HTTP 侧受 App 控制台开关（`expose`）控制，关闭后非 OPTIONS 请求一律 403。

## 8. 虚拟屏 flags 阶梯（`VdDisplay.flagLadder`）

基础 flags：`PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH(1<<6) | ROTATES_WITH_CONTENT(1<<7) | DESTROY_CONTENT_ON_REMOVAL(1<<8)`。

五级，从全量开始，任一 `SecurityException`/`Throwable` 自动降一档：

1. `base | TRUSTED(1<<10) | TOUCH_FEEDBACK_DISABLED(1<<13) | ALWAYS_UNLOCKED(1<<12)` + `OWN_DISPLAY_GROUP(1<<11)`（API 33+）+ `OWN_FOCUS(1<<14)`（API 34+）
2. 去掉 `OWN_FOCUS`
3. 去掉 `OWN_DISPLAY_GROUP`
4. `base | TRUSTED`
5. `base`（untreated fallback）

> **刻意不设** `STEAL_TOP_FOCUS_DISABLED(1<<16)`：在 Android 15–17 上会让横屏应用/游戏卡在 4:3 letterbox，无法旋转。

每级先试公开 API `DisplayManager.createVirtualDisplay(VirtualDisplayConfig)`，失败再试
`DisplayManagerGlobal` 反射。创建成功后（都包 try/catch，失败仅记日志）：

- `setRequestedRefreshRate(原生刷新率 60..120)`
- `setWindowingMode(displayId, 1)`（fullscreen）
- `setDisplayImePolicy(displayId, 2)`（HIDE，虚拟屏不抢主屏输入法）
- `setForcedDisplayDensityForUser(displayId, dpi, 0)`（锁定密度防 OEM 覆盖）

## 9. 为什么这么多「反射」

`VirtualDisplay`、`injectInputEvent`、`UiAutomation`、`captureDisplay`、`setDisplayImePolicy` 等
在 Android 上不是公开 SDK，但在 shell 身份（uid 2000）下可用。daemon 在启动时调用
`VMRuntime.setHiddenApiExemptions({"L"})` 解除 hidden API 限制。

所有这些 API 在不同厂商 ROM 上可能表现不同；这就是 flags 阶梯与各种 try/catch 回退存在的原因。
