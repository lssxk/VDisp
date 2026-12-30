package com.vdisp;

import android.graphics.Matrix;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;

import java.lang.reflect.Method;

/**
 * Input injection helper for a specific display.
 *
 * Portions Copyright (C) Operit2 contributors.
 * Derived from Operit2 android-ui-server/DisplayInput.java
 * (https://github.com/AAswordman/Operit2), licensed under AGPL-3.0.
 * Modified for VDisp: trimmed and added tap / longPress / swipe helpers.
 *
 * 移植自 Operit2 官方 android-ui-server/DisplayInput.java（精简版）。
 * 通过 InputManagerGlobal.injectInputEvent 把事件注入到指定 display。
 *
 * 官方注释：Rejects failed injection instead of redirecting events onto another display.
 */
final class DisplayInput {
    private final Object manager;
    private final Method inject;
    private final Method setDisplay;

    DisplayInput() throws Exception {
        Class<?> type = Class.forName(Build.VERSION.SDK_INT >= 34
                ? "android.hardware.input.InputManagerGlobal" : "android.hardware.input.InputManager");
        manager = type.getMethod("getInstance").invoke(null);
        inject = type.getMethod("injectInputEvent", InputEvent.class, int.class);
        setDisplay = InputEvent.class.getMethod("setDisplayId", int.class);
    }

    /** Retains pointer IDs, history, pressure, scroll axes and cancellation when scaling input. */
    void motion(MotionEvent original, int displayId, float scaleX, float scaleY) throws Exception {
        MotionEvent event = MotionEvent.obtain(original);
        try {
            Matrix matrix = new Matrix();
            matrix.setScale(scaleX, scaleY);
            event.transform(matrix);
            send(event, displayId);
        } finally {
            event.recycle();
        }
    }

    /** Sends both key transitions to the selected display without global key actions. */
    void key(int displayId, int keyCode) throws Exception {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) throw new IllegalArgumentException("Unknown Android key");
        long timestamp = SystemClock.uptimeMillis();
        int[] actions = new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP};
        for (int i = 0; i < actions.length; i++) {
            KeyEvent event = new KeyEvent(timestamp, timestamp, actions[i], keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
            send(event, displayId);
        }
    }

    /** Rejects failed injection instead of redirecting events onto another display. */
    void send(InputEvent event, int displayId) throws Exception {
        setDisplay.invoke(event, displayId);
        if (!Boolean.TRUE.equals(inject.invoke(manager, event, 0))) {
            throw new IllegalStateException("Android rejected input for display " + displayId);
        }
    }

    // ---------------- 便捷手势（官方 ShellUiAutomation.touch 同款） ----------------

    /** Uses genuine touchscreen events rather than AccessibilityService gesture dispatch. */
    private void touch(int display, int action, long down, float x, float y) throws Exception {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            send(event, display);
        } finally {
            event.recycle();
        }
    }

    void tap(int displayId, float x, float y) throws Exception {
        long down = SystemClock.uptimeMillis();
        touch(displayId, MotionEvent.ACTION_DOWN, down, x, y);
        touch(displayId, MotionEvent.ACTION_UP, down, x, y);
    }

    void longPress(int displayId, float x, float y, int durationMs) throws Exception {
        long down = SystemClock.uptimeMillis();
        touch(displayId, MotionEvent.ACTION_DOWN, down, x, y);
        try {
            Thread.sleep(Math.max(50, durationMs));
            touch(displayId, MotionEvent.ACTION_UP, down, x, y);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            touch(displayId, MotionEvent.ACTION_CANCEL, down, x, y);
        }
    }

    void swipe(int displayId, float x1, float y1, float x2, float y2, int durationMs) throws Exception {
        int duration = Math.max(50, durationMs);
        long down = SystemClock.uptimeMillis();
        touch(displayId, MotionEvent.ACTION_DOWN, down, x1, y1);
        boolean completed = false;
        try {
            while (true) {
                long elapsed = SystemClock.uptimeMillis() - down;
                if (elapsed >= duration) break;
                float fraction = elapsed / (float) duration;
                touch(displayId, MotionEvent.ACTION_MOVE, down,
                        x1 + (x2 - x1) * fraction, y1 + (y2 - y1) * fraction);
                Thread.sleep(Math.min(16, duration - elapsed));
            }
            completed = true;
        } finally {
            touch(displayId, completed ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL, down, x2, y2);
        }
    }
}
