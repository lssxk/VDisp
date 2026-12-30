package com.vdisp.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 物理屏（id=0 主屏 / id=1 副屏）上的悬浮小窗（v3）。
 *
 * 与 v2 的差别：
 *  - UI：CodexGo 虚拟屏 PiP 风格；三态 EXPANDED（顶栏 + 画面 + 右下角缩放）→ X → MINI（96dp 小窗）→ X → CAPSULE（胶囊）；
 *  - 画面：TextureView（SurfaceTexture 的 Surface 交给 daemon，GPU 合成，可旋转/变换）；
 *  - 横屏游戏适配：感知虚拟屏 rotation，按逻辑尺寸换纵横比、用 Matrix 把画面转正、触控坐标映射到逻辑坐标系；
 *  - 无底部 dock（声音/大小/关闭等），无最大化/停靠网格（被三态取代）。
 *
 * 部分常量借用自 CodexGo（Apache-2.0，Copyright (c) 2026 张重阳）：
 * mini 宽 96dp、形态过渡 280ms + cubic-bezier (0.22,1,0.36,1)。
 * 详见 THIRD_PARTY_NOTICES.md 与 licenses/Apache-2.0.txt。
 */
public class OverlayWindow {

    public static final int PHYSICAL_DISPLAY_MAIN = 0;
    public static final int PHYSICAL_DISPLAY_SECONDARY = 1;

    public interface Listener {
        void onGeometry(int x, int y, int w, int h);
        void onError(String msg);
        /** Surface 就绪（交给 daemon 当虚拟屏输出）。 */
        void onSurfaceReady(Surface surface, int vw, int vh, int vdpi);
        /** Surface 即将销毁（应先 detach）。 */
        void onSurfaceDestroyed();
        /** 三态切换（WindowChrome.MODE_*）。 */
        void onModeChanged(int mode);
        /** 用户点击顶栏关闭按钮：关闭虚拟屏并断开 daemon。 */
        void onCloseRequested();
    }

    private static final int MODE_EXPANDED = WindowChrome.MODE_EXPANDED;
    private static final int MODE_MINI = WindowChrome.MODE_MINI;
    private static final int MODE_CAPSULE = WindowChrome.MODE_CAPSULE;

    private final Context appContext;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final ViewConfiguration gestures;

    private Context displayContext;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private WindowChrome chrome;
    private Listener listener;

    private int targetDisplayId = PHYSICAL_DISPLAY_MAIN;
    private int dispW = 1080, dispH = 2400;
    private float density = 3f;

    // 虚拟屏基础（创建）尺寸 = 输出 buffer 尺寸
    private int vw = DaemonBridge.DEFAULT_W;
    private int vh = DaemonBridge.DEFAULT_H;
    private int vdpi = DaemonBridge.DEFAULT_DPI;
    private int vdId = -1;
    private int rotation = 0;

    private final Rect screen = new Rect();
    private final Rect area = new Rect();
    private final Rect frame = new Rect();
    private final Rect expandedFrame = new Rect();

    private boolean attached = false;
    private boolean visible = false;
    private int mode = MODE_EXPANDED;

    private SurfaceTexture textureSurfaceTexture;
    private Surface surface;

    private ValueAnimator transition;
    private boolean layoutScheduled = false;
    private int touchLogCount = 0;

    private final Runnable layoutFrame = new Runnable() {
        public void run() { applyFrame(); }
    };
    private final Runnable applyTransformRunnable = new Runnable() {
        public void run() { applySurfaceTransform(); }
    };

