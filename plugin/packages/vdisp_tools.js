/*
METADATA
{
    "name": "vdisp_tools",
    "api_version": "2.0.1",
    "display_name": {
        "zh": "虚拟屏工具",
        "en": "Virtual Display Tools"
    },
    "description": "VDisp 虚拟屏的 AI 工具：创建/销毁虚拟屏、点击/滑动/输入、启动应用到虚拟屏、读取虚拟屏控件树、截图、控制物理屏小窗。v2 通过 daemon 的 HTTP 127.0.0.1:18502 执行。daemon 启动流程（固定，禁止自行探索）：① 先调 vd_state 探测 daemon 是否在运行；② 未运行（unreachable）→ 直接执行启动脚本，不要去文件系统里找/扫、不要遍历 /proc、不要翻源码；③ 启动脚本与 dex 随 APK 分发：APK 内相对位置 assets/vdisp_start.sh、assets/vdisp.dex（部署后 /data/local/tmp/vdisp_start.sh、/data/local/tmp/vdisp.dex；dex 默认用 APK 携带的，插件自动拉起时直接从已安装 APK 的 assets 解出，不要从 /sdcard 候选目录复制）；④ setsid sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &（普通 nohup 会被 shell 回收）；⑤ 等 1–2 秒后重试 vd_state，成功再继续原操作。daemon 未运行会自动拉起；手动启动 daemon 必须用 setsid 脱离 shell 会话。特定情况下可直接走 HTTP 接口（需要 key）：POST http://127.0.0.1:18502/cmd（Content-Type: application/json），JSON body 必须带固定 64 位 key（或请求头 X-VDisp-Key）= c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec；例：{\"cmd\":\"state\",\"key\":\"c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec\"}。可用 cmd：state / create / destroy / tap / longpress / swipe / text / key / launch / screenshot / ui_dump / show_overlay / hide_overlay（无 key 返回 401）。",
    "category": "Utility",
    "tools": [
        {
            "name": "vd_create",
            "description": "创建虚拟屏（默认 preset=1.5k：1260×2100@560）。可传 preset：main / secondary / 1.5k，或直接传 w/h/dpi 覆盖。返回 displayId。",
            "parameters": [
                {"name": "preset", "type": "string", "description": "尺寸预设：main / secondary / 1.5k", "required": false},
                {"name": "w", "type": "number", "description": "宽度", "required": false},
                {"name": "h", "type": "number", "description": "高度", "required": false},
                {"name": "dpi", "type": "number", "description": "densityDpi", "required": false},
                {"name": "name", "type": "string", "description": "虚拟屏名称", "required": false}
            ]
        },
        {
            "name": "vd_state",
            "description": "查询虚拟屏当前状态（displayId、尺寸、surface 是否已挂、owner 是否在线等）。",
            "parameters": []
        },
        {
            "name": "vd_destroy",
            "description": "销毁虚拟屏。",
            "parameters": []
        },
        {
            "name": "vd_tap",
            "description": "在虚拟屏坐标 (x,y) 点击（DisplayInput 注入，毫秒级）。",
            "parameters": [
                {"name": "x", "type": "number", "description": "x 坐标", "required": true},
                {"name": "y", "type": "number", "description": "y 坐标", "required": true}
            ]
        },
        {
            "name": "vd_longpress",
            "description": "在虚拟屏坐标 (x,y) 长按。",
            "parameters": [
                {"name": "x", "type": "number", "description": "x 坐标", "required": true},
                {"name": "y", "type": "number", "description": "y 坐标", "required": true},
                {"name": "dur", "type": "number", "description": "时长 ms，默认 600", "required": false}
            ]
        },
        {
            "name": "vd_swipe",
            "description": "在虚拟屏上滑动。",
            "parameters": [
                {"name": "x1", "type": "number", "description": "起点 x", "required": true},
                {"name": "y1", "type": "number", "description": "起点 y", "required": true},
                {"name": "x2", "type": "number", "description": "终点 x", "required": true},
                {"name": "y2", "type": "number", "description": "终点 y", "required": true},
                {"name": "dur", "type": "number", "description": "时长 ms，默认 300", "required": false}
            ]
        },
        {
            "name": "vd_text",
            "description": "向虚拟屏焦点输入框写入文本（ACTION_SET_TEXT，支持任意 Unicode；失败回退 input text 仅 ASCII）。",
            "parameters": [
                {"name": "text", "type": "string", "description": "要输入的文本", "required": true}
            ]
        },
        {
            "name": "vd_key",
            "description": "向虚拟屏发送按键（如 BACK / HOME / ENTER）。",
            "parameters": [
                {"name": "code", "type": "string", "description": "keyevent 名称或键码", "required": true}
            ]
        },
        {
            "name": "vd_launch",
            "description": "把指定包名的应用启动到虚拟屏上（am start --display）。",
            "parameters": [
                {"name": "pkg", "type": "string", "description": "包名", "required": true}
            ]
        },
        {
            "name": "vd_ui_dump",
            "description": "读取虚拟屏内当前窗口的控件树（daemon shell 身份 UiAutomation，免无障碍设置）。",
            "parameters": [
                {"name": "max_depth", "type": "number", "description": "最大深度，默认 30", "required": false},
                {"name": "max_nodes", "type": "number", "description": "最大节点数，默认 2000", "required": false}
            ]
        },
        {
            "name": "vd_screenshot",
            "description": "截取虚拟屏当前画面（captureDisplay 实时合成图，返回 JPEG base64）。",
            "parameters": [
                {"name": "max_width", "type": "number", "description": "最大宽度，默认 720", "required": false},
                {"name": "quality", "type": "number", "description": "JPEG 质量 1-100，默认 80", "required": false},
                {"name": "path", "type": "string", "description": "可选：写到设备文件路径", "required": false}
            ]
        },
        {
            "name": "vd_overlay",
            "description": "查询/控制 App 在物理屏上的悬浮小窗（v2：小窗由 App 端控制，此工具仅返回提示）。",
            "parameters": [
                {"name": "action", "type": "string", "description": "show 或 hide", "required": true},
                {"name": "display", "type": "number", "description": "物理屏 id：0 主屏 / 1 副屏", "required": false}
            ]
        }
    ]
}
*/

