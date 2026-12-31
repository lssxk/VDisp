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

    /**
     * 固定的 64 位 API key：daemon 的 18500 / 18501 / 18502 三个本机端口都校验，
     * 插件请求需带同一 key（HTTP 用 X-VDisp-Key 头，TCP 用 JSON 的 key 字段 / 首行 key）。
     * 与 dsh-go / Operit 插件里的 VDISP_KEY 一致，改动需同步。
     */
    public static final String API_KEY = "c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec";
    public static final String HEADER_KEY = "X-VDisp-Key";

    /** daemon → App：有虚拟屏需要显示小窗（后台服务自动拉起 OverlayWindow，不打开 MainActivity）。 */
    public static final String ACTION_SHOW_OVERLAY = "com.vdisp.app.SHOW_OVERLAY";
    /** daemon → App：虚拟屏已销毁，收起后台小窗。 */
    public static final String ACTION_HIDE_OVERLAY = "com.vdisp.app.HIDE_OVERLAY";
    public static final String EXTRA_DISPLAY = "display";
    /** 无障碍输入通道：文本内容（EXTRA_DISPLAY = 目标虚拟屏 displayId）。 */
    public static final String EXTRA_TEXT = "text";
    /** daemon → App：让 App 的无障碍服务在虚拟屏焦点输入框执行 ACTION_SET_TEXT（UiAutomation 不可用时的输入通道）。 */
    public static final String ACTION_UI_SET_TEXT = "com.vdisp.app.UI_SET_TEXT";

    private VdIpc() {}
}