    public OverlayWindow(Context context) {
        this.appContext = context.getApplicationContext();
        this.gestures = ViewConfiguration.get(this.appContext);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    // ---------------- 对外状态 ----------------

    public int getTargetDisplayId() { return targetDisplayId; }
    public int getWindowX() { return frame.left; }
    public int getWindowY() { return frame.top; }
    public int getWindowW() { return frame.width(); }
    public int getWindowH() { return frame.height(); }
    public boolean isAttached() { return attached; }
    public boolean isShowing() { return attached && visible; }
    public int getVirtualDisplayId() { return vdId; }
    public int getMode() { return mode; }
    public int getRotation() { return rotation; }

    public void setSubtitle(String text) {
        if (chrome != null) chrome.setSubtitle(text);
    }

    public String getModeName() {
        if (mode == MODE_EXPANDED) return "展开";
        if (mode == MODE_MINI) return "mini";
        return "胶囊";
    }

    /** 当前交给 daemon 的 Surface（TextureView 的 SurfaceTexture 包装）。 */
    public Surface currentSurface() {
        return surface;
    }

    private int logicalW() { return (rotation & 1) == 1 ? vh : vw; }
    private int logicalH() { return (rotation & 1) == 1 ? vw : vh; }
    private float aspect() { return logicalH() / (float) Math.max(1, logicalW()); }

    // ---------------- 虚拟屏尺寸 / 旋转 ----------------

    public synchronized void setVirtualSize(int w, int h, int displayId) {
        setVirtualSize(w, h, displayId, 0);
    }

    /** 4 参版本：dpi>0 时同步 OverlayWindow 的 vdpi（否则 attachSurface 会用旧 dpi 让 daemon 重建虚拟屏）。 */
    public synchronized void setVirtualSize(int w, int h, int displayId, int dpi) {
        boolean changed = (w > 0 && w != vw) || (h > 0 && h != vh);
        if (w > 0) vw = w;
        if (h > 0) vh = h;
        if (dpi > 0) vdpi = dpi;
        vdId = displayId;
        if (chrome != null) chrome.setSubtitle(vw + "×" + vh + "@" + vdpi);
        if (changed) {
            SurfaceTexture st = textureSurfaceTexture;
            if (st != null) {
                try { st.setDefaultBufferSize(vw, vh); } catch (Throwable t) { /* ignore */ }
            }
            if (attached && chrome != null) {
                if (mode == MODE_EXPANDED) {
                    int ww = Math.min(frame.width(), maxExpandedWidth());
                    if (ww < 1) ww = defaultExpandedWidth();
                    setFrame(frame.left, frame.top, ww, expandedHeight(ww));
                } else if (mode == MODE_MINI) {
                    int ww = miniWidth();
                    setFrame(frame.left, frame.top, ww, miniHeight(ww));
                }
                chrome.texture.post(applyTransformRunnable);
            }
        }
        if (listener != null) listener.onGeometry(frame.left, frame.top, frame.width(), frame.height());
    }

    /** 设置虚拟屏旋转（0..3）。改变时会自动调整窗口比例与画面变换。 */
    public void setRotation(int rot) {
        rot = ((rot % 4) + 4) % 4;
        if (rot == rotation) return;
        rotation = rot;
        android.util.Log.i("VDisp", "rotation -> " + rot + " logical=" + logicalW() + "x" + logicalH());
        if (!attached || chrome == null) return;
        adaptLayoutForAspect(true);
        chrome.texture.post(applyTransformRunnable);
    }

    private void adaptLayoutForAspect(boolean recenter) {
        if (chrome == null || !attached) return;
        if (mode == MODE_EXPANDED) {
            int w = frame.width();
            if (aspect() < 1f) w = defaultExpandedWidth(); // 横屏：尽量占宽
            w = Math.min(w, maxExpandedWidth());
            if (w < 1) w = defaultExpandedWidth();
            int h = expandedHeight(w);
            int left = recenter ? frame.centerX() - w / 2 : frame.left;
            int top = recenter ? frame.centerY() - h / 2 : frame.top;
            android.util.Log.i("VDisp", "adaptLayout aspect=" + aspect() + " area=" + area.toShortString()
                    + " frame=" + frame.toShortString() + " -> w=" + w + " h=" + h
                    + " left=" + left + " top=" + top + " maxW=" + maxExpandedWidth());
            setFrame(left, top, w, h);
            expandedFrame.set(frame);
        } else if (mode == MODE_MINI) {
            int w = miniWidth(), h = miniHeight(w);
            int left = recenter ? frame.centerX() - w / 2 : frame.left;
            int top = recenter ? frame.centerY() - h / 2 : frame.top;
            setFrame(left, top, w, h);
        }
        // CAPSULE 尺寸固定
    }

    private void queryRotationFromDisplay() {
        try {
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null || vdId < 0) return;
            Display d = dm.getDisplay(vdId);
            if (d != null) setRotation(d.getRotation());
        } catch (Throwable t) { /* ignore */ }
    }

    private int lastPhysRot = -1;
    private int physOrient = -1;
    /** 拿到 daemon 返回的物理屏几何信息后，本地 Display API 读数不可靠（本 App 可能跑在副屏），停用本地兜底。 */
    private boolean useDaemonPhys = false;

