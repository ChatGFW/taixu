package com.ai.assistance.shower;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 输出到标准输出，由宿主启动命令统一重定向至已探测可写工作目录下的 shower.log。
 * 避免硬编码 /data/local/tmp/shower.log（小米/澎湃 Android 16 等机型上该目录可能缺失）。
 */
final class ServerLog {
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);

    private ServerLog() {}

    static synchronized void d(String msg, Throwable t) {
        try {
            System.out.println(FMT.format(new Date()) + " " + msg);
            if (t != null) {
                t.printStackTrace(System.out);
            }
            System.out.flush();
        } catch (Throwable ignored) {
        }
    }
}
