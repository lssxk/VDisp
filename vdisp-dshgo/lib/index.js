// VDisp 虚拟屏 dsh-go 插件：
//  - 给 AI 注册 12 个 vd_* 工具（与 Operit 插件功能一致，走 daemon HTTP 127.0.0.1:18502）
//  - 提供输入框上方状态条 + 面板
//  - 所有请求带固定 64 位 key（与 daemon 一致）
//  - daemon 未运行时尝试拉起启动脚本；失败时给出 android_shell 命令提示（由 AI 调系统 android_shell 工具）
import http from 'node:http'
import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, writeFile } from 'node:fs/promises'
import { dirname, isAbsolute, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

export const name = 'local-vdisp'

export const VDISP_KEY = 'c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec'
const DAEMON_HOST = '127.0.0.1'
const DAEMON_PORT = 18502

const HERE = dirname(fileURLToPath(import.meta.url))
const PLUGIN_ROOT = dirname(HERE)

const VD_PRESETS = {
  main: { w: 1080, h: 2400, dpi: 480 },
  secondary: { w: 422, h: 682, dpi: 180 },
  '1.5k': { w: 1260, h: 2100, dpi: 560 },
}

const START_SCRIPT_CANDIDATES = [
  join(PLUGIN_ROOT, 'assets', 'vdisp_start.sh'),
]

const DEX_CANDIDATES = [
  join(PLUGIN_ROOT, 'assets', 'vdisp.dex'),
]

// v3.2.6：dex / 启动脚本默认使用 APK 携带的——从已安装 APK（pm path com.vdisp.app）的
// assets/vdisp.dex、assets/vdisp_start.sh 解出到 /data/local/tmp；不再从 /sdcard 候选目录复制。
const DEPLOY_FROM_APK =
  'APK=$(pm path com.vdisp.app 2>/dev/null | head -1 | sed "s/^package://"); ' +
  'if [ -n "$APK" ] && [ -s "$APK" ]; then ' +
  'unzip -p "$APK" assets/vdisp.dex > $D/vdisp.dex.new 2>/dev/null && [ -s $D/vdisp.dex.new ] && mv -f $D/vdisp.dex.new $D/vdisp.dex; ' +
  'unzip -p "$APK" assets/vdisp_start.sh > $D/vdisp_start.sh.new 2>/dev/null && [ -s $D/vdisp_start.sh.new ] && mv -f $D/vdisp_start.sh.new $D/vdisp_start.sh; ' +
  'fi; '

function androidShellCommand() {
  return (
    'D=/data/local/tmp; ' +
    DEPLOY_FROM_APK +
    'chmod 755 $D/vdisp_start.sh 2>/dev/null; ' +
    // v3.2.3：pid 会被系统循环复用，kill 前校验 /proc/<pid>/cmdline 是 com.vdisp.Daemon，避免误杀无关进程
    'P=$(cat $D/vdisp.pid 2>/dev/null); ' +
    'if [ -n "$P" ] && [ -d /proc/$P ] && tr "\\0" " " < /proc/$P/cmdline 2>/dev/null | grep -q "com.vdisp.Daemon"; then kill $P 2>/dev/null; sleep 1; fi; ' +
    'setsid sh $D/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> $D/vdisp.log 2>&1 < /dev/null & echo $! > $D/vdisp.pid'
  )
}

function httpCall(payload, timeoutMs = 20000) {
  return new Promise((resolvePromise, reject) => {
    const body = JSON.stringify({ ...payload, key: VDISP_KEY })
    const req = http.request(
      {
        host: DAEMON_HOST,
        port: DAEMON_PORT,
        path: '/cmd',
        method: 'POST',
        timeout: timeoutMs,
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(body),
          'X-VDisp-Key': VDISP_KEY,
        },
      },
      (res) => {
        let text = ''
        res.setEncoding('utf8')
        res.on('data', (chunk) => { text += chunk })
        res.on('end', () => {
          try {
            resolvePromise(JSON.parse(text))
          } catch (e) {
            resolvePromise({ ok: false, err: 'daemon bad response: ' + text.slice(0, 200) })
          }
        })
      },
    )
    req.on('timeout', () => { req.destroy(new Error('timeout')) })
    req.on('error', (err) => reject(err))
    req.end(body)
  })
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms))
}

