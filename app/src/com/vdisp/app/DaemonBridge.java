package com.vdisp.app;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * daemon ctrl 通道客户端（M2 实装）。
 *
 * 通道选择：TCP 127.0.0.1:18500。M1 实测 daemon 在 u:r:shell:s0、App 在
 * u:r:untrusted_app，SELinux 会拒绝跨域连 abstract unix socket（PermissionError），
 * 所以 App 侧只能走 TCP loopback（daemon 的 TCP 主通道）。
 *
 * 协议：客户端发一行 UTF-8 JSON（\n 结尾），服务端回一行 JSON。
 *   {"cmd":"ping"} → {"ok":true,"displayId":<id>}
 *   {"cmd":"create","w":1080,"h":2400,"dpi":480,"name":"vdisp"} → {"ok":true,"displayId":...}
 *   {"cmd":"state"} / {"cmd":"tap","x":..,"y":..} / {"cmd":"swipe",...} / {"cmd":"start","component":"pkg/.Act"} ...
 */
public final class DaemonBridge {

    /** 仅同域（unix）可用的旧通道名，保留常量做参考。 */
    public static final String CTRL_SOCK = "vdisp_ctrl";
    public static final String FRAME_SOCK = "vdisp_frames";

    public static final String HOST = "127.0.0.1";
    public static final int DEFAULT_CTRL_PORT = 18500;
    public static final int DEFAULT_FRAMES_PORT = 18501;

    public static final int DEFAULT_W = 1080;
    public static final int DEFAULT_H = 2400;
    public static final int DEFAULT_DPI = 480;
    public static final String DEFAULT_NAME = "vdisp";

    private DaemonBridge() {}

    /** 构造一条请求（内部吞掉 JSONException，调用方无需 try）。 */
    public static JSONObject make(String cmd) {
        try {
            return new JSONObject().put("cmd", cmd);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** 同步发一条 ctrl 请求（默认端口 18500，超时 8s）。 */
    public static JSONObject request(JSONObject req) throws Exception {
        return request(req, DEFAULT_CTRL_PORT, 8000);
    }

    public static JSONObject request(JSONObject req, int port, int timeoutMs) throws Exception {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(HOST, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            s.setTcpNoDelay(true);
            // 18500 端口固定 key 鉴权（与 daemon / 插件一致）
            if (!req.has("key")) req.put("key", com.vdisp.ipc.VdIpc.API_KEY);
            OutputStream os = s.getOutputStream();
            os.write((req.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = br.readLine();
            if (line == null) throw new java.io.EOFException("daemon closed connection");
            return new JSONObject(line);
        } finally {
            try { s.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    public static JSONObject ping() throws Exception {
        return request(new JSONObject().put("cmd", "ping"));
    }

    public static JSONObject state() throws Exception {
        return request(new JSONObject().put("cmd", "state"));
    }

    public static JSONObject create(int w, int h, int dpi, String name) throws Exception {
        return request(new JSONObject().put("cmd", "create")
                .put("w", w).put("h", h).put("dpi", dpi).put("name", name));
    }

    public static JSONObject destroy() throws Exception {
        return request(new JSONObject().put("cmd", "destroy"));
    }

    public static JSONObject tap(int x, int y) throws Exception {
        return request(new JSONObject().put("cmd", "tap").put("x", x).put("y", y));
    }

    public static JSONObject swipe(int x1, int y1, int x2, int y2, int dur) throws Exception {
        return request(new JSONObject().put("cmd", "swipe")
                .put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2).put("dur", dur));
    }

    public static JSONObject start(String component) throws Exception {
        return request(new JSONObject().put("cmd", "start").put("component", component));
    }

    public static JSONObject quality(int q, long interval) throws Exception {
        JSONObject o = new JSONObject().put("cmd", "quality");
        if (q > 0) o.put("q", q);
        if (interval > 0) o.put("interval", interval);
        return request(o);
    }

    /** 异步回调（结果回到调用线程，不是主线程；调用方自行 post）。 */
    public interface Callback {
        void onResult(JSONObject res, Exception err);
    }

    public static void requestAsync(final JSONObject req, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                JSONObject res = null;
                Exception err = null;
                try {
                    res = request(req);
                } catch (Exception e) {
                    err = e;
                }
                if (cb != null) cb.onResult(res, err);
            }
        }, "vdisp-ctrl").start();
    }
}
