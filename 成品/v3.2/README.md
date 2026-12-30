# VDisp v3.2.2（2026-12-30）

## 文件

| 文件 | 说明 |
|---|---|
| `vdisp-app.apk` | VDisp App v3.2.2（versionCode 4；含后台小窗服务 `OverlayService`、透明唤醒入口 `OverlayStarter`、App 图标、小窗顶栏「关闭虚拟屏」按钮） |
| `vdisp.dex` | daemon（三端口 key 鉴权、`keyAuth:true`、create 自动唤起后台小窗、`--no-overlay`、show_overlay/hide_overlay） |
| `vdisp_start.sh` | daemon 启动脚本 |
| `vdisp_bridge.toolpkg` | Operit 插件 v3.2.2（12 个 `vd_*` 工具，带 key，自动拉起 daemon；`vd_create` 默认 1.5K 1260×2100@560） |
| `local-vdisp-3.2.2.tgz` | dsh-go 插件成品包（npm pack 产物，源码在仓库 `vdisp-dshgo/`，含检查通过的清单/工具/面板/状态条） |
| `vd.py` | 命令行客户端（已适配三端口 key） |
| `deploy_and_start.sh` | shell 部署脚本（部署 dex/启动脚本到 `/data/local/tmp` 并拉起） |

## 固定 key（App / daemon / 两个插件一致）

```
c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec
```

- HTTP 18502：请求头 `X-VDisp-Key` 或 JSON body 的 `key` 字段；不匹配 401。
- TCP 18500：JSON 里的 `key`；不匹配返回 unauthorized 并断开。
- TCP 18501：连上后先发一行 key；不匹配不发帧直接断开。

## 本次改动要点（3.2.2）

1. **小窗顶栏「关闭虚拟屏」按钮**：展开态顶栏「实时」胶囊左侧新增关闭按钮（自绘「门框 + 向右箭头」），
   点击后 `detachSurface()` + 向 daemon 发 `quit`（销毁虚拟屏并退出 daemon）+ 收起小窗；
   主界面与后台 `OverlayService` 两种路径行为一致。
2. **App 图标**：新增 `res/drawable/ic_launcher.png`（圆角方形、四角透明），Manifest 配 `icon` / `roundIcon`。
3. **小窗宽度规则**：宽 <210dp 隐藏「实时」与关闭按钮；宽 <120dp 再隐藏副标题；展开态最小宽度 160dp → 100dp。
4. **修复：控制栏启动 daemon 后点「在物理屏 0 显示小窗」出现两个小窗** ——
   `OverlayStarter` 在主界面短暂 `onPause` 时误判前台状态；`isForegroundActive()` 增加 800ms 宽限。
5. **控制栏「启动 daemon」不再自动拉起小窗** —— daemon 新增 `--no-overlay` 启动参数，
   App 通过 Shizuku 启动 daemon 时带上它（只建虚拟屏、不自动显示小窗，小窗由主界面自己显示）；
   其他渠道（插件/脚本）启动 daemon 仍保持默认自动显示小窗。
6. **修复：AI 拉起后台小窗后再点「在物理屏 0 显示小窗」出现两个小窗** ——
   `MainActivity.onResume()` / `doShowOverlay()` 也会收掉后台小窗；`OverlayService.onStartCommand` 重置 `destroyed`，
   收起后仍可再次由 AI 拉起。
7. **版本号统一升至 3.2.2**：App `versionCode 4`、Operit 插件 3.2.2、dsh-go 插件（`package.json` 与 tgz 文件名）。

### 3.2.1 修复（同样包含在本版中）

- **不打开 App 时小窗不显示**：`requestOverlayShow()` 只要当前没有 Surface 就 `am start` 拉起透明 `OverlayStarter`
  （此前 `ownerAlive=true` 无 Surface 时只走广播，被 vivo 等 ROM 拦截）；daemon 启动时初始 `create` 也会调用。