/** 尝试在插件进程里直接拉起（只有引擎本身以 shell/root 身份运行时才有效）。 */
function trySpawnStart() {
  const script = START_SCRIPT_CANDIDATES.find((p) => existsSync(p))
  if (!script) return false
  const dex = DEX_CANDIDATES.find((p) => existsSync(p))
  const run = (bin) => {
    try {
      const cmd = `D=/data/local/tmp; ` +
        DEPLOY_FROM_APK +
        (dex ? `[ -s $D/vdisp.dex ] || cp -f "${dex}" $D/vdisp.dex; ` : '') +
        `[ -s $D/vdisp_start.sh ] || cp -f "${script}" $D/vdisp_start.sh; chmod 755 $D/vdisp_start.sh; ` +
        // v3.2.3：旧 daemon 仍在跑（旧版/卡死）时按 cmdline 身份校验后先结束它，再启动；pid 被复用时不动
        `P=$(cat $D/vdisp.pid 2>/dev/null); ` +
        `if [ -n "$P" ] && [ -d /proc/$P ] && tr "\\0" " " < /proc/$P/cmdline 2>/dev/null | grep -q "com.vdisp.Daemon"; then kill $P 2>/dev/null; sleep 1; fi; ` +
        `setsid sh $D/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> $D/vdisp.log 2>&1 < /dev/null & echo $! > $D/vdisp.pid`
      const child = spawn(bin, ['-c', cmd], { detached: true, stdio: 'ignore' })
      child.unref()
      return true
    } catch {
      return false
    }
  }
  return run('/system/bin/sh') || run('sh')
}

let ensureInFlight = null

async function ensureDaemon() {
  if (ensureInFlight) return ensureInFlight
  ensureInFlight = (async () => {
    // 先看已有 daemon 是否为新版（带 keyAuth）
    try {
      const st = await httpCall({ cmd: 'state' }, 1500)
      if (st && st.ok) {
        if (st.keyAuth) return { ok: true }
        // 旧版 daemon：无 keyAuth，需要重启为新版
      }
    } catch { /* 连不上 */ }
    trySpawnStart()
    for (let i = 0; i < 12; i++) {
      await sleep(400)
      try {
        const st = await httpCall({ cmd: 'state' }, 1200)
        if (st && st.ok && st.keyAuth) return { ok: true }
      } catch { /* 继续等 */ }
    }
    return { ok: false, err: 'daemon_not_running', hint: { tool: 'android_shell', command: androidShellCommand() } }
  })().catch(() => ({ ok: false, err: 'daemon_not_running', hint: { tool: 'android_shell', command: androidShellCommand() } }))
  const res = await ensureInFlight
  ensureInFlight = null
  return res
}

async function vdCall(payload, opts = {}) {
  const timeoutMs = opts.timeoutMs || 20000
  try {
    const res = await httpCall(payload, timeoutMs)
    return res
  } catch (err) {
    if (opts.noStart) {
      return { ok: false, err: 'daemon unreachable: ' + String(err?.message || err) }
    }
    const ensured = await ensureDaemon()
    if (!ensured.ok) {
      return {
        ok: false,
        err: 'daemon 未运行（daemon_not_running）',
        hint: ensured.hint,
      }
    }
    try {
      return await httpCall(payload, timeoutMs)
    } catch (err2) {
      return {
        ok: false,
        err: 'daemon unreachable: ' + String(err2?.message || err2),
        hint: { tool: 'android_shell', command: androidShellCommand() },
      }
    }
  }
}

function sessionCwd(exec) {
  try {
    const cwd = exec && exec.agent && exec.agent.session && exec.agent.session.header && exec.agent.session.header.cwd
    if (typeof cwd === 'string' && cwd.length > 0) return cwd
  } catch { /* ignore */ }
  return process.cwd()
}

function formatToolResult(_args, value) {
  if (!value || typeof value !== 'object') {
    return [{ type: 'text', text: String(value) }]
  }
  if (value.ok === false) {
    const lines = [`失败：${value.err || '未知错误'}`]
    if (value.hint && value.hint.command) {
      lines.push(`需要先启动 daemon：可调用 ${value.hint.tool} 工具执行：`)
      lines.push(value.hint.command)
    }
    return [{ type: 'text', text: lines.join('\n') }]
  }
  let text = JSON.stringify(value, null, 2)
  if (text.length > 6000) text = text.slice(0, 6000) + '\n…（已截断）'
  return [{ type: 'text', text }]
}

