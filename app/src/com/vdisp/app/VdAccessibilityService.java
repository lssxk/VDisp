package com.vdisp.app;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * 无障碍输入通道（App 进程）。
 *
 * 背景：daemon 的 shell UiAutomation 同一时刻只允许一个连接，被别的进程占用（或连接失败）时
 * ACTION_SET_TEXT 走不通，只剩 `input text` 的 ASCII 回退（中文会失败）。
 * 这个 AccessibilityService 由 daemon 经 ContentProvider.call("setText") 唤醒，
 * 在虚拟屏（displayId）的焦点输入框上执行 ACTION_SET_TEXT，支持任意 Unicode 中文。
 *
 * 需要在系统设置里启用：设置 → 无障碍 → VDisp（或用 shell：
 *   settings put secure enabled_accessibility_services com.vdisp.app/com.vdisp.app.VdAccessibilityService）
 */
public class VdAccessibilityService extends AccessibilityService {

    private static volatile VdAccessibilityService sInstance;

    /** 服务是否已连接（已在无障碍里启用并绑定）。 */
    public static boolean isConnected() {
        return sInstance != null;
    }

    /** 供其它组件调用：在 displayId 的焦点输入框写入 text。 */
    public static boolean setText(int displayId, String text) {
        VdAccessibilityService s = sInstance;
        if (s == null) return false;
        return s.setTextOnDisplay(displayId, text == null ? "" : text);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (sInstance == this) sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) sInstance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    /** 在指定 display 的窗口里找焦点输入框并执行 ACTION_SET_TEXT。 */
    private boolean setTextOnDisplay(int displayId, String text) {
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = getWindowsOnAllDisplays();
            if (all == null) return false;
            List<AccessibilityWindowInfo> wins = all.get(displayId);
            if (wins == null) return false;

            for (int i = 0; i < wins.size(); i++) {
                AccessibilityWindowInfo w = wins.get(i);
                if (w == null) continue;
                AccessibilityNodeInfo root = null;
                AccessibilityNodeInfo focus = null;
                try {
                    root = w.getRoot();
                    if (root == null) continue;
                    focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (focus == null || !focus.isEditable() || focus.isPassword()) continue;
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                    if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true;
                } catch (Throwable t) {
                    // 换下一个窗口
                } finally {
                    if (focus != null) {
                        try { focus.recycle(); } catch (Throwable ignored) {}
                    }
                    if (root != null) {
                        try { root.recycle(); } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable t) {
            // ignore
        }
        return false;
    }
}
