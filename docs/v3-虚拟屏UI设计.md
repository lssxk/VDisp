# VDisp v3 设计：CodexGo 风格虚拟屏 UI + 横屏自适应 + App 选择 + 接口开关

> 状态：设计（先文档后代码）。基于 v2（`docs/v2设计文档.md`）与 CodexGo（`docs/codexgo虚拟屏实现对比.md`）的对比结论。

## 0. 需求

1. 小窗 UI 按 CodexGo 的虚拟屏 PiP 风格重做（暗色玻璃卡片、44dp 顶栏、状态点、名称/副标题、状态胶囊、圆形图标按钮）。
2. **不要多虚拟屏**（单屏，沿用现有 daemon）。
3. **不要底部控件**（声音/大小/关闭等 dock 去掉）。
4. **自动适配横屏游戏**：虚拟屏里的游戏转横屏时，小窗自动变横屏比例并正确显示/触控。
5. **退出/收起按钮放在上方虚拟屏名称右边**（顶栏右侧的 X 按钮）。
6. 交互三态：**完全展开 → 点 X → mini 小窗 → 再点 X → 胶囊**；胶囊/小窗点击回到展开。
7. 完整版还包括上一轮需求：
   - App 内选择已安装 App 启动到虚拟屏；
   - App 内开关「暴露给 Operit 的接口（HTTP 18502）」。

## 1. 窗口三态

| 状态 | 尺寸 | 说明 |
|---|---|---|
| EXPANDED 展开 | 宽 = min(0.68×可用宽, 按纵横比能放下的最大宽)，高 = 44dp 顶栏 + 宽×纵横比 | 顶栏 + 实时画面 + 右下角缩放手柄 |
| MINI 小窗 | 宽 96dp，高 = 宽×纵横比 | 只剩实时画面（无顶栏），右上角小 X（→胶囊），底部「点此展开」提示；点画面回展开；可拖动 |
| CAPSULE 胶囊 | 104×36dp 药丸 | 状态点 + 「虚拟屏」，点按展开；可拖动 |

### 1.1 顶栏（仅 EXPANDED，44dp）

```
[● 7dp] [虚拟屏 / 1080×2400 · 实时]           [实时胶囊] [X 30dp 圆形]
```

- 状态点：7dp 圆，色 `LIVE`（存在虚拟屏时绿色）。
- 名称：「虚拟屏」12.5sp SemiBold，色 `INK`；副标题 10sp，色 `INK2`（`宽×高@dpi`）。
- 状态胶囊：「实时」10sp，色 `LIVE`，底 `LIVE_SOFT`，圆角 pill，padding 7×2dp。
- **X 按钮**：30dp 圆形，底 `CHIP_BG`，1px(stroke) `CHIP_EDGE`，X 图标 14dp；位置在顶栏右侧、名称右边。
  - 点击行为：EXPANDED → MINI；MINI → CAPSULE。
  - 内容描述：「收起」。
- 顶栏可拖动窗口（按住顶栏移动）。

### 1.2 画面区

- `TextureView`（取代 SurfaceView）显示 VirtualDisplay 输出（SurfaceTexture 的 Surface 交给 daemon）。
- 画面区圆角 14dp，底色 `WELL`（`#101216`）。
- 右下角缩放手柄：22dp 圆形，底 `GLASS` 92%，边 `GLASS_EDGE`，斜向箭头图标；拖动改宽度（保持纵横比，锚定左上角），范围 [160dp, 最大适配宽]。

### 1.3 颜色（CodexGo 暗色玻璃色板）

| 名称 | 值 | 用途 |
|---|---|---|
| GLASS | `#1E2026` | 卡片底 |
| GLASS_EDGE | `#3E434F` | 卡片描边 1dp |
| WELL | `#101216` | 画面区底 |
| CHIP_BG | `#2A2E37` | 圆按钮底 |
| CHIP_EDGE | `#454B58` | 圆按钮描边 |
| INK | `#F1F3F8` | 主文字 |
| INK2 | `#9AA3B2` | 副文字 |
| LIVE | `#34D399` | 状态点/实时胶囊 |
| LIVE_SOFT | `#2634D399` | 实时胶囊底 |

