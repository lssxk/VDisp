package com.vdisp.app;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.MotionEvent;
import android.view.Surface;

import com.vdisp.ipc.VdIpc;

/**
 * daemon Binder 代理（App 侧）。
 *
 * 持有 daemon 通过广播/ContentProvider 推来的 VdServer binder，
 * 用 transact 直接调 6 个事务（见 VdIpc）。
 */
public final class VdClient {

    public interface Listener {
        /** daemon 的 Binder 已就绪/失联。 */
        void onConnectionChanged(boolean connected);
    }

    private static final VdClient INSTANCE = new VdClient();

    private volatile IBinder remote;
    private final java.util.concurrent.CopyOnWriteArrayList<Listener> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        public void binderDied() {
            remote = null;
            notifyConnection(false);
        }
    };

    private VdClient() {}

    public static VdClient get() {
        return INSTANCE;
    }

    /** 兼容旧用法：替换全部监听器。 */
    public void setListener(Listener l) {
        listeners.clear();
        if (l != null) listeners.addIfAbsent(l);
    }

    public void addListener(Listener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    private void notifyConnection(boolean connected) {
        for (Listener l : listeners) {
            try { l.onConnectionChanged(connected); } catch (Throwable t) { /* ignore */ }
        }
    }

    public boolean isConnected() {
        IBinder b = remote;
        return b != null && b.isBinderAlive();
    }

    /** daemon 推送 endpoint 时调用（由 VdBridgeProvider / 广播接收器）。 */
    public void setRemote(IBinder binder) {
        if (binder == null) return;
        IBinder old = remote;
        if (old == binder) return;
        if (old != null) {
            try { old.unlinkToDeath(death, 0); } catch (Throwable t) { /* ignore */ }
        }
        remote = binder;
        try {
            binder.linkToDeath(death, 0);
        } catch (RemoteException e) {
            remote = null;
            return;
        }
        notifyConnection(true);
    }

    public void clearRemote() {
        IBinder old = remote;
        remote = null;
        if (old != null) {
            try { old.unlinkToDeath(death, 0); } catch (Throwable t) { /* ignore */ }
        }
        notifyConnection(false);
    }

    private IBinder requireRemote() {
        IBinder b = remote;
        if (b == null || !b.isBinderAlive()) throw new IllegalStateException("daemon not connected");
        return b;
    }

    /** 一次事务调用（同步）。成功时返回 reply（调用方负责 recycle）。 */
    private Parcel transact(int code, Parcel data) throws RemoteException {
        IBinder b = requireRemote();
        Parcel reply = Parcel.obtain();
        try {
            b.transact(code, data, reply, 0);
            reply.readException();
            return reply;
        } catch (RemoteException e) {
            reply.recycle();
            // binder 死了：清掉，等 daemon 重新推
            if (!b.isBinderAlive()) clearRemote();
            throw e;
        } catch (RuntimeException e) {
            reply.recycle();
            throw e;
        }
    }

    public int ping() throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = null;
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            reply = transact(VdIpc.TX_PING, data);
            return reply.readInt();
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    /** 把 SurfaceView 的 Surface 交给 daemon（GPU 零拷贝直通）。返回 displayId。 */
    public int attachSurface(Surface surface, int w, int h, int dpi) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = null;
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            data.writeParcelable(surface, 0);
            data.writeInt(w);
            data.writeInt(h);
            data.writeInt(dpi);
            reply = transact(VdIpc.TX_ATTACH_SURFACE, data);
            return reply.readInt();
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    public void detachSurface() throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = null;
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            reply = transact(VdIpc.TX_DETACH_SURFACE, data);
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    /** 逐事件触摸：MotionEvent 直接写进 Binder Parcel，oneway 不等回复。 */
    public void sendMotion(MotionEvent event) {
        IBinder b = remote;
        if (b == null || !b.isBinderAlive()) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            event.writeToParcel(data, 0);
            b.transact(VdIpc.TX_SEND_MOTION, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable t) {
            // 触摸不能抛到 UI 线程；daemon 失联时静默丢弃
        } finally {
            data.recycle();
        }
    }

    /** 通用命令（JSON 进 JSON 出）。 */
    public String exec(String json) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = null;
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            data.writeString(json);
            reply = transact(VdIpc.TX_EXEC, data);
            return reply.readString();
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }

    /** 把 App 的 owner token 交给 daemon（daemon linkToDeath：App 死了自动退出）。 */
    public void attachOwner(IBinder token) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = null;
        try {
            data.writeInterfaceToken(VdIpc.DESCRIPTOR);
            data.writeStrongBinder(token);
            reply = transact(VdIpc.TX_ATTACH_OWNER, data);
        } finally {
            data.recycle();
            if (reply != null) reply.recycle();
        }
    }
}