var DAEMON_HTTP = "http://127.0.0.1:18502/cmd";
var VDISP_KEY = "c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec";
// vdisp_start.sh（与 VDisp/app/assets/vdisp_start.sh 相同），base64 内嵌，供自动部署到 /data/local/tmp
var VDISP_START_SH_B64 = "IyEvc3lzdGVtL2Jpbi9zaAojIFZEaXNwIGRhZW1vbiDlkK/liqjohJrmnKzvvIhNMe+8iQojCiMg6IOM5pmv77yaT3Blcml0IOeahOWGhee9riBBbmRyb2lkIHN5c3RlbSBzaGVsbCDnmoQgZW52IOaegeeugO+8iOWPquaciSBIT01FL1BBVEgvVE1QRElS77yJ77yMCiMg55u05o6l6LeRIGFwcF9wcm9jZXNzIOS8muaKpSAiQU5EUk9JRF9EQVRBIGVudmlyb25tZW50IHZhcmlhYmxlIHVuc2V0Iu+8mwojIOihpeS6hiBBTkRST0lEX0RBVEEg5LmL5ZCO6L+Y5Lya5ZugIEJPT1RDTEFTU1BBVEggLyBERVgyT0FUQk9PVENMQVNTUEFUSCDkuLrnqbrogIwKIyBBUlQgYWJvcnTvvIhDaGVjayBmYWlsZWQ6ICFsb2NhdGlvbi5lbXB0eSgp77yJ44CCCiMg5omA5Lul6L+Z6YeM5LuO5ZCM5py65Lu75oSP5LiA5LiqIHNoZWxsKHVpZCAyMDAwKSDov5vnqIvnmoQgL3Byb2MvPHBpZD4vZW52aXJvbiDmioTkuIDku73lrozmlbTnjq/looPjgIIKIwojIOeUqOazle+8mgojICAgdmRpc3Bfc3RhcnQuc2ggWy0tdz0xMDgwIC0taD0yNDAwIC0tZHBpPTQ4MCAtLW5hbWU9dmRpc3AgLS1wb3J0PTE4NTAwIC0tZnBvcnQ9MTg1MDFdCiMg5YmN5Y+w6L+Q6KGM77yb6KaB5bi46am76K+355SoIG5vaHVwIC4uLiAmCgpERVg9IiR7VkRJU1BfREVYOi0vZGF0YS9sb2NhbC90bXAvdmRpc3AuZGV4fSIKRU5WRklMRT0iJHtWRElTUF9FTlZGSUxFOi0vZGF0YS9sb2NhbC90bXAvdmRpc3BfZW52LnNofSIKCiMgMSkg546v5aKD5Y+Y6YeP77ya5LyY5YWI55So5bey5pyJ5b+r54Wn77yM5ZCm5YiZ546w5Zy65LuOIHNoZWxsIOi/m+eoi+aKhAppZiBbICEgLXMgIiRFTlZGSUxFIiBdOyB0aGVuCiAgZm9yIHAgaW4gL3Byb2MvWzAtOV0qOyBkbwogICAgcGlkPSIke3AjL3Byb2MvfSIKICAgIFsgLXIgIiRwL2Vudmlyb24iIF0gfHwgY29udGludWUKICAgIHVpZD0kKGF3ayAnL15VaWQ6L3twcmludCAkMn0nICIkcC9zdGF0dXMiIDI+L2Rldi9udWxsKQogICAgWyAiJHVpZCIgPSAiMjAwMCIgXSB8fCBjb250aW51ZQogICAgaWYgdHIgJ1wwJyAnXG4nIDwgIiRwL2Vudmlyb24iIDI+L2Rldi9udWxsIHwgZ3JlcCAtcSAnXkJPT1RDTEFTU1BBVEg9JzsgdGhlbgogICAgICB0ciAnXDAnICdcbicgPCAiJHAvZW52aXJvbiIgXAogICAgICAgIHwgZ3JlcCAtRSAnXihBTkRST0lEX1JPT1R8QU5EUk9JRF9EQVRBfEFORFJPSURfQVJUX1JPT1R8QU5EUk9JRF9JMThOX1JPT1R8QU5EUk9JRF9UWkRBVEFfUk9PVHxBTkRST0lEX0FTU0VUU3xBTkRST0lEX1NUT1JBR0V8QVNFQ19NT1VOVFBPSU5UfEJPT1RDTEFTU1BBVEh8REVYMk9BVEJPT1RDTEFTU1BBVEh8U1RBTkRBTE9ORV9TWVNURU1TRVJWRVJfSkFSU3xTWVNURU1TRVJWRVJDTEFTU1BBVEh8RVhURVJOQUxfU1RPUkFHRXxET1dOTE9BRF9DQUNIRXxNRU1UQUdfT1BUSU9OU3xQQVRIfFRNUERJUik9JyBcCiAgICAgICAgfCBhd2sgLUY9ICd7az0kMTsgc3ViKC9eW149XSo9LywiIik7IHByaW50ZiAiZXhwb3J0ICVzPVx4Mjclc1x4MjdcbiIsIGssICQwfScgXAogICAgICAgID4gIiRFTlZGSUxFIgogICAgICBicmVhawogICAgZmkKICBkb25lCmZpCgppZiBbIC1zICIkRU5WRklMRSIgXTsgdGhlbgogIC4gIiRFTlZGSUxFIgplbHNlCiAgIyDlhZzlupXvvJroh7PlsJHnu5nkuIrov5nkupvvvIzog73ov4cgQVJUIOWIneWni+WMlu+8iOiLpeS7jeWksei0peivt+eUqOWujOaVtOW/q+eFp++8iQogIGV4cG9ydCBBTkRST0lEX1JPT1Q9L3N5c3RlbQogIGV4cG9ydCBBTkRST0lEX0RBVEE9L2RhdGEKICBleHBvcnQgQU5EUk9JRF9BUlRfUk9PVD0vYXBleC9jb20uYW5kcm9pZC5hcnQKICBleHBvcnQgQU5EUk9JRF9JMThOX1JPT1Q9L2FwZXgvY29tLmFuZHJvaWQuaTE4bgogIGV4cG9ydCBBTkRST0lEX1RaREFUQV9ST09UPS9hcGV4L2NvbS5hbmRyb2lkLnR6ZGF0YQpmaQoKZXhwb3J0IENMQVNTUEFUSD0iJERFWCIKZXhlYyAvc3lzdGVtL2Jpbi9hcHBfcHJvY2VzcyAvc3lzdGVtL2JpbiBjb20udmRpc3AuRGFlbW9uICIkQCIK";