### 1.4 形态动画

状态切换时窗口 frame 用 280ms `PathInterpolator(0.22, 1, 0.36, 1)`（CodexGo 的 PipMorphEase）过渡；同时切换 chrome 可见性：
- → MINI：顶栏隐藏、画面区铺满、右上角小 X（22dp）、底部提示显示。
- → CAPSULE：画面区隐藏（TextureView GONE → SurfaceTexture 释放 → 通知 App 层 detachSurface），胶囊层显示，卡片圆角 = 高/2。
- → EXPANDED：恢复顶栏/手柄；TextureView 可见后重新 onSurfaceTextureAvailable → attachSurface 重新挂载（daemon 仅 setSurface，不重建屏）。

## 2. 横屏自适应（自动适配横屏游戏）

### 2.1 daemon：flags 阶梯（CodexGo 同款）

基础：`PUBLIC(1) | OWN_CONTENT_ONLY(8) | SUPPORTS_TOUCH(1<<6) | ROTATES_WITH_CONTENT(1<<7) | DESTROY_CONTENT_ON_REMOVAL(1<<8)`。
- 不设 `STEAL_TOP_FOCUS_DISABLED(1<<16)`（Android 15–17 上会导致横屏游戏卡 4:3，**必须省略**）。
- 阶梯（任一层失败（SecurityException/Throwable）自动降档）：
  1. `base | TRUSTED(1<<10) | OWN_DISPLAY_GROUP(1<<11) | ALWAYS_UNLOCKED(1<<12) | TOUCH_FEEDBACK_DISABLED(1<<13) | OWN_FOCUS(1<<14)`（API34+ 加 OWN_FOCUS）
  2. 去掉 OWN_FOCUS
  3. 去掉 OWN_DISPLAY_GROUP（保留 TRUSTED|ALWAYS_UNLOCKED|TOUCH_FEEDBACK_DISABLED）
  4. `base | TRUSTED`
  5. `base`（untreated fallback）
- 每层先试公开 API `DisplayManager.createVirtualDisplay(VirtualDisplayConfig)`，失败再试 `DisplayManagerGlobal` 反射。
- `VirtualDisplayConfig.Builder.setRequestedRefreshRate(原生刷新率 60..120)`（try/catch）。
- 创建后（都 try/catch，失败仅日志）：
  - `IWindowManager.setWindowingMode(displayId, 1)`（fullscreen），回退 `wm set-display-windowing-mode -d <id> 1`；
  - `IWindowManager.setDisplayImePolicy(displayId, 2)`（HIDE，虚拟屏不弹键盘/不抢主屏输入法），回退 `cmd window set-display-ime-policy <id> 2`；
  - `IWindowManager.setForcedDisplayDensityForUser(displayId, dpi, 0)`（锁定密度，防 OEM 覆盖）。
- `state` 增加 `rotation`（`Display.getRotation()` 0..3）。

### 2.2 App：旋转感知与布局

- 纵横比按逻辑尺寸：`rotation` 为 1/3 → 逻辑宽=vh、逻辑高=vw（横屏）；否则 宽=vw、高=vh。
- 旋转来源：① App 侧 `DisplayManager.DisplayListener.onDisplayChanged(displayId==vdId)` → `DisplayManager.getDisplay(vdId).getRotation()`（即时）；② 1.5s 的 state 轮询里 `state.rotation` 兜底。
- 旋转变化时：重算纵横比 → 展开态重新适配窗口（横屏时宽度尽量占满可用宽、高度=宽度×纵横比+顶栏）；mini 态重算高度；重排 TextureView 变换。
- 画面变换（TextureView.setTransform，坐标语义=默认拉伸填满视图后的视图坐标）：
  - r=0：单位矩阵。
  - r=1：`M = [0, W/H, 0; -H/W, 0, H]`
  - r=2：`M = [-1, 0, W; 0, -1, H]`
  - r=3：`M = [0, -W/H, W; H/W, 0, 0]`
  （W,H 为 TextureView 宽高；对应 CodexGo `mapBufferPointToUpright` 的逆变换）
