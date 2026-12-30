package com.vdisp.app;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Surface;

import org.json.JSONObject;

/**
 * 后台小窗服务：AI 调 daemon 的 create / show_overlay 时，daemon 广播唤起本服务，
 * 由本服务创建 OverlayWindow 并把 Surface 挂给虚拟屏——不需要打开 MainActivity，也不发通知。
 *
 * 进程存活依赖：悬浮小窗可见（系统 importance=VISIBLE）；daemon 侧 linkToDeath 的 owner token
 * 也由本服务持有，服务进程结束后 daemon 仍按 auto-exit 自动退出。
 */
public class OverlayService extends Service implements OverlayWindow.Listener, VdClient.Listener {

    public static final String ACTION_SHOW = "com.vdisp.app.action.SHOW_OVERLAY";
    public static final String ACTION_HIDE = "com.vdisp.app.action.HIDE_OVERLAY";
    public static final String EXTRA_DISPLAY = "display";

    private static volatile OverlayService sInstance;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final IBinder ownerToken = new Binder();

    private OverlayWindow overlay;
    private int targetDisplay = OverlayWindow.PHYSICAL_DISPLAY_MAIN;
    private int vw = DaemonBridge.DEFAULT_W;
    private int vh = DaemonBridge.DEFAULT_H;
    private int vdpi = DaemonBridge.DEFAULT_DPI;
    private int vdId = -1;
    private boolean destroyed = false;
    private boolean loggedPermission = false;

    public static void requestShow(Context ctx, int physicalDisplay) {
        try {
            Intent i = new Intent(ctx.getApplicationContext(), OverlayService.class);
            i.setAction(ACTION_SHOW);
            i.putExtra(EXTRA_DISPLAY, physicalDisplay);
            ctx.getApplicationContext().startService(i);
        } catch (Throwable t) {
            android.util.Log.w("VDisp", "start OverlayService failed: " + t);
        }
    }

    public static void requestHide() {
        final OverlayService inst = sInstance;
        if (inst == null) return;
        inst.ui.post(new Runnable() {
            public void run() {
                inst.stopAndDestroy();
                inst.stopSelf();
            }
        });
    }

    /** 主界面打开时调用：把后台小窗收掉，避免和 MainActivity 的小窗重复。 */
    public static void shutdownIfRunning() {
        final OverlayService inst = sInstance;
        if (inst == null) return;
        inst.ui.post(new Runnable() {
            public void run() {
                inst.stopAndDestroy();
                inst.stopSelf();
            }
        });
    }

    public static boolean isShowing() {
        final OverlayService inst = sInstance;
        return inst != null && inst.overlay != null && inst.overlay.isShowing();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        overlay = new OverlayWindow(this);
        overlay.setListener(this);
        VdClient.get().addListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_SHOW : intent.getAction();
        if (ACTION_HIDE.equals(action)) {
            stopAndDestroy();
            stopSelf();
            return START_NOT_STICKY;
        }
        // 之前被 stopSelf 收起过（如主界面 onResume 收掉后台小窗）但实例尚未销毁：重置以便重新显示
        if (destroyed) {
            destroyed = false;
            if (overlay == null) {
                overlay = new OverlayWindow(this);
                overlay.setListener(this);
            }
        }
        int d = intent == null ? OverlayWindow.PHYSICAL_DISPLAY_MAIN
                : intent.getIntExtra(EXTRA_DISPLAY, OverlayWindow.PHYSICAL_DISPLAY_MAIN);
        targetDisplay = (d == OverlayWindow.PHYSICAL_DISPLAY_SECONDARY)
                ? OverlayWindow.PHYSICAL_DISPLAY_SECONDARY : OverlayWindow.PHYSICAL_DISPLAY_MAIN;
        ensureOverlay();
        return START_STICKY;
    }

    private void ensureOverlay() {
        if (destroyed) return;
        if (!Settings.canDrawOverlays(this)) {
            if (!loggedPermission) {
                loggedPermission = true;
                android.util.Log.w("VDisp", "OverlayService: 缺少悬浮窗权限，AI 创建的小窗无法显示（请先在 VDisp 主界面授权一次）");
            }
            stopSelf();
            return;
        }
        if (VdClient.get().isConnected()) {
            attachOwnerAndSync();
        } else {
            // 催 daemon 重推 Binder（18500 需要 key，DaemonBridge 已自动带上）
            new Thread(new Runnable() {
                public void run() {
                    try { DaemonBridge.request(DaemonBridge.make("rehandshake")); }
                    catch (Throwable t) { /* daemon 没起就算了 */ }
                }
            }, "vdisp-overlay-handshake").start();
        }
    }

