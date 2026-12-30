package com.vdisp.app;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 帧流客户端（M2 实装）。
 *
 * 通道：TCP 127.0.0.1:18501（daemon 的 TCP frames 主通道；unix socket 跨域不可用）。
 * 协议：服务端→客户端单向二进制，循环：
 *     [4 字节大端 int len][len 字节 JPEG]
 * daemon 在新客户端连上后会立刻补发最近一帧（sendLast），所以静止画面也能出图。
 *
 * 断线自动重连（1s 间隔），直到 stop() 被调用。
 */
public class FrameClient {

    public interface Listener {
        void onFrame(byte[] jpeg);
        void onError(Exception e);
        /** 连接状态变化（可选，回调在帧线程）。 */
        void onState(boolean connected);
    }

    public static final String HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 18501;

    private volatile boolean running;
    private Thread thread;
    private Socket socket;
    private int port = DEFAULT_PORT;
    private volatile Listener listener;

    public FrameClient() {}

    public void setPort(int port) {
        this.port = port;
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isConnected() {
        Socket s = socket;
        return running && s != null && s.isConnected() && !s.isClosed();
    }

    /** 启动后台线程连接并循环读帧。重复调用安全（已在跑则忽略）。 */
    public synchronized void start(Listener l) {
        this.listener = l;
        if (running) return;
        running = true;
        thread = new Thread(new Runnable() {
            public void run() {
                loop();
            }
        }, "vdisp-frames");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (Exception e) { /* ignore */ }
        }
        socket = null;
        Thread t = thread;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(1500); } catch (InterruptedException e) { /* ignore */ }
        }
        thread = null;
    }

    private void loop() {
        boolean lastConnected = false;
        while (running) {
            Socket s = null;
            try {
                s = new Socket();
                socket = s;
                s.connect(new InetSocketAddress(HOST, port), 3000);
                s.setSoTimeout(0);
                s.setTcpNoDelay(true);
                // 声明为「会话客户端」：daemon 只在所有会话客户端都断开后才自动退出（M3）。
                // 一次性抓帧客户端（如 vd.py frame）不发 hello，不会影响 daemon 生命周期。
                try {
                    s.getOutputStream().write("hello\n".getBytes("UTF-8"));
                    s.getOutputStream().flush();
                } catch (Exception e) { /* ignore */ }
                if (lastConnected != true) {
                    lastConnected = true;
                    Listener l = listener;
                    if (l != null) l.onState(true);
                }
                InputStream in = s.getInputStream();
                DataInputStream din = new DataInputStream(in);
                while (running) {
                    int len = din.readInt();
                    if (len <= 0 || len > 32 * 1024 * 1024) {
                        throw new EOFException("bad frame length: " + len);
                    }
                    byte[] buf = new byte[len];
                    din.readFully(buf);
                    Listener l = listener;
                    if (l != null && running) l.onFrame(buf);
                }
            } catch (Exception e) {
                if (running) {
                    if (lastConnected) {
                        lastConnected = false;
                        Listener l = listener;
                        if (l != null) l.onState(false);
                    }
                    Listener l = listener;
                    if (l != null) l.onError(e);
                }
            } finally {
                if (s != null) {
                    try { s.close(); } catch (Exception e) { /* ignore */ }
                }
                if (socket == s) socket = null;
            }
            if (running) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
            }
        }
    }
}