- 触控映射：TextureView 的视图坐标（画面已正立）线性缩放到逻辑尺寸 `logicalW × logicalH` 后注入（daemon `setDisplayId` + `injectInputEvent`，InputDispatcher 使用旋转后的逻辑坐标系）。
- SurfaceTexture 默认缓冲尺寸 `setDefaultBufferSize(vw, vh)`（创建尺寸不变；旋转时 SF 把旋转后的内容侧向投影进该缓冲，由 App 侧旋转回正）。

## 3. App 内选择 App 启动到虚拟屏

- 控制台新增按钮「选择 App 启动到虚拟屏（任意 App）」→ `PackageManager.queryIntentActivities(MAIN/LAUNCHER)` 列表（按名称排序）→ 选择后 `VdClient.exec({"cmd":"launch","pkg":...})`。
- daemon `launch`：`getLaunchIntentForPackage` → `am start --display <id> -n <component>`（已有）。

## 4. 接口暴露开关（暴露给 Operit）

- 控制台新增 `Switch`：「暴露给 Operit 的接口（HTTP 18502）」，默认开，存 `SharedPreferences`。
- 切换 → `VdClient.exec({"cmd":"expose","on":true|false})`；连接 daemon 后自动重下发当前值。
- daemon：`static volatile boolean exposed = true`；`state` 返回 `exposed`；HttpApi 在非 OPTIONS 请求前检查，若关闭则返回 `403 {"ok":false,"err":"exposed disabled by app"}`。Binder/TCP 18500 不受影响（App 自身与调试脚本用）。

## 5. 验收

1. 展开态 UI 截图：顶栏（点/名称/副标题/实时胶囊/X）+ 画面 + 右下角手柄；无底部控件。
2. 点顶栏 X → mini 小窗（96dp 宽预览 + 小 X）；再点小 X → 胶囊；点胶囊 → 回展开。
3. 拖动：顶栏拖动窗口；mini/胶囊拖动；手柄缩放。
4. 启动横屏应用（游戏）→ `state.rotation` 变 1/3 → 小窗自动变横屏比例、画面正立、触控坐标正确；竖屏应用切回后恢复。
5. 控制台选 App（如计算器）→ 虚拟屏启动。
6. 关接口开关 → `curl 127.0.0.1:18502/ping` 返回 403；开 → 正常。

## 6. 实现与实测修复记录（2026-12-29）

实现过程中在真机（vivo Android 15）上暴露并修复了以下问题（均先查真实原因再改）：

1. **TextureView 画面 1:1 裁剪**：像素测量（对比虚拟屏原图与窗口截图红色下划线 bbox 均为 132px 宽、位置 (72,110)）发现画面按原始像素显示，只露出 1080×2400 的左上角。
   原因：TextureView 每次尺寸变化会把 `SurfaceTexture.defaultBufferSize` 重置为视图尺寸，SurfaceTexture 变换矩阵据此缩放。
   修法：`onSurfaceTextureSizeChanged` 里重新 `setDefaultBufferSize(vw, vh)`，默认矩阵恢复「拉伸铺满视图」。
2. **展开态纵横比失真**：stage 左右下各有 6dp 边距，原 `expandedHeight=header+w*aspect` 只给高度留 1 个边距 → 内容 317×766 而非 317×704（约 8% 竖向拉伸）。
   修法：`expandedHeight(w) = headerH + round((w-2m)*aspect) + m`；`maxExpandedWidth` 同步按 `(area.height-headerH-m)/aspect + 2m` 计算。
3. **紧凑顶栏**：窄窗口（<210dp，如物理屏横屏时 381px 宽）标题被截断。
   修法：`WindowChrome.setCompact()` 隐藏「实时」胶囊、副标题去掉 `@dpi` 后缀；在 `updateLayoutBounds()` 里按 `frame.width() < dp(210)` 调用（覆盖 `positionInitially` 与 `applyFrameRaw` 两条路径）。
4. **旋转矩阵实测修正**：r=0 identity 铺满正常，但 r=1 时画面上下颠倒 180°。
   原因：旋转后 SurfaceTexture 的缓冲区仍是 1080×2400（竖向），内容方向与 CodexGo 的 “upright = (by, W-bx)” 假设相反。
   修法：r=1 与 r=3 公式对调（r=1 用 `[0, W/H, 0; -H/W, 0, H]`，r=3 用 `[0, -W/H, W; H/W, 0, 0]`）。实测横屏游戏画面正立、触控坐标正确（点中「开始游戏」进入下一屏）。
