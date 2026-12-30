package com.vdisp;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.MotionEvent;
import android.view.Surface;

import com.vdisp.ipc.VdIpc;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * VDisp v2 的 Binder 服务端（手写 Parcel 协议，见 VdIpc）。
 *
 * 事务：
 *   TX_PING           → int displayId
 *   TX_ATTACH_SURFACE → int displayId
 *   TX_DETACH_SURFACE → void
 *   TX_SEND_MOTION    → oneway，无回复
 *   TX_EXEC           → String json
 *   TX_ATTACH_OWNER   → void（linkToDeath 自动退出）
 */
final class VdServer extends Binder {

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile IBinder owner;
    private final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        public void binderDied() {
            Daemon.onOwnerDied();
        }
    };

    VdServer() {
        super();
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        try {
            switch (code) {
                case VdIpc.TX_PING: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    int id = Daemon.currentDisplayId();
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeInt(id);
                    }
                    return true;
                }
                case VdIpc.TX_ATTACH_SURFACE: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    Surface surface = data.readParcelable(Surface.class.getClassLoader());
                    int w = data.readInt();
                    int h = data.readInt();
                    int dpi = data.readInt();
                    try {
                        int id = Daemon.attachSurface(surface, w, h, dpi);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(id);
                        }
                    } catch (Throwable t) {
                        if (reply != null) reply.writeException(t instanceof Exception ? (Exception) t : new Exception(t));
                    }
                    return true;
                }
                case VdIpc.TX_DETACH_SURFACE: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    try {
                        Daemon.detachSurface();
                        if (reply != null) reply.writeNoException();
                    } catch (Throwable t) {
                        if (reply != null) reply.writeException(t instanceof Exception ? (Exception) t : new Exception(t));
                    }
                    return true;
                }
                case VdIpc.TX_SEND_MOTION: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    // 直接在 Binder data Parcel 里读 MotionEvent（App 端 writeToParcel），
                    // 省掉 marshall/unmarshall 的一次拷贝，延迟最低。
                    MotionEvent ev = MotionEvent.CREATOR.createFromParcel(data);
                    try {
                        Daemon.handleMotion(ev);
                    } finally {
                        try { ev.recycle(); } catch (Throwable t) { /* ignore */ }
                    }
                    return true;
                }
                case VdIpc.TX_EXEC: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    String json = data.readString();
                    String result;
                    try {
                        result = execSerialized(json == null ? "{}" : json);
                    } catch (Throwable t) {
                        result = "{\"ok\":false,\"err\":" + org.json.JSONObject.quote(String.valueOf(t)) + "}";
                    }
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeString(result);
                    }
                    return true;
                }
                case VdIpc.TX_ATTACH_OWNER: {
                    data.enforceInterface(VdIpc.DESCRIPTOR);
                    IBinder token = data.readStrongBinder();
                    try {
                        attachOwner(token);
                        if (reply != null) reply.writeNoException();
                    } catch (Throwable t) {
                        if (reply != null) reply.writeException(t instanceof Exception ? (Exception) t : new Exception(t));
                    }
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        } catch (RemoteException e) {
            throw e;
        } catch (Throwable t) {
            Daemon.log("VdServer.onTransact err code=" + code + " " + t);
            if (reply != null) {
                try {
                    reply.writeException(t instanceof Exception ? (Exception) t : new Exception(t));
                } catch (Throwable t2) { /* ignore */ }
            }
            return true;
        }
    }

    /** 耗时命令（ui_dump/screenshot/swipe）串行到工作线程，避免占满 binder 线程池。 */
    private String execSerialized(final String json) throws Exception {
        Future<String> f = worker.submit(new Callable<String>() {
            public String call() throws Exception {
                return Daemon.exec(json);
            }
        });
        return f.get(90, TimeUnit.SECONDS);
    }

    private void attachOwner(IBinder token) throws RemoteException {
        if (token == null) throw new IllegalArgumentException("owner token is null");
        IBinder old = owner;
        if (old != null && old != token) {
            try { old.unlinkToDeath(death, 0); } catch (Throwable t) { /* ignore */ }
        }
        owner = token;
        token.linkToDeath(death, 0);
        Daemon.onOwnerAttached();
    }
}
