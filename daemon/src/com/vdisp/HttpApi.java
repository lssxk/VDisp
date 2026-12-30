package com.vdisp;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 极简 HTTP API（Operit ToolPkg 插件用 Tools.Network.httpPost 调 daemon）。
 *   POST /cmd   body=JSON  → {"cmd":"state"} 等，返回 JSON
 *   GET  /state → 同 {"cmd":"state"}
 * 只监听 127.0.0.1。
 */
final class HttpApi {

    private HttpApi() {}

    static void start(final int port) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                ServerSocket srv = null;
                try {
                    srv = new ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"));
                    Daemon.log("http api ready (tcp " + port + ")");
                    while (true) {
                        final Socket c = srv.accept();
                        Thread h = new Thread(new Runnable() {
                            public void run() { handle(c); }
                        }, "vdisp-http");
                        h.setDaemon(true);
                        h.start();
                    }
                } catch (Throwable e) {
                    Daemon.log("http api err: " + e);
                } finally {
                    try { if (srv != null) srv.close(); } catch (Throwable e) { /* ignore */ }
                }
            }
        }, "vdisp-http-accept");
        t.setDaemon(true);
        t.start();
    }

    private static void handle(Socket c) {
        try {
            c.setSoTimeout(15000);
            InputStream in = c.getInputStream();
            OutputStream out = c.getOutputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int state = 0; // 0=读头 1=读完
            int b;
            while (state == 0 && (b = in.read()) >= 0) {
                head.write(b);
                int n = head.size();
                if (n >= 4) {
                    byte[] a = head.toByteArray();
                    if (a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') state = 1;
                }
                if (n > 16384) break;
            }
            String headerText = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) { respond(out, 400, "{\"ok\":false,\"err\":\"bad request\"}"); return; }
            String[] requestLine = lines[0].split(" ");
            String method = requestLine.length > 0 ? requestLine[0] : "";
            String path = requestLine.length > 1 ? requestLine[1] : "/";
            int contentLength = 0;
            String headerKey = "";
            for (int i = 1; i < lines.length; i++) {
                int idx = lines[i].indexOf(':');
                if (idx > 0) {
                    String k = lines[i].substring(0, idx).trim();
                    String v = lines[i].substring(idx + 1).trim();
                    if (k.equalsIgnoreCase("Content-Length")) {
                        try { contentLength = Integer.parseInt(v); } catch (Exception e) { contentLength = 0; }
                    } else if (k.equalsIgnoreCase(com.vdisp.ipc.VdIpc.HEADER_KEY)) {
                        headerKey = v;
                    }
                }
            }
            if (contentLength < 0) contentLength = 0;
            if (contentLength > 4 * 1024 * 1024) { respond(out, 413, "{\"ok\":false,\"err\":\"body too large\"}"); return; }
            byte[] body = new byte[contentLength];
            int off = 0;
            while (off < contentLength) {
                int r = in.read(body, off, contentLength - off);
                if (r < 0) break;
                off += r;
            }
            String bodyText = new String(body, 0, off, StandardCharsets.UTF_8).trim();

            if ("OPTIONS".equalsIgnoreCase(method)) {
                respondOptions(out);
                return;
            }
            String effectiveKey = headerKey;
            if (!com.vdisp.ipc.VdIpc.API_KEY.equals(effectiveKey) && bodyText.startsWith("{")) {
                try {
                    effectiveKey = new org.json.JSONObject(bodyText).optString("key", "");
                } catch (Throwable t) { /* ignore */ }
            }
            if (!com.vdisp.ipc.VdIpc.API_KEY.equals(effectiveKey)) {
                respond(out, 401, "{\"ok\":false,\"err\":\"unauthorized (bad or missing key)\"}");
                return;
            }
            if (!Daemon.exposed) {
                respond(out, 403, "{\"ok\":false,\"err\":\"exposed disabled by app\"}");
                return;
            }
            if ("GET".equalsIgnoreCase(method) && (path.startsWith("/state") || path.startsWith("/ping"))) {
                String cmd = path.startsWith("/ping") ? "{\"cmd\":\"ping\"}" : "{\"cmd\":\"state\"}";
                respond(out, 200, Daemon.exec(cmd));
                return;
            }
            if ("POST".equalsIgnoreCase(method) && (path.startsWith("/cmd") || path.equals("/"))) {
                String req = bodyText.isEmpty() ? "{}" : bodyText;
                respond(out, 200, Daemon.exec(req));
                return;
            }
            respond(out, 404, "{\"ok\":false,\"err\":\"not found\"}");
        } catch (Throwable t) {
            Daemon.log("http handle err: " + t);
        } finally {
            try { c.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    private static void respond(OutputStream out, int code, String json) throws Exception {
        byte[] data = (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8);
        String status = code == 200 ? "200 OK" : (code == 400 ? "400 Bad Request"
                : (code == 401 ? "401 Unauthorized"
                : (code == 403 ? "403 Forbidden"
                : (code == 404 ? "404 Not Found" : (code == 413 ? "413 Payload Too Large" : code + " Error")))));
        String head = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.flush();
    }

    private static void respondOptions(OutputStream out) throws Exception {
        String head = "HTTP/1.1 204 No Content\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type, X-VDisp-Key\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }
}
