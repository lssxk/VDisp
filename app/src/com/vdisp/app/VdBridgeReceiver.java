package com.vdisp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import com.vdisp.ipc.VdIpc;

/**
 * 接收 daemon 的握手广播（主路径，官方 AndroidUiServer 同款）。
 *
 * daemon（shell 身份）用 IActivityManager.broadcastIntent 发：
 *   action = com.vdisp.app.VD_SERVER_READY, package = com.vdisp.app,
 *   extra "endpoint" = Bundle{server: VdServer binder}
 * manifest 声明 android:permission="android.permission.DUMP"：只有持 DUMP 的 shell/system 能发。
 */
public class VdBridgeReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (VdIpc.ACTION_SERVER_READY.equals(action)) {
            Bundle endpoint = intent.getBundleExtra(VdIpc.EXTRA_ENDPOINT);
            if (endpoint == null) return;
            IBinder binder = endpoint.getBinder(VdIpc.EXTRA_SERVER);
            if (binder == null) return;
            VdClient.get().setRemote(binder);
            return;
        }
        if (VdIpc.ACTION_SHOW_OVERLAY.equals(action)) {
            // 主界面在前台时由 MainActivity 自己显示小窗，避免重复窗口
            if (MainActivity.isForegroundActive()) return;
            int display = intent.getIntExtra(VdIpc.EXTRA_DISPLAY, OverlayWindow.PHYSICAL_DISPLAY_MAIN);
            OverlayService.requestShow(context, display);
            return;
        }
        if (VdIpc.ACTION_HIDE_OVERLAY.equals(action)) {
            OverlayService.requestHide();
            return;
        }
        if (VdIpc.ACTION_UI_SET_TEXT.equals(action)) {
            int display = intent.getIntExtra(VdIpc.EXTRA_DISPLAY, -1);
            String text = intent.getStringExtra(VdIpc.EXTRA_TEXT);
            VdAccessibilityService.setText(display, text == null ? "" : text);
        }
    }
}
