package com.vdisp.app;

/**
 * 负责把 shell 身份的 daemon 拉起来（骨架）。
 *
 * 方案 1（自动）：App 集成 Shizuku API，用户授权后在 Shizuku.newProcess 里以 uid 2000 执行：
 *   CLASSPATH=<dex> app_process /system/bin com.vdisp.Daemon --w=1080 --h=2400 --dpi=480
 * 方案 2（兜底）：生成一段命令，用户复制到 Operit 的 Android system shell 里执行一次。
 */
public class DaemonLauncher {

    /** 生成一次性手动启动命令（骨架只返回字符串）。 */
    public static String manualCommand(String dexPath, int w, int h, int dpi) {
        return "ANDROID_ROOT=/system ANDROID_DATA=/data ANDROID_ART_ROOT=/apex/com.android.art "
                + "CLASSPATH=" + dexPath
                + " app_process /system/bin com.vdisp.Daemon --w=" + w + " --h=" + h + " --dpi=" + dpi;
    }

    /** TODO: 通过 Shizuku 自动启动；返回是否成功。 */
    public static boolean startViaShizuku(String dexPath, int w, int h, int dpi) {
        throw new UnsupportedOperationException("TODO: Shizuku.newProcess");
    }
}
