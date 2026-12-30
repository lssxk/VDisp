package com.vdisp;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.SparseArray;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * shell-identity (uid 2000) UiAutomation: dump the view tree, take screenshots and
 * set text without requiring the user to install or enable an accessibility service.
 *
 * Portions Copyright (C) Operit2 contributors.
 * Derived from Operit2 android-ui-server/ShellUiAutomation.java
 * (https://github.com/AAswordman/Operit2), licensed under AGPL-3.0.
 * Modified for VDisp: trimmed to windows / dumpTree / screenshot / setText / close.
 *
 * 移植自 Operit2 官方 android-ui-server/ShellUiAutomation.java（精简版）。
 * shell 身份（uid 2000）的 UiAutomation：读控件树、截图、文字输入，不需要用户安装/开启无障碍服务。
 */
final class ShellUiAutomation implements AutoCloseable {

    private final Context context;
    private final HandlerThread callbacks = new HandlerThread("vdisp-ui-events");
    private UiAutomation automation;
    private Exception semanticFailure;
    private volatile boolean stopping;

    ShellUiAutomation(Context context) {
        this.context = context;
    }

    /** Connects off the main Looper while preserving the user's existing accessibility services. */
    private synchronized UiAutomation semantic() throws Exception {
        if (stopping) throw new IllegalStateException("VDisp daemon is stopping");
        if (automation != null) return automation;
        if (semanticFailure != null) throw new IllegalStateException("The shell UI connection failed; restart the daemon", semanticFailure);
        UiAutomation created = null;
        try {
            callbacks.start();
            Class<?> connectionType = Class.forName("android.app.IUiAutomationConnection");
            Object connection = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
            created = (UiAutomation) UiAutomation.class
                    .getConstructor(Looper.class, connectionType).newInstance(callbacks.getLooper(), connection);
            UiAutomation.class.getMethod("connect", int.class).invoke(created,
                    UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = created.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            final CountDownLatch windowsReady = new CountDownLatch(1);
            created.setOnAccessibilityEventListener(new UiAutomation.OnAccessibilityEventListener() {
                public void onAccessibilityEvent(AccessibilityEvent event) {
                    if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                        windowsReady.countDown();
                    }
                }
            });
            try {
                created.setServiceInfo(info);
                // Window snapshots can already be available without a new TYPE_WINDOWS_CHANGED event.
                if (!hasWindows(created)) windowsReady.await(5, TimeUnit.SECONDS);
            } finally {
                created.setOnAccessibilityEventListener(null);
            }
            automation = created;
            Daemon.log("UiAutomation connected");
            return created;
        } catch (Exception error) {
            semanticFailure = error;
            if (created != null) {
                try { destroy(created); } catch (Exception cleanup) { error.addSuppressed(cleanup); }
            }
            callbacks.quitSafely();
            throw error;
        }
    }

    /** Checks the actual initial snapshot and releases every temporary framework window handle. */
    private static boolean hasWindows(UiAutomation connection) {
        SparseArray<List<AccessibilityWindowInfo>> displays = connection.getWindowsOnAllDisplays();
        boolean present = false;
        for (int i = 0; i < displays.size(); i++) {
            List<AccessibilityWindowInfo> list = displays.valueAt(i);
            if (list == null) continue;
            for (int j = 0; j < list.size(); j++) {
                AccessibilityWindowInfo window = list.get(j);
                if (window == null) continue;
                present = true;
                window.recycle();
            }
        }
        return present;
    }

    /** 指定 displayId 上的窗口列表（JSON 数组）。 */
    JSONArray windows(int displayId) throws Exception {
        UiAutomation ua = semantic();
        JSONArray result = new JSONArray();
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        for (int i = 0; i < all.size(); i++) {
            List<AccessibilityWindowInfo> list = all.valueAt(i);
            if (list == null) continue;
            for (int j = 0; j < list.size(); j++) {
                AccessibilityWindowInfo window = list.get(j);
                if (window == null) continue;
                try {
                    if (displayId >= 0 && window.getDisplayId() != displayId) continue;
                    result.put(describe(window));
                } finally {
                    window.recycle();
                }
            }
        }
        return result;
    }

    /** Exposes the same window schema as the ordinary Android provider. */
    private JSONObject describe(AccessibilityWindowInfo window) throws Exception {
        Rect bounds = new Rect();
        window.getBoundsInScreen(bounds);
        AccessibilityNodeInfo root = window.getRoot();
        try {
            return new JSONObject()
                    .put("windowId", Integer.toString(window.getId()))
                    .put("displayId", window.getDisplayId())
                    .put("title", text(window.getTitle()))
                    .put("packageName", root == null ? "" : text(root.getPackageName()))
                    .put("bounds", bounds(bounds))
                    .put("isActive", window.isActive())
                    .put("isFocused", window.isFocused())
                    .put("isMinimized", false);
        } finally {
            if (root != null) root.recycle();
        }
    }

    /**
     * 读指定虚拟屏当前焦点窗口的控件树。
     * 返回 {displayId, windows:[...], windowId, tree:{...}}。
     */
    JSONObject dumpTree(int displayId, int maxDepth, int maxNodes) throws Exception {
        UiAutomation ua = semantic();
        JSONArray wins = new JSONArray();
        AccessibilityWindowInfo target = null;
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        for (int i = 0; i < all.size(); i++) {
            List<AccessibilityWindowInfo> list = all.valueAt(i);
            if (list == null) continue;
            for (int j = 0; j < list.size(); j++) {
                AccessibilityWindowInfo window = list.get(j);
                if (window == null) continue;
                try {
                    if (displayId >= 0 && window.getDisplayId() != displayId) {
                        window.recycle();
                        continue;
                    }
                    wins.put(describe(window));
                    if (target == null || window.isFocused() || window.isActive()) {
                        if (target != null) target.recycle();
                        target = window;
                    } else {
                        window.recycle();
                    }
                } catch (Exception e) {
                    try { window.recycle(); } catch (Exception e2) {}
                }
            }
        }
        JSONObject res = new JSONObject();
        res.put("displayId", displayId);
        res.put("windows", wins);
        if (target == null) {
            res.put("tree", JSONObject.NULL);
            res.put("err", "no window on display " + displayId);
            return res;
        }
        try {
            AccessibilityNodeInfo root = target.getRoot();
            if (root == null) {
                res.put("tree", JSONObject.NULL);
                res.put("err", "window has no root");
                return res;
            }
            try {
                int[] budget = new int[]{Math.max(1, maxNodes)};
                Rect origin = new Rect();
                target.getBoundsInScreen(origin);
                res.put("windowId", Integer.toString(target.getId()));
                res.put("tree", node(root, origin, 0, Math.max(1, maxDepth), budget));
                res.put("truncated", budget[0] <= 0);
            } finally {
                root.recycle();
            }
        } finally {
            target.recycle();
        }
        return res;
    }

    /** Serializes the complete exposed tree in the shared Host coordinate and property schema. */
    private JSONObject node(AccessibilityNodeInfo node, Rect origin, int depth, int maxDepth, int[] budget) throws Exception {
        budget[0]--;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        bounds.offset(-origin.left, -origin.top);
        JSONArray children = new JSONArray();
        if (depth < maxDepth && budget[0] > 0) {
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                if (budget[0] <= 0) break;
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    try {
                        children.put(node(child, origin, depth + 1, maxDepth, budget));
                    } finally {
                        child.recycle();
                    }
                }
            }
        }
        JSONArray actions = new JSONArray();
        List<AccessibilityNodeInfo.AccessibilityAction> list = node.getActionList();
        if (list != null) {
            for (int i = 0; i < list.size(); i++) actions.put(list.get(i).getId());
        }
        boolean password = node.isPassword();
        return new JSONObject()
                .put("className", nullable(node.getClassName()))
                .put("resourceId", nullable(node.getViewIdResourceName()))
                .put("text", password ? JSONObject.NULL : nullable(node.getText()))
                .put("contentDesc", password ? JSONObject.NULL : nullable(node.getContentDescription()))
                .put("bounds", bounds(bounds))
                .put("isClickable", node.isClickable())
                .put("children", children)
                .put("properties", new JSONObject()
                        .put("isEnabled", node.isEnabled())
                        .put("isFocused", node.isFocused())
                        .put("isFocusable", node.isFocusable())
                        .put("isEditable", node.isEditable())
                        .put("isVisible", node.isVisibleToUser())
                        .put("isScrollable", node.isScrollable())
                        .put("isSelected", node.isSelected())
                        .put("isCheckable", node.isCheckable())
                        .put("isChecked", node.isChecked())
                        .put("isPassword", node.isPassword())
                        .put("actions", actions));
    }

    private static String bounds(Rect rect) {
        return "[" + rect.left + "," + rect.top + "][" + rect.right + "," + rect.bottom + "]";
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString();
    }

    private static Object nullable(CharSequence value) {
        return value == null ? JSONObject.NULL : value.toString();
    }

    // ---------------- 文字输入 ----------------

    /**
     * 向指定 display 的焦点输入框写入任意 Unicode 文本（ACTION_SET_TEXT）。
     * 找不到焦点/不可编辑 → 抛异常，由调用方回退 input text。
     */
    boolean setText(int displayId, String value) throws Exception {
        UiAutomation ua = semantic();
        AccessibilityNodeInfo root = rootOf(ua, displayId);
        if (root == null) throw new IllegalStateException("no window on display " + displayId);
        try {
            AccessibilityNodeInfo node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (node == null) throw new IllegalStateException("no focused input on display " + displayId);
            try {
                if (!node.isEditable()) throw new IllegalStateException("focused node is not editable");
                if (node.isPassword()) throw new IllegalStateException("focused node is a password field");
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
                if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    throw new IllegalStateException("Android rejected text input");
                }
                return true;
            } finally {
                node.recycle();
            }
        } finally {
            root.recycle();
        }
    }

    private AccessibilityNodeInfo rootOf(UiAutomation ua, int displayId) throws Exception {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        AccessibilityNodeInfo best = null;
        for (int i = 0; i < all.size(); i++) {
            List<AccessibilityWindowInfo> list = all.valueAt(i);
            if (list == null) continue;
            for (int j = 0; j < list.size(); j++) {
                AccessibilityWindowInfo window = list.get(j);
                if (window == null) continue;
                try {
                    if (displayId >= 0 && window.getDisplayId() != displayId) continue;
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root == null) continue;
                    if (best == null || window.isFocused() || window.isActive()) {
                        if (best != null) best.recycle();
                        best = root;
                    } else {
                        root.recycle();
                    }
                } finally {
                    window.recycle();
                }
            }
        }
        return best;
    }

    // ---------------- 截图 ----------------

    /** 截取指定 display 的合成画面（API 34+ captureDisplay；旧版 mirrorDisplay 兜底）。 */
    Bitmap screenshot(int displayId) throws Exception {
        Bitmap image;
        if (Build.VERSION.SDK_INT >= 34) {
            Method captureDisplay = displayCaptureMethod();
            Class<?>[] parameterTypes = captureDisplay.getParameterTypes();
            Class<?> capture = parameterTypes[1].getDeclaringClass();
            if (capture == null || capture != parameterTypes[2].getDeclaringClass()) {
                throw new IllegalStateException("Android display capture types have different owners: " + captureDisplay);
            }
            Object listener = capture.getMethod("createSyncCaptureListener").invoke(null);
            if (!parameterTypes[2].isInstance(listener)) {
                throw new IllegalStateException("Android display capture returned an incompatible listener");
            }
            Object manager = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
            captureDisplay.invoke(manager, displayId, null, listener);
            Object buffer = listener.getClass().getMethod("getBuffer").invoke(listener);
            if (buffer == null) throw new IllegalStateException("Android compositor returned no display screenshot");
            android.hardware.HardwareBuffer hardware =
                    (android.hardware.HardwareBuffer) buffer.getClass().getMethod("getHardwareBuffer").invoke(buffer);
            try {
                Bitmap wrapped = (Bitmap) buffer.getClass().getMethod("asBitmap").invoke(buffer);
                if (wrapped == null) throw new IllegalStateException("Android compositor returned an invalid display screenshot");
                try {
                    image = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                } finally {
                    wrapped.recycle();
                }
            } finally {
                if (hardware != null) hardware.close();
            }
        } else {
            image = captureLegacyDisplay(displayId);
        }
        if (image == null) throw new IllegalStateException("Android rejected the display screenshot");
        return image;
    }

    /** Resolves the capture contract from WindowManager so framework class moves preserve its exact types. */
    private static Method displayCaptureMethod() throws Exception {
        Method selected = null;
        Method[] methods = Class.forName("android.view.IWindowManager").getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method method = methods[i];
            if (!method.getName().equals("captureDisplay")) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 3 || types[0] != int.class || method.getReturnType() != void.class) continue;
            if (selected != null) throw new IllegalStateException("Android exposes multiple display capture contracts");
            selected = method;
        }
        if (selected == null) throw new NoSuchMethodException("Android WindowManager has no display capture contract");
        return selected;
    }

    /** Captures an exact mirrored display through Android 11-13 compositor layer APIs. */
    private Bitmap captureLegacyDisplay(int displayId) throws Exception {
        Class<?> surfaceType = Class.forName("android.view.SurfaceControl");
        Object mirror = surfaceType.getConstructor().newInstance();
        try {
            Object manager = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
            boolean mirrored = (Boolean) Class.forName("android.view.IWindowManager")
                    .getMethod("mirrorDisplay", int.class, surfaceType).invoke(manager, displayId, mirror);
            if (!mirrored) throw new IllegalStateException("Android rejected display mirroring for capture");
            Display screen = context.getSystemService(DisplayManager.class).getDisplay(displayId);
            if (screen == null) throw new IllegalStateException("The captured Android display has closed");
            DisplayMetrics metrics = new DisplayMetrics();
            screen.getRealMetrics(metrics);
            Object buffer = surfaceType.getMethod("captureLayers", surfaceType, Rect.class, float.class)
                    .invoke(null, mirror, new Rect(0, 0, metrics.widthPixels, metrics.heightPixels), 1f);
            if (buffer == null) throw new IllegalStateException("Android compositor returned no mirrored screenshot");
            Object storage = buffer.getClass().getMethod("getHardwareBuffer").invoke(buffer);
            try {
                Bitmap wrapped = (Bitmap) buffer.getClass().getMethod("asBitmap").invoke(buffer);
                if (wrapped == null) throw new IllegalStateException("Android compositor returned invalid mirrored pixels");
                try {
                    return wrapped.copy(Bitmap.Config.ARGB_8888, false);
                } finally {
                    wrapped.recycle();
                }
            } finally {
                if (storage != null) {
                    try { ((android.hardware.HardwareBuffer) storage).close(); } catch (Throwable t) { /* ignore */ }
                }
            }
        } finally {
            surfaceType.getMethod("release").invoke(mirror);
        }
    }

    /** 把 Bitmap 编码为 JPEG（可缩放 maxWidth）。 */
    static byte[] encodeJpeg(Bitmap source, int maxWidth, int quality) throws Exception {
        Bitmap frame = source;
        try {
            if (maxWidth > 0 && source.getWidth() > maxWidth) {
                int height = Math.max(1, source.getHeight() * maxWidth / source.getWidth());
                frame = Bitmap.createScaledBitmap(source, maxWidth, height, true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!frame.compress(Bitmap.CompressFormat.JPEG, Math.max(1, Math.min(100, quality)), out)) {
                throw new IllegalStateException("Android could not encode the display screenshot");
            }
            return out.toByteArray();
        } finally {
            if (frame != source) frame.recycle();
        }
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void close() throws Exception {
        stopping = true;
        try {
            if (automation != null) destroy(automation);
        } finally {
            automation = null;
            callbacks.quitSafely();
        }
    }

    /** Disconnects the hidden shell connection without depending on non-SDK compile stubs. */
    private static void destroy(UiAutomation value) throws Exception {
        UiAutomation.class.getMethod("destroy").invoke(value);
    }
}
