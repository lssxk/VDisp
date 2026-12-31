package com.vdisp.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;

import com.vdisp.ipc.VdIpc;

/**
 * 接收 daemon 推送的 Binder endpoint（ContentProvider 路径，备用）。
 *
 * daemon（uid 2000 shell）调：
 *   ContentResolver.call("content://com.vdisp.app.bridge", "endpoint", null, {server: Binder})
 * 这里校验 calling uid == 2000，然后把 Binder 交给 VdClient。
 */
public class VdBridgeProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            int uid = Binder.getCallingUid();
            if (uid != Process.SHELL_UID && uid != Process.SYSTEM_UID) {
                out.putBoolean("ok", false);
                out.putString("err", "uid " + uid + " not allowed");
                return out;
            }
            // 无障碍输入：daemon（shell）→ App 的 VdAccessibilityService 在虚拟屏焦点输入框执行 ACTION_SET_TEXT
            if ("setText".equals(method) && extras != null) {
                int displayId = extras.getInt(VdIpc.EXTRA_DISPLAY, -1);
                String text = extras.getString(VdIpc.EXTRA_TEXT, "");
                boolean ok = VdAccessibilityService.setText(displayId, text);
                out.putBoolean("ok", ok);
                if (!ok) {
                    out.putString("err", VdAccessibilityService.isConnected()
                            ? "setText failed (no editable focus on display " + displayId + ")"
                            : "accessibility service not enabled");
                }
                return out;
            }
            if (!"endpoint".equals(method) || extras == null) {
                out.putBoolean("ok", false);
                out.putString("err", "unknown method " + method);
                return out;
            }
            IBinder binder = extras.getBinder(VdIpc.EXTRA_SERVER);
            if (binder == null) {
                out.putBoolean("ok", false);
                out.putString("err", "no binder");
                return out;
            }
            VdClient.get().setRemote(binder);
            out.putBoolean("ok", true);
            return out;
        } catch (Throwable t) {
            out.putBoolean("ok", false);
            out.putString("err", String.valueOf(t));
            return out;
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