const OUTPUT_SCHEMA = {
  type: 'object',
  properties: { ok: { type: 'boolean' } },
  required: ['ok'],
  additionalProperties: true,
}

const baseProps = {
  preset: { type: 'string', enum: ['main', 'secondary', '1.5k'], description: '尺寸预设：main / secondary / 1.5k' },
  w: { type: 'integer', description: '宽度' },
  h: { type: 'integer', description: '高度' },
  dpi: { type: 'integer', description: 'densityDpi' },
  name: { type: 'string', description: '虚拟屏名称' },
}

const TOOL_DEFS = [
  {
    name: 'vd_create',
    description: '创建虚拟屏（默认 1080x2400 dpi=480）。可传 preset：main / secondary / 1.5k（1260×2100@560）。返回 displayId。',
    parameters: { type: 'object', properties: baseProps, additionalProperties: false },
    run: async (args) => {
      const req = { cmd: 'create' }
      if (args.preset) {
        const p = VD_PRESETS[String(args.preset).toLowerCase()]
        if (p) Object.assign(req, p)
      }
      if (args.w) req.w = args.w
      if (args.h) req.h = args.h
      if (args.dpi) req.dpi = args.dpi
      if (args.name) req.name = args.name
      return req
    },
    timeoutMs: 30000,
  },
  {
    name: 'vd_state',
    description: '查询虚拟屏当前状态（displayId、尺寸、surface 是否已挂、owner 是否在线等）。',
    parameters: { type: 'object', properties: {}, additionalProperties: false },
    run: async () => ({ cmd: 'state' }),
  },
  {
    name: 'vd_destroy',
    description: '销毁虚拟屏。',
    parameters: { type: 'object', properties: {}, additionalProperties: false },
    run: async () => ({ cmd: 'destroy' }),
  },
  {
    name: 'vd_tap',
    description: '在虚拟屏坐标 (x,y) 点击（毫秒级注入）。',
    parameters: {
      type: 'object',
      properties: { x: { type: 'number', description: 'x 坐标' }, y: { type: 'number', description: 'y 坐标' } },
      required: ['x', 'y'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'tap', x: args.x, y: args.y }),
  },
  {
    name: 'vd_longpress',
    description: '在虚拟屏坐标 (x,y) 长按。',
    parameters: {
      type: 'object',
      properties: {
        x: { type: 'number', description: 'x 坐标' },
        y: { type: 'number', description: 'y 坐标' },
        dur: { type: 'integer', description: '时长 ms，默认 600' },
      },
      required: ['x', 'y'],
      additionalProperties: false,
    },
    run: async (args) => {
      const req = { cmd: 'longpress', x: args.x, y: args.y }
      if (args.dur) req.dur = args.dur
      return req
    },
  },
  {
    name: 'vd_swipe',
    description: '在虚拟屏上滑动。',
    parameters: {
      type: 'object',
      properties: {
        x1: { type: 'number', description: '起点 x' },
        y1: { type: 'number', description: '起点 y' },
        x2: { type: 'number', description: '终点 x' },
        y2: { type: 'number', description: '终点 y' },
        dur: { type: 'integer', description: '时长 ms，默认 300' },
      },
      required: ['x1', 'y1', 'x2', 'y2'],
      additionalProperties: false,
    },
    run: async (args) => {
      const req = { cmd: 'swipe', x1: args.x1, y1: args.y1, x2: args.x2, y2: args.y2 }
      if (args.dur) req.dur = args.dur
      return req
    },
  },
  {
    name: 'vd_text',
    description: '向虚拟屏焦点输入框写入文本（ACTION_SET_TEXT，支持任意 Unicode；失败回退 input text 仅 ASCII）。',
    parameters: {
      type: 'object',
      properties: { text: { type: 'string', description: '要输入的文本' } },
      required: ['text'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'text', text: args.text }),
  },
  {
    name: 'vd_key',
    description: '向虚拟屏发送按键（如 BACK / HOME / ENTER）。',
    parameters: {
      type: 'object',
      properties: { code: { type: 'string', description: 'keyevent 名称或键码' } },
      required: ['code'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'key', code: args.code }),
  },
  {
    name: 'vd_launch',
    description: '把指定包名的应用启动到虚拟屏上（am start --display）。',
    parameters: {
      type: 'object',
      properties: { pkg: { type: 'string', description: '包名' } },
      required: ['pkg'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'launch', pkg: args.pkg }),
  },
  {
    name: 'vd_ui_dump',
    description: '读取虚拟屏内当前窗口的控件树（shell 身份 UiAutomation，免无障碍设置）。',
    parameters: {
      type: 'object',
      properties: {
        max_depth: { type: 'integer', description: '最大深度，默认 30' },
        max_nodes: { type: 'integer', description: '最大节点数，默认 2000' },
      },
      additionalProperties: false,
    },
    run: async (args) => {
      const req = { cmd: 'ui_dump' }
      if (args.max_depth) req.max_depth = args.max_depth
      if (args.max_nodes) req.max_nodes = args.max_nodes
      return req
    },
    timeoutMs: 40000,
  },
  {
    name: 'vd_screenshot',
    description: '截取虚拟屏当前画面（实时合成图，保存为 JPEG 到工作区并返回路径）。',
    parameters: {
      type: 'object',
      properties: {
        max_width: { type: 'integer', description: '最大宽度，默认 720' },
        quality: { type: 'integer', description: 'JPEG 质量 1-100，默认 80' },
        path: { type: 'string', description: '可选：保存路径（相对当前工作区）' },
      },
      additionalProperties: false,
    },
    run: async (args, exec) => {
      const req = { cmd: 'screenshot' }
      if (args.max_width) req.max_width = args.max_width
      if (args.quality) req.quality = args.quality
      const res = await vdCall(req, { timeoutMs: 40000 })
      if (res && res.ok && typeof res.jpegBase64 === 'string') {
        try {
          const cwd = sessionCwd(exec)
          const outPath = args.path
            ? (isAbsolute(args.path) ? args.path : resolve(cwd, args.path))
            : join(cwd, `vdisp_screenshot_${Date.now()}.jpg`)
          await mkdir(dirname(outPath), { recursive: true })
          await writeFile(outPath, Buffer.from(res.jpegBase64, 'base64'))
          delete res.jpegBase64
          res.savedPath = outPath
        } catch (e) {
          res.saveError = String(e?.message || e)
        }
      }
      return res
    },
    timeoutMs: 45000,
    direct: true,
  },
  {
    name: 'vd_overlay',
    description: '查询/控制 App 在物理屏上的悬浮小窗（小窗由 App 端控制，此工具仅返回提示；daemon 会自动显示小窗）。',
    parameters: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['show', 'hide'], description: 'show 或 hide' },
        display: { type: 'integer', description: '物理屏 id：0 主屏 / 1 副屏' },
      },
      required: ['action'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: args.action === 'show' ? 'show_overlay' : 'hide_overlay' }),
  },
]

