# API 参考（daemon 命令 / 协议）

所有命令都走统一的 `exec(json)`：`{"cmd":"...", ...}` → `{"ok":true, ...}`。
三条入口等价：Binder（App）、TCP `127.0.0.1:18500`（行 JSON）、HTTP `127.0.0.1:18502`。

## HTTP 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/cmd`（或 `/`） | body 为 JSON 命令 → 返回 JSON |
| `GET` | `/state` | 等价于 `{"cmd":"state"}` |
| `GET` | `/ping` | 等价于 `{"cmd":"ping"}` |
| `OPTIONS` | 任意 | 返回 CORS 预检（`204`） |

- 响应：`Content-Type: application/json; charset=utf-8`，`Access-Control-Allow-Origin: *`，`Connection: close`。
- body > 4MB → `413`；未知路径 → `404`。
- 当 App 控制台的「暴露给 Operit 的接口」开关关闭时，除了 `OPTIONS` 以外的请求一律返回
  `403 {"ok":false,"err":"exposed disabled by app"}`。

```bash
curl -s http://127.0.0.1:18502/state
curl -s -X POST http://127.0.0.1:18502/cmd -d '{"cmd":"tap","x":540,"y":1200}'
```

## TCP 接口

- `127.0.0.1:18500`：一行一个 JSON 请求，返回一行 JSON（`vd.py` / 脚本用）。
- `127.0.0.1:18501`：每次连接返回一帧 `[4 字节大端长度][JPEG]`（`vd.py frame` 用）。

## 命令表

| cmd | 参数 | 返回 | 说明 |
|---|---|---|---|
| `ping` | — | `{ok, displayId, v}` | 探活 |
| `state` | — | `{ok, displayId, w, h, dpi, name, surfaceAttached, ownerAlive, hadOwner, autoExitMs, ctrlPort, framesPort, httpPort, rotation, exposed, orientLock, physRotation, physModeW, physModeH, phys1Rotation, phys1ModeW, phys1ModeH, v}` | 完整状态（含物理屏几何） |
| `expose` | `on` (bool) | `{ok, exposed}` | 开关 HTTP 接口 |
| `orientlock` | `on` (bool) | `{ok, orientLock}` | 开关「按应用声明方向固定虚拟屏旋转」（默认开） |
| `create` | `w`, `h`, `dpi`, `name` | `{ok, displayId, w, h, dpi, name}` | 重建虚拟屏；若已有 Surface 则沿用 |
| `destroy` | — | `{ok}` | 销毁虚拟屏（里头 App 退出） |
| `attach` | — | `{ok, displayId}` | 查询当前 displayId |
| `detach` | — | `{ok}` | 摘掉 Surface，保留虚拟屏 |
| `quality` | `q` (10..100) | `{ok, q, interval}` | v0.1 兼容；影响 18501 单帧 JPEG 质量 |
| `methods` | — | `{ok, methods[]}` | 命令列表 |
| `tap` | `x`, `y` | `{ok}` | 点击 |
| `longpress` | `x`, `y`, `dur`(默认 600) | `{ok}` | 长按 |
| `swipe` | `x1`, `y1`, `x2`, `y2`, `dur`(默认 300) | `{ok}` | 滑动（多点插值） |
| `key` | `code` | `{ok, code}` | 按键（`KEYCODE_BACK` 或整数） |
| `text` | `text` | `{ok, method}` | 输入文字（优先 `ACTION_SET_TEXT`，否则 `input text`） |
| `launch` | `pkg` | `{ok, out}` | 用 launch intent 启动 App 到虚拟屏 |
| `start` | `component` | `{ok, out}` | 启动指定 component 到虚拟屏 |
| `ui_dump` | `max_depth`(30), `max_nodes`(2000) | `{ok, displayId, windows[], windowId, tree, truncated}` | 读控件树 |
| `windows` | — | `{ok, displayId, windows[]}` | 仅窗口列表 |
| `screenshot` | `display`(默认当前虚拟屏), `max_width`(720), `quality`(80), `path`, `inline` | `{ok, width, height, bytes, ts, path?, jpegBase64?}` | 截图（JPEG） |
| `dests` | — | `{ok, displays[]}` | 所有 displayId |
| `quit` | — | `{ok}` | 销毁虚拟屏并退出 daemon（小窗顶栏「关闭虚拟屏」按钮也发它） |
| `rehandshake` | — | `{ok, broadcast, provider}` | 让 daemon 重新推送 Binder |

> 坐标一律以虚拟屏的逻辑像素为准（如 1080×2400）。`tap/swipe/key/text` 在无虚拟屏时返回
> `{"ok":false,"err":"no virtual display"}`。
>
> `launch` / `start` 走 `am start --display <id> -f 0x18000000`（NEW_TASK | MULTIPLE_TASK），
> App 已在物理屏运行时也会在虚拟屏里新开一个任务。

## `state` 返回示例