// v3.2.6：dex / 启动脚本默认使用 APK 携带的——从已安装 APK（pm path com.vdisp.app）的
// assets/vdisp.dex、assets/vdisp_start.sh 解出到 /data/local/tmp；不再从 /sdcard 候选目录复制
// （那些文件可能和 APK 版本不一致，是旧 dex）。
var VD_DEPLOY_FROM_APK = ""
    + "APK=$(pm path com.vdisp.app 2>/dev/null | head -1 | sed 's/^package://'); "
    + "if [ -n \"$APK\" ] && [ -s \"$APK\" ]; then "
    + "unzip -p \"$APK\" assets/vdisp.dex > $D/vdisp.dex.new 2>/dev/null && [ -s $D/vdisp.dex.new ] && mv -f $D/vdisp.dex.new $D/vdisp.dex; "
    + "unzip -p \"$APK\" assets/vdisp_start.sh > $D/vdisp_start.sh.new 2>/dev/null && [ -s $D/vdisp_start.sh.new ] && mv -f $D/vdisp_start.sh.new $D/vdisp_start.sh; "
    + "fi; ";

/**
 * 尺寸预设（与 App 控制台一致）。
 *   main      : 1080×2400@480（旧主屏预设）
 *   secondary : 422×682@180（副屏/小窗预设）
 *   1.5k      : 1260×2100@560（1.5K 屏 + OriginOS 6 默认小窗比例 3:5）
 */
