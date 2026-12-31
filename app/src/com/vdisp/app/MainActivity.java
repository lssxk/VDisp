package com.vdisp.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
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

    // ---- 控制台界面 ----
    private static final int C_BG = 0xFFF6F6F2;
    private static final int C_SURFACE = 0xFFFFFFFF;
    private static final int C_INK = 0xFF17171A;
    private static final int C_INK2 = 0xFF6E6E76;
    private static final int C_LINE = 0xFFE5E5DF;
    private static final int C_ACCENT = 0xFF1D6B4F;
    private static final int C_DANGER = 0xFFA53A30;
    private static final int C_SEG = 0xFFEDEDE8;

    private static final int STYLE_PRIMARY = 0;
    private static final int STYLE_OUTLINE = 1;
    private static final int STYLE_DANGER = 2;
    private static final int STYLE_PLAIN = 3;

    private TextView statusHeadline;
    private TextView statusHint;
    private TextView statusPerm;
    private TextView statusScreen;
    private TextView statusWindow;
    private TextView statusShizuku;
    private View statusDot;
    private TextView startDaemonBtn;
    private TextView sizeInfo;
    private TextView[] sizeTabs;
    private String[] sizeModes;
    private ScrollView logScroll;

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
        page.setFillViewport(true);
        page.setBackgroundColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(28));
        page.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        root.addView(makeText("VDisp", 26, C_INK, true));
        root.addView(makeText("虚拟屏控制台", 13, C_INK2, false), lpTop(dp(2)));

        // 状态卡：当前能不能用、下一步做什么
        LinearLayout status = makeCard();
        root.addView(status, lpTop(dp(16)));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        head.addView(statusDot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        statusHeadline = makeText("未连接", 17, C_INK, true);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hl.leftMargin = dp(8);
        head.addView(statusHeadline, hl);
        status.addView(head);

        statusHint = makeText("", 12, C_INK2, false);
        status.addView(statusHint, lpTop(dp(4)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(12), 0, 0);
        startDaemonBtn = makeButton("启动 daemon", STYLE_PRIMARY, new View.OnClickListener() {
            public void onClick(View v) { doStartDaemon(); }
        });
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        a1.rightMargin = dp(4);
        actions.addView(startDaemonBtn, a1);
        TextView pingBtn = makeButton("检测连接", STYLE_OUTLINE, new View.OnClickListener() {
            public void onClick(View v) { doPing(); }
        });
        LinearLayout.LayoutParams a2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        a2.leftMargin = dp(4);
        actions.addView(pingBtn, a2);
        status.addView(actions);

        View divider = new View(this);
        divider.setBackgroundColor(0xFFECECE7);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        dlp.topMargin = dp(14);
        status.addView(divider, dlp);

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(6), 0, 0);
        statusPerm = makeStatusValue();
        statusPerm.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!Settings.canDrawOverlays(MainActivity.this)) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                }
            }
        });
        addStatusRow(rows, "悬浮窗权限", statusPerm);
        statusScreen = makeStatusValue();
        addStatusRow(rows, "虚拟屏", statusScreen);
        statusWindow = makeStatusValue();
        addStatusRow(rows, "小窗", statusWindow);
        statusShizuku = makeStatusValue();
        addStatusRow(rows, "Shizuku", statusShizuku);
        status.addView(rows);

        // 虚拟屏：先选预设，再创建、显示
        root.addView(makeSection("虚拟屏"), lpTop(dp(24)));
        sizeModes = new String[]{SIZE_MAIN, SIZE_SECONDARY, SIZE_1K5};
        final String[] sizeLabels = new String[]{"主屏", "副屏", "1.5K"};
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(makeRound(C_SEG, 0, 0, 10));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        sizeTabs = new TextView[sizeModes.length];
        for (int i = 0; i < sizeModes.length; i++) {
            final String mode = sizeModes[i];
            TextView tab = makeText(sizeLabels[i], 13, C_INK2, false);
            tab.setGravity(Gravity.CENTER);
            tab.setClickable(true);
            tab.setFocusable(true);
            tab.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    setSizeMode(mode);
                    updateSizeUi();
                    refreshStatus();
                }
            });
            seg.addView(tab, new LinearLayout.LayoutParams(0, dp(36), 1f));
            sizeTabs[i] = tab;
        }
        root.addView(seg, lpTop(dp(2)));
        sizeInfo = makeText("", 12, C_INK2, false);
        root.addView(sizeInfo, lpTop(dp(8)));
        root.addView(makeButton("创建虚拟屏", STYLE_PRIMARY, new View.OnClickListener() {
            public void onClick(View v) { doCreate(); }
        }), lpTop(dp(10)));
        root.addView(makePair(
                makeButton("主屏显示", STYLE_OUTLINE, new View.OnClickListener() {
                    public void onClick(View v) { doShowOverlay(OverlayWindow.PHYSICAL_DISPLAY_MAIN); }
                }),
                makeButton("副屏显示", STYLE_OUTLINE, new View.OnClickListener() {
                    public void onClick(View v) { doShowOverlay(OverlayWindow.PHYSICAL_DISPLAY_SECONDARY); }
                })), lpTop(dp(8)));
        root.addView(makePair(
                makeButton("隐藏小窗", STYLE_PLAIN, new View.OnClickListener() {
                    public void onClick(View v) {
                        overlay.hide();
                        log("已隐藏小窗");
                    }
                }),
                makeButton("关闭虚拟屏", STYLE_DANGER, new View.OnClickListener() {
                    public void onClick(View v) { closeVirtualScreen(); }
                })), lpTop(dp(8)));

        // 内容：在虚拟屏里运行 App
        root.addView(makeSection("内容"), lpTop(dp(24)));
        root.addView(makePair(
                makeButton("选择 App 启动", STYLE_OUTLINE, new View.OnClickListener() {
                    public void onClick(View v) { showAppPicker(); }
                }),
                makeButton("示例 App", STYLE_OUTLINE, new View.OnClickListener() {
                    public void onClick(View v) { doStartCalculator(); }
                })), lpTop(dp(2)));
        TextView dumpBtn = makeButton("查询控件树", STYLE_PLAIN, new View.OnClickListener() {
            public void onClick(View v) { doUiDump(); }
        });
        dumpBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        dumpBtn.setPadding(dp(2), 0, 0, 0);
        root.addView(dumpBtn, lpHeight(dp(36), dp(4)));

        // 接口开关
        root.addView(makeSection("接口"), lpTop(dp(24)));
        LinearLayout apiCard = makeCard();
        root.addView(apiCard, lpTop(dp(2)));
        LinearLayout apiRow = new LinearLayout(this);
        apiRow.setOrientation(LinearLayout.HORIZONTAL);
        apiRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout apiText = new LinearLayout(this);
        apiText.setOrientation(LinearLayout.VERTICAL);
        apiText.addView(makeText("本地接口", 14, C_INK, true));
        apiText.addView(makeText("HTTP 18502 · 供 Operit 与脚本调用", 12, C_INK2, false),
                lpTop(dp(2)));
        apiRow.addView(apiText, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        exposeSwitch = new android.widget.Switch(this);
        exposeSwitch.setChecked(exposeOn);
        exposeSwitch.setContentDescription("本地接口开关");
        tintSwitch(exposeSwitch);
        exposeSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                setExpose(isChecked, true);
            }
        });
        apiRow.addView(exposeSwitch, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        apiCard.addView(apiRow);

        // 日志
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        logHeader.addView(makeSection("日志"), new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = makeText("清空", 12, C_INK2, false);
        clear.setPadding(dp(10), dp(2), dp(2), dp(2));
        clear.setClickable(true);
        clear.setFocusable(true);
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (logTv != null) logTv.setText(""); }
        });
        logHeader.addView(clear);
        root.addView(logHeader, lpTop(dp(24)));

        logTv = makeText("", 11, 0xFF4F4F56, false);
        logTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        logTv.setLineSpacing(dp(2), 1f);
        logTv.setPadding(dp(12), dp(12), dp(12), dp(12));
        logTv.setMovementMethod(ScrollingMovementMethod.getInstance());
        logTv.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.setBackground(makeRound(C_SURFACE, C_LINE, 1, 14));
        logScroll.setPadding(0, dp(2), 0, dp(2));
        logScroll.addView(logTv, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(140));
        llp.topMargin = dp(2);
        root.addView(logScroll, llp);

        updateSizeUi();
        return page;
    }

    /** 关闭小窗并销毁虚拟屏（原 ⑦ 的行为不变）。 */
    private void closeVirtualScreen() {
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

    private TextView makeText(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL);
        t.setIncludeFontPadding(false);
        return t;
    }

    private TextView makeSection(String title) {
        TextView t = makeText(title, 13, 0xFF55555C, true);
        t.setPadding(dp(2), 0, 0, 0);
        return t;
    }

    private TextView makeStatusValue() {
        TextView v = makeText("", 13, C_INK, false);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        return v;
    }

    private void addStatusRow(LinearLayout parent, String label, TextView value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(34));
        row.addView(makeText(label, 13, C_INK2, false), new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.4f));
        row.addView(value, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.6f));
        parent.addView(row);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(14));
        card.setBackground(makeRound(C_SURFACE, C_LINE, 1, 16));
        return card;
    }

    private GradientDrawable makeRound(int fill, int stroke, int strokeDp, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), stroke);
        return g;
    }

    private GradientDrawable makeCircle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private TextView makeButton(String label, int style, View.OnClickListener l) {
        TextView b = makeText(label, 14, C_INK, false);
        b.setGravity(Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setOnClickListener(l);
        applyButtonStyle(b, style);
        return b;
    }

    private void applyButtonStyle(TextView b, int style) {
        if (style == STYLE_PRIMARY) {
            b.setBackground(makeRound(C_INK, 0, 0, 12));
            b.setTextColor(Color.WHITE);
            b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            b.setClipToOutline(true);
            b.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        } else if (style == STYLE_OUTLINE) {
            b.setBackground(makeRound(C_SURFACE, C_LINE, 1, 12));
            b.setTextColor(C_INK);
            b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            b.setClipToOutline(true);
            b.setForeground(new RippleDrawable(ColorStateList.valueOf(0x22000000), null, null));
        } else if (style == STYLE_DANGER) {
            b.setBackground(makeRound(C_SURFACE, 0xFFEAD6D2, 1, 12));
            b.setTextColor(C_DANGER);
            b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            b.setClipToOutline(true);
            b.setForeground(new RippleDrawable(ColorStateList.valueOf(0x22000000), null, null));
        } else {
            b.setBackground(null);
            b.setTextColor(C_INK2);
            b.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            b.setClipToOutline(false);
            b.setForeground(new RippleDrawable(ColorStateList.valueOf(0x14000000), null, null));
        }
    }

    private LinearLayout makePair(TextView left, TextView right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, dp(44), 1f);
        a.rightMargin = dp(4);
        row.addView(left, a);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, dp(44), 1f);
        b.leftMargin = dp(4);
        row.addView(right, b);
        return row;
    }

    private LinearLayout.LayoutParams lpTop(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = top;
        return lp;
    }

    private LinearLayout.LayoutParams lpHeight(int height, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, height);
        lp.topMargin = top;
        return lp;
    }

    private void tintSwitch(android.widget.Switch sw) {
        sw.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{C_ACCENT, 0xFFD8D8D3}));
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
    }

    private void updateSizeUi() {
        if (sizeTabs == null || sizeModes == null) return;
        for (int i = 0; i < sizeTabs.length; i++) {
            boolean on = sizeModes[i].equals(sizeMode);
            TextView tab = sizeTabs[i];
            tab.setBackground(on ? makeRound(C_SURFACE, 0xFFE0E0DA, 1, 8) : null);
            tab.setClipToOutline(on);
            tab.setTextColor(on ? C_INK : C_INK2);
            tab.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            tab.setSelected(on);
        }
        if (sizeInfo != null) {
            String name = SIZE_SECONDARY.equals(sizeMode) ? "副屏"
                    : SIZE_1K5.equals(sizeMode) ? "1.5K" : "主屏";
            sizeInfo.setText(name + " · " + sizeW() + "×" + sizeH() + " · " + sizeDpi() + "dpi");
        }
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
            log("缺少悬浮窗权限，请先授权");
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
                        log(fok ? "daemon 已启动并连接" : "daemon 未就绪（可检测连接或查看 vdisp.log）");
                        refreshStatus();
                    }
                });
            }
        });
    }

    private void refreshStatus() {
        if (statusHeadline == null) return;

        boolean granted = Settings.canDrawOverlays(this);
        int shzState;
        String shz;
        try {
            if (Shizuku.pingBinder()) {
                int perm = -1;
                try { perm = Shizuku.checkSelfPermission(); } catch (Throwable t) { /* ignore */ }
                shzState = perm == PackageManager.PERMISSION_GRANTED ? 2 : 1;
                shz = "已连接 · " + (shzState == 2 ? "已允许" : "未允许");
            } else {
                shzState = 0;
                shz = "未连接";
            }
        } catch (Throwable t) {
            shzState = -1;
            shz = "不可用";
        }

        statusDot.setBackground(makeCircle(connected ? C_ACCENT : 0xFFC6C6C0));
        statusHeadline.setText(connected ? "已连接" : "未连接");
        if (connected) {
            statusHint.setText("daemon 正在运行");
        } else if (shzState == 2) {
            statusHint.setText("daemon 未运行，点「启动 daemon」");
        } else if (shzState == 1) {
            statusHint.setText("Shizuku 已连接，启动时需允许权限");
        } else if (shzState == 0) {
            statusHint.setText("Shizuku 未连接，daemon 需手动启动");
        } else {
            statusHint.setText("Shizuku 不可用，daemon 需手动启动");
        }

        statusPerm.setText(granted ? "已授权" : "未授权 · 去开启");
        statusPerm.setTextColor(granted ? C_INK : C_ACCENT);
        statusScreen.setText(vdId >= 0 ? (vw + "×" + vh + " · id " + vdId) : "未创建");
        if (overlay != null && overlay.isShowing()) {
            String where = overlay.getTargetDisplayId() == OverlayWindow.PHYSICAL_DISPLAY_MAIN
                    ? "主屏" : "副屏";
            statusWindow.setText(where + " · " + overlay.getModeName());
        } else {
            statusWindow.setText("未显示");
        }
        statusShizuku.setText(shz);
        statusShizuku.setTextColor(shzState == 2 ? C_INK : shzState == 1 ? C_ACCENT : C_INK2);

        if (startDaemonBtn != null) {
            applyButtonStyle(startDaemonBtn, connected ? STYLE_OUTLINE : STYLE_PRIMARY);
        }
        if (exposeSwitch != null && exposeSwitch.isChecked() != exposeOn) {
            exposeSwitch.setChecked(exposeOn);
        }
        updateSizeUi();
    }

    private void log(final String s) {
        android.util.Log.i("VDisp", s);
        ui.post(new Runnable() {
            public void run() {
                if (logTv != null) {
                    logTv.append(s + "\n");
                    if (logScroll != null) {
                        logScroll.post(new Runnable() {
                            public void run() {
                                // 只滚日志框自身，不把焦点交给日志；fullScroll() 会抢焦点，
                                // 导致外层页面跟着把日志滚进视野（每点一次按钮页面就往下跳）。
                                View child = logScroll.getChildAt(0);
                                if (child == null) return;
                                int viewport = logScroll.getHeight()
                                        - logScroll.getPaddingTop() - logScroll.getPaddingBottom();
                                logScroll.scrollTo(0, Math.max(0, child.getHeight() - viewport));
                            }
                        });
                    }
                    refreshStatus();
                }
            }
        });
    }
}
