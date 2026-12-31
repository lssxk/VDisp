package com.vdisp;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import com.vdisp.ipc.VdIpc;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * VDisp v2 daemon。shell 身份（uid 2000）通过 app_process 运行。
 *
 *   CLASSPATH=/data/local/tmp/vdisp.dex app_process /system/bin com.vdisp.Daemon \
 *     --w=1080 --h=2400 --dpi=480 --name=vdisp --pkg=com.vdisp.app \
 *     --port=18500 --fport=18501 --hport=18502 --state=/data/local/tmp/vdisp_state.json --auto-exit=5000
 *
 * 三条入口共用 exec(json)：
 *   - Binder（VdServer，TX_EXEC）—— App
 *   - TCP 127.0.0.1:18500 行 JSON —— vd.py 脚本（兼容 v0.1）
 *   - HTTP 127.0.0.1:18502 POST /cmd —— Operit ToolPkg 插件
 */
public class Daemon {

    static Context ctx;
    static VdDisplay display;
    static DisplayInput input;
    static ShellUiAutomation automation;
    static VdServer server;

    static int tcpCtrlPort = 18500;
    static int tcpFramesPort = 18501;
    static int httpPort = 18502;
    static String appPkg = "com.vdisp.app";
    static String stateFile = "/data/local/tmp/vdisp_state.json";
    static volatile long autoExitMs = 5000;
    static volatile int frameQuality = 75;
    /** 是否允许 Operit 侧（HTTP 18502）调用接口；App 控制台开关控制。 */
    static volatile boolean exposed = true;
    /** 启动时是否自动拉起后台小窗（App 控制栏启动 daemon 时传 --no-overlay 关闭）。 */
    static boolean autoOverlayOnStart = true;

    static volatile boolean hadOwner = false;
    static volatile boolean ownerAlive = false;
    static volatile long ownerDiedAt = 0;

    public static void main(String[] args) {
        log("starting v2, args=" + java.util.Arrays.toString(args));
        int w = 1080, h = 2400, dpi = 480;
        String name = "vdisp";
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--w=")) w = parseInt(a.substring(4), w);
            else if (a.startsWith("--h=")) h = parseInt(a.substring(4), h);
            else if (a.startsWith("--dpi=")) dpi = parseInt(a.substring(6), dpi);
            else if (a.startsWith("--name=")) name = a.substring(7);
            else if (a.startsWith("--port=")) tcpCtrlPort = parseInt(a.substring(7), tcpCtrlPort);
            else if (a.startsWith("--fport=")) tcpFramesPort = parseInt(a.substring(8), tcpFramesPort);
            else if (a.startsWith("--hport=")) httpPort = parseInt(a.substring(8), httpPort);
            else if (a.startsWith("--pkg=")) appPkg = a.substring(6);
            else if (a.startsWith("--state=")) stateFile = a.substring(8);
            else if (a.startsWith("--auto-exit=")) autoExitMs = parseInt(a.substring(12), (int) autoExitMs);
            else if (a.equals("--no-overlay")) autoOverlayOnStart = false;
        }
        if (probeExisting()) {
            log("another vdisp daemon already serving port " + tcpCtrlPort + ", exit");
            return;
        }
        relaxHiddenApi();
        Looper.prepareMainLooper();
        try {
            initContext();
        } catch (Throwable t) {
            log("FATAL initContext: " + t);
            t.printStackTrace(System.out);
            return;
        }
        try {
            display = new VdDisplay(ctx);
            input = new DisplayInput();
            automation = new ShellUiAutomation(ctx);
            server = new VdServer();
        } catch (Throwable t) {
            log("FATAL init components: " + t);
            t.printStackTrace(System.out);
            return;
        }
        // 先把虚拟屏建起来（无 surface；App 连上后 attachSurface 再 setSurface）
        try {
            display.create(w, h, dpi, name, null);
            if (autoOverlayOnStart) requestOverlayShow();  // 启动即拉起，不打开 App 也能显示小窗
        } catch (Throwable t) {
            log("WARN initial create failed: " + t);
        }
        saveState();