var VD_PRESETS = {
    "main": { w: 1080, h: 2400, dpi: 480 },
    "secondary": { w: 422, h: 682, dpi: 180 },
    "1.5k": { w: 1260, h: 2100, dpi: 560 }
};

/**
 * 调 daemon HTTP API。返回 {ok, ...} 对象（字符串）。
 * 当前 Operit ToolPkg API（2.0.x）的网络命名空间是 Tools.Net；旧版本可能叫 Tools.Network，
 * 这里两者都兼容。请求体带上固定 64 位 key（daemon 校验）。
 */
async function rawVdCall(req) {
    try {
        var body = JSON.stringify(req);
        var net = (typeof Tools !== "undefined" && Tools) ? (Tools.Net || Tools.Network || null) : null;
        if (!net || typeof net.httpPost !== "function") {
            return JSON.stringify({ ok: false, err: "__no_net__ Tools.Net.httpPost unavailable" });
        }
        var res = await net.httpPost(DAEMON_HTTP, body);
        if (res && typeof res.content === "string" && res.content.length > 0) {
            return res.content;
        }
        if (res && typeof res === "object") {
            var s = JSON.stringify(res);
            if (s && s !== "{}") return s;
        }
        return JSON.stringify({ ok: false, err: "__unreachable__ empty response" });
    } catch (e) {
        return JSON.stringify({ ok: false, err: "__unreachable__ daemon unreachable: " + String(e) });
    }
}