5. **物理屏几何读取不可靠**（本机折叠屏：App 的 Activity 可能位于副屏 display 1）：
   - `displayContext.getResources().getDisplayMetrics()` 返回了副屏尺寸 682×422 → area 被压成 634×260（窗口变成 280×260）；
   - 改用 `Display.getMode()+getRotation()` 后，App 进程里 display 0 的 `getRotation()` 长期滞后（一直为 3），`WindowMetrics.getBounds()` 返回 422×682（副屏），窗口 `onConfigurationChanged` 也未触发。
   修法：**daemon 在 `state` 中附带物理屏信息**（`physRotation/physModeW/physModeH`，以及 display 1 的 `phys1*`；由 shell 身份的 daemon 读取，数值正确）；App 轮询拿到后置 `useDaemonPhys=true`，停用本地 Display 几何兜底，并用 `(rot&1)?交换:不换` 计算逻辑尺寸。
6. **物理屏方向变化时窗口回中**：`fitToDisplay()` 原来只“缩”不“放”，转回竖屏后窗口停在角落且保持 381 宽。
   修法：记录 `physOrient`，方向变化（含首次拿到 daemon 几何时）用 `defaultExpandedWidth()` 重置宽度并居中到 `area`。
7. **控制台小屏不可滚动**：副屏 682px 高时 ⑨ 按钮与接口开关被挤出屏幕。
   修法：整个 `buildUi()` 包进外层 `ScrollView`，日志框固定 `dp(140)` 高度。

### 6.1 验收结果（实测）

| # | 项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 展开态 UI（顶栏/实时胶囊/X/右下角手柄/无底部控件） | ✅ | `成品/v3/v5_portrait.png`、`v6_calc_portrait.png` |
| 2 | 三态循环：X→mini→X→胶囊→点胶囊→展开 | ✅ | `ev1_expanded.jpg`、`ev2_mini.jpg`、`ev3_capsule.jpg`；日志「小窗模式：mini/胶囊/展开」 |
| 3 | 画面铺满（TextureView 修复） | ✅ | `v4_calc_fit.png`（计算器完整显示）、`v6_calc_portrait.png` |
| 4 | 触控转发（竖屏） | ✅ | 点 AC → 虚拟屏数字清空（`v7_vd69_after_tap.jpg`）；日志 `touch ... vd=180,1401 logical=1080x2400` |
| 5 | 横屏游戏自动适配 | ✅ | 斗地主在虚拟屏旋转 → `state.rotation=1` → 窗口 1032×598 → 画面正立（`v12_land_upright.png`）、`v11_rot_fixed.png` |
| 6 | 横屏触控 | ✅ | 点「开始游戏」→ 虚拟屏进入「选择游戏」（`v13_vd73_after_tap.jpg`） |
| 7 | ⑨ 选 App 启动到虚拟屏 | ✅ | 选「ADB WiFi」→ 虚拟屏显示其主界面（`v16_picker.jpg`、`v16_picked_app.jpg`），日志「启动 ADB WiFi → Starting: ...」 |
| 8 | 接口开关 | ✅ | 关 → `/ping` 返回 403 `{"ok":false,"err":"exposed disabled by app"}`；开 → 200，`state.exposed=true` |
| 9 | 物理屏旋转（lock1/lock0）窗口自适应 | ✅ | logs：`phys geometry from daemon rot=1 -> 2400x1080` → attrs (1058,139)(381×917)；rot=0 → (189,204)(702×1630) |
| 10 | 安装流程（shell 安装需读屏点「继续安装」） | ✅ | 安装对话框在 d0/d1 都出现过；读屏点蓝色按钮（d0 竖屏 (539,2246)；d1 (211,613)）→ `inst.log` Success、`lastUpdateTime` 更新（`inst_dlg.jpg`、`dlg_d0r0.png` 等） |

### 6.2 已知限制

