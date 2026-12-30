/*
METADATA
{
    "name": "vdisp_tools",
    "api_version": "2.0.1",
    "display_name": {
        "zh": "虚拟屏工具",
        "en": "Virtual Display Tools"
    },
    "description": "VDisp 虚拟屏的 AI 工具：创建/销毁虚拟屏、点击/滑动/输入、启动应用到虚拟屏、读取虚拟屏控件树、截图、控制物理屏小窗。v2 通过 daemon 的 HTTP 127.0.0.1:18502 执行。",
    "category": "Utility",
    "tools": [
        {
            "name": "vd_create",
            "description": "创建虚拟屏（默认 1080x2400 dpi=480）。可传 preset：main / secondary / 1.5k（1260×2100@560）。返回 displayId。",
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
 * 这里两者都兼容。
 */
async function vdCall(req) {
    try {
        var body = JSON.stringify(req);
        var net = (typeof Tools !== "undefined" && Tools) ? (Tools.Net || Tools.Network || null) : null;
        if (!net || typeof net.httpPost !== "function") {
            return JSON.stringify({ ok: false, err: "Tools.Net.httpPost unavailable" });
        }
        var res = await net.httpPost(DAEMON_HTTP, body);
        if (res && typeof res.content === "string" && res.content.length > 0) {
            return res.content;
        }
        if (res && typeof res === "object") {
            return JSON.stringify(res);
        }
        return JSON.stringify({ ok: false, err: "empty response" });
    } catch (e) {
        return JSON.stringify({ ok: false, err: "daemon unreachable: " + String(e) });
    }
}

async function vd_create(params) {
    var req = { cmd: "create" };
    if (params && params.preset) {
        var p = VD_PRESETS[String(params.preset).toLowerCase()];
        if (p) { req.w = p.w; req.h = p.h; req.dpi = p.dpi; }
    }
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
    return JSON.stringify({ ok: false, err: "overlay 由 App 端控制（在 VDisp 控制台点 ④/④b 显示小窗）" });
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