function buildView() {
  return {
    type: 'stack',
    title: '虚拟屏',
    children: [
      { type: 'metric', label: '状态', value: { $: 'data.status' } },
      { type: 'metric', label: '尺寸', value: { $: 'data.size' } },
      { type: 'metric', label: 'displayId', value: { $: 'data.displayId' } },
      { type: 'metric', label: 'Surface', value: { $: 'data.surface' } },
      { type: 'text', text: { $: 'data.hint' }, tone: 'muted' },
    ],
  }
}

async function readPanelData() {
  try {
    const st = await vdCall({ cmd: 'state' }, { timeoutMs: 1500, noStart: true })
    if (st && st.ok) {
      return {
        status: st.displayId >= 0 ? '运行中' : '未创建',
        size: `${st.w || 0}×${st.h || 0}@${st.dpi || 0}`,
        displayId: String(st.displayId),
        surface: st.surfaceAttached ? '已挂载' : '未挂载',
        hint: st.keyAuth ? 'AI 可直接调用 vd_* 工具操作虚拟屏。' : 'daemon 版本较旧，需要重启为新版。',
      }
    }
    return {
      status: '未连接',
      size: '—',
      displayId: '—',
      surface: '—',
      hint: 'daemon 未运行：AI 调 vd_create 时会自动尝试拉起；失败会返回 android_shell 命令。',
    }
  } catch {
    return {
      status: '未连接',
      size: '—',
      displayId: '—',
      surface: '—',
      hint: 'daemon 未运行。',
    }
  }
}