- 物理屏旋转后自适应有 ≤1.5s 延迟（等 daemon state 轮询）；`DisplayListener` 在 App 进程里对 display 0 不可靠，已用轮询替代。
- 首次 attach 时 App 本地几何可能读到错误方向（折叠屏），约 1 秒后由 daemon 几何自动纠正并居中。
- `Display.getRotation()` 对虚拟屏（vdId）在 App 进程内正常，继续用于虚拟屏旋转。

## 7. 控制台自己启动 daemon（Shizuku）——2026-12-30

### 7.1 背景

- daemon 需以 shell（uid 2000）运行：createVirtualDisplay（TRUSTED 等 flags）、InputManager.injectInputEvent、ShellUiAutomation（ui_dump/截图）都需要 shell 权限。
- 以前只能靠 shell 脚本（`deploy_and_start.sh`）启动；daemon 被 App 进程死亡带走（owner gone 5s auto exit）或手机重启后，**控制台所有功能都用不了**，用户要求「控制台自己能打开 daemon」。
- 设备上装有 **Stellar（roro.stellar.manager）**：它是 Shizuku 兼容服务（`stellar_server` 以 uid 2000 运行，dex 中有 `ShizukuCompat/ShizukuProvider/IShizukuService` 兼容层；Operit 的 uid 2000 终端也是 Shizuku 协议）。因此给 App 接入**标准 Shizuku API** 即可让控制台以 shell 身份启动 daemon。

### 7.2 接入（Shizuku API 13.0.0，Maven Central 下载，放 `app/libs/`）

| jar | 内容 |
|---|---|
| `shizuku-api-13.0.0.jar` | `rikka.shizuku.Shizuku`、`ShizukuRemoteProcess` 等（13.0.0 的 `newProcess` 仍是 public） |
| `shizuku-provider-13.0.0.jar` | `rikka.shizuku.ShizukuProvider`（接收服务端推送的 binder） |
| `shizuku-aidl-13.0.0.jar` | `moe.shizuku.server.*` AIDL stub（缺它会 `NoClassDefFoundError: IShizukuApplication$Stub`） |
| `shizuku-shared-13.0.0.jar` | `ShizukuApiConstants` |

Manifest（`app/AndroidManifest.xml`）：
- `<uses-permission android:name="moe.shizuku.manager.permission.API_V23" />`
- `<meta-data android:name="moe.shizuku.client.V3_SUPPORT" android:value="true" />`
- `<provider android:name="rikka.shizuku.ShizukuProvider" android:authorities="com.vdisp.app.shizuku" android:exported="true" android:multiprocess="false" android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />`

`app/build.sh`：javac classpath 与 d8 输入都加入上述 4 个 jar。

### 7.3 流程

1. App 进程启动时，Stellar 的 BinderSender 向 `content://com.vdisp.app.shizuku` 推 binder → `Shizuku` 就绪（日志「Shizuku 服务已连接（uid=2000）」）。
2. 控制台新增按钮 **「①b 启动 daemon（Shizuku · shell 身份）」**：
   - 若 daemon 已连（rehandshake 成功）→ 提示「daemon 已在运行」；
   - `Shizuku.pingBinder()` 为 false → 提示 Shizuku 服务未连接；
   - `Shizuku.checkSelfPermission()` 非 GRANTED → `Shizuku.requestPermission(0x5653)` → Stellar 弹「授权请求：要允许 VDisp 使用 shizuku 吗？（始终允许/仅此一次/拒绝）」，回调 `OnRequestPermissionResultListener` 后继续；
   - `Shizuku.newProcess(new String[]{"sh","-c",script}, null, "/data/local/tmp")` 以 uid 2000 执行：
     `[缺文件时从 /sdcard/Operit2/Operitxuniping/成品/v3 补 vdisp.dex、vdisp_start.sh]` → `nohup sh /data/local/tmp/vdisp_start.sh --w=1080 --h=2400 --dpi=480 >> /data/local/tmp/vdisp.log 2>&1 & echo $! > vdisp.pid` → 立即返回；
   - 随后 App 轮询 rehandshake（最多约 6s）→ 连上后打日志「daemon 已启动并连接」。
