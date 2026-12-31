// VDisp 虚拟屏 —— DSH（DeepSeek Harness）Host 插件
//
// 把 VDisp daemon 的虚拟屏能力注册成 12 个 vd_* 工具，供 AI 直接调用：
//   - 请求走 daemon 的 HTTP 接口 http://127.0.0.1:18502/cmd（固定 key，X-VDisp-Key + body key）
//   - 功能与 Operit ToolPkg 插件、dsh-go 插件（local-vdisp）一致
//   - vd_screenshot 会把 JPEG 保存到工作区，并通过 attachments 服务把图片直接附在结果里
//   - daemon 未运行时依次尝试：本机 shell 拉起（assets 随包附带）→ DSHA 设备 shell；
//     仍失败则给出当前环境可执行的启动说明
import http from 'node:http'
import { spawnSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdir, writeFile } from 'node:fs/promises'
import { basename, dirname, extname, isAbsolute, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

export const name = 'vdisp-dsh'

/** 与 daemon / Operit / dsh-go 插件一致的固定 64 位 API key。 */
export const VDISP_KEY = 'c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec'
const DAEMON_HOST = '127.0.0.1'
const DAEMON_PORT = 18502
const DAEMON_START_ARGS = '--w=1260 --h=2100 --dpi=560 --name=vdisp'

const VD_PRESETS = {
  main: { w: 1080, h: 2400, dpi: 480 },
  secondary: { w: 422, h: 682, dpi: 180 },
  '1.5k': { w: 1260, h: 2100, dpi: 560 },
}

const HERE = dirname(fileURLToPath(import.meta.url))
const PKG_ROOT = dirname(HERE)
const ASSETS_DIR = join(PKG_ROOT, 'assets')
const WORKSPACE_DIR = dirname(PKG_ROOT)
// v3.2.6：dex / 启动脚本默认使用 APK 携带的——从已安装 APK（pm path com.vdisp.app）的
// assets/vdisp.dex、assets/vdisp_start.sh 解出到 /data/local/tmp；不再扫 /sdcard 候选目录。
const DEPLOY_FROM_APK =
  'APK=$(pm path com.vdisp.app 2>/dev/null | head -1 | sed "s/^package://"); ' +
  'if [ -n "$APK" ] && [ -s "$APK" ]; then ' +
  'unzip -p "$APK" assets/vdisp.dex > $D/vdisp.dex.new 2>/dev/null && [ -s $D/vdisp.dex.new ] && mv -f $D/vdisp.dex.new $D/vdisp.dex; ' +
  'unzip -p "$APK" assets/vdisp_start.sh > $D/vdisp_start.sh.new 2>/dev/null && [ -s $D/vdisp_start.sh.new ] && mv -f $D/vdisp_start.sh.new $D/vdisp_start.sh; ' +
  'fi; '

function errorText(err) {
  return String(err?.message || err)
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms))
}

/** 拉起 daemon 的 shell 命令（仅在具备设备 shell 的环境执行）。 */
function startCommand() {
  return (
    'D=/data/local/tmp; ' +
    DEPLOY_FROM_APK +
    // APK 解不出来时退回插件自带 assets（tgz 内 assets/vdisp.dex、assets/vdisp_start.sh）
    `if [ ! -s $D/vdisp.dex ] && [ -s "${ASSETS_DIR}/vdisp.dex" ]; then cp -f "${ASSETS_DIR}/vdisp.dex" $D/vdisp.dex; fi; ` +
    `if [ ! -s $D/vdisp_start.sh ] && [ -s "${ASSETS_DIR}/vdisp_start.sh" ]; then cp -f "${ASSETS_DIR}/vdisp_start.sh" $D/vdisp_start.sh; fi; ` +
    'chmod 755 $D/vdisp_start.sh 2>/dev/null; ' +
    // v3.2.3：pid 会被系统循环复用，kill 前校验 /proc/<pid>/cmdline 是 com.vdisp.Daemon，避免误杀无关进程
    'P=$(cat $D/vdisp.pid 2>/dev/null); ' +
    'if [ -n "$P" ] && [ -d /proc/$P ] && tr "\\0" " " < /proc/$P/cmdline 2>/dev/null | grep -q "com.vdisp.Daemon"; then kill $P 2>/dev/null; sleep 1; fi; ' +
    `setsid sh $D/vdisp_start.sh ${DAEMON_START_ARGS} >> $D/vdisp.log 2>&1 < /dev/null & echo $! > $D/vdisp.pid`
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
          } catch {
            resolvePromise({ ok: false, err: `daemon 返回了非 JSON 响应（HTTP ${res.statusCode}）：${text.slice(0, 200)}` })
          }
        })
      },
    )
    req.on('timeout', () => { req.destroy(new Error('timeout')) })
    req.on('error', (err) => reject(err))
    req.end(body)
  })
}

