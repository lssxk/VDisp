package com.vdisp.app;

import android.app.Activity;
import android.os.Bundle;

import com.vdisp.ipc.VdIpc;

/**
 * 透明唤醒入口：仅给 daemon（shell/DUMP）通过 am start 拉起后台小窗服务用，
 * 不显示任何界面，onCreate 里启动 OverlayService 后立即 finish。
 * 用于绕过部分 ROM（如 vivo）对后台广播接收器“skip for auto start”的拦截。
 */
public class OverlayStarter extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 主界面在前台时由主界面自己管理小窗，避免两个悬浮窗叠加
        if (MainActivity.isForegroundActive()) { finish(); return; }
        int display = getIntent() == null
                ? OverlayWindow.PHYSICAL_DISPLAY_MAIN
                : getIntent().getIntExtra(VdIpc.EXTRA_DISPLAY, OverlayWindow.PHYSICAL_DISPLAY_MAIN);
        OverlayService.requestShow(this, display);
        finish();
        try { overridePendingTransition(0, 0); } catch (Throwable t) { /* ignore */ }
    }
}
