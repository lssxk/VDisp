# vdisp-dsh（DSH 虚拟屏插件）

> 版本 3.3.0，与 VDisp App / daemon / Operit 插件版本号同步。
> 支持 DSH 0.2.x / 0.3.x（`engines.dsh` 包含 `>=0.3.0-alpha.1 <0.4.0-0`）。

给 **DSH（DeepSeek Harness）** 的 AI 注册 VDisp 虚拟屏工具，功能与 Operit 插件、dsh-go 插件（`local-vdisp`）一致。源码在 `vdisp-dsh/`，是一个标准 Cordis Host bundle（无 Client 代码）。

## 工具（12 个）

| 工具 | 作用 |
|---|---|
| `vd_create` | 创建/重建虚拟屏（preset：main 1080×2400@480 / secondary 422×682@180 / 1.5k 1260×2100@560，或 w/h/dpi） |
| `vd_state` | 查询虚拟屏状态（displayId、宽高、dpi、Surface、旋转等） |
| `vd_destroy` | 销毁虚拟屏（daemon 保留） |
| `vd_tap` / `vd_longpress` / `vd_swipe` | 虚拟屏逻辑像素坐标下的点击、长按、滑动 |
| `vd_text` / `vd_key` | 向虚拟屏焦点输入框写入文字 / 发送按键 |
| `vd_launch` | 在虚拟屏中启动指定包名的应用 |
| `vd_ui_dump` | 读取虚拟屏当前窗口的控件树（shell 身份 UiAutomation，无需无障碍） |
| `vd_screenshot` | 截取虚拟屏 JPEG：保存到工作区并把图片直接附在工具结果里 |
| `vd_overlay` | 显示 / 收起物理屏上的 VDisp 悬浮小窗 |

- 请求走 daemon HTTP：`POST http://127.0.0.1:18502/cmd`，固定 key（`X-VDisp-Key` 请求头 + body `key`），与 App / Operit / dsh-go 插件一致。
- daemon 未运行时，工具会先自动尝试拉起（本机 shell → DSHA 设备 shell），再轮询等待；仍失败时返回当前环境可执行的启动说明，不假设存在 `android_shell` 工具。
- 截图通过 DSH 的 `attachments` 服务把 JPEG 作为 image block 直接返回；模型即可看图，`savedPath` 仍可交给 `read_image` 或用户打开。

## 与 Operit / dsh-go 成品插件的关系

| | Operit ToolPkg | dsh-go 插件 `local-vdisp` | 本插件 `vdisp-dsh` |
|---|---|---|---|
| 工具 | 12 个 `vd_*`（HTTP + key） | 12 个 `vd_*` + 状态条/面板 | 12 个 `vd_*` + 系统提示小节 |
| 截图 | 返回 JPEG base64 | 保存到工作区返回 `savedPath` | 保存到工作区 + 直接返回图片 |
| daemon 拉起 | `Tools.System.terminal` 自动部署启动 | 先尝试 shell，失败给 `android_shell` 命令 | 本机 shell / DSHA 设备 shell；失败给启动说明 |

## 安装现状（本机 profile `web`）

- `vdisp-dsh` bundle 已安装并启用（`link:/sdcard/Qperit2/Operitxuniping/vdisp-dsh`），`vd_*` 工具与系统提示小节已在本会话生效。
- 原 `local-vdisp` bundle **已停用但保留依赖与源码**（`/root/.dsh/plugin-src/local-vdisp`），避免与 `vdisp-dsh` 重复注册同名 `vd_*` 工具；dsh-go 侧继续使用 `vdisp-dshgo/` 成品插件。
- 安装时 pnpm 需要重新解析 profile 里既有的 `dsh-purge-community`（GitHub tarball）依赖，网络不通会失败；本次用本机已装副本临时打包完成安装，随后已把 `package.json` 与 `pnpm-lock.yaml` 中的 purge 依赖恢复为原 GitHub 地址（仅新增 `vdisp-dsh` 的 link 条目）。

## 安装步骤（换机/重装）

源码目录：`/sdcard/Qperit2/Operitxuniping/vdisp-dsh`

方式一：DSH 的插件管理工具

```js
plugin_manager({ action: 'install_bundle', target: '/sdcard/Qperit2/Operitxuniping/vdisp-dsh' })
```

方式二：设置 → 插件 → 安装本地插件，选择上面的目录。

安装后本 profile 会出现 `vdisp-dsh` bundle，`vd_*` 工具立即可调用（HMR）。

## 使用前提：daemon 在运行

DSH 插件运行在 DSHA 的容器里（proot），**拓扑共享设备网络**：`127.0.0.1:18502` 能直达设备上的 VDisp daemon；但容器里没有 Android `/data/local/tmp`，也不能用设备 shell 策略之外的方式启动 `app_process`。

当前设备上可靠的启动方式：

1. 手机上打开 **VDisp 控制台**，点「**启动 daemon**」（需要 Shizuku）；或
2. 在 **Operit** 里调用任意 `vd_*` 工具一次，Operit 插件会自动部署 `/data/local/tmp/vdisp.dex` 并以 shell 身份拉起 daemon。

daemon 起来后（`vd_state` 返回 `keyAuth:true`），本插件的所有 `vd_*` 工具即可使用。设备 shell 通道若具备执行权限，插件也会直接用 `/root/dsh-bin/adb-shell` 尝试 `nohup sh /data/local/tmp/vdisp_start.sh …`；被策略拦截时会跳过并返回上面的说明。

## 本次验证记录

- 安装结果：bundle `vdisp-dsh` 启用，系统提示出现 `plugin:vdisp-dsh` 小节，AI 工具列表出现 12 个 `vd_*`。
- 用本地 mock daemon（`127.0.0.1:18502`，同样校验固定 key）走**真实 DSH 工具管线**验证：`vd_state`、`vd_create`（1.5k）、`vd_ui_dump`、`vd_screenshot`（直接返回 image block 并写出 `savedPath`）、`vd_tap`、`vd_overlay`、`vd_destroy` 全部成功；mock 日志确认每个请求都带 `key`（HTTP 头 + body）。
- daemon 未运行时：`vd_state` 返回中文启动指引（本环境无 `android_shell` 时不再给无效工具名）；本 DSHA 环境下直接返回，耗时约 0.25s。
- **真机画面未在本次验证**：验证时设备上的 VDisp daemon 处于退出状态（`/data/local/tmp/vdisp.log` 末行 `quit requested, exiting`）。启动 daemon 后先调 `vd_state` 应返回 `keyAuth: true`，再调 `vd_create` / `vd_launch` / `vd_screenshot` 做真机复核。
- 插件 manager 报告的 `restart-required / unmanaged-plugin` 指重启 DSH 后 profile 状态才完全一致；当前会话里工具已可调用，重启后以磁盘上的最新 `lib/index.js` 为准（相比首次加载版，daemon 不可拉起的场景下不再空等轮询）。

## 自检

```sh
node --check vdisp-dsh/lib/index.js
node -e "import('./vdisp-dsh/lib/index.js').then(m => console.log(Object.keys(m)))"
```

安装后可用 `cordis_inspect_query` 的 `Tool.listTools` 确认 12 个 `vd_*` 工具已注册；`Config.listConfigs` 可按 `vdisp-dsh` 查到 bundle 元数据（标题/描述/图标来自 `locale/*.json` 与 `icon.svg`）。
