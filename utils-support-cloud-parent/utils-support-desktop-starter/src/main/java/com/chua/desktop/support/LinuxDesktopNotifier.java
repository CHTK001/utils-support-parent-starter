package com.chua.desktop.support;
import com.chua.common.support.lang.cmd.OsFamily;
import com.chua.common.support.utils.StringUtils;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Linux 桌面通知实现。
 *
 * @author CH
 * @since 4.0.0
 */

public class LinuxDesktopNotifier implements NativeDesktopNotifier {

    /**
     * 子进程最长等待时间（秒），超时即强杀，避免调用方线程被卡死
     */
    private static final long TIMEOUT_SECONDS = 30L;

    /**
     * 通知
    */
    @Override
    public void notify(String title, String content, String icon) throws Exception {
        ProcessBuilder pb;
        if (StringUtils.isNotBlank(icon)) {
            pb = new ProcessBuilder("notify-send", "-i", icon, title, content);
        } else {
            pb = new ProcessBuilder("notify-send", title, content);
        }
        pb.redirectErrorStream(true);
        // stdout 直接丢弃，避免子进程写满管道缓冲区后永久阻塞
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        try {
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("桌面通知子进程超时未结束: " + TIMEOUT_SECONDS + "s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
            }
        }
        int exitCode = p.exitValue();
        if (exitCode != 0) {
            throw new IOException("桌面通知子进程失败, exitCode=" + exitCode);
        }
    }
    @Override public boolean isSupported() {
        OsFamily os = OsFamily.current();
        return !os.isWindows() && !os.isMacOs();
    }
    @Override public String getPlatform() { return "linux"; }
}