    @Override
    public void onConnectionChanged(final boolean connected) {
        if (!connected) return;
        ui.post(new Runnable() {
            public void run() {
                if (!destroyed) attachOwnerAndSync();
            }
        });
    }

    private void attachOwnerAndSync() {
        final VdClient c = VdClient.get();
        if (!c.isConnected()) return;
        new Thread(new Runnable() {
            public void run() {
                try { c.attachOwner(ownerToken); } catch (Throwable t) { /* ignore */ }
                try {
                    SharedPreferences sp = getSharedPreferences("vdisp", MODE_PRIVATE);
                    boolean expose = sp.getBoolean("expose", true);
                    c.exec("{\"cmd\":\"expose\",\"on\":" + expose + "}");
                } catch (Throwable t) { /* ignore */ }
                try {
                    String s = c.exec("{\"cmd\":\"state\"}");
                    JSONObject o = new JSONObject(s);
                    if (!o.optBoolean("ok", false)) return;
                    final int id = o.optInt("displayId", -1);
                    if (id < 0) return;
                    final int w = o.optInt("w", vw);
                    final int h = o.optInt("h", vh);
                    final int dpi = o.optInt("dpi", vdpi);
                    ui.post(new Runnable() {
                        public void run() {
                            if (destroyed || overlay == null) return;
                            vdId = id; vw = w; vh = h; vdpi = dpi;
                            overlay.setVirtualSize(vw, vh, vdId, vdpi);
                            if (!overlay.isShowing() || overlay.getTargetDisplayId() != targetDisplay) {
                                overlay.attach(targetDisplay);
                            }
                        }
                    });
                } catch (Throwable t) {
                    android.util.Log.w("VDisp", "OverlayService state failed: " + t);
                }
            }
        }, "vdisp-overlay-sync").start();
    }

    // ---------------- OverlayWindow.Listener ----------------

    @Override
    public void onGeometry(int x, int y, int w, int h) { }

    @Override
    public void onError(String msg) {
        android.util.Log.w("VDisp", "OverlayService overlay error: " + msg);
    }

    @Override
    public void onSurfaceReady(final Surface surface, final int w, final int h, final int dpi) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    int id = VdClient.get().attachSurface(surface, w, h, dpi);
                    vdId = id;
                    android.util.Log.i("VDisp", "OverlayService surface attached, displayId=" + id);
                } catch (Throwable t) {
                    android.util.Log.w("VDisp", "OverlayService attachSurface failed: " + t);
                }
            }
        }, "vdisp-overlay-surface").start();
    }

    @Override
    public void onSurfaceDestroyed() {
        new Thread(new Runnable() {
            public void run() {
                try { VdClient.get().detachSurface(); } catch (Throwable t) { /* ignore */ }
            }
        }, "vdisp-overlay-detach").start();
    }

    @Override
    public void onModeChanged(int mode) { }

    @Override
    public void onCloseRequested() {
        // 顶栏关闭按钮：关闭虚拟屏并断开 daemon（quit 会销毁虚拟屏后退出进程）
        new Thread(new Runnable() {
            public void run() {
                try { if (overlay != null && overlay.isShowing()) VdClient.get().detachSurface(); } catch (Throwable t) { /* ignore */ }
                try { VdClient.get().exec("{\"cmd\":\"quit\"}"); } catch (Throwable t) { /* ignore */ }
                try { VdClient.get().clearRemote(); } catch (Throwable t) { /* ignore */ }
                ui.post(new Runnable() {
                    public void run() {
                        stopAndDestroy();
                        stopSelf();
                    }
                });
            }
        }, "vdisp-overlay-close").start();
    }

    private void stopAndDestroy() {
        if (destroyed) return;
        destroyed = true;
        try {
            if (overlay != null && overlay.isShowing()) VdClient.get().detachSurface();
        } catch (Throwable t) { /* ignore */ }
        if (overlay != null) {
            overlay.setListener(null);
            try { overlay.shutdown(); } catch (Throwable t) { /* ignore */ }
            overlay = null;
        }
    }

    @Override
    public void onDestroy() {
        VdClient.get().removeListener(this);
        stopAndDestroy();
        if (sInstance == this) sInstance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