export function apply(ctx) {
  // 1) 给 AI 注册 vd_* 工具
  ctx.inject(['tools'], (toolsCtx) => {
    for (const def of TOOL_DEFS) {
      ctx.effect(
        () =>
          toolsCtx.tools.register({
            name: def.name,
            description: def.description,
            parameters: def.parameters,
            output: { schema: OUTPUT_SCHEMA, render: formatToolResult },
            timeoutMs: def.timeoutMs || 30000,
            execute: async (args, exec) => {
              try {
                const req = await def.run(args || {}, exec)
                if (req && req.ok === false) return req
                if (def.direct) return req
                return await vdCall(req, { timeoutMs: def.timeoutMs || 30000 })
              } catch (err) {
                return { ok: false, err: String(err?.message || err) }
              }
            },
          }),
        `vdisp: tool ${def.name}`,
      )
    }
  })

  // 2) 提示词：告诉 AI 怎么用工具、daemon 未运行时怎么用 android_shell 拉起
  ctx.inject(['systemPrompt'], (pCtx) => {
    try {
      pCtx.effect(
        () =>
          pCtx.systemPrompt.section({
            name: 'plugin:local-vdisp',
            order: 5000,
            text: () =>
              [
                '## VDisp 虚拟屏（插件 local-vdisp）',
                '操作虚拟屏用插件工具：vd_create / vd_state / vd_destroy / vd_tap / vd_longpress / vd_swipe / vd_text / vd_key / vd_launch / vd_ui_dump / vd_screenshot / vd_overlay。',
                'AI 创建虚拟屏后 App 会自动在后台显示悬浮小窗，不需要用户手动打开 VDisp。',
                '如果 vd_* 工具返回 ok:false 且带 hint.tool = android_shell：先调用 android_shell 工具执行 hint.command 启动 daemon（可能需要用户确认一次），然后再重试原工具。',
                'daemon 启动流程（固定，禁止自行探索）：① 先调 vd_state 探测 daemon 是否在运行；② 未运行（unreachable）→ 直接执行启动脚本，不要去文件系统里找/扫、不要遍历 /proc、不要翻源码；③ 启动脚本与 dex 随 APK 分发：APK 内相对位置 assets/vdisp_start.sh、assets/vdisp.dex（部署后 /data/local/tmp/vdisp_start.sh、/data/local/tmp/vdisp.dex；dex 默认用 APK 携带的，不要从 /sdcard 候选目录复制）；④ 手动启动必须用 setsid 脱离 shell 会话（普通 `nohup ... &` 会被回收）：`setsid sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &`；⑤ 等 1–2 秒后重试 vd_state。',
                '特定情况下可直接走 HTTP 接口（需要 key）：POST http://127.0.0.1:18502/cmd（Content-Type: application/json），JSON body 必须带固定 64 位 key（或请求头 X-VDisp-Key）= c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec；例：{"cmd":"state","key":"c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec"}。可用 cmd：state / create / destroy / tap / longpress / swipe / text / key / launch / screenshot / ui_dump / show_overlay / hide_overlay（无 key 返回 401）。',
                '截图后返回 savedPath；读取该文件即可查看画面。',
              ].join('\n'),
          }),
        'vdisp: system prompt section',
      )
    } catch { /* ignore */ }
  })

  // 3) dsh-go 原生界面：输入框上方状态条 + 面板
  ctx.inject(['dshGo'], (gCtx) => {
    gCtx.dshGo.strip('vd-status', (scope, emit) => {
      let stopped = false
      let timer = null
      const tick = async () => {
        const d = await readPanelData()
        if (stopped) return
        const connected = d.status === '运行中' || d.status === '未创建'
        emit({
          text: connected ? `虚拟屏 ${d.size}` : '虚拟屏 未连接',
          icon: 'computer',
          tone: connected ? 'good' : 'muted',
        })
        if (!stopped) timer = setTimeout(tick, 3000)
      }
      tick()
      return () => {
        stopped = true
        if (timer) clearTimeout(timer)
      }
    })

    gCtx.dshGo.panel('vdisp', {
      view: () => buildView(),
      data: (scope, emit) => {
        let stopped = false
        let timer = null
        const tick = async () => {
          const d = await readPanelData()
          if (stopped) return
          emit(d)
          if (!stopped) timer = setTimeout(tick, 3000)
        }
        tick()
        return () => {
          stopped = true
          if (timer) clearTimeout(timer)
        }
      },
    })
  })
}
