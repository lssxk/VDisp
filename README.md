<div align="center">

# VDisp

**Android 上的自研虚拟屏：一个悬浮小窗，一个 shell 守护进程，一套可被 AI 调用的自动化接口。**

在手机里再开一块「屏幕」——把任意 App 跑在里面，用悬浮小窗实时显示和触控，
同时让你的 AI / 脚本通过本地 HTTP 接口读控件树、截图、点击、输入。

[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-green.svg)](#兼容性)
[![Language](https://img.shields.io/badge/Java-8-orange.svg)](#目录结构)

</div>

---

## 这是什么

VDisp 利用 Android 的 `VirtualDisplay` API，在**不安装任何额外模块**的情况下创建一块独立虚拟屏，
并把它直接渲染到一个可拖拽、可缩放的**悬浮小窗**里。它由三部分组成：

| 组件 | 运行身份 | 作用 |
|---|---|---|
| **daemon**（`vdisp.dex`） | shell（uid 2000），`app_process` | 创建虚拟屏、注入触控/按键、读控件树、截图；暴露 Binder + TCP + HTTP 三个接口 |
| **App**（`com.vdisp.app`） | 普通应用（可经 Shizuku 拉起 daemon） | 控制台 + 悬浮小窗 UI（三态：展开 / mini / 胶囊）+ 旋转自适应 |
| **插件**（`vdisp_bridge.toolpkg`） | Operit ToolPkg | 把 daemon 的 HTTP 接口包装成 12 个 `vd_*` 工具 |
| **dsh-go 插件**（`vdisp-dshgo/`） | dsh-go 插件（`local-vdisp`） | 同样 12 个 `vd_*` 工具 + 输入框状态条 / 「虚拟屏」面板 |

一句话：**给需要「第二块屏」的人和需要「能看能点的虚拟屏」的 AI 工具准备的。**

---

## 亮点

- **真·虚拟屏，不是投屏**：`VirtualDisplay` 独立显示，里面跑的 App 不受主屏干扰。
- **GPU 直通，零拷贝**：虚拟屏的 `Surface` 直接交给 App 的 `TextureView`，不是「抓帧→解码→重编码」的帧管线，画面 60fps 自然流畅。
- **悬浮小窗三态**：展开 → 点 X → mini 预览 → 再点 X → 胶囊；点一下又回到展开。暗色玻璃卡片风格，可拖动、可缩放、窄窗口自动紧凑；展开态顶栏有「关闭虚拟屏」按钮（一键 `quit`：销毁虚拟屏并退出 daemon）。
- **横屏自适应**：虚拟屏内游戏/视频转横屏时，小窗按纵横比重排、画面转正、触控坐标自动补偿。
- **flags 阶梯**：虚拟屏创建 flags 五级降档，遇到厂商 ROM 的 `SecurityException` 自动退一档重试；刻意不设 `STEAL_TOP_FOCUS_DISABLED`（否则 Android 15–17 横屏应用会卡 4:3）。
- **AI 友好**：shell 身份的 `UiAutomation` 直接读控件树/截图/设文字，无需用户开启无障碍服务；密码框自动脱敏。
- **三条通道**：Binder（App 双向）、TCP 18500 JSON 行（脚本）、TCP 18501 帧流（旧版兼容）、HTTP 18502（插件）；三个本机端口都要求固定 64 位 key（HTTP 用 `X-VDisp-Key` 头或 body `key`，TCP 在 JSON 里带 `key` 或连接后先发一行 key），详见 [`docs/api.md`](docs/api.md)。
- **跨设备自包含**：daemon 的 `vdisp.dex` + 启动脚本打包在 APK 的 assets 里，App 自己释放到 `/data/local/tmp` 并启动，不依赖任何外部目录。
- **可一键关闭接口**：控制台一个开关就能把 HTTP 18502 接口关闭（返回 403），Binder/TCP 不受影响。
- **不打开 App 也能显示小窗**：AI / 插件 `create` 虚拟屏后，daemon 通过 `am start` 拉起透明入口 `OverlayStarter`，由后台 `OverlayService` 挂上 Surface（无前台服务通知）——不用先开控制台。

---

## 工作原理

```
┌──────────────────────── 物理屏（display 0 / 1）─────────────────────────┐
│                                                                        │
│   ┌───────────────────────────────┐      ┌─────────────────────────┐   │
│   │  VDisp App（控制台）           │      │  悬浮小窗 OverlayWindow  │   │
│   │  ① 申请权限  ①b 启动 daemon    │      │  ┌───────────────────┐  │   │
│   │  ② ping  ③/③b 创建虚拟屏       │      │  │ TextureView        │  │   │
│   │  ④/④b 显示小窗  ⑤ 隐藏   ⑦ 关闭 │◄────►│  │ （虚拟屏的 Surface）│  │   │
│   │  ⑧ ui_dump  ⑨ 选 App 启动      │Binder│  └───────────────────┘  │   │
│   └───────────────┬───────────────┘      └─────────────────────────┘   │
│                   │  Binder 6 事务 + 调度                               │
│   ┌───────────────▼────────────────────────────────────────────────┐   │
│   │  daemon  com.vdisp.Daemon（app_process, uid 2000）              │   │
│   │  VdDisplay（VirtualDisplay + flags 阶梯）                       │   │
│   │  DisplayInput（InputManager 反射注入）                         │   │
│   │  ShellUiAutomation（UiAutomation：控件树/截图/文字）           │   │
│   │  VdServer（Binder） │ TCP 18500 │ HTTP 18502 / TCP 18501       │   │
│   └───────────────┬───────────────────────────────┬───────────────┘   │
│                   │ VirtualDisplay.setSurface     │ 自动化命令        │
│                   ▼                               ▼                    │
│   ┌─────────────────────────────┐      ┌──────────────────────────┐   │
│   │ 虚拟屏（displayId 动态）      │      │ Operit ToolPkg 插件       │   │
│   │ 里面跑任意 App（计算器/游戏…） │      │ 12 个 vd_* 工具 → HTTP    │   │
│   └─────────────────────────────┘      └──────────────────────────┘   │
└────────────────────────────────────────────────────────────────────────┘
```

更详细的链路说明见 [`docs/architecture.md`](docs/architecture.md)。

---

## 快速开始

### 1. 环境要求

- Android 11+（API 30+），已在 Android 15（vivo）真机实测。
- 一个能以 **shell（uid 2000）** 身份运行进程的入口，二选一：
  - **Shizuku 或兼容服务**（如 Stellar）：装好后在 App 里点「①b 启动 daemon」即可；
  - **adb / 任意 shell 终端**：用 `adb shell` 手动跑 daemon 启动脚本（见下）。
- 构建时需要 Android SDK 的 `android.jar`（platform 35）与 `build-tools` 的 `aapt2 / d8 / apksigner`，以及 OpenJDK。

### 2. 构建

```bash
bash daemon/build.sh    # → daemon/build/vdisp.dex
bash app/build.sh       # → app/build/vdisp-app.apk（自动把 dex + 启动脚本打进 assets）
bash plugin/build.sh    # → plugin/build/vdisp_bridge.toolpkg
# 或一步到位：
bash scripts/build_all.sh

# dsh-go 插件（可选）：同步最新 dex 后 npm 打包
cp daemon/build/vdisp.dex vdisp-dshgo/assets/vdisp.dex
(cd vdisp-dshgo && npm pack)   # → vdisp-dshgo/local-vdisp-3.2.x.tgz
```

构建脚本默认在 `~/vdisp/tc` 找工具链（`pf/android-35/android.jar`、`bt/android-14/`），
也可以自己指定：`TC=/path/to/tc bash app/build.sh`。详见 [`docs/build.md`](docs/build.md)。

### 3. 安装与运行

```bash
# 安装 App（首次也会自动生成一个 debug 签名，仅适合测试；正式发布请换自己的 keystore）
cp app/build/vdisp-app.apk /data/local/tmp/
pm install -r /data/local/tmp/vdisp-app.apk
appops set com.vdisp.app SYSTEM_ALERT_WINDOW allow

# 打开控制台
am start -n com.vdisp.app/.MainActivity
```

在控制台里：① 申请悬浮窗权限 → ①b 启动 daemon（或先 `adb shell` 手动启动）→ ③/③b 创建虚拟屏 → ④/④b 显示小窗。

用 adb 手动启动 daemon（不依赖 Shizuku）：

```bash
adb push daemon/build/vdisp.dex /data/local/tmp/vdisp.dex
adb push app/assets/vdisp_start.sh /data/local/tmp/vdisp_start.sh
adb shell chmod 755 /data/local/tmp/vdisp_start.sh
# 注意：必须 setsid 脱离 shell 会话；普通 nohup 在 android_shell（命令结束回收进程组）里 daemon 活不下来
adb shell setsid sh /data/local/tmp/vdisp_start.sh --w=1080 --h=2400 --dpi=480 \
    >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &
```

用 shell 自动给 App 开无障碍（v3.2.4 起，可选；UiAutomation 不可用时用它做中文文字输入）：

```bash
adb shell sh tools/deploy_and_start.sh a11y   # 受限设置放行 + 合并写 enabled_accessibility_services
```

> 部分 ROM（vivo/小米等）会拦截 shell 写 `enabled_accessibility_services`，此时请到 系统设置 → 无障碍 → 已下载的服务 → VDisp 无障碍输入 手动开启；
> 小米等还需在开发者选项里启用「USB 调试（安全设置）」。

插件（按需装一个或都装）：

- Operit：导入 `plugin/build/vdisp_bridge.toolpkg`；
- dsh-go：把 `vdisp-dshgo/` 拷到 dsh-go 的插件目录，再 `dsh plugin --profile web add <路径>`（见 [`vdisp-dshgo/README.md`](vdisp-dshgo/README.md)）。

### 4. 用 AI / 脚本控制

```bash
KEY=c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec

# 查询状态
curl -s -H "X-VDisp-Key: $KEY" http://127.0.0.1:18502/state

# 在虚拟屏里启动一个 App，点一下，截一张图
curl -s -H "X-VDisp-Key: $KEY" -X POST http://127.0.0.1:18502/cmd -d '{"cmd":"launch","pkg":"com.android.settings"}'
curl -s -H "X-VDisp-Key: $KEY" -X POST http://127.0.0.1:18502/cmd -d '{"cmd":"tap","x":540,"y":1200}'
curl -s -H "X-VDisp-Key: $KEY" -X POST http://127.0.0.1:18502/cmd -d '{"cmd":"screenshot","max_width":720,"quality":80}'

# 读控件树
curl -s -H "X-VDisp-Key: $KEY" -X POST http://127.0.0.1:18502/cmd -d '{"cmd":"ui_dump","max_depth":10,"max_nodes":200}'
```

完整命令表见 [`docs/api.md`](docs/api.md)。附带一个零依赖的 Python 客户端：[`tools/vd.py`](tools/vd.py)。

---

## 控制台按钮

| 按钮 | 作用 |
|---|---|
| ① 申请悬浮窗权限 | 跳转系统授权页（`SYSTEM_ALERT_WINDOW`） |
| ①b 启动 daemon（Shizuku · shell 身份） | 通过 Shizuku 以 uid 2000 释放并启动 daemon（首次会弹授权） |
| ② 探测 daemon（ping） | 检查 Binder 是否连通 |
| ③ / ③b 创建虚拟屏 | 按「主屏大小 1080×2400」或「副屏大小 422×682」创建 |
| ③c 创建虚拟屏（1.5K） | 按 1.5K 预设 1260×2100@560（比例取 OriginOS 6 默认小窗 3:5）创建 |
| ④ / ④b 显示小窗 | 在物理屏 0 / 物理屏 1（副屏）显示悬浮窗 |
| ⑤ 隐藏小窗 | 仅隐藏窗口，虚拟屏与 App 继续运行 |
| ⑥ 启动示例 App（计算器 / 系统设置） | 在虚拟屏里启动一个演示 App（优先计算器，否则系统设置） |
| ⑦ 关闭小窗 | **同时销毁虚拟屏**（虚拟屏内的 App 会退出） |
| ⑧ 查询控件树 | 打印 `ui_dump` 前 300 字 |
| ⑨ 选择 App 启动到虚拟屏 | 从已安装 App 列表中选一个启动到虚拟屏 |
| 开关：暴露给 Operit 的接口（HTTP 18502） | 开 = HTTP 可用；关 = 全部返回 403（Binder/TCP 不受影响） |

> 按钮里的尺寸（1080×2400@480、422×682@180）是默认预设，可在源码 `MainActivity` / `DaemonBridge` 里改。

---

## 目录结构

```
VDisp/
├── README.md                    本文件
├── LICENSE                      AGPL-3.0（全文）
├── THIRD_PARTY_NOTICES.md       第三方组件与许可声明
├── licenses/Apache-2.0.txt     Apache-2.0 全文（CodexGo 部分）
├── CHANGELOG.md                 版本变更记录
├── CONTRIBUTING.md              参与贡献说明
├── docs/
│   ├── architecture.md          架构与链路
│   ├── api.md                   daemon 命令 / 协议参考
│   ├── build.md                 构建与部署
│   ├── ui.md                    悬浮小窗 UI（三态 / 旋转）
│   ├── licensing.md             许可证说明与合规要点
│   └── images/overlay_calc.png  运行截图
├── shared/src/com/vdisp/ipc/    Binder 协议常量（App 与 daemon 共用）
├── daemon/src/com/vdisp/        shell 守护进程
│   ├── Daemon.java              入口 / 命令分发 / TCP+HTTP / 自动退出
│   ├── VdDisplay.java           VirtualDisplay 创建、flags 阶梯、热切 Surface
│   ├── DisplayInput.java        触控 / 按键注入（※ 衍生自 Operit2，AGPL-3.0）
│   ├── ShellUiAutomation.java   控件树 / 截图 / 文字（※ 衍生自 Operit2，AGPL-3.0）
│   ├── VdServer.java            Binder 服务（6 个事务）
│   └── HttpApi.java             127.0.0.1:18502 HTTP JSON API
├── app/                         Android App
│   ├── AndroidManifest.xml
│   ├── src/com/vdisp/app/       控制台 + 悬浮小窗 + 握手 + 客户端
│   │   ├── OverlayService.java  后台小窗服务（无通知，挂 Surface）
│   │   └── OverlayStarter.java  透明入口（shell 拉起 OverlayService）
│   ├── res/                     字符串 / 无障碍配置 / 图标（drawable/ic_launcher.png）
│   ├── assets/vdisp_start.sh    daemon 启动脚本（随 APK 分发）
│   ├── libs/                    Shizuku API 4 个 jar（MIT）
│   └── build.sh                 aapt2 + javac + d8 + apksigner
├── plugin/                      Operit ToolPkg 插件（薄工具层）
│   ├── manifest.json / main.js
│   └── packages/vdisp_tools.js  12 个 vd_* 工具
├── vdisp-dshgo/                 dsh-go 插件（local-vdisp：12 个 vd_* 工具 + 状态条/面板）
│   ├── package.json / cordis.patch.yml / lib/index.js
│   └── assets/                  vdisp.dex + vdisp_start.sh（随插件分发的 daemon 副本）
├── scripts/build_all.sh         一键构建
└── tools/
    ├── vd.py                    零依赖 Python 客户端
    └── deploy_and_start.sh      shell 部署脚本
```

---

## 兼容性

| 项 | 说明 |
|---|---|
| Android | 11（API 30）– 15（API 35） |
| 已验证机型 | vivo Android 15 折叠屏（主屏 1080×2400@480 + 副屏 422×682@180） |
| 需要的身份 | daemon 需 shell（uid 2000）；App 侧正常安装即可 |
| 依赖 | Shizuku API 13.0.0（MIT，已随仓库） |

已实测场景：三态切换、拖动/缩放、触控转发（竖屏+横屏）、`ui_dump`、`screenshot`、
`launch`/`start`、接口开关 403、外屏 180dpi、daemon 内嵌 assets 跨目录启动、⑦ 关闭小窗并销毁虚拟屏。

已知限制：

- 物理屏旋转后窗口自适应有 ≤1.5s 的轮询延迟；
- 预设尺寸（主屏 1080×2400@480 / 副屏 422×682@180）是常量，换设备需要改源码或在控制台手动创建；
- 需要设备上存在 Shizuku（或兼容服务）或能人为以 shell 身份启动 daemon；
- 需要 `SYSTEM_ALERT_WINDOW`（悬浮窗）权限；
- 部分厂商 ROM 对 `createVirtualDisplay` / `UiAutomation` 有限制，flags 阶梯会自动降档。

---

## 许可证

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布，见 [`LICENSE`](LICENSE)。

为什么是 AGPL：`DisplayInput.java` 与 `ShellUiAutomation.java` 移植自 Operit2（AGPL-3.0），
衍生产品必须沿用同一许可。**如果你需要更宽松的许可（MIT/Apache-2.0）**，可以重写这两个文件
（见 [`docs/licensing.md`](docs/licensing.md)）。

第三方组件：Shizuku API（MIT）、CodexGo（Apache-2.0：借用部分小窗常量与 flags 思路）。详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 与 [`licenses/Apache-2.0.txt`](licenses/Apache-2.0.txt)。

翻译：本仓库的文档与注释以中文为主。

---

## 免责声明

VDisp 是独立的第三方项目，与 Operit2、CodexGo / Sol Next、Shizuku 的维护者均**无官方关联**，
也未获得他们的背书。项目中提及这些名字仅用于说明代码来源或参考关系。

VDisp 需要 elevated（shell）权限才能工作，并使用 Android 的隐藏 API。请仅在自己的设备上、
遵守当地法律法规与各应用用户协议的前提下使用。作者不鼓励也不支持将其用于绕过应用安全机制、
未经授权的自动化或在未授权的设备上运行。使用风险自负。

---

## English summary

VDisp is an on-device virtual display toolkit for Android: a shell-identity daemon (uid 2000,
`app_process`) that creates a `VirtualDisplay`, injects touch/key events and reads the view tree,
plus a standalone app that shows the display in a draggable three-state overlay window and talks
to the daemon over Binder, TCP and HTTP. A thin Operit ToolPkg (and a dsh-go plugin in
`vdisp-dshgo/`) exposes the HTTP API as 12 `vd_*` AI tools. The daemon is bundled inside the APK assets, so it works on any device that can run a
process as shell (via Shizuku or adb).

Licensed under AGPL-3.0 because two daemon files are derived from Operit2 (AGPL-3.0).
See `THIRD_PARTY_NOTICES.md` for details.
