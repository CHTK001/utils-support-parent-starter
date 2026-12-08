package com.chua.desktop.support;

import com.chua.common.support.lang.cmd.OsFamily;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Windows 桌面通知实现。
 *
 * @author CH
 * @since 4.0.0
 */

public class WindowsDesktopNotifier implements NativeDesktopNotifier {

    /**
     * 子进程最长等待时间（秒），超时即强杀，避免调用方线程被卡死
     */
    private static final long TIMEOUT_SECONDS = 30L;

    /**
     * 通知
    */
    @Override
    public void notify(String title, String content, String icon) throws Exception {
        String script = String.format(
            "[System.Reflection.Assembly]::LoadWithPartialName('System.Windows.Forms') | Out-Null;"
            + "$ni=New-Object System.Windows.Forms.NotifyIcon;"
            + "$ni.Icon=[System.Drawing.SystemIcons]::Information;"
            + "$ni.Visible=True;"
            + "$ni.ShowBalloonTip(5000,'%s','%s',[System.Windows.Forms.ToolTipIcon]::Info)",
            title.replace("'", "''"), content.replace("'", "''"));
        var pb = new ProcessBuilder("powershell", "-NoProfile", "-Command", script);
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
    @Override public boolean isSupported() { return OsFamily.current().isWindows(); }
    @Override public String getPlatform() { return "windows"; }
}