3. 状态区新增一行「Shizuku（用于启动 daemon）：已连接 uid=2000 权限=允许/未允许/未连接」。
4. `autostart`（`am start --ez autostart true …`）在 daemon 未连接时会**自动尝试用 Shizuku 启动一次**（`autoDaemonTried` 防重复；已授权时无弹窗）。

### 7.4 实测结果（2026-12-30）

- 首次点 ①b → Stellar 授权弹窗（`shizuku_perm1.png`）→ 点「始终允许」→ 日志
  `Shizuku 权限已允许` → `Shizuku(2000) 启动 daemon → started pid=21382` → `daemon 已启动并连接`；
  `ps`：`2000 21382 app_process /system/bin com.vdisp.Daemon --w=1080 --h=2400 --dpi=480`；
  `state`：`displayId=81 ownerAlive=true`。
- 强停 App + kill daemon 后 `am start --ez autostart true --ei display 0 --es size main`：
  `autostart: daemon 未连接 → 尝试通过 Shizuku 自动启动 daemon → Shizuku(2000) 启动 daemon → started pid=22316 → daemon Binder 已连接 → 虚拟屏 displayId=82 → 小窗显示中`（**无第二次授权弹窗**，说明「始终允许」已持久化）。
- 控制台截图：`shizuku_console1.png`（Shizuku 已连接 uid=2000 权限=未允许）、`shizuku_after_autostart.png`（权限=允许，daemon 已连接，虚拟屏 id=82，小窗显示中）。
- 注意：daemon 仍保留「owner 死 5s auto exit」；App 被杀后再打开控制台点 ①b（或 autostart）即可重新拉起。
- 若 Stellar 未运行/关闭了 Shizuku 兼容层，按钮会提示「Shizuku 服务未连接」，此时仍可按旧方式用 shell 脚本启动。

---

## 8. 外屏预设 dpi=180 保持修复（2026-12-30）

### 现象
控制台点「③b 创建虚拟屏（副屏大小 422×682）」→「④b 在物理屏 1 显示小窗」后，虚拟屏被重建为 `422×682@480`，控件明显过大（422 宽 @480dpi ≈ 140dp 宽）。

### 根因（daemon 日志实证）
- `virtual display created, displayId=84 422x682@180`（③b 创建正确）
- 随后 `virtual display created, displayId=85 422x682@480` + `attachSurface -> displayId=85 422x682@480`
- `OverlayWindow.setVirtualSize(w,h,displayId)` 只更新宽高/displayId，**不同步 `vdpi`**（仍为默认 480）；`MainActivity.attachAndShow()` / `doCreate()` 都只调 3 参版本；`TextureView` 的 `onSurfaceReady(surface, vw, vh, vdpi)` 因此传出旧 480 → `VdClient.attachSurface(…,480)` → daemon `attachSurface` 里 `display.dpi() == dpi` 不匹配（180≠480）→ `display.create()` 按 480 重建。
- 另：轮询里 `dpi != vdpi` 的判断放在 `vdpi = dpi` 赋值之后，恒为 false，纯 dpi 变化不刷新副标题。

### 修复
1. `OverlayWindow`：新增 4 参重载 `setVirtualSize(w,h,displayId,dpi)`（dpi>0 时同步 `vdpi` 并刷新副标题）；原 3 参保留转发。
2. `MainActivity.doCreate()` / `attachAndShow()`（两处）改用 4 参，传当前 `vdpi`；`create ok` 日志附带 `@dpi`。
3. `OverlayWindow` 轮询：先算 `dpiChanged` 再赋值，`changed` 条件含 `dpiChanged`，调用 `setVirtualSize(w,h,id,vdpi)`。
4. `MainActivity.runAuto()`：已有虚拟屏的比对由宽高两项改为宽高+dpi 三项（否则已有 422×682@480 时 `--es size secondary` 不会重建）。

### 实测
- 冷启动 autostart（size secondary, display 1）：`create 422x682@180 (displayId=87)` → `attachSurface -> 87 422x682@180`（无重建）→ state dpi=180。
- 按钮流程读屏实测：③b → `create ok, displayId=91 422×682@180`；④b → `attachSurface -> displayId=91 422x682@180`（displayId 不变、dpi 保持）。
- 180dpi 下计算器界面正常（`成品/v3/dpi180_ext_calc.png`）；切回 main 预设回归 `displayId=88 1080×2400@480` 正常。


