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
        if (intent == null || !VdIpc.ACTION_SERVER_READY.equals(intent.getAction())) return;
        Bundle endpoint = intent.getBundleExtra(VdIpc.EXTRA_ENDPOINT);
        if (endpoint == null) return;
        IBinder binder = endpoint.getBinder(VdIpc.EXTRA_SERVER);
        if (binder == null) return;
        VdClient.get().setRemote(binder);
    }
}