        new Thread(new Runnable() { public void run() { ctrlServer(); } }, "vdisp-ctrl").start();
        new Thread(new Runnable() { public void run() { frameServer(); } }, "vdisp-frames").start();
        HttpApi.start(httpPort);
        new Thread(new Runnable() { public void run() { autoExitWatcher(); } }, "vdisp-auto-exit").start();
        new Thread(new Runnable() { public void run() { handshakeLoop(); } }, "vdisp-handshake").start();
        new Thread(new Runnable() { public void run() { orientationLockLoop(); } }, "vdisp-orient-lock").start();

        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            public void run() {
                log("shutdown hook: releasing display " + currentDisplayId());
                try { if (display != null) display.destroy(); } catch (Throwable t) { /* ignore */ }
                saveState();
            }
        }, "vdisp-shutdown"));

        log("ready (v2), displayId=" + currentDisplayId());
        Looper.loop();
    }

    static int parseInt(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }

    static void log(String s) {
        System.out.println("VDISP " + s);
        System.out.flush();
    }

    /** 探测是否已有 daemon 在监听 ctrl 端口（多实例防重）。 */
    static boolean probeExisting() {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", tcpCtrlPort), 600);
            s.setSoTimeout(600);
            s.getOutputStream().write(("{\"cmd\":\"ping\",\"key\":\"" + VdIpc.API_KEY + "\"}\n")
                    .getBytes(StandardCharsets.UTF_8));
            s.getOutputStream().flush();
            byte[] buf = new byte[128];
            int n = s.getInputStream().read(buf);
            if (n > 0) return new String(buf, 0, n, StandardCharsets.UTF_8).contains("\"ok\":true");
        } catch (Throwable t) {
            // 连不上 = 没有实例在跑
        } finally {
            try { if (s != null) s.close(); } catch (Exception e) { /* ignore */ }
        }
        return false;
    }

    static void relaxHiddenApi() {
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Method getRuntime = vm.getDeclaredMethod("getRuntime");
            getRuntime.setAccessible(true);
            Object rt = getRuntime.invoke(null);
            Method setEx = vm.getDeclaredMethod("setHiddenApiExemptions", String[].class);
            setEx.setAccessible(true);
            setEx.invoke(rt, (Object) new String[]{"L"});
            log("hidden api exemptions set");
        } catch (Throwable t) {
            log("relaxHiddenApi failed: " + t);
        }
    }

    static void initContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Method systemMain = at.getDeclaredMethod("systemMain");
        systemMain.setAccessible(true);
        Object activityThread = systemMain.invoke(null);
        Method getSystemContext = at.getDeclaredMethod("getSystemContext");
        getSystemContext.setAccessible(true);
        ctx = (Context) getSystemContext.invoke(activityThread);
        // 系统 Context 的 packageName 是 "android"，与 uid 2000(shell) 不匹配，
        // DisplayManagerService 会抛 "packageName must match the calling uid"。
        ctx = new android.content.ContextWrapper(ctx) {
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
        };
        log("ctx pkg=" + ctx.getPackageName());
    }

    static void saveState() {
        try {
            JSONObject o = new JSONObject();
            o.put("displayId", currentDisplayId());
            o.put("w", display == null ? 0 : display.width());
            o.put("h", display == null ? 0 : display.height());
            o.put("dpi", display == null ? 0 : display.dpi());
            o.put("name", display == null ? "" : display.name());
            o.put("ctrlPort", tcpCtrlPort);
            o.put("framesPort", tcpFramesPort);
            o.put("httpPort", httpPort);
            o.put("surfaceAttached", display != null && display.hasSurface());
            o.put("ownerAlive", ownerAlive);
            o.put("ts", System.currentTimeMillis());
            java.io.FileOutputStream fos = new java.io.FileOutputStream(stateFile);
            try { fos.write(o.toString().getBytes(StandardCharsets.UTF_8)); } finally { fos.close(); }
        } catch (Throwable t) {
            log("saveState err " + t);
        }
    }

    // ---------------- Binder 回调入口 ----------------

    static int currentDisplayId() {
        return display == null ? -1 : display.displayId();
    }

    /** App 把 SurfaceView 的 Surface 传进来：已有屏则 setSurface，否则 create。返回 displayId。 */
    static synchronized int attachSurface(Surface surface, int w, int h, int dpi) throws Exception {
        if (display == null) throw new IllegalStateException("display manager not ready");
        int cur = display.displayId();
        boolean sizeMatches = cur >= 0 && display.width() == w && display.height() == h && display.dpi() == dpi;
        if (sizeMatches) {
            display.setSurface(surface);
        } else {
            display.create(w, h, dpi, display.name(), surface);
        }
        saveState();
        log("attachSurface -> displayId=" + display.displayId() + " " + w + "x" + h + "@" + dpi);
        return display.displayId();
    }

    static synchronized void detachSurface() {
        if (display != null) display.setSurface(null);
        saveState();
        log("detachSurface");
    }

    /** 逐事件触摸：App 端 MotionEvent 经 Binder Parcel 直接重建，注入虚拟屏。 */
    static void handleMotion(MotionEvent ev) {
        int displayId = currentDisplayId();
        if (displayId < 0 || ev == null) return;
        try {
            input.send(ev, displayId);
            if (motionLogCount < 6) {
                motionLogCount++;
                log("handleMotion ok action=" + ev.getActionMasked() + " x=" + ev.getX() + " y=" + ev.getY());
            }
        } catch (Throwable t) {
            log("handleMotion err: " + t);
        }
    }

    static volatile int motionLogCount = 0;

    static void onOwnerAttached() {
        hadOwner = true;
        ownerAlive = true;
        ownerDiedAt = 0;
        log("owner attached");
        saveState();
    }

    static void onOwnerDied() {
        ownerAlive = false;
        ownerDiedAt = System.currentTimeMillis();
        log("owner died");
        // 立即把虚拟屏输出摘掉，避免 SurfaceFlinger 拿着已死的 buffer
        try { if (display != null) display.setSurface(null); } catch (Throwable t) { /* ignore */ }
        saveState();
    }

    // ---------------- 握手（daemon → App 推送 Binder） ----------------

    /**
     * App 无法主动连 daemon 的 Binder，所以 daemon 启动后主动把 VdServer 推给 App：
     *  1) 广播 ACTION_SERVER_READY（App 以 permission=DUMP 注册，只接受 shell/system 发送）；
     *  2) 同时尝试 ContentResolver.call(content://com.vdisp.app.bridge, "endpoint")。
     * 循环常驻：owner 未连上时 1.5s 一次，已连上时 3s 一次（App 重启后能重新拿到 Binder）。
     */
    static void handshakeLoop() {
        int attempts = 0;
        while (true) {
            attempts++;
            if (server == null) break;
            try { sendEndpointBroadcast(); } catch (Throwable t) {
                if (attempts == 1) log("handshake broadcast err: " + t);
            }
            try { callProvider(); } catch (Throwable t) {
                if (attempts == 1) log("handshake provider err: " + t);
            }
            if (attempts == 1) log("handshake started (broadcast + provider)");
            try {
                Thread.sleep(ownerAlive ? 3000 : 1500);
            } catch (InterruptedException e) { return; }
        }
    }

    /** 官方 ShellContext.handoff 同款：以 shell 身份发广播（IActivityManager.broadcastIntent）。 */
    private static boolean sendEndpointBroadcast() {
        try {
            Bundle endpoint = new Bundle();
            endpoint.putBinder(VdIpc.EXTRA_SERVER, server);
            Intent intent = new Intent(VdIpc.ACTION_SERVER_READY);
            intent.setPackage(appPkg);
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            intent.putExtra(VdIpc.EXTRA_ENDPOINT, endpoint);
            return broadcastToApp(intent);
        } catch (Throwable t) {
            log("sendEndpointBroadcast err: " + t);
            return false;
        }
    }

    /** 通用：以 shell 身份给 App 发广播（App 的接收器要求发送方持 DUMP，shell 满足）。 */
    private static boolean broadcastToApp(Intent intent) {
        try {
            // 必须带 FLAG_RECEIVER_INCLUDE_BACKGROUND(0x01000000)：
            // 否则 App 在后台时系统按 "skipped by policy: Background execution not allowed"
            // 静默丢弃（enqueue 后不 dispatch），比如 text 的无障碍回退、SHOW_OVERLAY。
            intent.addFlags(0x01000000);
            Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            Method m = Class.forName("android.app.IActivityManager").getMethod("broadcastIntent",
                    Class.forName("android.app.IApplicationThread"), Intent.class, String.class,
                    Class.forName("android.content.IIntentReceiver"), int.class, String.class, Bundle.class,
                    String[].class, int.class, Bundle.class, boolean.class, boolean.class, int.class);
            int userId = 0;
            try {
                Class<?> uh = Class.forName("android.os.UserHandle");
                userId = (Integer) uh.getMethod("myUserId").invoke(null);
            } catch (Throwable t) { userId = 0; }
            int result = (Integer) m.invoke(am, null, intent, null, null, 0, null, null,
                    null, -1, null, false, false, userId);
            return result == 0;
        } catch (Throwable t) {
            log("broadcastToApp err: " + t);
            return false;
        }
    }

    private static volatile long lastOverlayBroadcastAt = 0;

    /** 通知 App 后台显示小窗（不打开 MainActivity）。 */
    static void requestOverlayShow() {
        long now = System.currentTimeMillis();
        if (now - lastOverlayBroadcastAt < 800) return;
        lastOverlayBroadcastAt = now;
        // ownerAlive 可能只是 App 主界面在后台活着（无 Surface），广播又会被 ROM 拦，
        // 所以只有「owner 活着且已经有 Surface」才不用走 am start 唤醒。
        final boolean needWake = !ownerAlive || display == null || !display.hasSurface();
        new Thread(new Runnable() {
            public void run() {
                try {
                    Intent intent = new Intent(VdIpc.ACTION_SHOW_OVERLAY);
                    intent.setPackage(appPkg);
                    intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    intent.putExtra(VdIpc.EXTRA_DISPLAY, 0);
                    boolean ok = broadcastToApp(intent);
                    log("requestOverlayShow broadcast -> " + ok);
                } catch (Throwable t) {
                    log("requestOverlayShow broadcast err: " + t);
                }
                // 进程未活（或 ROM 拦截后台广播自启动，如 vivo）→ 用 am start 透明入口唤醒
                if (needWake) {
                    try {
                        String out = exec("/system/bin/am", "start",
                                "-n", appPkg + "/.OverlayStarter",
                                "--user", "0",
                                "-f", "0x10000020",
                                "--activity-no-animation",
                                "--activity-exclude-from-recents",
                                "--ei", VdIpc.EXTRA_DISPLAY, "0");
                        log("requestOverlayShow am start -> " + out);
                    } catch (Throwable t) {
                        log("requestOverlayShow am start err: " + t);
                    }
                }
            }
        }, "vdisp-show-overlay").start();
    }

    /** 通知 App 收起后台小窗。 */
    static void requestOverlayHide() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Intent intent = new Intent(VdIpc.ACTION_HIDE_OVERLAY);
                    intent.setPackage(appPkg);
                    intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    broadcastToApp(intent);
                } catch (Throwable t) {
                    log("requestOverlayHide err: " + t);
                }
            }
        }, "vdisp-hide-overlay").start();
    }

    /** 备用：ContentResolver.call 到 App 的 VdBridgeProvider。 */
    private static boolean callProvider() {
        try {
            Bundle extras = new Bundle();
            extras.putBinder(VdIpc.EXTRA_SERVER, server);
            Bundle out = ctx.getContentResolver().call(
                    android.net.Uri.parse("content://" + appPkg + ".bridge"), "endpoint", null, extras);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------- TCP ctrl（JSON line，兼容 v0.1 / vd.py） ----------------

    static void ctrlServer() {
        try {
            ServerSocket srv = new ServerSocket(tcpCtrlPort, 16, InetAddress.getByName("127.0.0.1"));
            log("ctrl server ready (tcp " + tcpCtrlPort + ")");
            while (true) {
                final Socket c = srv.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() { handleCtrlClient(c); }
                }, "vdisp-ctrl-client");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable t) {
            log("ctrl server err " + t);
        }
    }

    static void handleCtrlClient(Socket c) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            OutputStream os = c.getOutputStream();
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                String resp;
                try {
                    JSONObject req = new JSONObject(line);
                    if (!VdIpc.API_KEY.equals(req.optString("key", ""))) {
                        resp = "{\"ok\":false,\"err\":\"unauthorized (bad or missing key)\"}";
                        os.write((resp + "\n").getBytes(StandardCharsets.UTF_8));
                        os.flush();
                        break;
                    }
                    resp = exec(line);
                } catch (Throwable t) {
                    resp = "{\"ok\":false,\"err\":" + JSONObject.quote(String.valueOf(t)) + "}";
                }
                os.write((resp + "\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } catch (Throwable t) {
            // 客户端断开
        } finally {
            try { c.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    // ---------------- 帧端口（兼容 vd.py frame：按需截一张） ----------------

    static void frameServer() {
        try {
            ServerSocket srv = new ServerSocket(tcpFramesPort, 8, InetAddress.getByName("127.0.0.1"));
            log("frame server ready (tcp " + tcpFramesPort + ")");
            while (true) {
                final Socket c = srv.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() { handleFrameClient(c); }
                }, "vdisp-frame-client");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable t) {
            log("frame server err " + t);
        }
    }

    static void handleFrameClient(Socket c) {
        try {
            c.setSoTimeout(3000);
            c.setTcpNoDelay(true);
            // 鉴权：客户端连上后先发一行 key（原始 key 或 {"key":"..."}），校验失败不发帧直接断开
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            String line = br.readLine();
            String authKey = "";
            if (line != null) {
                line = line.trim();
                if (line.startsWith("{")) {
                    try { authKey = new JSONObject(line).optString("key", ""); } catch (Throwable t) { authKey = ""; }
                } else {
                    authKey = line;
                }
            }
            if (!VdIpc.API_KEY.equals(authKey)) {
                log("frame client unauthorized");
                return;
            }
            c.setSoTimeout(15000);
            int displayId = currentDisplayId();
            if (displayId < 0) return;
            Bitmap bmp = automation.screenshot(displayId);
            byte[] jpg;
            try {
                jpg = ShellUiAutomation.encodeJpeg(bmp, 0, 75);
            } finally {
                bmp.recycle();
            }
            byte[] head = ByteBuffer.allocate(4).putInt(jpg.length).array();
            OutputStream os = c.getOutputStream();
            os.write(head);
            os.write(jpg);
            os.flush();
        } catch (Throwable t) {
            log("frame client err: " + t);
        } finally {
            try { c.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    // ---------------- 自动退出 ----------------

    static void autoExitWatcher() {
        if (autoExitMs <= 0) {
            log("auto-exit disabled");
            return;
        }
        log("auto-exit watcher: grace=" + autoExitMs + "ms");
        while (true) {
            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
            try {
                if (!hadOwner || ownerAlive || ownerDiedAt == 0) continue;
                long now = System.currentTimeMillis();
                if (now - ownerDiedAt >= autoExitMs) {
                    log("owner gone for " + (now - ownerDiedAt) + "ms, auto exit");
                    if (display != null) display.destroy();
                    saveState();
                    new Thread(new Runnable() {
                        public void run() {
                            try { Thread.sleep(100); } catch (Exception e) { /* ignore */ }
                            System.exit(0);
                        }
                    }, "vdisp-auto-exit-now").start();
                    return;
                }
            } catch (Throwable t) {
                log("auto-exit watcher err " + t);
            }
        }
    }

    // ---------------- exec：所有命令的统一入口 ----------------

    static synchronized String exec(String json) throws Exception {
        JSONObject req;
        try {
            req = new JSONObject(json);
        } catch (Exception e) {
            req = new JSONObject();
            req.put("cmd", "ping");
        }
        String cmd = req.optString("cmd", "");
        JSONObject res = new JSONObject();
        try {
            switch (cmd) {
                case "ping":
                    res.put("ok", true);
                    res.put("displayId", currentDisplayId());
                    res.put("v", 2);
                    break;
                case "state":
                    res.put("ok", true);
                    res.put("displayId", currentDisplayId());
                    res.put("w", display == null ? 0 : display.width());
                    res.put("h", display == null ? 0 : display.height());
                    res.put("dpi", display == null ? 0 : display.dpi());
                    res.put("name", display == null ? "" : display.name());
                    res.put("surfaceAttached", display != null && display.hasSurface());
                    res.put("ownerAlive", ownerAlive);
                    res.put("hadOwner", hadOwner);
                    res.put("autoExitMs", autoExitMs);
                    res.put("ctrlPort", tcpCtrlPort);
                    res.put("framesPort", tcpFramesPort);
                    res.put("httpPort", httpPort);
                    res.put("rotation", display == null ? 0 : display.rotation());
                    try {
                        android.hardware.display.DisplayManager dm0 =
                                (android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                        if (dm0 != null) {
                            for (int pdi = 0; pdi <= 1; pdi++) {
                                android.view.Display pd = dm0.getDisplay(pdi);
                                if (pd == null) continue;
                                String pfx = pdi == 0 ? "phys" : "phys1";
                                res.put(pfx + "Rotation", pd.getRotation());
                                android.view.Display.Mode pm = pd.getMode();
                                if (pm != null) {
                                    res.put(pfx + "ModeW", pm.getPhysicalWidth());
                                    res.put(pfx + "ModeH", pm.getPhysicalHeight());
                                }
                            }
                        }
                    } catch (Throwable t) { /* ignore */ }
                    res.put("exposed", exposed);
                    res.put("orientLock", orientLock);
                    res.put("keyAuth", true);
                    res.put("v", 2);
                    break;
                case "orientlock": {
                    boolean on = req.optBoolean("on", req.optBoolean("enabled", true));
                    orientLock = on;
                    res.put("ok", true);
                    res.put("orientLock", orientLock);
                    log("orientlock -> " + orientLock);
                    break;
                }
                case "expose": {
                    boolean on = req.optBoolean("on", req.optBoolean("enabled", true));
                    exposed = on;
                    res.put("ok", true);
                    res.put("exposed", exposed);
                    log("expose -> " + exposed);
                    break;
                }
                case "create": {
                    int w = req.optInt("w", display == null ? 1080 : display.width());
                    int h = req.optInt("h", display == null ? 2400 : display.height());
                    int dpi = req.optInt("dpi", display == null ? 480 : display.dpi());
                    String name = req.optString("name", display == null ? "vdisp" : display.name());
                    // create 重建虚拟屏；若当前有 surface 则沿用（Surface 对象仍有效，避免 App 断流）
                    Surface keep = display.currentSurface();
                    int id = display.create(w, h, dpi, name, keep);
                    saveState();
                    res.put("ok", true);
                    res.put("displayId", id);
                    res.put("w", w);
                    res.put("h", h);
                    res.put("dpi", dpi);
                    res.put("name", name);
                    // 无 surface（AI 直接创建、App 未打开过）→ 后台拉起 App 小窗挂 Surface
                    if (keep == null || !keep.isValid()) requestOverlayShow();
                    break;
                }
                case "show_overlay":
                    requestOverlayShow();
                    res.put("ok", true);
                    res.put("displayId", currentDisplayId());
                    break;
                case "hide_overlay":
                    requestOverlayHide();
                    res.put("ok", true);
                    break;
                case "destroy":
                    display.destroy();
                    saveState();
                    requestOverlayHide();
                    res.put("ok", true);
                    break;
                case "attach":
                    res.put("ok", true);
                    res.put("displayId", currentDisplayId());
                    break;
                case "detach":
                    detachSurface();
                    res.put("ok", true);
                    break;
                case "quality": {
                    // v0.1 兼容：v2 无 JPEG 帧流，q 作用于 18501 按需单帧截图，interval 忽略
                    int q = req.optInt("q", 0);
                    if (q > 0) frameQuality = Math.max(10, Math.min(100, q));
                    res.put("ok", true);
                    res.put("q", frameQuality);
                    res.put("interval", 0);
                    break;
                }
                case "methods":
                    res.put("ok", true);
                    res.put("methods", new org.json.JSONArray(java.util.Arrays.asList(
                            "ping", "state", "create", "destroy", "quality", "tap", "longpress",
                            "swipe", "text", "key", "launch", "start", "screenshot", "dests",
                            "quit", "ui_dump", "windows", "rehandshake", "methods", "attach", "detach",
                            "show_overlay", "hide_overlay")));
                    break;
                case "tap": {
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    input.tap(id, (float) req.optDouble("x", 0), (float) req.optDouble("y", 0));
                    res.put("ok", true);
                    break;
                }
                case "longpress": {
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    input.longPress(id, (float) req.optDouble("x", 0), (float) req.optDouble("y", 0),
                            req.optInt("dur", 600));
                    res.put("ok", true);
                    break;
                }
                case "swipe": {
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    input.swipe(id,
                            (float) req.optDouble("x1", 0), (float) req.optDouble("y1", 0),
                            (float) req.optDouble("x2", 0), (float) req.optDouble("y2", 0),
                            req.optInt("dur", 300));
                    res.put("ok", true);
                    break;
                }
                case "key": {
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    String codeStr = req.optString("code", "");
                    int code = parseKeyCode(codeStr);
                    input.key(id, code);
                    res.put("ok", true);
                    res.put("code", code);
                    break;
                }
                case "text": {
                    String text = req.optString("text", "");
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    try {
                        automation.setText(id, text);
                        res.put("ok", true);
                        res.put("method", "ui_automation");
                    } catch (Throwable t) {
                        // 回退 1：App 的无障碍服务（VdAccessibilityService，ACTION_SET_TEXT，支持中文）
                        // 走 broadcastToApp（ContentResolver.call 会因 calling package=android 与 uid 2000 不匹配被拒）
                        boolean a11yOk = false;
                        String a11yErr = "";
                        try {
                            Intent it = new Intent(VdIpc.ACTION_UI_SET_TEXT);
                            it.setPackage(appPkg);
                            it.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                            it.putExtra(VdIpc.EXTRA_DISPLAY, id);
                            it.putExtra(VdIpc.EXTRA_TEXT, text);
                            a11yOk = broadcastToApp(it);
                            if (!a11yOk) a11yErr = "broadcast failed";
                        } catch (Throwable tt) {
                            a11yErr = String.valueOf(tt);
                        }
                        if (a11yOk) {
                            log("text fallback -> accessibility broadcast ok");
                            res.put("ok", true);
                            res.put("method", "accessibility");
                        } else {
                            // 回退 2：input text（仅 ASCII）
                            log("text fallback -> accessibility broadcast failed: " + a11yErr);
                            String out = exec("/system/bin/input", "-d", "" + id, "text", text);
                            res.put("ok", true);
                            res.put("method", "input");
                            res.put("out", out);
                            if (a11yErr != null && !a11yErr.isEmpty()) res.put("a11y_err", a11yErr);
                        }
                    }
                    break;
                }
                case "launch": {
                    String pkg = req.getString("pkg");
                    Intent it = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
                    String out;
                    if (it != null && it.getComponent() != null) {
                        ComponentName cn = it.getComponent();
                        out = exec("/system/bin/am", "start", "--display", "" + currentDisplayId(),
                                "-f", "0x18000000", "-n", cn.flattenToString());
                    } else {
                        out = exec("/system/bin/am", "start", "--display", "" + currentDisplayId(),
                                "-f", "0x18000000",
                                "-a", "android.intent.action.MAIN",
                                "-c", "android.intent.category.LAUNCHER", "-p", pkg);
                    }
                    res.put("ok", true);
                    res.put("out", out);
                    break;
                }
                case "start":
                    res.put("ok", true);
                    res.put("out", exec("/system/bin/am", "start", "--display", "" + currentDisplayId(),
                            "-f", "0x18000000", "-n", req.getString("component")));
                    break;
                case "ui_dump": {
                    int id = currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no virtual display");
                    int maxDepth = req.optInt("max_depth", 30);
                    int maxNodes = req.optInt("max_nodes", 2000);
                    JSONObject dump = automation.dumpTree(id, maxDepth, maxNodes);
                    res.put("ok", true);
                    res.put("displayId", id);
                    res.put("windows", dump.opt("windows"));
                    res.put("windowId", dump.opt("windowId"));
                    res.put("tree", dump.opt("tree"));
                    if (dump.has("err")) res.put("err", dump.opt("err"));
                    res.put("truncated", dump.optBoolean("truncated", false));
                    break;
                }
                case "windows": {
                    int id = currentDisplayId();
                    res.put("ok", true);
                    res.put("displayId", id);
                    res.put("windows", automation.windows(id));
                    break;
                }
                case "screenshot": {
                    int id = req.has("display") ? req.optInt("display", 0) : currentDisplayId();
                    if (id < 0) throw new IllegalStateException("no display");
                    int maxWidth = req.optInt("max_width", 720);
                    int quality = req.optInt("quality", 80);
                    String path = req.optString("path", "");
                    Bitmap bmp = automation.screenshot(id);
                    byte[] jpg;
                    int bw, bh;
                    try {
                        bw = bmp.getWidth();
                        bh = bmp.getHeight();
                        jpg = ShellUiAutomation.encodeJpeg(bmp, maxWidth, quality);
                    } finally {
                        bmp.recycle();
                    }
                    res.put("ok", true);
                    res.put("width", bw);
                    res.put("height", bh);
                    res.put("bytes", jpg.length);
                    res.put("ts", System.currentTimeMillis());
                    if (!path.isEmpty()) {
                        String p = path;
                        if (p.endsWith(".png")) p = p.substring(0, p.length() - 4) + ".jpg";
                        java.io.FileOutputStream fos = new java.io.FileOutputStream(p);
                        try { fos.write(jpg); } finally { fos.close(); }
                        res.put("path", p);
                    }
                    if (req.optBoolean("inline", path.isEmpty())) {
                        res.put("jpegBase64", android.util.Base64.encodeToString(jpg, android.util.Base64.NO_WRAP));
                    }
                    break;
                }
                case "dests": {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    try {
                        Class<?> dmG = Class.forName("android.hardware.display.DisplayManagerGlobal");
                        Object global = dmG.getMethod("getInstance").invoke(null);
                        int[] ids = (int[]) global.getClass().getMethod("getDisplayIds").invoke(global);
                        if (ids != null) for (int i = 0; i < ids.length; i++) arr.put(String.valueOf(ids[i]));
                    } catch (Throwable t) {
                        log("dests err " + t);
                    }
                    res.put("ok", true);
                    res.put("displays", arr);
                    break;
                }
                case "quit":
                    res.put("ok", true);
                    log("quit requested, exiting");
                    try { if (display != null) display.destroy(); } catch (Throwable t) { /* ignore */ }
                    saveState();
                    new Thread(new Runnable() {
                        public void run() {
                            try { Thread.sleep(150); } catch (Exception e) { /* ignore */ }
                            System.exit(0);
                        }
                    }, "vdisp-quit").start();
                    break;
                case "rehandshake": {
                    // App 重启后主动请求再推一次 Binder
                    boolean b = false, p = false;
                    try { b = sendEndpointBroadcast(); } catch (Throwable t) { log("rehandshake broadcast err: " + t); }
                    try { p = callProvider(); } catch (Throwable t) { /* ignore */ }
                    res.put("ok", true);
                    res.put("broadcast", b);
                    res.put("provider", p);
                    break;
                }
                default:
                    res.put("ok", false);
                    res.put("err", "unknown cmd " + cmd);
            }
        } catch (Throwable t) {
            res = new JSONObject();
            res.put("ok", false);
            res.put("err", String.valueOf(t));
            log("exec " + cmd + " err: " + t);
        }
        return res.toString();
    }

    // ---------------- 方向锁定：读应用声明方向 → 固定虚拟屏旋转 ----------------

    /**
     * 解决“部分横屏应用会变成竖屏”：虚拟屏带 FLAG_ROTATES_WITH_CONTENT，旋转由顶部 Activity
     * 的 requestedOrientation 决定；但应用切 Activity / 重建期间，系统会把虚拟屏 rotation
     * 回退到 0，之后不再自动恢复。
     *
     * 做法：每秒读一次虚拟屏内栈顶 Activity 声明的 requestedOrientation，映射为旋转值，
     * 用 `cmd window user-rotation -d <id> lock <rot>` 固定该虚拟屏旋转；应用又声明新方向就再转一次。
     */
    static volatile boolean orientLock = true;

    static void orientationLockLoop() {
        int lastLocked = -1;
        while (true) {
            try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
            try {
                if (!orientLock) { lastLocked = -1; continue; }
                int id = currentDisplayId();
                if (id < 0) { lastLocked = -1; continue; }
                int want = desiredRotationForTopActivity(id);
                if (want < 0) {
                    if (lastLocked >= 0) { setUserRotation(id, null); lastLocked = -1; }
                    continue;
                }
                int cur = display.rotation();
                if (cur != want || lastLocked != want) {
                    setUserRotation(id, want);
                    if (cur != want) log("orientLock: rotation " + cur + " -> " + want);
                    lastLocked = want;
                }
            } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 读虚拟屏内栈顶 Activity 的 requestedOrientation，转 0..3；无法判断返回 -1。 */
    static int desiredRotationForTopActivity(int displayId) {
        try {
            String out = exec("/system/bin/dumpsys", "activity", "activities");
            String key = "Display #" + displayId + " ";
            int p = out.indexOf(key);
            if (p < 0) return -1;
            int end = out.indexOf("Display #", p + key.length());
            String sec = end > 0 ? out.substring(p, end) : out.substring(p);
            int o = sec.indexOf("requestedOrientation=");
            if (o < 0) return -1;
            int e = sec.indexOf('\n', o);
            String name = sec.substring(o + "requestedOrientation=".length(),
                    e < 0 ? sec.length() : e).trim();
            return rotationForOrientation(name);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** SCREEN_ORIENTATION_* → 旋转（竖=0/2，横=1/3）；未指定/传感器类返回 -1（不干预）。 */
    static int rotationForOrientation(String name) {
        if (name == null) return -1;
        if (name.equals("SCREEN_ORIENTATION_LANDSCAPE")
                || name.equals("SCREEN_ORIENTATION_SENSOR_LANDSCAPE")
                || name.equals("SCREEN_ORIENTATION_USER_LANDSCAPE")) return 1;
        if (name.equals("SCREEN_ORIENTATION_REVERSE_LANDSCAPE")) return 3;
        if (name.equals("SCREEN_ORIENTATION_PORTRAIT")
                || name.equals("SCREEN_ORIENTATION_SENSOR_PORTRAIT")
                || name.equals("SCREEN_ORIENTATION_USER_PORTRAIT")
                || name.equals("SCREEN_ORIENTATION_NOSENSOR")
                || name.equals("SCREEN_ORIENTATION_USER")
                || name.equals("SCREEN_ORIENTATION_UNSPECIFIED")) return 0;
        if (name.equals("SCREEN_ORIENTATION_REVERSE_PORTRAIT")) return 2;
        return -1;
    }

    /** 设置/解除该 display 的用户旋转锁；rotation==null 表示 free（恢复系统自动决定）。 */
    static void setUserRotation(int displayId, Integer rotation) {
        try {
            if (rotation == null) {
                exec("/system/bin/cmd", "window", "user-rotation", "-d", "" + displayId, "free");
            } else {
                exec("/system/bin/cmd", "window", "user-rotation", "-d", "" + displayId,
                        "lock", "" + rotation);
            }
        } catch (Throwable t) {
            log("setUserRotation err: " + t);
        }
    }

    static int parseKeyCode(String s) {
        if (s == null || s.isEmpty()) return KeyEvent.KEYCODE_UNKNOWN;
        String up = s.trim().toUpperCase();
        if (up.startsWith("KEYCODE_")) {
            int c = KeyEvent.keyCodeFromString(up);
            if (c != KeyEvent.KEYCODE_UNKNOWN) return c;
        }
        try { return Integer.parseInt(up); } catch (Exception e) { /* ignore */ }
        return KeyEvent.keyCodeFromString("KEYCODE_" + up);
    }

    static String exec(String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = r.readLine()) != null) sb.append(l).append('\n');
        p.waitFor();
        return sb.toString().trim();
    }
}