/** 探测 daemon；不可达或返回非 ok 时得到 null。 */
async function probeState(timeoutMs = 1500) {
  try {
    const st = await httpCall({ cmd: 'state' }, timeoutMs)
    return st && st.ok === true ? st : null
  } catch {
    return null
  }
}

/** 在能直接看到 Android /data/local/tmp 的主机上，用 sh 拉起 daemon。 */
function tryDirectSpawn() {
  if (!existsSync('/system/bin/sh') || !existsSync('/data/local/tmp')) return false
  try {
    spawnSync('/system/bin/sh', ['-c', startCommand()], { timeout: 8000, stdio: 'ignore' })
    return true
  } catch {
    return false
  }
}

/** DSHA 设备 shell（自动选择 root / Shizuku / ADB）；策略不允许时由包装器拦截，这里只记录结果。 */
function tryDeviceShell() {
  const wrapper = '/root/dsh-bin/adb-shell'
  if (!existsSync(wrapper)) return false
  try {
    const r = spawnSync(wrapper, [startCommand()], { timeout: 8000, stdio: 'ignore' })
    return r.status === 0
  } catch {
    return false
  }
}

/** 当前环境可用的 daemon 启动指引。 */
function buildStartHint(ctx) {
  const command = startCommand()
  const hint = { command }
  let androidShellTool = null
  try {
    const tools = ctx.get('tools')
    if (tools && typeof tools.get === 'function') androidShellTool = tools.get('android_shell') ? 'android_shell' : null
  } catch { /* ignore */ }
  if (androidShellTool) {
    hint.tool = androidShellTool
    return hint
  }
  if (existsSync('/root/.dsh/.bridge_port')) {
    hint.text = '在手机上打开 VDisp 控制台，点「启动 daemon」（需要 Shizuku）；或在 Operit 中调用任意 vd_* 工具一次，让 Operit 侧插件自动部署并拉起 daemon。启动后重试。'
  } else {
    hint.text = '在手机上打开 VDisp 控制台点「启动 daemon」（需要 Shizuku），或用具备设备 shell 的工具执行下面的命令。启动后重试。'
  }
  return hint
}

let ensureInFlight = null

async function ensureDaemon(ctx) {
  if (ensureInFlight) return ensureInFlight
  ensureInFlight = (async () => {
    const first = await probeState(1800)
    if (first && first.keyAuth) return { ok: true }
    // 旧版 daemon（无 key 鉴权）或未运行：尝试重新拉起。
    // 本环境没有任何可用的拉起途径时直接返回指引，不再白等轮询。
    const attempted = tryDirectSpawn() || tryDeviceShell()
    if (attempted) {
      for (let i = 0; i < 12; i++) {
        await sleep(400)
        const st = await probeState(1000)
        if (st && st.keyAuth) return { ok: true }
      }
    }
    if (first && !first.keyAuth) {
      return { ok: false, err: 'daemon 版本过旧（无 key 鉴权），需要重启 daemon 为新版（v3.2+）', hint: buildStartHint(ctx) }
    }
    return { ok: false, err: 'daemon 未运行（daemon_not_running）', hint: buildStartHint(ctx) }
  })().catch(() => ({ ok: false, err: 'daemon 未运行（daemon_not_running）', hint: buildStartHint(ctx) }))
  const res = await ensureInFlight
  ensureInFlight = null
  return res
}