```json
{
  "ok": true,
  "displayId": 96, "w": 422, "h": 682, "dpi": 180, "name": "vdisp",
  "surfaceAttached": true, "ownerAlive": true, "hadOwner": true, "autoExitMs": 5000,
  "ctrlPort": 18500, "framesPort": 18501, "httpPort": 18502,
  "rotation": 0,
  "physRotation": 3, "physModeW": 1080, "physModeH": 2400,
  "phys1Rotation": 3, "phys1ModeW": 682, "phys1ModeH": 422,
  "exposed": true, "v": 2
}
```

- `rotation`：虚拟屏旋转（0..3，同 `Surface.ROTATION_*`），供 App 横屏适配。
- `phys*` / `phys1*`：物理屏 0 / 1 的方向与模式宽高（shell 身份读取）。

## `ui_dump` 输出结构

```json
{
  "ok": true, "displayId": 131, "truncated": false,
  "windows": [
    {"windowId":"12","displayId":131,"title":"设置","packageName":"com.android.settings",
     "bounds":"[0,0][1080,2400]","isActive":true,"isFocused":true}
  ],
  "tree": {
    "className":"android.widget.FrameLayout", "resourceId":null, "text":null, "contentDesc":null,
    "bounds":"[0,0][1080,2400]", "isClickable":false,
    "properties":{"isEnabled":true,"isFocused":false,"isFocusable":false,"isEditable":false,
                  "isVisible":true,"isScrollable":false,"isSelected":false,"isCheckable":false,
                  "isChecked":false,"isPassword":false,"actions":[16]},
    "children":[]
  }
}
```

- 只返回 `displayId == 当前虚拟屏` 的窗口；
- 密码框的 `text` / `contentDesc` 返回 `null`（不泄露）；
- 超过 `max_depth` / `max_nodes` 时 `truncated=true`；
- `UiAutomation` 连接失败时返回 `{ok:false, err:...}`，此时可回退到 `screenshot`。

## daemon 启动参数

```
CLASSPATH=/data/local/tmp/vdisp.dex app_process /system/bin com.vdisp.Daemon \
  --w=1080 --h=2400 --dpi=480 --name=vdisp \
  --port=18500 --fport=18501 --hport=18502 \
  --pkg=com.vdisp.app --state=/data/local/tmp/vdisp_state.json --auto-exit=5000
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `--w` / `--h` / `--dpi` | 1080 / 2400 / 480 | 初始虚拟屏尺寸 |
| `--name` | `vdisp` | 虚拟屏名称 |
| `--port` | 18500 | TCP 控制端口 |
| `--fport` | 18501 | TCP 帧端口 |
| `--hport` | 18502 | HTTP 端口 |
| `--pkg` | `com.vdisp.app` | App 包名（握手广播/Provider 用） |
| `--state` | `/data/local/tmp/vdisp_state.json` | 状态落盘文件 |
| `--auto-exit` | 5000 | owner 死后自动退出延迟 ms（0 = 关闭） |
| `--no-overlay` | 关（默认自动显示） | 启动时不自动拉起后台小窗；App 控制台经 Shizuku 启动 daemon 时传它（小窗由主界面自己显示） |

## 端口鉴权（v3.2.0+）

三个本机端口都要求固定 64 位 key（常量在 `shared/src/com/vdisp/ipc/VdIpc.java` 的 `API_KEY`，
与 dsh-go / Operit 插件、`vd.py` 保持一致）：

| 端口 | 协议 | 带 key 方式 |
|---|---|---|
| 18500 | TCP ctrl，行 JSON | JSON 里加 `"key":"<64位>"` |
| 18501 | TCP frames | 连上后先发一行 `<64位key>`（或 `{"key":"..."}`），再读 `[4字节长度][JPEG]` |
| 18502 | HTTP `/cmd`、`/state`、`/ping` | 请求头 `X-VDisp-Key: <64位>`，或 POST body 的 JSON 里带 `"key"` |

不匹配时：HTTP 返回 `401 {"ok":false,"err":"unauthorized (bad or missing key)"}`；
TCP 18500 返回 `{"ok":false,"err":"unauthorized (bad or missing key)"}` 并断开；
TCP 18501 不发帧直接断开。

## 插件工具（`vd_*`）

| 工具 | 对应命令 |
|---|---|
| `vd_create` | `create`（支持 `preset`：main / secondary / 1.5k） |
| `vd_state` | `state` |
| `vd_destroy` | `destroy` |
| `vd_tap` | `tap` |
| `vd_longpress` | `longpress` |
| `vd_swipe` | `swipe` |
| `vd_text` | `text` |
| `vd_key` | `key` |
| `vd_launch` | `launch` |
| `vd_ui_dump` | `ui_dump` |
| `vd_screenshot` | `screenshot` |
| `vd_overlay` | `show_overlay` / `hide_overlay`（后台小窗显示/收起） |

插件本质：`POST http://127.0.0.1:18502/cmd`，JSON body 带固定 `key`（或请求头 `X-VDisp-Key`）。

`create` 且虚拟屏没有 Surface 时，daemon 会自动通知 App 后台显示悬浮小窗（`SHOW_OVERLAY`；
进程未活时用 `am start` 拉起透明入口），所以 AI 创建虚拟屏后不需要先打开 VDisp 主界面。
