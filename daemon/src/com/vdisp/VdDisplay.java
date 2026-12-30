package com.vdisp;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Display;
import android.view.Surface;

import java.lang.reflect.Method;

/**
 * 虚拟屏生命周期管理（v2 / v3）。
 *
 * v3 改动（对齐 CodexGo 的横屏/游戏适配）：
 *  - flags 阶梯（5 级）：带 SUPPORTS_TOUCH | ROTATES_WITH_CONTENT | DESTROY_CONTENT_ON_REMOVAL，
 *    逐级降档（SecurityException 兜底）；刻意不设 STEAL_TOP_FOCUS_DISABLED（Android 15-17 会卡横屏）。
 *  - 创建后：设置原生刷新率、fullscreen 窗口模式、DISPLAY_IME_POLICY_HIDE、锁定密度。
 *  - 暴露 rotation()（Display.getRotation，供 state 返回 & App 横屏适配）。
 *
 * flags 阶梯与「不设 STEAL_TOP_FOCUS_DISABLED」的处理参考/借用自 CodexGo
 * （Apache-2.0，Copyright (c) 2026 张重阳），详见 THIRD_PARTY_NOTICES.md。
 */
final class VdDisplay {

    // AOSP DisplayManager 常量（部分 @hide，数值取自 AOSP）
    static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    static final int FLAG_TRUSTED = 1 << 10;
    static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;
    static final int FLAG_OWN_FOCUS = 1 << 14;
    // 不设 FLAG_STEAL_TOP_FOCUS_DISABLED(1<<16)：Android 15-17 会导致横屏游戏卡在 4:3 letterbox

    static final int WINDOWING_MODE_FULLSCREEN = 1;
    static final int DISPLAY_IME_POLICY_HIDE = 2;

    private final Context ctx;
    private VirtualDisplay vd;
    private int displayId = -1;
    private int w = 1080, h = 2400, dpi = 480;
    private String name = "vdisp";
    private Surface surface;
    private PowerManager.WakeLock wakeLock;

    VdDisplay(Context ctx) {
        this.ctx = ctx;
    }

    synchronized int displayId() { return displayId; }
    synchronized int width() { return w; }
    synchronized int height() { return h; }
    synchronized int dpi() { return dpi; }
    synchronized String name() { return name; }
    synchronized boolean hasSurface() { return surface != null && surface.isValid(); }
    synchronized Surface currentSurface() { return surface; }