function isUnreachable(resText) {
    try {
        var o = JSON.parse(String(resText));
        if (o && o.ok === false) {
            var e = String(o.err || "");
            return e.indexOf("__unreachable__") >= 0 || e.indexOf("unreachable") >= 0
                || e.indexOf("Connection refused") >= 0 || e.indexOf("ECONNREFUSED") >= 0
                || e.indexOf("Failed to connect") >= 0;
        }
    } catch (e) { /* ignore */ }
    return false;
}

/** 用 Operit 的 Android shell（uid 2000）执行命令。 */
async function runAndroidShell(cmd, timeoutMs) {
    var sys = (typeof Tools !== "undefined" && Tools) ? Tools.System : null;
    if (!sys) throw new Error("Tools.System unavailable");
    if (sys.terminal && typeof sys.terminal.create === "function" && typeof sys.terminal.exec === "function") {
        var session = await sys.terminal.create("vdisp_daemon_" + Date.now(), "shell");
        try {
            var r = await sys.terminal.exec(session.sessionId, cmd, timeoutMs || 20000);
            if (r && r.timedOut) throw new Error("shell timeout: " + (r.output || ""));
            return r && typeof r.output === "string" ? r.output : "";
        } finally {
            try { await sys.terminal.close(session.sessionId); } catch (e) { /* ignore */ }
        }
    }
    if (typeof sys.shell === "function") {
        var out = await sys.shell(cmd);
        return out && typeof out.output === "string" ? out.output : String(out || "");
    }
    throw new Error("Tools.System.terminal unavailable");
}

var vdStartInFlight = null;

/**
 * v3.2.3：pid 会被系统循环复用（pid_max=32768），只看 /proc/<pid> 存在会把无关进程误判成 daemon。
 * 判断“daemon 在跑”必须同时校验 /proc/<pid>/cmdline 里是 com.vdisp.Daemon。
 * 命中时 shell 变量 P 保留该 pid。
 */
var VD_DAEMON_PID_CHECK = "P=$(cat $D/vdisp.pid 2>/dev/null); [ -n \"$P\" ] && [ -d /proc/$P ] && tr '\\0' ' ' < /proc/$P/cmdline 2>/dev/null | grep -q 'com.vdisp.Daemon'";

/**
 * 生成“部署 + 拉起 daemon”的 shell 命令。
 * force=false：pid 确认是 daemon 才输出 already-running；否则启动。
 * force=true ：不看 already-running，先按 cmdline 身份校验杀掉旧 daemon（避免端口冲突）再启动。
 */
function buildStartCmd(force) {
    var cmd = ""
        + "D=/data/local/tmp; "
        + VD_DEPLOY_FROM_APK
        + "if [ ! -s $D/vdisp_start.sh ]; then echo '" + VDISP_START_SH_B64 + "' | base64 -d > $D/vdisp_start.sh; fi; "
        + "chmod 755 $D/vdisp_start.sh 2>/dev/null; "
        + "if [ -s $D/vdisp.dex ] && [ -s $D/vdisp_start.sh ]; then ";
    if (force) {
        cmd += "  if " + VD_DAEMON_PID_CHECK + "; then kill $P 2>/dev/null; sleep 1; fi; ";
    } else {
        cmd += "  if " + VD_DAEMON_PID_CHECK + "; then echo already-running pid=$P; ";
    }
    cmd += ""
        + "  else setsid sh $D/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> $D/vdisp.log 2>&1 < /dev/null & echo $! > $D/vdisp.pid; echo started pid=$(cat $D/vdisp.pid); fi; "
        + "else echo missing-dex-or-script; fi";
    return cmd;
}

/** 轮询 ping daemon，最多约 5 秒。 */
async function waitDaemonUp() {
    for (var i = 0; i < 10; i++) {
        await new Promise(function (r) { setTimeout(r, 500); });
        var ping = await rawVdCall({ cmd: "ping", key: VDISP_KEY });
        try {
            var o = JSON.parse(ping);
            if (o && o.ok) return true;
        } catch (e) { /* ignore */ }
    }
    return false;
}