    /** 轮询兜底：DisplayListener 的 rotation 可能滞后/不更新，这里每 1.5s 比对物理屏 rotation 与尺寸。 */
    private void syncPhysicalDisplay() {
        if (!attached || useDaemonPhys) return;
        try {
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(targetDisplayId);
            if (d == null) return;
            int rot = d.getRotation();
            Display.Mode m = d.getMode();
            int mw = m != null ? m.getPhysicalWidth() : 0;
            int mh = m != null ? m.getPhysicalHeight() : 0;
            int w = ((rot & 1) == 1) ? mh : mw;
            int h = ((rot & 1) == 1) ? mw : mh;
            if (w <= 0 || h <= 0) return;
            if (rot != lastPhysRot || w != dispW || h != dispH) {
                lastPhysRot = rot;
                android.util.Log.i("VDisp", "syncPhysicalDisplay rot=" + rot + " " + w + "x" + h
                        + " (was " + dispW + "x" + dispH + ")");
                dispW = w;
                dispH = h;
                fitToDisplay();
            }
        } catch (Throwable t) { /* ignore */ }
    }

    // ---------------- 尺寸计算 ----------------

    private int headerH() { return chrome == null ? 0 : chrome.headerHeightPx(); }

    /** 展开态画面区左右下各 6dp 边距（见 WindowChrome.setMode）。 */
    private int stageMargin() { return chrome == null ? 0 : chrome.dp(6); }

    private int expandedContentHeight(int w) {
        int sw = Math.max(1, w - 2 * stageMargin());
        return Math.max(1, Math.round(sw * aspect()));
    }

    private int expandedHeight(int w) {
        return headerH() + expandedContentHeight(w) + stageMargin();
    }

    private int maxExpandedWidth() {
        int m = stageMargin();
        int byWidth = area.width();
        int byHeight = (int) Math.floor((area.height() - headerH() - m) / Math.max(0.0001f, aspect())) + 2 * m;
        return Math.max(1, Math.min(byWidth, byHeight));
    }

    private int defaultExpandedWidth() {
        float frac = aspect() < 1f ? 0.94f : 0.68f;
        long v = Math.round(area.width() * frac);
        return Math.max(1, (int) Math.min(v, maxExpandedWidth()));
    }

    private int miniWidth() { return Math.max(1, Math.min(chrome.dp(96), area.width())); }
    private int miniHeight(int w) { return Math.max(1, Math.round(w * aspect())); }
    private int capsuleWidth() { return Math.max(1, Math.min(chrome.dp(104), area.width())); }
    private int capsuleHeight() { return Math.max(1, Math.min(chrome.dp(36), area.height())); }

    // ---------------- 窗口生命周期 ----------------

    /**
     * 读取目标物理屏当前逻辑尺寸（按旋转校正）与密度。
     * 不能用 displayContext.getResources().getDisplayMetrics()：
     * 当 App 的 Activity 在另一块屏（如副屏 display 1）时，Resources 配置跟随 App 所在屏，
     * 会返回错误尺寸（实测返回 682×422，导致 area 被压成 634×260）。
     */
    private void readDisplayGeometry(Display d) {
        if (d == null) return;
        int mw = 0, mh = 0, rot = -1;
        try {
            Display.Mode mode = d.getMode();
            if (mode != null) {
                mw = mode.getPhysicalWidth();
                mh = mode.getPhysicalHeight();
            }
            rot = d.getRotation();
            if (mw > 0 && mh > 0) {
                int w = mw, h = mh;
                if ((rot & 1) == 1) { int t = w; w = h; h = t; }
                dispW = w;
                dispH = h;
            }
        } catch (Throwable t) { /* ignore */ }
        android.graphics.Rect wmBounds = null;
        try {
            if (displayContext != null) {
                WindowManager dwm = (WindowManager) displayContext.getSystemService(Context.WINDOW_SERVICE);
                if (dwm != null) {
                    android.view.WindowMetrics wm = dwm.getMaximumWindowMetrics();
                    wmBounds = wm.getBounds();
                    float dens = wm.getDensity();
                    if (dens > 0f) density = dens;
                }
            }
        } catch (Throwable t) { /* ignore */ }
        android.util.Log.i("VDisp", "geom mode=" + mw + "x" + mh + " rot=" + rot
                + " -> " + dispW + "x" + dispH + " wm=" + (wmBounds == null ? "null" : wmBounds.toShortString()));
    }