    /** 虚拟屏当前旋转（0..3，同 Surface.ROTATION_*）。失败返回 0。 */
    synchronized int rotation() {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null && displayId >= 0) {
                Display d = dm.getDisplay(displayId);
                if (d != null) return d.getRotation();
            }
        } catch (Throwable t) { /* ignore */ }
        return 0;
    }

    /** flags 阶梯：从全量开始逐级降档。 */
    private static int[] flagLadder(int sdk) {
        int base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | FLAG_SUPPORTS_TOUCH
                | FLAG_ROTATES_WITH_CONTENT
                | FLAG_DESTROY_CONTENT_ON_REMOVAL;
        int full = base | FLAG_TRUSTED | FLAG_TOUCH_FEEDBACK_DISABLED | FLAG_ALWAYS_UNLOCKED;
        if (sdk >= 34) full |= FLAG_OWN_DISPLAY_GROUP | FLAG_OWN_FOCUS;
        else if (sdk >= 33) full |= FLAG_OWN_DISPLAY_GROUP;
        int noFocus = base | FLAG_TRUSTED | FLAG_TOUCH_FEEDBACK_DISABLED | FLAG_ALWAYS_UNLOCKED
                | (sdk >= 33 ? FLAG_OWN_DISPLAY_GROUP : 0);
        int safe = base | FLAG_TRUSTED | FLAG_TOUCH_FEEDBACK_DISABLED | FLAG_ALWAYS_UNLOCKED;
        int minimalTrusted = base | FLAG_TRUSTED;
        int untrusted = base;
        return new int[]{full, noFocus, safe, minimalTrusted, untrusted};
    }

    /** 创建虚拟屏（若已存在先销毁）。surface 可为 null；返回 displayId。 */
    synchronized int create(int w, int h, int dpi, String name, Surface surface) throws Exception {
        destroyLocked();
        this.w = w;
        this.h = h;
        this.dpi = dpi;
        this.name = name == null || name.isEmpty() ? "vdisp" : name;
        this.surface = surface;

        int sdk = android.os.Build.VERSION.SDK_INT;
        int[] ladder = flagLadder(sdk);
        VirtualDisplay created = null;
        Throwable lastErr = null;
        for (int tier = 0; tier < ladder.length && created == null; tier++) {
            int flags = ladder[tier];
            // 1) 公开 API
            try {
                VirtualDisplayConfig.Builder b = new VirtualDisplayConfig.Builder(this.name, w, h, dpi);
                b.setFlags(flags);
                if (surface != null && surface.isValid()) b.setSurface(surface);
                try {
                    float hz = nativeRefreshRateHz();
                    if (hz >= 30f && hz <= 144f) b.setRequestedRefreshRate(hz);
                } catch (Throwable t) { /* ignore */ }
                VirtualDisplayConfig cfg = b.build();
                DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                created = dm.createVirtualDisplay(cfg);
            } catch (Throwable t) {
                lastErr = t;
                if (tier == 0) Daemon.log("VdDisplay.create via DisplayManager failed: " + t);
            }
            // 2) 兜底：DisplayManagerGlobal 反射
            if (created == null) {
                try {
                    created = createViaGlobal(w, h, dpi, flags);
                } catch (Throwable t) {
                    lastErr = t;
                    if (tier == 0) Daemon.log("VdDisplay.create via DisplayManagerGlobal failed: " + t);
                }
            }
            if (created != null) {
                Daemon.log("VdDisplay.create succeeded at tier=" + tier + " flags=0x"
                        + Integer.toHexString(flags));
            } else {
                Daemon.log("VdDisplay tier=" + tier + " failed: " + lastErr);
            }
        }
        if (created == null) {
            this.surface = null;
            throw new RuntimeException("createVirtualDisplay failed: " + lastErr);
        }
        vd = created;
        Object d = vd.getDisplay();
        displayId = d == null ? -1 : ((Display) d).getDisplayId();
        acquireWakeLock();
        postCreateTuning();
        Daemon.log("virtual display created, displayId=" + displayId + " " + w + "x" + h + "@" + dpi
                + " surface=" + (this.surface != null && this.surface.isValid()));
        return displayId;
    }

    /** 创建后的系统调优（全 try/catch，失败只是日志）。 */
    private void postCreateTuning() {
        if (displayId < 0) return;
        try { setFullscreenWindowingMode(displayId); } catch (Throwable t) { Daemon.log("windowingMode skip: " + t); }
        try { setImePolicyHide(displayId); } catch (Throwable t) { Daemon.log("imePolicy skip: " + t); }
        try { enforceDensity(displayId, dpi); } catch (Throwable t) { Daemon.log("density skip: " + t); }
    }

    private Object windowManagerService() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object binder = sm.getMethod("getService", String.class).invoke(null, "window");
        if (binder == null) return null;
        Class<?> stub = Class.forName("android.view.IWindowManager$Stub");
        return stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
    }

    private void setFullscreenWindowingMode(int id) {
        boolean ok = false;
        try {
            Object wm = windowManagerService();
            if (wm != null) {
                Method m = wm.getClass().getMethod("setWindowingMode", int.class, int.class);
                m.invoke(wm, id, WINDOWING_MODE_FULLSCREEN);
                ok = true;
            }
        } catch (Throwable t) { /* fallback */ }
        if (!ok) {
            try {
                Daemon.exec("/system/bin/wm", "set-display-windowing-mode", "-d", "" + id,
                        "" + WINDOWING_MODE_FULLSCREEN);
            } catch (Throwable t) { Daemon.log("setWindowingMode fallback err: " + t); }
        }
    }

    private void setImePolicyHide(int id) {
        boolean ok = false;
        try {
            Object wm = windowManagerService();
            if (wm != null) {
                Method m = wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class);
                m.invoke(wm, id, DISPLAY_IME_POLICY_HIDE);
                ok = true;
            }
        } catch (Throwable t) { /* fallback */ }
        if (!ok) {
            try {
                Daemon.exec("/system/bin/cmd", "window", "set-display-ime-policy", "" + id,
                        "" + DISPLAY_IME_POLICY_HIDE);
            } catch (Throwable t) { Daemon.log("setImePolicy fallback err: " + t); }
        }
    }

    private void enforceDensity(int id, int density) {
        try {
            Object wm = windowManagerService();
            if (wm == null) return;
            try {
                Method m3 = wm.getClass().getMethod("setForcedDisplayDensityForUser",
                        int.class, int.class, int.class);
                m3.invoke(wm, id, density, 0);
                return;
            } catch (Throwable t) { /* try 2-arg */ }
            Method m2 = wm.getClass().getMethod("setForcedDisplayDensity", int.class, int.class);
            m2.invoke(wm, id, density);
        } catch (Throwable t) {
            Daemon.log("enforceDensity err: " + t);
        }
    }

    private float nativeRefreshRateHz() {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return 60f;
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return 60f;
            float hz = d.getRefreshRate();
            return hz > 0 ? Math.min(144f, Math.max(30f, hz)) : 60f;
        } catch (Throwable t) {
            return 60f;
        }
    }

    /** 兼容路径：反射 DisplayManagerGlobal.createVirtualDisplay（Android 15 第 5 参是 Executor）。 */
    private VirtualDisplay createViaGlobal(int w, int h, int dpi, int flags) throws Exception {
        Class<?> dmG = Class.forName("android.hardware.display.DisplayManagerGlobal");
        Object global = dmG.getMethod("getInstance").invoke(null);
        VirtualDisplayConfig.Builder b = new VirtualDisplayConfig.Builder(name, w, h, dpi);
        b.setFlags(flags);
        if (surface != null && surface.isValid()) b.setSurface(surface);
        VirtualDisplayConfig cfg = b.build();

        Class<?> mpCls = Class.forName("android.media.projection.MediaProjection");
        String cfgName = "android.hardware.display.VirtualDisplayConfig";
        String cbName = "android.hardware.display.VirtualDisplay$Callback";
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        java.util.concurrent.Executor exec = new java.util.concurrent.Executor() {
            public void execute(Runnable r) { mainHandler.post(r); }
        };
        Throwable lastErr = null;
        for (Method m : dmG.getMethods()) {
            if (!m.getName().equals("createVirtualDisplay")) continue;
            Class<?>[] pts = m.getParameterTypes();
            Object[] a = new Object[pts.length];
            boolean ok = true;
            for (int i = 0; i < pts.length; i++) {
                if (pts[i] == Context.class) a[i] = ctx;
                else if (pts[i] == mpCls) a[i] = null;
                else if (pts[i].getName().equals(cfgName)) a[i] = cfg;
                else if (pts[i].getName().equals(cbName)) a[i] = null;
                else if (pts[i] == Handler.class) a[i] = null;
                else if (pts[i] == java.util.concurrent.Executor.class) a[i] = exec;
                else if (pts[i] == String.class) a[i] = null;
                else { ok = false; break; }
            }
            if (!ok) continue;
            try {
                Object result = m.invoke(global, a);
                if (result != null) return (VirtualDisplay) result;
            } catch (Throwable t) {
                lastErr = t.getCause() != null ? t.getCause() : t;
            }
        }
        throw new RuntimeException("no matching createVirtualDisplay: " + lastErr);
    }

    /** 热切换输出 Surface（App 窗口重建 / 小窗关闭）。不重建虚拟屏，里面 App 不重启。 */
    synchronized void setSurface(Surface s) {
        this.surface = s;
        if (vd != null) {
            try {
                vd.setSurface(s);
                Daemon.log("VdDisplay.setSurface " + (s == null ? "null" : (s.isValid() ? "valid" : "invalid")));
            } catch (Throwable t) {
                Daemon.log("VdDisplay.setSurface err: " + t);
            }
        }
    }

    synchronized void destroy() {
        destroyLocked();
    }

    private void destroyLocked() {
        releaseWakeLock();
        try {
            if (vd != null) vd.release();
        } catch (Throwable t) {
            Daemon.log("VdDisplay.release err: " + t);
        }
        vd = null;
        displayId = -1;
        surface = null;
    }

    private void acquireWakeLock() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 33) return;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            // 官方：PowerManager.newWakeLock(SCREEN_BRIGHT_WAKE_LOCK|ACQUIRE_CAUSES_WAKEUP, name, displayId)
            Object wl = PowerManager.class.getMethod("newWakeLock", int.class, String.class, int.class)
                    .invoke(pm, PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "VDisp:hosted-display", displayId);
            if (wl instanceof PowerManager.WakeLock) {
                wakeLock = (PowerManager.WakeLock) wl;
                wakeLock.acquire();
            }
        } catch (Throwable t) {
            Daemon.log("wakeLock skip: " + t);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable t) { /* ignore */ }
        wakeLock = null;
    }
}