/** 部署并拉起 daemon（shell 身份）；单飞，避免并发工具调用重复拉起。 */
function startDaemon() {
    if (vdStartInFlight) return vdStartInFlight;
    vdStartInFlight = (async function () {
        await runAndroidShell(buildStartCmd(false), 20000);
        // 等 daemon 端口起来（最多约 5s）
        if (await waitDaemonUp()) return true;
        // 加固（v3.2.3）：already-running 判定过了但 ping 不通（daemon 卡死/版本不符）→ 强制重启一次
        await runAndroidShell(buildStartCmd(true), 20000);
        return await waitDaemonUp();
    })().catch(function () { return false; }).then(function (r) {
        vdStartInFlight = null;
        return r;
    });
    return vdStartInFlight;
}

async function vdCall(req) {
    req = Object.assign({}, req, { key: VDISP_KEY });
    var res = await rawVdCall(req);
    if (isUnreachable(res)) {
        try {
            var ok = await startDaemon();
            if (ok) res = await rawVdCall(req);
        } catch (e) { /* 保持原错误 */ }
    }
    return res;
}

async function vd_create(params) {
    var req = { cmd: "create" };
    // 默认 1.5K 预设（1260×2100@560）；传 preset 或 w/h/dpi 可覆盖
    var p = VD_PRESETS["1.5k"];
    if (params && params.preset) {
        var chosen = VD_PRESETS[String(params.preset).toLowerCase()];
        if (chosen) p = chosen;
    }
    req.w = p.w;
    req.h = p.h;
    req.dpi = p.dpi;
    if (params && params.w) req.w = params.w;
    if (params && params.h) req.h = params.h;
    if (params && params.dpi) req.dpi = params.dpi;
    if (params && params.name) req.name = params.name;
    return await vdCall(req);
}

async function vd_state(params) {
    return await vdCall({ cmd: "state" });
}

async function vd_destroy(params) {
    return await vdCall({ cmd: "destroy" });
}

async function vd_tap(params) {
    return await vdCall({ cmd: "tap", x: params.x, y: params.y });
}

async function vd_longpress(params) {
    var req = { cmd: "longpress", x: params.x, y: params.y };
    if (params && params.dur) req.dur = params.dur;
    return await vdCall(req);
}

async function vd_swipe(params) {
    var req = { cmd: "swipe", x1: params.x1, y1: params.y1, x2: params.x2, y2: params.y2 };
    if (params && params.dur) req.dur = params.dur;
    return await vdCall(req);
}

async function vd_text(params) {
    return await vdCall({ cmd: "text", text: params.text });
}

async function vd_key(params) {
    return await vdCall({ cmd: "key", code: params.code });
}

async function vd_launch(params) {
    return await vdCall({ cmd: "launch", pkg: params.pkg });
}

async function vd_ui_dump(params) {
    var req = { cmd: "ui_dump" };
    if (params && params.max_depth) req.max_depth = params.max_depth;
    if (params && params.max_nodes) req.max_nodes = params.max_nodes;
    return await vdCall(req);
}

async function vd_screenshot(params) {
    var req = { cmd: "screenshot" };
    if (params && params.max_width) req.max_width = params.max_width;
    if (params && params.quality) req.quality = params.quality;
    if (params && params.path) req.path = params.path;
    return await vdCall(req);
}

async function vd_overlay(params) {
    var action = (params && params.action) ? String(params.action) : "show";
    return await vdCall({ cmd: action === "hide" ? "hide_overlay" : "show_overlay" });
}

// 子包工具处理器必须导出，名称与 METADATA.tools[].name 一致。
exports.vd_create = vd_create;
exports.vd_state = vd_state;
exports.vd_destroy = vd_destroy;
exports.vd_tap = vd_tap;
exports.vd_longpress = vd_longpress;
exports.vd_swipe = vd_swipe;
exports.vd_text = vd_text;
exports.vd_key = vd_key;
exports.vd_launch = vd_launch;
exports.vd_ui_dump = vd_ui_dump;
exports.vd_screenshot = vd_screenshot;
exports.vd_overlay = vd_overlay;
