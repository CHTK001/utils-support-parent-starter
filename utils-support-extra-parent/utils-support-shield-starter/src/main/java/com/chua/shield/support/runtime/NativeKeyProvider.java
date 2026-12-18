package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * 原生进程密钥提供者：主密钥只在 {@code shield-keyholder} 进程内存中解开并持有，
 * JVM 每次只发送 {@code 条目标签 + 密文}，取回明文后立即清零密文副本。
 *
 * <p>协议（一行一条，Base64 为 UTF-8 文本）：</p>
 * <pre>
 * 启动参数：--keybox &lt;b64&gt; --license &lt;b64&gt; --binding &lt;label&gt;
 * 启动应答：READY  或  ERR &lt;message&gt;
 * 解密请求：D &lt;b64 label&gt; &lt;b64 sealed&gt;
 * 解密应答：K &lt;b64 plaintext&gt;  或  E &lt;message&gt;
 * 退出请求：Q
 * </pre>
 */
public final class NativeKeyProvider implements ShieldKeyProvider {

    private final Process process;
    private final BufferedWriter out;
    private final BufferedReader in;
    private final Path helper;
    private boolean closed;

    public NativeKeyProvider(Path helper, byte[] keyBox, byte[] licenseToken, String binding) {
        this.helper = helper;
        if (!Files.isRegularFile(helper)) {
            throw new ShieldException("原生密钥进程不存在：" + helper + "（可用 -Dshield.keyhelper 指定路径）");
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(
                    helper.toString(),
                    "--keybox", CryptoSupport.base64(keyBox),
                    "--license", CryptoSupport.base64(licenseToken),
                    "--binding", binding);
            builder.redirectErrorStream(false);
            if (helper.getParent() != null) {
                builder.directory(helper.getParent().toFile());
            }
            this.process = builder.start();
            this.out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            this.in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String hello = in.readLine();
            if (hello == null) {
                throw new ShieldException("原生密钥进程启动失败：" + readError());
            }
            if (hello.startsWith("ERR ")) {
                throw new ShieldException("原生密钥进程拒绝启动：" + hello.substring(4));
            }
            if (!hello.startsWith("READY")) {
                throw new ShieldException("原生密钥进程协议异常：" + hello);
            }
        } catch (IOException e) {
            throw new ShieldException("启动原生密钥进程失败：" + helper, e);
        }
    }

    @Override
    public String name() {
        return "native";
    }

    @Override
    public synchronized byte[] decrypt(String label, byte[] sealed) {
        if (closed) {
            throw new ShieldException("原生密钥进程已关闭（native key provider is closed）");
        }
        try {
            out.write("D " + CryptoSupport.base64(CryptoSupport.ascii(label)) + " "
                    + CryptoSupport.base64(sealed));
            out.write('\n');
            out.flush();
            String line = in.readLine();
            if (line == null) {
                throw new ShieldException("原生密钥进程无响应：" + readError());
            }
            if (line.startsWith("K ")) {
                return CryptoSupport.unbase64(line.substring(2).trim());
            }
            if (line.startsWith("E ")) {
                throw new ShieldException("原生密钥进程解密失败：" + line.substring(2));
            }
            throw new ShieldException("原生密钥进程协议异常：" + line);
        } catch (IOException e) {
            throw new ShieldException("原生密钥进程通信失败：" + helper, e);
        }
    }

    private String readError() {
        try {
            if (process.getErrorStream().available() > 0) {
                String text = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        } catch (IOException ignored) {
            // 忽略
        }
        return "exit=" + (process.isAlive() ? "running" : process.exitValue());
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            out.write("Q\n");
            out.flush();
        } catch (IOException ignored) {
            // 进程可能已退出
        }
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        try {
            out.close();
            in.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }
}
