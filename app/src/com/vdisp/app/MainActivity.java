package com.vdisp.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * 控制台（v2）。
 *
 * 流程：daemon 启动（脚本/Shizuku）→ daemon 广播 Binder endpoint → VdBridgeReceiver 收到 → VdClient 可用。
 * 这里负责：权限引导、daemon 状态、建屏参数、显示小窗（主屏/副屏）、启动示例 App、日志。
 */
public class MainActivity extends Activity implements OverlayWindow.Listener, VdClient.Listener {

    private TextView statusTv;
    private TextView logTv;
    private OverlayWindow overlay;
    private VdBridgeReceiver receiver;
    private boolean receiverRegistered = false;

    private int vdId = -1;
    private int vw = DaemonBridge.DEFAULT_W;
    private int vh = DaemonBridge.DEFAULT_H;
    private int vdpi = DaemonBridge.DEFAULT_DPI;
    private boolean connected = false;

    private static final String SIZE_MAIN = "main";
    private static final String SIZE_SECONDARY = "secondary";
    /** 1.5K 预设：宽 1260，比例用 OriginOS 6 默认小窗比例 3:5 → 1260×2100，dpi 560。 */
    private static final String SIZE_1K5 = "1.5k";
    private String sizeMode = SIZE_MAIN;

    private static final String PREFS = "vdisp";
    private static final String KEY_SIZE = "sizeMode";
    private static final String KEY_EXPOSE = "expose";

    private boolean exposeOn = true;
    private android.widget.Switch exposeSwitch;

    // ---- Shizuku（以 shell 身份启动 daemon） ----
    private static final int SHIZUKU_REQ_CODE = 0x5653;
    private boolean shizukuInited = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final android.os.Binder ownerToken = new android.os.Binder();

    /** 当前活跃的 MainActivity（单实例：避免多个实例各建一个 OverlayWindow，导致 ⑦ 关掉的是空壳）。 */
    private static MainActivity sActive;
    private static volatile boolean sForeground = false;
    private static volatile long sLastForegroundAt = 0;

