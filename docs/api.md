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
| `quit` | — | `{ok}` | 销毁虚拟屏并退出 daemon |
| `rehandshake` | — | `{ok, broadcast, provider}` | 让 daemon 重新推送 Binder |

> 坐标一律以虚拟屏的逻辑像素为准（如 1080×2400）。`tap/swipe/key/text` 在无虚拟屏时返回
> `{"ok":false,"err":"no virtual display"}`。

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
| `vd_overlay` | 提示：小窗由 App 端控制 |

插件本质：`Tools.Network.httpPost("http://127.0.0.1:18502/cmd", JSON.stringify(req))`。