    public synchronized void attach(int physicalDisplayId) {
        destroy();
        this.targetDisplayId = physicalDisplayId;

        DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(physicalDisplayId);
        if (d == null) throw new IllegalStateException("display " + physicalDisplayId + " not found");

        displayContext = appContext.createDisplayContext(d);
        readDisplayGeometry(d);
        android.util.Log.i("VDisp", "attach display=" + d.getDisplayId() + " size=" + dispW + "x" + dispH
                + " density=" + density);

        screen.set(0, 0, dispW, dispH);
        int margin = Math.round(8 * density);
        area.set(screen);
        area.inset(margin, margin);
        insetSystemBars();
        if (physicalDisplayId == PHYSICAL_DISPLAY_SECONDARY && area.top < 40) area.top = 40;

        wm = (WindowManager) displayContext.getSystemService(Context.WINDOW_SERVICE);

        mode = MODE_EXPANDED;
        expandedFrame.setEmpty();
        chrome = new WindowChrome(displayContext);
        wireChrome();

        lp = new WindowManager.LayoutParams();
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        try {
            lp.setFitInsetsTypes(0);
            lp.setFitInsetsIgnoringVisibility(true);
        } catch (Throwable t) { /* ignore */ }
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setTitle("VDispOverlay");

        positionInitially();
        wm.addView(chrome.root, lp);
        attached = true;
        visible = true;
        chrome.setSubtitle(vw + "×" + vh + "@" + vdpi);
        registerDisplayListener();
        mainHandler.removeCallbacks(statePoller);
        mainHandler.postDelayed(statePoller, 800);
        queryRotationFromDisplay();
    }

