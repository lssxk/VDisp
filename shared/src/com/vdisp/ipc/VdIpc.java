package com.vdisp.ipc;

/**
 * VDisp v2 的 Binder 协议常量（daemon 的 VdServer 与 App 的 VdClient 共用）。
 *
 * 手写 Parcel 协议（不用 aidl：本机 build-tools 的 aidl 二进制无法执行）。
 * 每个事务：
 *   data.writeInterfaceToken(DESCRIPTOR);
 *   ...参数...
 *   接收端 data.enforceInterface(DESCRIPTOR);
 *   ...读参数... reply.writeNoException(); ...写结果...（或 reply.writeException(e)）
 */
public final class VdIpc {

    public static final String DESCRIPTOR = "com.vdisp.ipc.IVdServer";

    /** 无参，返回 int displayId（-1 表示无虚拟屏）。 */
    public static final int TX_PING = 1;
    /** in Surface, int w, int h, int dpi → 返回 int displayId。 */
    public static final int TX_ATTACH_SURFACE = 2;
    /** 无参（detach 当前 surface，保留虚拟屏）。 */
    public static final int TX_DETACH_SURFACE = 3;
    /** in MotionEvent（oneway，不等回复）。 */
    public static final int TX_SEND_MOTION = 4;
    /** in String json → 返回 String json。 */
    public static final int TX_EXEC = 5;
    /** in IBinder owner token（daemon linkToDeath 用于自动退出）。 */
    public static final int TX_ATTACH_OWNER = 6;

    /** daemon → App 的 Binder 推送广播 action。 */
    public static final String ACTION_SERVER_READY = "com.vdisp.app.VD_SERVER_READY";
    /** 广播 extra：Bundle，内含 key=EXTRA_SERVER 的 IBinder。 */
    public static final String EXTRA_ENDPOINT = "endpoint";
    public static final String EXTRA_SERVER = "server";

    private VdIpc() {}
}