## 9. daemon 打进 APK（assets）—— 去固定目录、跨设备自包含（2026-12-30）

### 需求
- 原「①b 启动 daemon（Shizuku）」脚本硬编码 `S=/sdcard/Operit2/Operitxuniping/成品/v3`，只有本机该目录存在时才能启动 daemon；换设备或删目录即失效。
- 目标：daemon（`vdisp.dex` + `vdisp_start.sh`）随 APK 分发，App 自己释放到 `/data/local/tmp` 并启动，不依赖任何 `/sdcard` 固定目录。

### 方案
1. `app/assets/vdisp_start.sh`（与 `成品/v3/vdisp_start.sh` 同一份，md5 `98ff421efbc2033e3c93e41a6873a735`）+ `app/assets/vdisp.dex`（构建时从 `daemon/build/vdisp.dex` 复制）打进 APK assets。
2. `app/build.sh`：aapt2 link 增加 `-A app/assets`；构建前复制 `daemon/build/vdisp.dex` → `app/assets/vdisp.dex`（缺 dex 直接报错退出，避免漏打包）。
3. `MainActivity.startDaemonViaShizuku()` 去掉 `/sdcard` 路径：
   - `readAsset("vdisp.dex")` / `readAsset("vdisp_start.sh")` 读 APK 内字节；
   - `Shizuku.newProcess(["sh","-c","cat > <path>.new"])` + 写 stdin（`getOutputStream()`），以 shell(uid 2000) 身份写入 `/data/local/tmp/vdisp.dex.new`、`/data/local/tmp/vdisp_start.sh.new`；
   - 再 `sh -c "mv -f .new → 正式名; chmod 755; nohup sh vdisp_start.sh --w=… --h=… --dpi=… &"`（先写 .new 再 mv，避免覆盖正在使用的旧 dex）；
   - 启动参数由写死的 `--w=1080 --h=2400 --dpi=480` 改为当前预设 `sizeW()/sizeH()/sizeDpi()`。

### 实测（2026-12-30 14:07~14:09）
- 安装新 APK：`lastUpdateTime=2026-12-30 14:07:45`。
- **删除 `/data/local/tmp/vdisp.dex` + `vdisp_start.sh` 后冷启动**（`am start --ez autostart true --ei display 1 --es size secondary`）：
  `Shizuku(2000) 启动 daemon → started pid=13227` → `daemon Binder 已连接` → `displayId=92 422x682@180` → `小窗已显示在物理屏 1` → `Surface 已交给 daemon`；
  释放出来的 `/data/local/tmp/vdisp.dex` md5 `2cf75073521124696c1904bfdb409a04`、`vdisp_start.sh` md5 `98ff421efbc2033e3c93e41a6873a735`（与 assets 一致）；`ps` 显示 `shell 13227 app_process /system/bin com.vdisp.Daemon --w=422 --h=682 --dpi=180`（参数取当前预设，不再写死 1080×2400@480）。
- **把 `成品/v3` 临时改名为 `v3_hidden_test` 模拟「无固定目录/换设备」**，同时删除 tmp 下 daemon 文件再冷启动：仍成功 `Shizuku(2000) 启动 daemon → started pid=13557` → `displayId=93 422x682@180` → 小窗显示；随后恢复目录名 `成品/v3`。
- 源码检查：`app/src` 已无 `/sdcard` 路径引用（仅注释）；APK 内 `assets/vdisp.dex`（55268B）与 `assets/vdisp_start.sh`（2004B）md5 与源文件一致。
- 新 APK md5 `329e2aebfbd9d4ad74c0263080fd0d8b`（103036 字节；后续 §10 修复后为 `2847bb399529e2b8b184b06b123feff1`）。

### 跨设备仍需注意
- 预设尺寸「主屏 1080×2400@480 / 副屏 422×682@180」与物理屏 0/1 仍是本机数值（常量在 `DaemonBridge` / `MainActivity`），换设备后可按需在控制台改；若要自动适配其他设备屏幕，需另做（daemon state 目前只带 phys 宽高，无 density）。