async function vdCall(payload, opts = {}) {
  const timeoutMs = opts.timeoutMs || 20000
  try {
    return await httpCall(payload, timeoutMs)
  } catch (err) {
    if (opts.noStart) return { ok: false, err: 'daemon 不可达：' + errorText(err) }
    const ensured = await ensureDaemon(opts.ctx)
    if (!ensured.ok) return { ok: false, err: ensured.err, hint: ensured.hint }
    try {
      return await httpCall(payload, timeoutMs)
    } catch (err2) {
      return { ok: false, err: 'daemon 不可达：' + errorText(err2), hint: buildStartHint(opts.ctx) }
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

/** 截图统一存成 .jpg，避免把 JPEG 字节写进 .png 之类的扩展名。 */
function jpegPath(p) {
  const ext = extname(p)
  if (/^\.(jpe?g)$/i.test(ext)) return p
  return ext ? p.slice(0, -ext.length) + '.jpg' : p + '.jpg'
}

function formatToolResult(_args, value) {
  if (!value || typeof value !== 'object') return [{ type: 'text', text: String(value) }]
  if (value.ok === false) {
    const lines = [`失败：${value.err || '未知错误'}`]
    const h = value.hint
    if (h && h.tool && h.command) {
      lines.push(`VDisp daemon 未运行。调用 ${h.tool} 工具执行下面命令后再重试：`)
      lines.push(h.command)
    } else if (h && h.text) {
      lines.push(`启动 VDisp daemon：${h.text}`)
    } else if (h && h.command) {
      lines.push('启动 VDisp daemon 后再重试：')
      lines.push(h.command)
    }
    return [{ type: 'text', text: lines.join('\n') }]
  }
  const hasImage = Boolean(value.image && typeof value.image === 'object' && typeof value.image.attachmentId === 'string')
  let text
  if (hasImage) {
    const { image: _image, ...rest } = value
    text = JSON.stringify(rest, null, 2)
  } else {
    text = JSON.stringify(value, null, 2)
  }
  if (text.length > 6000) text = text.slice(0, 6000) + '\n…（已截断）'
  const blocks = [{ type: 'text', text }]
  if (hasImage) blocks.push({ type: 'image', attachment: value.image })
  return blocks
}

const OUTPUT_SCHEMA = {
  type: 'object',
  properties: {
    ok: { type: 'boolean' },
    image: {
      type: 'object',
      additionalProperties: true,
      properties: {
        attachmentId: { type: 'string' },
        mediaType: { type: 'string' },
        bytes: { type: 'number' },
        width: { type: 'number' },
        height: { type: 'number' },
        name: { type: 'string' },
      },
    },
  },
  required: ['ok'],
  additionalProperties: true,
}

const baseProps = {
  preset: {
    type: 'string',
    enum: ['main', 'secondary', '1.5k'],
    description: '尺寸预设：main 1080×2400@480 / secondary 422×682@180 / 1.5k 1260×2100@560',
  },
  w: { type: 'integer', description: '虚拟屏宽度（逻辑像素）' },
  h: { type: 'integer', description: '虚拟屏高度（逻辑像素）' },
  dpi: { type: 'integer', description: '虚拟屏 densityDpi' },
  name: { type: 'string', description: '虚拟屏名称' },
}

const TOOL_DEFS = [
  {
    name: 'vd_create',
    description: '创建（或按新尺寸重建）虚拟屏，首次创建会自动在物理屏显示 VDisp 悬浮小窗，无需手动打开 App。不传尺寸时沿用当前/初始 1080×2400@480；可用 preset 或 w/h/dpi 指定。返回 displayId。',
    parameters: { type: 'object', properties: baseProps, additionalProperties: false },
    timeoutMs: 30000,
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
  },
  {
    name: 'vd_state',
    description: '查询 VDisp 虚拟屏当前状态：displayId、宽高、dpi、悬浮小窗 Surface 是否已挂载、daemon owner 是否在线、旋转、HTTP 接口是否暴露等。',
    parameters: { type: 'object', properties: {}, additionalProperties: false },
    isConcurrencySafe: () => true,
    run: async () => ({ cmd: 'state' }),
  },
  {
    name: 'vd_destroy',
    description: '销毁虚拟屏（虚拟屏里运行的应用随之退出），daemon 保留。',
    parameters: { type: 'object', properties: {}, additionalProperties: false },
    run: async () => ({ cmd: 'destroy' }),
  },
  {
    name: 'vd_tap',
    description: '在虚拟屏坐标 (x,y) 点击一次（毫秒级注入）。坐标是虚拟屏逻辑像素（宽高见 vd_state）。',
    parameters: {
      type: 'object',
      properties: {
        x: { type: 'number', description: 'x 坐标（虚拟屏逻辑像素）' },
        y: { type: 'number', description: 'y 坐标（虚拟屏逻辑像素）' },
      },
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
        x: { type: 'number', description: 'x 坐标（虚拟屏逻辑像素）' },
        y: { type: 'number', description: 'y 坐标（虚拟屏逻辑像素）' },
        dur: { type: 'integer', description: '长按时长 ms，默认 600' },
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
    description: '在虚拟屏上从 (x1,y1) 滑动到 (x2,y2)。',
    parameters: {
      type: 'object',
      properties: {
        x1: { type: 'number', description: '起点 x' },
        y1: { type: 'number', description: '起点 y' },
        x2: { type: 'number', description: '终点 x' },
        y2: { type: 'number', description: '终点 y' },
        dur: { type: 'integer', description: '滑动时长 ms，默认 300' },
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
    description: '向虚拟屏当前焦点输入框写入文字（支持中文等任意 Unicode）；没有焦点时先用 vd_tap 点中输入框。',
    parameters: {
      type: 'object',
      properties: { text: { type: 'string', description: '要输入的文字' } },
      required: ['text'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'text', text: args.text }),
  },
  {
    name: 'vd_key',
    description: '向虚拟屏发送按键，如 BACK / HOME / ENTER / DEL / KEYCODE_BACK 等 keyevent 名称或键码。',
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
    description: '在虚拟屏中启动指定包名的应用（不打断物理屏前台）。',
    parameters: {
      type: 'object',
      properties: { pkg: { type: 'string', description: '应用包名，如 com.android.settings' } },
      required: ['pkg'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: 'launch', pkg: args.pkg }),
  },
  {
    name: 'vd_ui_dump',
    description: '读取虚拟屏当前窗口的控件树（文本、resourceId、bounds、可点击/可滚动等），用于定位控件坐标；无需无障碍设置。',
    parameters: {
      type: 'object',
      properties: {
        max_depth: { type: 'integer', description: '最大深度，默认 30' },
        max_nodes: { type: 'integer', description: '最大节点数，默认 2000' },
      },
      additionalProperties: false,
    },
    timeoutMs: 40000,
    isConcurrencySafe: () => true,
    run: async (args) => {
      const req = { cmd: 'ui_dump' }
      if (args.max_depth) req.max_depth = args.max_depth
      if (args.max_nodes) req.max_nodes = args.max_nodes
      return req
    },
  },
  {
    name: 'vd_screenshot',
    description: '截取虚拟屏当前画面（JPEG）：图片会直接附在结果里，同时保存到工作区，savedPath 为文件路径。可用 max_width / quality 控制大小。',
    parameters: {
      type: 'object',
      properties: {
        max_width: { type: 'integer', description: '输出图片最大宽度，默认 720' },
        quality: { type: 'integer', description: 'JPEG 质量 1-100，默认 80' },
        path: { type: 'string', description: '可选：保存路径（统一存为 .jpg）；相对路径按当前工作区解析' },
      },
      additionalProperties: false,
    },
    direct: true,
    isConcurrencySafe: () => true,
    timeoutMs: 45000,
    run: async (args, exec, ctx) => {
      const req = { cmd: 'screenshot' }
      if (args.max_width) req.max_width = args.max_width
      if (args.quality) req.quality = args.quality
      const res = await vdCall(req, { timeoutMs: 45000, ctx })
      if (!res || res.ok === false) return res
      const b64 = typeof res.jpegBase64 === 'string' ? res.jpegBase64 : ''
      delete res.jpegBase64
      if (!b64) {
        res.note = 'daemon 未返回图片数据'
        return res
      }
      const cwd = sessionCwd(exec)
      const outPath = jpegPath(
        args.path
          ? (isAbsolute(args.path) ? args.path : resolve(cwd, args.path))
          : join(cwd, `vdisp_screenshot_${Date.now()}.jpg`),
      )
      const bytes = Buffer.from(b64, 'base64')
      try {
        await mkdir(dirname(outPath), { recursive: true })
        await writeFile(outPath, bytes)
        res.savedPath = outPath
      } catch (e) {
        res.saveError = errorText(e)
      }
      // 通过 DSH 的 attachments 服务把图片作为模型可读的 image block 返回
      try {
        const attachments = ctx.get('attachments')
        if (attachments && typeof attachments.saveImage === 'function') {
          res.image = await attachments.saveImage({ data: bytes, mediaType: 'image/jpeg', name: basename(outPath) })
        }
      } catch (e) {
        res.imageError = errorText(e)
      }
      return res
    },
  },
  {
    name: 'vd_overlay',
    description: '显示或收起物理屏上的 VDisp 悬浮小窗：show 重新显示小窗；hide 收起小窗（虚拟屏保留）。',
    parameters: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['show', 'hide'], description: 'show 显示小窗 / hide 收起小窗' },
        display: { type: 'integer', description: '保留参数（兼容 Operit / dsh-go 插件）；小窗显示位置由 App 端决定' },
      },
      required: ['action'],
      additionalProperties: false,
    },
    run: async (args) => ({ cmd: args.action === 'show' ? 'show_overlay' : 'hide_overlay' }),
  },
]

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
            ...(def.isConcurrencySafe ? { isConcurrencySafe: def.isConcurrencySafe } : {}),
            execute: async (args, exec) => {
              try {
                const req = await def.run(args || {}, exec, ctx)
                if (req && req.ok === false) return req
                if (def.direct) return req
                return await vdCall(req, { timeoutMs: def.timeoutMs || 30000, ctx })
              } catch (err) {
                return { ok: false, err: errorText(err) }
              }
            },
          }),
        `vdisp: tool ${def.name}`,
      )
    }
  })

  // 2) 给模型的简短使用说明（工具细节都在各自 description 里，这里只讲流程与环境事实）
  ctx.inject(['systemPrompt'], (pCtx) => {
    try {
      pCtx.effect(
        () =>
          pCtx.systemPrompt.section({
            name: 'plugin:vdisp-dsh',
            order: 5000,
            text: () =>
              [
                '## VDisp 虚拟屏（插件 vdisp-dsh）',
                '用 vd_* 工具操作独立虚拟屏：vd_state 查状态；vd_create 建屏（App 会自动在物理屏显示悬浮小窗，无需手动打开 VDisp）；vd_launch 在虚拟屏里启动应用；vd_ui_dump / vd_screenshot 观察（截图会直接返回画面）；vd_tap / vd_longpress / vd_swipe / vd_text / vd_key 操作；vd_destroy 销毁。',
                'vd_* 坐标一律使用虚拟屏逻辑像素（宽高见 vd_state）。',
                '所有 vd_* 工具在 daemon 未运行时会自动尝试拉起；仍失败时按结果里的启动说明处理后重试。',
                'daemon 启动流程（固定，禁止自行探索）：① 先调 vd_state 探测 daemon 是否在运行；② 未运行（unreachable）→ 直接执行启动脚本，不要去文件系统里找/扫、不要遍历 /proc、不要翻源码；③ 启动脚本与 dex 随 APK 分发：APK 内相对位置 assets/vdisp_start.sh、assets/vdisp.dex（部署后 /data/local/tmp/vdisp_start.sh、/data/local/tmp/vdisp.dex；dex 默认用 APK 携带的，不要从 /sdcard 候选目录复制）；④ 手动启动必须用 setsid 脱离 shell 会话（普通 `nohup ... &` 会被回收）：`setsid sh /data/local/tmp/vdisp_start.sh --w=1260 --h=2100 --dpi=560 --name=vdisp >> /data/local/tmp/vdisp.log 2>&1 < /dev/null &`；⑤ 等 1–2 秒后重试 vd_state。',
                '特定情况下可直接走 HTTP 接口（需要 key）：POST http://127.0.0.1:18502/cmd（Content-Type: application/json），JSON body 必须带固定 64 位 key（或请求头 X-VDisp-Key）= c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec；例：{"cmd":"state","key":"c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec"}。可用 cmd：state / create / destroy / tap / longpress / swipe / text / key / launch / screenshot / ui_dump / show_overlay / hide_overlay（无 key 返回 401）。',
              ].join('\n'),
          }),
        'vdisp: system prompt section',
      )
    } catch { /* ignore */ }
  })
}