- **虚拟屏启动应用落到物理屏**：`launch` / `start` 的 `am start` 增加 `-f 0x18000000`（NEW_TASK|MULTIPLE_TASK）。
- **主界面显示「未连接 / 未创建」**：`MainActivity.onResume()` 在 `VdClient` 已连接时主动同步 `connected` 与 `state`。
- `OverlayStarter` 在主界面处于前台时直接结束，避免和主界面的小窗重复。

### 3.2.0 基线

- **AI 创建虚拟屏后不需要打开 App**：daemon 的 `create` 在没有 Surface 时会通知 App 后台显示悬浮小窗；
  vivo 等 ROM 会拦截后台广播自启动，所以进程未活时 daemon 会用 `am start` 拉起透明无界面的 `OverlayStarter`，
  由 `OverlayService` 显示小窗并挂 Surface（不打开 MainActivity、无前台服务通知）。
- **三个端口全部加 key 鉴权**（固定 64 位 key，非动态）。
- **两个插件都带自动拉起 daemon**：
  - Operit 插件用 `Tools.System.terminal`（shell 身份）部署 dex/脚本到 `/data/local/tmp` 并启动；
  - dsh-go 插件先尝试拉起，失败时返回 `android_shell` 工具命令提示（AI 可直接调用该工具执行，一次确认）。
- **dsh-go 插件**：注册全部 12 个 `vd_*` 工具给 AI，另有输入框上方状态条和「虚拟屏」面板；
  自带检查器 `check.mjs --load` 全部通过。

## 安装

### App + daemon

- 覆盖安装 APK：`pm install -r vdisp-app.apk`（与旧版同一 debug 签名）。
- daemon 一般不用手动部署：Operit / dsh-go 插件会在 daemon 未运行时自动部署并拉起。
  手动方式：把 `vdisp.dex`、`vdisp_start.sh` 放到 `/data/local/tmp/`，执行
  `sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp`。

### Operit 插件

导入 `vdisp_bridge.toolpkg`（版本 3.2.2）。

### dsh-go 插件

源码目录：仓库 `vdisp-dshgo/`。安装到本机引擎：

```sh
P="${DSH_HOME:-$HOME/.dsh}/dsh-go/plugins/local-vdisp"
mkdir -p "$(dirname "$P")"
cp -r vdisp-dshgo "$P"
dsh plugin --profile web add "$P"
```

也可以直接使用成品包 `local-vdisp-3.2.2.tgz`：解压出 `package/` 目录后移动到插件目录再 `add`：

```sh
tar xzf local-vdisp-3.2.2.tgz -C "$(dirname "$P")"
mv "$(dirname "$P")/package" "$P"
dsh plugin --profile web add "$P"
```

## 实测记录（本机）

- 18502 无 key → `401 unauthorized`；带 header key / body key → `200 ok`。
- 18500 无 key → `unauthorized`；带 key → `{"ok":true,"displayId":...,"v":2}`。
- 18501 无 key → 断开无帧；带 key → 收到 JPEG 帧（16KB）。
- `am force-stop com.vdisp.app`（从未打开 App）后 HTTP 调 `create`：
  约 0.7 秒内 `surfaceAttached=true`、`ownerAlive=true`。
- daemon 重启后不打开 App：`displayId=38, surfaceAttached=true` 小窗自动出现；
  `vd.py launch com.ss.android.ugc.aweme` 后抖音在虚拟屏小窗中运行（1260×2100@560）。
- 无 VDisp 主界面任务在前台（透明入口立即结束），只有 `VDispOverlay` 悬浮窗。
- `launch com.android.settings` 后 `ui_dump` 返回 1 个窗口 + 控件树，`screenshot` 返回 15KB JPEG。
- Operit 插件 `vd_state`/`vd_ui_dump`/`vd_overlay(show)` 带 key 正常。
- dsh-go 插件检查器通过（3.2.2）；假宿主调用 `vd_state`、`vd_screenshot` 正常（截图保存到工作区）。