    private void wireChrome() {
        chrome.configListener = new WindowChrome.RootConfigListener() {
            public void onRootConfigurationChanged(android.content.res.Configuration cfg) {
                int dpi = cfg.densityDpi;
                float dens = dpi > 0 ? dpi / 160f : density;
                int w = Math.round(cfg.screenWidthDp * dens);
                int h = Math.round(cfg.screenHeightDp * dens);
                android.util.Log.i("VDisp", "configChanged " + cfg.screenWidthDp + "x" + cfg.screenHeightDp
                        + " dpi=" + dpi + " orient=" + cfg.orientation + " -> " + w + "x" + h);
                if (w > 0 && h > 0) {
                    if (dens > 0) density = dens;
                    if (w != dispW || h != dispH) {
                        dispW = w;
                        dispH = h;
                        fitToDisplay();
                    }
                }
            }
        };
        chrome.closeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { collapseStep(); }
        });
        chrome.quitBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onCloseRequested();
            }
        });
        chrome.miniClose.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { collapseStep(); }
        });
        chrome.header.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) { return handleDragTouch(event, false); }
        });
        chrome.corner.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) { return handleResizeTouch(event); }
        });
        chrome.texture.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                if (mode == MODE_EXPANDED) return forwardTouch(v, event);
                return handleDragTouch(event, true);
            }
        });
        chrome.capsule.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) { return handleDragTouch(event, true); }
        });
        chrome.texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                android.util.Log.i("VDisp", "surfaceTextureAvailable " + width + "x" + height);
                textureSurfaceTexture = st;
                try { st.setDefaultBufferSize(vw, vh); } catch (Throwable t) { /* ignore */ }
                if (surface != null) {
                    try { surface.release(); } catch (Throwable t) { /* ignore */ }
                }
                surface = new Surface(st);
                applySurfaceTransform();
                if (listener != null) listener.onSurfaceReady(surface, vw, vh, vdpi);
            }

            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                // TextureView 每次尺寸变化都会把 defaultBufferSize 重置成 view 尺寸，
                // 这会让 SurfaceTexture 变换矩阵按「默认尺寸/缓冲尺寸」缩放导致画面 1:1 裁剪。
                // 这里重置回虚拟屏分辨率，保持「默认铺满视图」。
                try { st.setDefaultBufferSize(vw, vh); } catch (Throwable t) { /* ignore */ }
                applySurfaceTransform();
            }

            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                android.util.Log.i("VDisp", "surfaceTextureDestroyed");
                textureSurfaceTexture = null;
                if (listener != null) listener.onSurfaceDestroyed();
                if (surface != null) {
                    try { surface.release(); } catch (Throwable t) { /* ignore */ }
                    surface = null;
                }
                return true;
            }

            public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
    }

    private void collapseStep() {
        if (mode == MODE_EXPANDED) setMode(MODE_MINI);
        else if (mode == MODE_MINI) setMode(MODE_CAPSULE);
    }

    public void setMode(int newMode) {
        if (!attached || chrome == null) return;
        if (newMode == mode) return;
        android.util.Log.i("VDisp", "setMode " + mode + " -> " + newMode);
        if (mode == MODE_EXPANDED) expandedFrame.set(frame);
        mode = newMode;
        chrome.setMode(newMode);
        Rect target = computeModeFrame(newMode);
        animateFrame(target, 280);
        if (listener != null) listener.onModeChanged(mode);
    }

    private Rect computeModeFrame(int m) {
        int w, h, left, top;
        if (m == MODE_EXPANDED) {
            w = expandedFrame.width() > 0 ? expandedFrame.width() : defaultExpandedWidth();
            w = Math.min(w, maxExpandedWidth());
            h = expandedHeight(w);
            left = expandedFrame.width() > 0 ? expandedFrame.left : frame.centerX() - w / 2;
            top = expandedFrame.width() > 0 ? expandedFrame.top : frame.centerY() - h / 2;
        } else if (m == MODE_MINI) {
            w = miniWidth();
            h = miniHeight(w);
            left = frame.centerX() - w / 2;
            top = frame.centerY() - h / 2;
        } else {
            w = capsuleWidth();
            h = capsuleHeight();
            left = frame.centerX() - w / 2;
            top = frame.centerY() - h / 2;
        }
        return clampRect(left, top, w, h);
    }

    private Rect clampRect(int left, int top, int w, int h) {
        if (w > area.width()) w = area.width();
        if (h > area.height()) h = area.height();
        left = Math.max(area.left, Math.min(area.right - w, left));
        top = Math.max(area.top, Math.min(area.bottom - h, top));
        return new Rect(left, top, left + w, top + h);
    }

    private void animateFrame(final Rect target, long duration) {
        if (chrome == null) return;
        if (transition != null) transition.cancel();
        final Rect from = new Rect(frame);
        if (from.equals(target)) { applyFrameRaw(target.left, target.top, target.width(), target.height()); return; }
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(duration);
        a.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator anim) {
                float f = (Float) anim.getAnimatedValue();
                applyFrameRaw(
                        Math.round(from.left + (target.left - from.left) * f),
                        Math.round(from.top + (target.top - from.top) * f),
                        Math.round(from.width() + (target.width() - from.width()) * f),
                        Math.round(from.height() + (target.height() - from.height()) * f));
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator animation) {
                if (transition == animation) transition = null;
                applyFrameRaw(target.left, target.top, target.width(), target.height());
            }
        });
        transition = a;
        a.start();
    }

    private void positionInitially() {
        int w = defaultExpandedWidth();
        int h = expandedHeight(w);
        int left = area.centerX() - w / 2;
        int top = area.top + chrome.dp(22);
        frame.set(left, top, left + w, top + h);
        clampFrame();
        updateLayoutBounds();
    }

    private void insetSystemBars() {
        try {
            if (displayContext == null) return;
            WindowManager dwm = (WindowManager) displayContext.getSystemService(Context.WINDOW_SERVICE);
            if (dwm == null) return;
            android.view.WindowMetrics wmMetrics = dwm.getMaximumWindowMetrics();
            if (wmMetrics == null) return;
            android.graphics.Insets insets = wmMetrics.getWindowInsets().getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            if (insets != null) {
                area.left += insets.left;
                area.top += insets.top;
                area.right -= insets.right;
                area.bottom -= insets.bottom;
            }
        } catch (Throwable t) {
            android.util.Log.w("VDisp", "insetSystemBars: " + t);
        }
    }

    private void clampFrame() {
        int w = Math.min(frame.width(), area.width());
        int h = frame.height();
        if (w < 1) w = 1;
        if (h < 1) h = 1;
        int left = Math.max(area.left, Math.min(area.right - w, frame.left));
        int top = Math.max(area.top, Math.min(area.bottom - h, frame.top));
        frame.set(left, top, left + w, top + h);
    }

    private void updateLayoutBounds() {
        if (lp == null) return;
        lp.x = frame.left;
        lp.y = frame.top;
        lp.width = frame.width();
        lp.height = frame.height();
        if (chrome != null) {
            chrome.setCompact(frame.width() < chrome.dp(210));
            chrome.setNarrow(frame.width() < chrome.dp(120));
        }
        scheduleLayout();
    }

    private void scheduleLayout() {
        if (attached && !layoutScheduled && chrome != null) {
            layoutScheduled = true;
            chrome.root.postOnAnimation(layoutFrame);
        }
    }

    private void applyFrame() {
        layoutScheduled = false;
        if (!attached || chrome == null || lp == null || wm == null) return;
        try {
            wm.updateViewLayout(chrome.root, lp);
        } catch (Throwable t) {
            android.util.Log.w("VDisp", "updateViewLayout: " + t);
        }
    }

    private void applyFrameRaw(int left, int top, int w, int h) {
        if (w < 1) w = 1;
        if (h < 1) h = 1;
        if (frame.left == left && frame.top == top && frame.width() == w && frame.height() == h) return;
        frame.set(left, top, left + w, top + h);
        updateLayoutBounds();
        if (listener != null) listener.onGeometry(frame.left, frame.top, frame.width(), frame.height());
    }

    private void setFrame(int left, int top, int w, int h) {
        if (w > area.width()) w = area.width();
        if (h > area.height()) h = area.height();
        left = Math.max(area.left, Math.min(area.right - w, left));
        top = Math.max(area.top, Math.min(area.bottom - h, top));
        applyFrameRaw(left, top, w, h);
    }

    public void show() {
        chromePost(new Runnable() {
            public void run() {
                if (chrome != null) {
                    chrome.root.setVisibility(View.VISIBLE);
                    visible = true;
                }
            }
        });
    }

    public void hide() {
        chromePost(new Runnable() {
            public void run() {
                if (chrome != null) {
                    chrome.root.setVisibility(View.INVISIBLE);
                    visible = false;
                }
            }
        });
    }

    private void chromePost(Runnable r) {
        mainHandler.post(r);
    }

    public synchronized void destroy() {
        attached = false;
        visible = false;
        mainHandler.removeCallbacks(statePoller);
        unregisterDisplayListener();
        if (transition != null) { transition.cancel(); transition = null; }
        WindowChrome c = chrome;
        WindowManager w = wm;
        chrome = null;
        if (c != null) {
            try {
                if (w != null) w.removeViewImmediate(c.root);
            } catch (Throwable t) { /* ignore */ }
        }
        if (surface != null) {
            try { surface.release(); } catch (Throwable t) { /* ignore */ }
            surface = null;
        }
        textureSurfaceTexture = null;
        wm = null;
        displayContext = null;
        lp = null;
        mode = MODE_EXPANDED;
        expandedFrame.setEmpty();
    }

    public void shutdown() {
        destroy();
        bg.shutdownNow();
    }

    // ---------------- 显示监听 / 旋转适配 ----------------

    private DisplayManager.DisplayListener displayListener;

    private void registerDisplayListener() {
        try {
            if (displayListener != null) return;
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            displayListener = new DisplayManager.DisplayListener() {
                public void onDisplayAdded(int displayId) { }
                public void onDisplayRemoved(int displayId) { }
                public void onDisplayChanged(final int displayId) {
                    mainHandler.post(new Runnable() {
                        public void run() {
                            if (!attached) return;
                            if (displayId == targetDisplayId) {
                                if (!useDaemonPhys) {
                                    refreshGeometryAndFit();
                                    // DisplayInfo 在回调瞬间可能还是旧 rotation，稍后再复算一次兜底
                                    mainHandler.postDelayed(new Runnable() {
                                        public void run() { if (attached && !useDaemonPhys) refreshGeometryAndFit(); }
                                    }, 350);
                                }
                            }
                            if (displayId == vdId) queryRotationFromDisplay();
                        }
                    });
                }
            };
            dm.registerDisplayListener(displayListener, mainHandler);
        } catch (Throwable t) { /* ignore */ }
    }

    private void unregisterDisplayListener() {
        try {
            if (displayListener == null) return;
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) dm.unregisterDisplayListener(displayListener);
        } catch (Throwable t) { /* ignore */ }
        displayListener = null;
    }

    /** 重新读取物理屏几何信息并重算布局。 */
    private void refreshGeometryAndFit() {
        if (!attached || chrome == null) return;
        try {
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(targetDisplayId);
            readDisplayGeometry(d);
        } catch (Throwable t) { /* ignore */ }
        fitToDisplay();
    }

    /** 用当前 dispW/dispH 重算 area 并 clamp 窗口（不读 Display 信息）。 */
    public void fitToDisplay() {
        if (!attached || chrome == null) return;
        screen.set(0, 0, dispW, dispH);
        int margin = Math.round(8 * density);
        area.set(screen);
        area.inset(margin, margin);
        insetSystemBars();
        if (targetDisplayId == PHYSICAL_DISPLAY_SECONDARY && area.top < 40) area.top = 40;
        int orient = dispW > dispH ? 1 : 0;
        boolean orientChanged = (physOrient != orient);
        physOrient = orient;
        android.util.Log.i("VDisp", "fitToDisplay disp=" + dispW + "x" + dispH + " density=" + density
                + " area=" + area.toShortString() + " frame=" + frame.toShortString() + " mode=" + mode
                + (orientChanged ? " orientChanged" : ""));
        if (mode == MODE_EXPANDED) {
            int w;
            int left;
            int top;
            if (orientChanged) {
                w = defaultExpandedWidth();
                left = area.centerX() - w / 2;
                top = area.top + chrome.dp(22);
            } else {
                w = Math.min(frame.width(), maxExpandedWidth());
                if (w < 1) w = defaultExpandedWidth();
                left = frame.left;
                top = frame.top;
            }
            setFrame(left, top, w, expandedHeight(w));
        } else if (mode == MODE_MINI) {
            int w = miniWidth();
            setFrame(frame.left, frame.top, w, miniHeight(w));
        } else {
            setFrame(frame.left, frame.top, capsuleWidth(), capsuleHeight());
        }
    }

    // ---------------- 手势：拖动 / 缩放 ----------------

    private int dPointer = -1;
    private float dDownX, dDownY;
    private boolean dMoved;
    private Rect dStartFrame;

    private boolean handleDragTouch(MotionEvent event, boolean tapExpands) {
        if (!attached || chrome == null) return true;
        if (transition != null) return true;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dPointer = event.getPointerId(0);
                dDownX = event.getRawX();
                dDownY = event.getRawY();
                dStartFrame = new Rect(frame);
                dMoved = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int idx = event.findPointerIndex(dPointer);
                if (idx < 0) return true;
                float dx = event.getRawX(idx) - dDownX;
                float dy = event.getRawY(idx) - dDownY;
                if (!dMoved && Math.hypot(dx, dy) > gestures.getScaledTouchSlop()) dMoved = true;
                if (dMoved) {
                    setFrame(dStartFrame.left + Math.round(dx), dStartFrame.top + Math.round(dy),
                            frame.width(), frame.height());
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dMoved && tapExpands && (mode == MODE_MINI || mode == MODE_CAPSULE)) {
                    setMode(MODE_EXPANDED);
                }
                dPointer = -1;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dPointer = -1;
                return true;
        }
        return true;
    }

    private int rPointer = -1;
    private float rDownX, rDownY;
    private boolean rMoved;
    private Rect rStartFrame;
    private float rStartWidth;

    private boolean handleResizeTouch(MotionEvent event) {
        if (!attached || chrome == null || mode != MODE_EXPANDED) return true;
        if (transition != null) return true;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                rPointer = event.getPointerId(0);
                rDownX = event.getRawX();
                rDownY = event.getRawY();
                rStartFrame = new Rect(frame);
                rStartWidth = frame.width();
                rMoved = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int idx = event.findPointerIndex(rPointer);
                if (idx < 0) return true;
                float dx = event.getRawX(idx) - rDownX;
                float dy = event.getRawY(idx) - rDownY;
                if (!rMoved && Math.hypot(dx, dy) > gestures.getScaledTouchSlop()) rMoved = true;
                if (!rMoved) return true;
                float a = aspect();
                float widthDelta = (dx + a * dy) / (1f + a * a);
                int minW = Math.min(chrome.dp(100), maxExpandedWidth());
                int maxW = maxExpandedWidth();
                int newW = Math.round(rStartWidth + widthDelta);
                newW = Math.max(minW, Math.min(maxW, newW));
                setFrame(rStartFrame.left, rStartFrame.top, newW, expandedHeight(newW));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                rPointer = -1;
                return true;
        }
        return true;
    }

    // ---------------- 画面变换（旋转） ----------------

    /**
     * 把 TextureView 的画面按虚拟屏 rotation 转正。
     * 实测语义：TextureView 的变换矩阵作用在「视图像素坐标」上——
     *   uv = M · (x, y, 1) / (W, H)   （默认 identity = 拉伸铺满视图）
     * 因此按虚拟屏逻辑坐标到缓冲区的映射反推：
     *   r=0: identity
     *   r=1: [0, -W/H, W;  H/W, 0, 0]   （逻辑 2400×1080）
     *   r=2: [-1, 0, W;     0, -1, H]
     *   r=3: [0, W/H, 0;   -H/W, 0, H]
     */
    private void applySurfaceTransform() {
        WindowChrome c = chrome;
        if (c == null) return;
        TextureView tv = c.texture;
        int W = tv.getWidth(), H = tv.getHeight();
        if (W <= 0 || H <= 0) return;
        float fw = W, fh = H;
        Matrix m = new Matrix();
        switch (rotation & 3) {
            case 1:
                // 实测 rotation=1：缓冲区（1080×2400）内容与逻辑画面方向相反 90°，需此矩阵
                m.setValues(new float[]{0f, fw / fh, 0f, -fh / fw, 0f, fh, 0f, 0f, 1f});
                break;
            case 2:
                m.setValues(new float[]{-1f, 0f, fw, 0f, -1f, fh, 0f, 0f, 1f});
                break;
            case 3:
                m.setValues(new float[]{0f, -fw / fh, fw, fh / fw, 0f, 0f, 0f, 0f, 1f});
                break;
            default:
                m.setValues(new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f});
        }
        tv.setTransform(m);
    }

    // ---------------- 触摸转发（逐事件） ----------------

    private boolean forwardTouch(View view, MotionEvent event) {
        if (!attached || chrome == null || mode != MODE_EXPANDED || transition != null) return true;
        int vwView = view.getWidth();
        int vhView = view.getHeight();
        if (vwView <= 0 || vhView <= 0) return true;
        int lw = logicalW(), lh = logicalH();
        MotionEvent scaled = null;
        try {
            scaled = MotionEvent.obtain(event);
            Matrix matrix = new Matrix();
            matrix.setScale(lw / (float) vwView, lh / (float) vhView);
            scaled.transform(matrix);
            VdClient.get().sendMotion(scaled);
            if (touchLogCount < 3) {
                touchLogCount++;
                android.util.Log.i("VDisp", "touch " + event.getActionMasked()
                        + " view=" + event.getX() + "," + event.getY()
                        + " -> vd=" + scaled.getX() + "," + scaled.getY()
                        + " logical=" + lw + "x" + lh + " rot=" + rotation
                        + " connected=" + VdClient.get().isConnected());
            }
        } catch (Throwable t) {
            android.util.Log.w("VDisp", "forwardTouch err: " + t);
        } finally {
            if (scaled != null) scaled.recycle();
        }
        return true;
    }

    // ---------------- 虚拟屏状态轮询（外部 create 重建后自动同步） ----------------

    private final Runnable statePoller = new Runnable() {
        public void run() {
            if (!attached) return;
            VdClient c = VdClient.get();
            if (c.isConnected()) {
                bg.execute(new Runnable() {
                    public void run() {
                        try {
                            JSONObject o = new JSONObject(VdClient.get().exec("{\"cmd\":\"state\"}"));
                            if (!o.optBoolean("ok", false)) return;
                            final int id = o.optInt("displayId", -1);
                            final int w = o.optInt("w", 0);
                            final int h = o.optInt("h", 0);
                            final int dpi = o.optInt("dpi", 0);
                            final int rot = o.optInt("rotation", -1);
                            final boolean hasSurface = o.optBoolean("surfaceAttached", false);
                            final String pfx = (targetDisplayId == 1) ? "phys1" : "phys";
                            final int physRot = o.optInt(pfx + "Rotation", -1);
                            final int physW = o.optInt(pfx + "ModeW", 0);
                            final int physH = o.optInt(pfx + "ModeH", 0);
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    if (!attached) return;
                                    if (physRot >= 0 && physW > 0 && physH > 0) {
                                        useDaemonPhys = true;
                                        int w = ((physRot & 1) == 1) ? physH : physW;
                                        int h = ((physRot & 1) == 1) ? physW : physH;
                                        if (w != dispW || h != dispH) {
                                            android.util.Log.i("VDisp", "phys geometry from daemon rot="
                                                    + physRot + " -> " + w + "x" + h);
                                            dispW = w;
                                            dispH = h;
                                            fitToDisplay();
                                        }
                                    } else {
                                        syncPhysicalDisplay();
                                    }
                                    if (rot >= 0) setRotation(rot);
                                    boolean dpiChanged = (dpi > 0 && dpi != vdpi);
                                    boolean changed = (id != vdId) || (w > 0 && w != vw)
                                            || (h > 0 && h != vh) || dpiChanged;
                                    if (dpi > 0) vdpi = dpi;
                                    boolean idChanged = (id != vdId);
                                    vdId = id;
                                    if (changed) {
                                        android.util.Log.i("VDisp", "poll state changed: " + w + "x" + h
                                                + " id=" + id + " rot=" + rot + " dpi=" + vdpi);
                                        setVirtualSize(w, h, id, vdpi);
                                    }
                                    if (idChanged && id >= 0) queryRotationFromDisplay();
                                    if (!hasSurface && id >= 0) {
                                        final Surface s = currentSurface();
                                        if (s != null && s.isValid()) {
                                            bg.execute(new Runnable() {
                                                public void run() {
                                                    try { VdClient.get().attachSurface(s, vw, vh, vdpi); }
                                                    catch (Throwable t) { /* ignore */ }
                                                }
                                            });
                                        }
                                    }
                                }
                            });
                        } catch (Throwable t) { /* ignore */ }
                    }
                });
            }
            mainHandler.postDelayed(this, 1500);
        }
    };
}