## 10. 「⑦ 关闭小窗」关不掉虚拟屏修复（2026-12-30）

### 现象
启动虚拟屏并启动 App 使用后，点控制台「⑦ 关闭小窗」无法关掉虚拟屏：日志打印「已关闭小窗」但小窗/虚拟屏仍在（`dumpsys display` 里 `vdisp` 仍存在、`state.displayId` 仍有效）。

### 根因（dumpsys/logcat 实证）
1. **同一 task 里出现两个 MainActivity 实例**：`dumpsys activity activities` 显示 `Task{…#278}` 有 `Hist #0`（`am start --ez autostart true` 启动，带 extras）与 `Hist #1`（从分屏启动器 `cn.pashiguoke.subscreen` 启动的 LAUNCHER intent）。每个实例在 `onCreate` 各 new 一个 `OverlayWindow`。用户点 ⑦ 的是**后启动的新实例**，它的 overlay 从未 attach（没显示），`overlay.destroy()` 只是把空壳销毁；真正显示的小窗属于旧实例，仍在屏幕上。
2. **⑦ 从未向 daemon 发 `destroy`**：原实现只有 `VdClient.detachSurface()` + `overlay.destroy()`，虚拟屏本身（displayId 93/94）一直存在，虚拟屏里的 App 也还在跑。
3. **即使 daemon 侧销毁了，App 的 statePoller 会自动重建**：实测 HTTP 发 `{"cmd":"destroy"}` → 日志 `poll state changed: 422x682 id=-1` → 1.5s 后 `id=94`（poller 的 `!hasSurface` 分支无条件 `attachSurface`，daemon 见 `cur<0` 就 `create()` 重建）。

### 修复
1. `MainActivity` 增加 `private static MainActivity sActive`：新实例 `onCreate` 时若存在旧实例，先 `old.overlay.shutdown()`、`old.finish()` 并清空 `sActive`，再把自己设为 `sActive`；`onDestroy` 只有 `sActive == this` 才清 `VdClient.setListener(null)`，避免旧实例销毁时误清掉新实例的 listener。
2. 「⑦ 关闭小窗」改为：向 daemon `exec({"cmd":"destroy"})`（销毁虚拟屏，虚拟屏里的 App 随 `FLAG_DESTROY_CONTENT_ON_REMOVAL` 退出）+ `detachSurface()` + `overlay.destroy()` + `vdId = -1`；日志「已关闭小窗（并销毁虚拟屏）」。
3. `OverlayWindow` statePoller 的补挂 Surface 条件由 `if (!hasSurface)` 改为 `if (!hasSurface && id >= 0)`：daemon 已无虚拟屏（`id=-1`）时不再自动重建。

### 实测
- 安装新 APK（lastUpdateTime `2026-12-30 14:26:22`，md5 `2847bb399529e2b8b184b06b123feff1`）。
- 冷启动 autostart（`--ei display 1 --es size secondary`）→ daemon pid=21849，`displayId=95 422x682@180`，小窗显示，`Surface 已交给 daemon`。
- 在虚拟屏启动计算器（HTTP `{"cmd":"start","component":"com.android.bbkcalculator/.Calculator"}`）→ 小窗内计算器正常显示（`close_before.png`）。
- 读屏点「⑦ 关闭小窗」→ logcat `surfaceTextureDestroyed` → `已关闭小窗（并销毁虚拟屏）`；`state` → `displayId:-1, surfaceAttached:false`；`dumpsys display | grep -c vdisp` = **0**；`dumpsys window` 无 `VDispOverlay`；`dumpsys activity` 无 `d95` 的 Calculator（虚拟屏内 App 随虚拟屏销毁退出）；截图 `close_after.png` 小窗已消失。
- 再点「④b 在物理屏 1（副屏）显示小窗」→ 重新创建 `displayId=96 422x682@180`、小窗显示正常（可重复开关）。
- 单实例：`dumpsys activity` 中 `com.vdisp.app` 的 `ActivityRecord` 只剩 1 个（`t281`），`dumpsys window` 只剩 1 个 `VDispOverlay`。