    /** 主界面是否在前台（后台小窗服务据此避免重复显示小窗）。 */
    public static boolean isForegroundActive() {
        if (sActive == null) return false;
        if (sForeground) return true;
        // daemon 用 am start 拉起透明 OverlayStarter 时会让主界面短暂 onPause，
        // 800ms 宽限内仍视为前台，避免误判后拉起后台小窗、与主界面小窗叠加。
        return android.os.SystemClock.uptimeMillis() - sLastForegroundAt < 800;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 清掉旧实例（同一 task 里可能被 am start / 分屏启动器再拉一个 MainActivity）
        MainActivity old = sActive;
        if (old != null && old != this) {
            try {
                if (old.overlay != null) old.overlay.shutdown();
            } catch (Throwable t) { /* ignore */ }
            try { old.finish(); } catch (Throwable t) { /* ignore */ }
        }
        sActive = this;
        // 打开主界面后收掉 AI 拉起的后台小窗，避免两个悬浮窗叠加
        OverlayService.shutdownIfRunning();
        setContentView(buildUi());

        overlay = new OverlayWindow(this);
        overlay.setListener(this);
        sizeMode = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SIZE, SIZE_MAIN);
        exposeOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_EXPOSE, true);

        VdClient.get().addListener(this);
        registerEndpointReceiver();
        initShizuku();
        handleIntent();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent();
    }

    /** 支持 am start --ez autostart true --ei display 0 [--es size main|secondary] 自动跑完整流程。 */
    private void handleIntent() {
        Intent it = getIntent();
        if (it == null || !it.getBooleanExtra("autostart", false)) return;
        final int disp = it.getIntExtra("display", OverlayWindow.PHYSICAL_DISPLAY_MAIN);
        String sz = it.getStringExtra("size");
        if (sz != null && sz.length() > 0) {
            setSizeMode(sz);
        }
        log("autostart: 目标物理屏 " + disp + " 分辨率=" + sizeMode + " " + sizeW() + "×" + sizeH());
        ui.postDelayed(new Runnable() {
            public void run() { runAuto(disp); }
        }, 500);
    }

    private int sizeW() {
        if (SIZE_SECONDARY.equals(sizeMode)) return 422;
        if (SIZE_1K5.equals(sizeMode)) return 1260;
        return DaemonBridge.DEFAULT_W;
    }
    private int sizeH() {
        if (SIZE_SECONDARY.equals(sizeMode)) return 682;
        if (SIZE_1K5.equals(sizeMode)) return 2100;
        return DaemonBridge.DEFAULT_H;
    }
    private int sizeDpi() {
        if (SIZE_SECONDARY.equals(sizeMode)) return 180;
        if (SIZE_1K5.equals(sizeMode)) return 560;
        return DaemonBridge.DEFAULT_DPI;
    }

    private void setSizeMode(String mode) {
        if (SIZE_SECONDARY.equalsIgnoreCase(mode)) sizeMode = SIZE_SECONDARY;
        else if (SIZE_1K5.equalsIgnoreCase(mode)) sizeMode = SIZE_1K5;
        else sizeMode = SIZE_MAIN;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SIZE, sizeMode).apply();
    }

    private void registerEndpointReceiver() {
        try {
            if (receiverRegistered) return;
            receiver = new VdBridgeReceiver();
            IntentFilter f = new IntentFilter(com.vdisp.ipc.VdIpc.ACTION_SERVER_READY);
            registerReceiver(receiver, f, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
            receiverRegistered = true;
        } catch (Throwable t) {
            log("registerReceiver 失败：" + t);
        }
    }

    private void unregisterEndpointReceiver() {
        try {
            if (receiverRegistered && receiver != null) unregisterReceiver(receiver);
        } catch (Throwable t) { /* ignore */ }
        receiverRegistered = false;
    }

    // ---------------- VdClient.Listener ----------------

    @Override
    public void onConnectionChanged(final boolean isConnected) {
        connected = isConnected;
        if (isConnected) {
            // 把 owner token 交给 daemon：App 进程死了 daemon 自动退出
            try {
                VdClient.get().attachOwner(ownerToken);
            } catch (Throwable t) {
                log("attachOwner 失败：" + t);
            }
            // 把接口暴露开关同步给 daemon（HTTP 18502）
            try {
                VdClient.get().exec("{\"cmd\":\"expose\",\"on\":" + exposeOn + "}");
            } catch (Throwable t) { /* ignore */ }
            // 读一次 state，刷新 vdId/尺寸
            try {
                String s = VdClient.get().exec("{\"cmd\":\"state\"}");
                JSONObject o = new JSONObject(s);
                if (o.optBoolean("ok", false)) {
                    vdId = o.optInt("displayId", vdId);
                    vw = o.optInt("w", vw);
                    vh = o.optInt("h", vh);
                    vdpi = o.optInt("dpi", vdpi);
                }
            } catch (Throwable t) { /* ignore */ }
            // daemon 重启后新虚拟屏没有 surface：把当前 SurfaceView 的 Surface 重新交给它
            if (overlay != null && overlay.isShowing()) {
                final android.view.Surface s = overlay.currentSurface();
                if (s != null && s.isValid()) {
                    bg(new Runnable() {
                        public void run() {
                            try {
                                VdClient.get().attachSurface(s, vw, vh, vdpi);
                            } catch (Throwable t) {
                                ui.post(new Runnable() {
                                    public void run() { log("re-attachSurface 失败：" + t); }
                                });
                            }
                        }
                    });
                }
            }
        }
        ui.post(new Runnable() {
            public void run() {
                log(isConnected ? "daemon Binder 已连接" : "daemon Binder 断开");
                refreshStatus();
            }
        });
    }

    // ---------------- 自动流程 ----------------

    private boolean autoDaemonTried = false;

    private void runAuto(final int displayId) {
        if (!VdClient.get().isConnected()) {
            log("autostart: daemon 未连接（等待广播…）");
            if (!autoDaemonTried) {
                autoDaemonTried = true;
                log("autostart: 尝试通过 Shizuku 自动启动 daemon");
                doStartDaemon();
            }
            // 等 3 秒重试一次
            ui.postDelayed(new Runnable() {
                public void run() { runAuto(displayId); }
            }, 3000);
            return;
        }
        try {
            String s = VdClient.get().exec("{\"cmd\":\"state\"}");
            JSONObject res = new JSONObject(s);
            if (res.optBoolean("ok", false) && res.optInt("displayId", -1) >= 0) {
                int curW = res.optInt("w", 0);
                int curH = res.optInt("h", 0);
                int curDpi = res.optInt("dpi", 0);
                if (curW != sizeW() || curH != sizeH() || curDpi != sizeDpi()) {
                    log("autostart: 已有虚拟屏 " + curW + "×" + curH + "@" + curDpi + " 与预设 "
                            + sizeW() + "×" + sizeH() + "@" + sizeDpi() + " 不一致，按预设重建");
                    doCreateThenShow(displayId);
                    return;
                }
                vdId = res.optInt("displayId", -1);
                vw = res.optInt("w", vw);
                vh = res.optInt("h", vh);
                vdpi = res.optInt("dpi", vdpi);
                log("autostart: 已有虚拟屏 displayId=" + vdId);
                attachAndShow(displayId);
            } else {
                log("autostart: 无虚拟屏，开始创建");
                doCreateThenShow(displayId);
            }
        } catch (Throwable t) {
            log("autostart 失败：" + t);
        }
    }

    private void doCreateThenShow(final int displayId) {
        try {
            String req = "{\"cmd\":\"create\",\"w\":" + sizeW() + ",\"h\":" + sizeH()
                    + ",\"dpi\":" + sizeDpi() + ",\"name\":\"vdisp\"}";
            String s = VdClient.get().exec(req);
            JSONObject res = new JSONObject(s);
            if (!res.optBoolean("ok", false)) {
                log("create 失败：" + res.optString("err"));
                return;
            }
            vdId = res.optInt("displayId", -1);
            vw = res.optInt("w", vw);
            vh = res.optInt("h", vh);
            vdpi = res.optInt("dpi", vdpi);
            log("create ok, displayId=" + vdId + " " + vw + "×" + vh);
            attachAndShow(displayId);
        } catch (Throwable t) {
            log("create 异常：" + t);
        }
    }

    private void attachAndShow(int displayId) {
        try {
            if (overlay.isShowing() && overlay.getTargetDisplayId() == displayId) {
                overlay.setVirtualSize(vw, vh, vdId, vdpi);
                refreshStatus();
                return;
            }
            overlay.setVirtualSize(vw, vh, vdId, vdpi);
            overlay.attach(displayId);
            log("小窗已显示在物理屏 " + displayId + "（" + overlay.getWindowW() + "×"
                    + overlay.getWindowH() + "）");
            refreshStatus();
        } catch (Throwable t) {
            log("显示小窗失败：" + t);
        }
    }

    // ---------------- OverlayWindow.Listener ----------------

    @Override
    public void onGeometry(int x, int y, int w, int h) {
        refreshStatus();
    }

    @Override
    public void onModeChanged(int mode) {
        String name = mode == WindowChrome.MODE_EXPANDED ? "展开"
                : (mode == WindowChrome.MODE_MINI ? "mini" : "胶囊");
        log("小窗模式：" + name);
        refreshStatus();
    }

    @Override
    public void onError(String msg) {
        log(msg);
    }

    @Override
    public void onSurfaceReady(final android.view.Surface surface, final int vw0, final int vh0, final int dpi0) {
        bg(new Runnable() {
            public void run() {
                try {
                    int id = VdClient.get().attachSurface(surface, vw0, vh0, dpi0);
                    vdId = id;
                    ui.post(new Runnable() {
                        public void run() {
                            log("Surface 已交给 daemon，displayId=" + vdId + "（GPU 直通）");
                            refreshStatus();
                        }
                    });
                } catch (Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("attachSurface 失败：" + t); }
                    });
                }
            }
        });
    }

    @Override
    public void onSurfaceDestroyed() {
        bg(new Runnable() {
            public void run() {
                try {
                    VdClient.get().detachSurface();
                } catch (Throwable t) { /* ignore */ }
            }
        });
    }

    @Override
    public void onCloseRequested() {
        // 顶栏关闭按钮：关闭虚拟屏并断开 daemon（quit 会销毁虚拟屏后退出进程）
        try { if (VdClient.get().isConnected()) VdClient.get().detachSurface(); } catch (Throwable t) { /* ignore */ }
        overlay.destroy();
        vdId = -1;
        refreshStatus();
        bg(new Runnable() {
            public void run() {
                try { if (VdClient.get().isConnected()) VdClient.get().exec("{\"cmd\":\"quit\"}"); } catch (Throwable t) { /* ignore */ }
                try { VdClient.get().clearRemote(); } catch (Throwable t) { /* ignore */ }
                ui.post(new Runnable() {
                    public void run() {
                        log("已关闭虚拟屏并退出 daemon");
                        refreshStatus();
                    }
                });
            }
        });
    }

    /** 选 App 启动到虚拟屏：列已安装的可启动 App。 */
    private void showAppPicker() {
        if (!VdClient.get().isConnected()) {
            log("选择 App 失败：daemon 未连接");
            return;
        }
        bg(new Runnable() {
            public void run() {
                try {
                    Intent it = new Intent(Intent.ACTION_MAIN);
                    it.addCategory(Intent.CATEGORY_LAUNCHER);
                    final java.util.List<android.content.pm.ResolveInfo> ris =
                            getPackageManager().queryIntentActivities(it, 0);
                    java.util.TreeMap<String, String> uniq = new java.util.TreeMap<>();
                    for (android.content.pm.ResolveInfo ri : ris) {
                        if (ri.activityInfo == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (getPackageName().equals(pkg)) continue;
                        CharSequence lb = null;
                        try { lb = ri.loadLabel(getPackageManager()); } catch (Throwable t) { /* ignore */ }
                        String label = lb == null ? pkg : lb.toString();
                        String key = label + "\n" + pkg;
                        if (!uniq.containsKey(key)) uniq.put(key, pkg);
                    }
                    final String[] entries = uniq.keySet().toArray(new String[0]);
                    ui.post(new Runnable() {
                        public void run() { showAppDialog(entries); }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("列出 App 失败：" + t); }
                    });
                }
            }
        });
    }

    private void showAppDialog(final String[] entries) {
        if (entries == null || entries.length == 0) {
            log("没有可启动的 App");
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择 App 启动到虚拟屏")
                .setItems(entries, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String[] parts = entries[which].split("\n");
                        String label = parts[0];
                        String pkg = parts.length > 1 ? parts[1] : parts[0];
                        doLaunchPackage(pkg, label);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doLaunchPackage(final String pkg, final String label) {
        bg(new Runnable() {
            public void run() {
                try {
                    JSONObject res = new JSONObject(VdClient.get().exec(
                            "{\"cmd\":\"launch\",\"pkg\":\"" + pkg.replace("\"", "") + "\"}"));
                    final String out = res.optString("out", res.toString());
                    ui.post(new Runnable() {
                        public void run() {
                            log("启动 " + label + " → " + out);
                            if (overlay != null) overlay.setSubtitle(label);
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("启动失败：" + t); }
                    });
                }
            }
        });
    }

    /** 接口暴露开关（HTTP 18502）。 */
    private void setExpose(final boolean on, boolean push) {
        exposeOn = on;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_EXPOSE, on).apply();
        log("接口暴露：" + (on ? "开" : "关"));
        if (push && VdClient.get().isConnected()) {
            bg(new Runnable() {
                public void run() {
                    try {
                        VdClient.get().exec("{\"cmd\":\"expose\",\"on\":" + on + "}");
                    } catch (Throwable t) { /* ignore */ }
                }
            });
        }
        refreshStatus();
    }

    // ---------------- UI ----------------

    private View buildUi() {
        ScrollView page = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(16));
        root.setBackgroundColor(Color.parseColor("#F5F5F7"));

        TextView title = new TextView(this);
        title.setText("VDisp 控制台（v3）");
        title.setTextSize(22);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        statusTv = new TextView(this);
        statusTv.setTextSize(14);
        statusTv.setTextColor(Color.parseColor("#333333"));
        statusTv.setPadding(0, dp(8), 0, dp(8));
        root.addView(statusTv);

        root.addView(makeBtn("① 申请悬浮窗权限", new View.OnClickListener() {
            public void onClick(View v) {
                if (Settings.canDrawOverlays(MainActivity.this)) {
                    log("悬浮窗权限已有");
                } else {
                    Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            }
        }));

        root.addView(makeBtn("①b 启动 daemon（Shizuku · shell 身份）", new View.OnClickListener() {
            public void onClick(View v) { doStartDaemon(); }
        }));

        root.addView(makeBtn("② 探测 daemon（ping）", new View.OnClickListener() {
            public void onClick(View v) { doPing(); }
        }));

        root.addView(makeBtn("③ 创建虚拟屏（主屏大小 1080×2400）", new View.OnClickListener() {
            public void onClick(View v) { setSizeMode(SIZE_MAIN); doCreate(); }
        }));

        root.addView(makeBtn("③b 创建虚拟屏（副屏大小 422×682）", new View.OnClickListener() {
            public void onClick(View v) { setSizeMode(SIZE_SECONDARY); doCreate(); }
        }));

        root.addView(makeBtn("③c 创建虚拟屏（1.5K 1260×2100 · 小窗比例 3:5）", new View.OnClickListener() {
            public void onClick(View v) { setSizeMode(SIZE_1K5); doCreate(); }
        }));

        root.addView(makeBtn("④ 在物理屏 0 显示小窗", new View.OnClickListener() {
            public void onClick(View v) { doShowOverlay(OverlayWindow.PHYSICAL_DISPLAY_MAIN); }
        }));

        root.addView(makeBtn("④b 在物理屏 1（副屏）显示小窗", new View.OnClickListener() {
            public void onClick(View v) { doShowOverlay(OverlayWindow.PHYSICAL_DISPLAY_SECONDARY); }
        }));

        root.addView(makeBtn("⑤ 隐藏小窗", new View.OnClickListener() {
            public void onClick(View v) {
                overlay.hide();
                log("已隐藏小窗");
            }
        }));

        root.addView(makeBtn("⑥ 启动示例 App（计算器 / 系统设置）", new View.OnClickListener() {
            public void onClick(View v) { doStartCalculator(); }
        }));

        root.addView(makeBtn("⑦ 关闭小窗", new View.OnClickListener() {
            public void onClick(View v) {
                try { if (VdClient.get().isConnected()) VdClient.get().detachSurface(); } catch (Throwable t) { /* ignore */ }
                overlay.destroy();
                vdId = -1;
                bg(new Runnable() {
                    public void run() {
                        try {
                            if (VdClient.get().isConnected()) VdClient.get().exec("{\"cmd\":\"destroy\"}");
                        } catch (Throwable t) { /* ignore */ }
                        ui.post(new Runnable() {
                            public void run() {
                                log("已关闭小窗（并销毁虚拟屏）");
                                refreshStatus();
                            }
                        });
                    }
                });
            }
        }));

        root.addView(makeBtn("⑧ 查询控件树（ui_dump 前 300 字）", new View.OnClickListener() {
            public void onClick(View v) { doUiDump(); }
        }));

        root.addView(makeBtn("⑨ 选择 App 启动到虚拟屏（任意 App）", new View.OnClickListener() {
            public void onClick(View v) { showAppPicker(); }
        }));

        exposeSwitch = new android.widget.Switch(this);
        exposeSwitch.setText("暴露给 Operit 的接口（HTTP 18502）");
        exposeSwitch.setTextSize(14);
        exposeSwitch.setPadding(0, dp(8), 0, 0);
        exposeSwitch.setChecked(exposeOn);
        exposeSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                setExpose(isChecked, true);
            }
        });
        root.addView(exposeSwitch);

        logTv = new TextView(this);
        logTv.setTextSize(12);
        logTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        logTv.setTextColor(Color.parseColor("#222222"));
        logTv.setBackgroundColor(Color.parseColor("#FFFFFFFF"));
        logTv.setPadding(dp(8), dp(8), dp(8), dp(8));
        logTv.setMovementMethod(ScrollingMovementMethod.getInstance());
        ScrollView sc = new ScrollView(this);
        sc.addView(logTv);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(140));
        slp.topMargin = dp(10);
        root.addView(sc, slp);

        page.addView(root);
        return page;
    }

    private Button makeBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sForeground = true;
        sLastForegroundAt = android.os.SystemClock.uptimeMillis();
        // 回到主界面时收掉 AI 拉起的后台小窗，避免与主界面小窗重复
        OverlayService.shutdownIfRunning();
        refreshStatus();
        // 若 Binder 还没连上，主动通过 TCP 18500 让 daemon 重推一次 endpoint
        if (!VdClient.get().isConnected()) {
            bg(new Runnable() {
                public void run() {
                    try {
                        DaemonBridge.request(new JSONObject().put("cmd", "rehandshake"));
                    } catch (Throwable t) { /* daemon 没起就算了 */ }
                }
            });
        } else {
            // 已连接时新加的 listener 不会再收到回调：主动同步 connected 与虚拟屏状态，
            // 否则重新打开主界面会显示「未连接 / 未创建」。
            connected = true;
            bg(new Runnable() {
                public void run() {
                    try {
                        String s = VdClient.get().exec("{\"cmd\":\"state\"}");
                        JSONObject o = new JSONObject(s);
                        if (o.optBoolean("ok", false)) {
                            vdId = o.optInt("displayId", vdId);
                            vw = o.optInt("w", vw);
                            vh = o.optInt("h", vh);
                            vdpi = o.optInt("dpi", vdpi);
                        }
                    } catch (Throwable t) { /* ignore */ }
                    ui.post(new Runnable() {
                        public void run() { refreshStatus(); }
                    });
                }
            });
        }
    }

    @Override
    protected void onPause() {
        sForeground = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterEndpointReceiver();
        if (sActive == this) {
            sActive = null;
            sForeground = false;
            VdClient.get().removeListener(this);
        }
        if (overlay != null) overlay.shutdown();
    }

    // ---------------- 动作 ----------------

    private void bg(final Runnable r) {
        new Thread(r, "vdisp-ui-bg").start();
    }

    private void doPing() {
        if (!VdClient.get().isConnected()) {
            log("ping 失败：daemon 未连接");
            refreshStatus();
            return;
        }
        bg(new Runnable() {
            public void run() {
                try {
                    int id = VdClient.get().ping();
                    final int fid = id;
                    ui.post(new Runnable() {
                        public void run() {
                            log("ping ok, displayId=" + fid);
                            refreshStatus();
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() {
                            log("ping 失败：" + t);
                            refreshStatus();
                        }
                    });
                }
            }
        });
    }

    private void doCreate() {
        if (!VdClient.get().isConnected()) {
            log("create 失败：daemon 未连接");
            return;
        }
        bg(new Runnable() {
            public void run() {
                try {
                    String req = "{\"cmd\":\"create\",\"w\":" + sizeW() + ",\"h\":" + sizeH()
                            + ",\"dpi\":" + sizeDpi() + ",\"name\":\"vdisp\"}";
                    JSONObject res = new JSONObject(VdClient.get().exec(req));
                    if (!res.optBoolean("ok", false)) {
                        final String err = res.optString("err");
                        ui.post(new Runnable() {
                            public void run() { log("create 返回错误：" + err); }
                        });
                        return;
                    }
                    final int id = res.optInt("displayId", -1);
                    final int w = res.optInt("w", vw);
                    final int h = res.optInt("h", vh);
                    final int dpi = res.optInt("dpi", vdpi);
                    ui.post(new Runnable() {
                        public void run() {
                            vdId = id;
                            vw = w;
                            vh = h;
                            vdpi = dpi;
                            log("create ok, displayId=" + vdId + " " + vw + "×" + vh + "@" + vdpi);
                            overlay.setVirtualSize(vw, vh, vdId, vdpi);
                            refreshStatus();
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("create 异常：" + t); }
                    });
                }
            }
        });
    }

    private void doShowOverlay(final int displayId) {
        if (!Settings.canDrawOverlays(this)) {
            log("缺少悬浮窗权限，请先点 ①");
            return;
        }
        // 先收掉 AI 拉起的后台小窗，避免两个小窗叠在一起
        OverlayService.shutdownIfRunning();
        if (!VdClient.get().isConnected()) {
            log("daemon 未连接（先启动 daemon）");
            return;
        }
        bg(new Runnable() {
            public void run() {
                try {
                    JSONObject res = new JSONObject(VdClient.get().exec("{\"cmd\":\"state\"}"));
                    if (res.optBoolean("ok", false)) {
                        final int id = res.optInt("displayId", -1);
                        final int w = res.optInt("w", vw);
                        final int h = res.optInt("h", vh);
                        final int dpi = res.optInt("dpi", vdpi);
                        ui.post(new Runnable() {
                            public void run() {
                                vdId = id;
                                vw = w;
                                vh = h;
                                vdpi = dpi;
                                attachAndShow(displayId);
                            }
                        });
                    } else {
                        ui.post(new Runnable() {
                            public void run() { attachAndShow(displayId); }
                        });
                    }
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("state 失败：" + t); }
                    });
                }
            }
        });
    }

    /** 示例 App：优先选一个通用计算器，找不到就回退到系统设置。 */
    private String pickDemoPackage() {
        String[] candidates = new String[]{
                "com.android.calculator2", "com.google.android.calculator",
                "com.android.bbkcalculator", "com.baidu.calculator", "com.android.settings"
        };
        for (String pkg : candidates) {
            try {
                if (getPackageManager().getPackageInfo(pkg, 0) != null) return pkg;
            } catch (Throwable ignored) { /* not installed */ }
        }
        return "com.android.settings";
    }

    private void doStartCalculator() {
        if (!VdClient.get().isConnected()) {
            log("start 失败：daemon 未连接");
            return;
        }
        final String pkg = pickDemoPackage();
        bg(new Runnable() {
            public void run() {
                try {
                    JSONObject res = new JSONObject(VdClient.get().exec(
                            "{\"cmd\":\"launch\",\"pkg\":\"" + pkg + "\"}"));
                    final String out = res.optString("out", res.toString());
                    ui.post(new Runnable() {
                        public void run() { log("launch " + pkg + " 返回：" + out); }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("start 失败：" + t); }
                    });
                }
            }
        });
    }

    private void doUiDump() {
        if (!VdClient.get().isConnected()) {
            log("ui_dump 失败：daemon 未连接");
            return;
        }
        bg(new Runnable() {
            public void run() {
                try {
                    String s = VdClient.get().exec("{\"cmd\":\"ui_dump\",\"max_nodes\":60,\"max_depth\":6}");
                    final String out = s.length() > 300 ? s.substring(0, 300) + "…" : s;
                    ui.post(new Runnable() {
                        public void run() { log("ui_dump: " + out); }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { log("ui_dump 失败：" + t); }
                    });
                }
            }
        });
    }

    // ---------------- Shizuku：控制台自己启动 daemon ----------------

    private void initShizuku() {
        if (shizukuInited) return;
        shizukuInited = true;
        try {
            Shizuku.addBinderReceivedListenerSticky(new Shizuku.OnBinderReceivedListener() {
                public void onBinderReceived() {
                    String s = "Shizuku 服务已连接";
                    try { s += "（uid=" + Shizuku.getUid() + "）"; } catch (Throwable t) { /* ignore */ }
                    final String msg = s;
                    ui.post(new Runnable() { public void run() { log(msg); refreshStatus(); } });
                }
            });
            Shizuku.addBinderDeadListener(new Shizuku.OnBinderDeadListener() {
                public void onBinderDead() {
                    ui.post(new Runnable() { public void run() { log("Shizuku 服务断开"); refreshStatus(); } });
                }
            });
            Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != SHIZUKU_REQ_CODE) return;
                    final boolean ok = grantResult == PackageManager.PERMISSION_GRANTED;
                    ui.post(new Runnable() {
                        public void run() {
                            log("Shizuku 权限" + (ok ? "已允许" : "被拒绝"));
                            refreshStatus();
                        }
                    });
                    if (ok) startDaemonViaShizuku();
                }
            });
        } catch (Throwable t) {
            log("Shizuku 初始化失败：" + t);
        }
    }

    private void doStartDaemon() {
        initShizuku();
        bg(new Runnable() {
            public void run() {
                // 1) daemon 可能已在运行
                try { DaemonBridge.request(new JSONObject().put("cmd", "rehandshake")); } catch (Throwable t) { /* ignore */ }
                if (VdClient.get().isConnected()) {
                    ui.post(new Runnable() { public void run() { log("daemon 已在运行"); refreshStatus(); } });
                    return;
                }
                // 2) Shizuku binder 是否可用
                boolean hasBinder = false;
                try { hasBinder = Shizuku.pingBinder(); } catch (Throwable t) { /* ignore */ }
                if (!hasBinder) {
                    ui.post(new Runnable() {
                        public void run() { log("启动 daemon 失败：Shizuku 服务未连接（需要 Shizuku 正在运行）"); }
                    });
                    return;
                }
                // 3) Shizuku 权限
                int perm = PackageManager.PERMISSION_DENIED;
                try { perm = Shizuku.checkSelfPermission(); } catch (Throwable t) { /* ignore */ }
                if (perm != PackageManager.PERMISSION_GRANTED) {
                    ui.post(new Runnable() {
                        public void run() {
                            log("请求 Shizuku 权限…（请在弹窗中允许）");
                            try {
                                Shizuku.requestPermission(SHIZUKU_REQ_CODE);
                            } catch (Throwable t) {
                                log("请求 Shizuku 权限失败：" + t);
                            }
                        }
                    });
                    return;
                }
                startDaemonViaShizuku();
            }
        });
    }

    /** 从 APK assets 读文件（daemon 打进 APK，跨设备自包含，不再依赖 /sdcard 固定目录）。 */
    private byte[] readAsset(String name) throws Exception {
        java.io.InputStream is = getAssets().open(name);
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try { is.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 以 shell(uid 2000) 身份把字节写入 /data/local/tmp 下的文件（stdin 管道，不经过 /sdcard）。 */
    private static void pushFileViaShizuku(byte[] data, String path) throws Exception {
        ShizukuRemoteProcess p = Shizuku.newProcess(
                new String[]{"sh", "-c", "cat > '" + path + "'"}, null, "/data/local/tmp");
        java.io.OutputStream os = p.getOutputStream();
        try {
            os.write(data);
            os.flush();
        } finally {
            try { os.close(); } catch (Throwable t) { /* ignore */ }
        }
        int code = p.waitFor();
        if (code != 0) throw new RuntimeException("push " + path + " exit=" + code);
    }

    private void startDaemonViaShizuku() {
        bg(new Runnable() {
            public void run() {
                String out = "";
                int uid = -1;
                try {
                    uid = Shizuku.getUid();
                    // daemon 随 APK assets 分发：先写 .new 再 mv 覆盖（避免覆盖正在使用的旧 dex），不依赖任何 /sdcard 目录
                    pushFileViaShizuku(readAsset("vdisp.dex"), "/data/local/tmp/vdisp.dex.new");
                    pushFileViaShizuku(readAsset("vdisp_start.sh"), "/data/local/tmp/vdisp_start.sh.new");
                    String script = "D=/data/local/tmp; "
                            // v3.2.3：先按 cmdline 身份校验结束旧 daemon（pid 会被系统复用，不能盲杀）
                            + "P=$(cat $D/vdisp.pid 2>/dev/null); "
                            + "if [ -n \"$P\" ] && [ -d /proc/$P ] && tr '\\0' ' ' < /proc/$P/cmdline 2>/dev/null | grep -q 'com.vdisp.Daemon'; then kill $P 2>/dev/null; sleep 1; fi; "
                            + "mv -f $D/vdisp.dex.new $D/vdisp.dex; "
                            + "mv -f $D/vdisp_start.sh.new $D/vdisp_start.sh; "
                            + "chmod 755 $D/vdisp_start.sh 2>/dev/null; "
                            + "nohup sh $D/vdisp_start.sh --w=" + sizeW() + " --h=" + sizeH()
                            + " --dpi=" + sizeDpi() + " --no-overlay >> $D/vdisp.log 2>&1 & "
                            + "echo $! > $D/vdisp.pid; echo started pid=$(cat $D/vdisp.pid)";
                    ShizukuRemoteProcess p = Shizuku.newProcess(new String[]{"sh", "-c", script}, null, "/data/local/tmp");
                    java.io.InputStream is = p.getInputStream();
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[512];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 4096) break;
                    }
                    try { p.waitFor(); } catch (Throwable t) { /* ignore */ }
                    out = bos.toString("UTF-8").trim();
                } catch (final Throwable t) {
                    ui.post(new Runnable() { public void run() { log("Shizuku 启动 daemon 异常：" + t); } });
                    return;
                }
                final String fout = out;
                final int fuid = uid;
                ui.post(new Runnable() {
                    public void run() { log("Shizuku(" + fuid + ") 启动 daemon → " + fout); }
                });
                // 等 daemon 就绪：最多约 6 秒
                boolean ok = false;
                for (int i = 0; i < 12 && !ok; i++) {
                    try { Thread.sleep(500); } catch (InterruptedException e) { break; }
                    try { DaemonBridge.request(new JSONObject().put("cmd", "rehandshake")); } catch (Throwable t) { /* ignore */ }
                    ok = VdClient.get().isConnected();
                }
                final boolean fok = ok;
                ui.post(new Runnable() {
                    public void run() {
                        log(fok ? "daemon 已启动并连接" : "daemon 未就绪（可点 ② ping 或看 vdisp.log）");
                        refreshStatus();
                    }
                });
            }
        });
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("悬浮窗权限：").append(Settings.canDrawOverlays(this) ? "有" : "无").append("\n");
        sb.append("daemon Binder：").append(connected ? "已连接" : "未连接").append("\n");
        sb.append("虚拟屏：").append(vdId >= 0 ? ("id=" + vdId + "  " + vw + "×" + vh + "@" + vdpi) : "未创建").append("\n");
        sb.append("小窗：").append(overlay != null && overlay.isShowing()
                ? ("显示中 @" + overlay.getTargetDisplayId() + "  " + overlay.getWindowX() + ","
                + overlay.getWindowY() + " " + overlay.getWindowW() + "×" + overlay.getWindowH()
                + " [" + overlay.getModeName() + "] rot=" + overlay.getRotation())
                : "未显示").append("\n");
        sb.append("接口暴露（HTTP 18502）：").append(exposeOn ? "开" : "关").append("\n");
        String shz;
        try {
            if (Shizuku.pingBinder()) {
                int uid = -1;
                try { uid = Shizuku.getUid(); } catch (Throwable t) { /* ignore */ }
                int perm = -1;
                try { perm = Shizuku.checkSelfPermission(); } catch (Throwable t) { /* ignore */ }
                shz = "已连接 uid=" + uid + " 权限=" + (perm == PackageManager.PERMISSION_GRANTED ? "允许" : "未允许");
            } else {
                shz = "未连接";
            }
        } catch (Throwable t) {
            shz = "不可用";
        }
        sb.append("Shizuku（用于启动 daemon）：").append(shz).append("\n");
        statusTv.setText(sb.toString());
    }

    private void log(final String s) {
        android.util.Log.i("VDisp", s);
        ui.post(new Runnable() {
            public void run() {
                if (logTv != null) {
                    logTv.append(s + "\n");
                    refreshStatus();
                }
            }
        });
    }
}
