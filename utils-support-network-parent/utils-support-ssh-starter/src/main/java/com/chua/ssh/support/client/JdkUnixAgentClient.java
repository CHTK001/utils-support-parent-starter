package com.chua.ssh.support.client;

import org.apache.sshd.agent.SshAgent;
import org.apache.sshd.agent.common.AbstractAgentProxy;
import org.apache.sshd.common.util.buffer.Buffer;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.apache.sshd.common.util.threads.CloseableExecutorService;
import org.apache.sshd.common.util.threads.ThreadUtils;

import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 JDK 标准 {@link SocketChannel}（AF_UNIX）的 ssh-agent 客户端。
 *
 * <p>MINA 自带的 {@code unix.AgentClient} 走 APR/tomcat-jni 原生库，
 * 在无 APR 的环境（Windows 原生、多数 Linux 发行版默认）直接抛
 * {@code Error loading Apache Portable Runtime}，显式路径也救不了
 * （{@code UnixAgentFactory} 只读 {@code SSH_AUTH_SOCK}）。
 * 本类只替换传输层：报文组装/解析复用 {@link AbstractAgentProxy}，
 * 通道用 JDK 17+ 的 {@link StandardProtocolFamily#UNIX}，
 * 这样显式 {@code agentSocket} 路径在真 Unix 域套接字上可达。</p>
 *
 * <p>MSYS2/Git Bash 的 {@code /tmp/*.sock} 只是普通文件 + 命名管道桥，
 * JDK 的 AF_UNIX 连不上（Connection refused），那类环境仍需原生
 * Unix 套接字（Linux / WSL 发行版内）才可达——与 MINA 原生行为一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class JdkUnixAgentClient extends AbstractAgentProxy {

    /**
     * Unix 域套接字通道。
     */
    private final SocketChannel channel;

    /**
     * 是否已关闭（幂等关闭）。
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 本客户端持有的执行器（随通道关闭）。
     */
    private final CloseableExecutorService executor;

    /**
     * 连接指定套接字路径。
     *
     * @param socketPath Unix 域套接字路径
     * @throws IOException 连接失败
     */
    JdkUnixAgentClient(String socketPath) throws IOException {
        super(ThreadUtils.newSingleThreadExecutor("JdkUnixAgentClient[" + socketPath + "]"));
        this.executor = getExecutorService();
        this.channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            channel.connect(UnixDomainSocketAddress.of(Path.of(socketPath)));
        } catch (IOException | RuntimeException e) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // 已在失败路径，静默清理
            }
            try {
                executor.close();
            } catch (Exception ignored) {
                // 已在失败路径，静默清理
            }
            throw e;
        }
    }

    @Override
    public CloseableExecutorService getExecutorService() {
        // AbstractAgentProxy 已持有同一执行器（构造器传入）；子类字段在构造初期
        // 尚未赋值时直接用父类字段，避免 close 期 NPE（2026-12-15 真链路实证）。
        var parentExecutor = super.getExecutorService();
        return parentExecutor != null ? parentExecutor : executor;
    }

    @Override
    protected Buffer request(Buffer buf) throws IOException {
        if (closed.get()) {
            throw new IOException("ssh-agent 通道已关闭");
        }
        Buffer payload = prepare(buf);
        ByteBuffer bytes = ByteBuffer.wrap(payload.getCompactData());
        while (bytes.hasRemaining()) {
            channel.write(bytes);
        }
        // 响应帧：4 字节大端长度 + 负载（负载首字节为消息类型，与 AbstractAgentProxy 的解析约定一致）
        ByteBuffer lenBuf = ByteBuffer.allocate(4);
        readFully(lenBuf);
        lenBuf.flip();
        int len = lenBuf.getInt();
        if (len < 0 || len > 1 << 20) {
            throw new IOException("ssh-agent 响应长度不合法: " + len);
        }
        ByteBuffer body = ByteBuffer.allocate(len);
        readFully(body);
        body.flip();
        ByteArrayBuffer resp = new ByteArrayBuffer();
        resp.putRawBytes(body.array(), 0, body.remaining());
        return resp;
    }

    /**
     * 读满定长缓冲。
     *
     * @param dst 目标缓冲
     * @throws IOException 通道关闭或 EOF
     */
    private void readFully(ByteBuffer dst) throws IOException {
        while (dst.hasRemaining()) {
            int n = channel.read(dst);
            if (n < 0) {
                throw new EOFException("ssh-agent 通道已关闭（读到 EOF）");
            }
        }
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            try {
                channel.close();
            } finally {
                var exec = getExecutorService();
                if (exec != null) {
                    exec.close();
                }
            }
        }
    }

    /**
     * 对外暴露的套接字路径（便于日志与诊断）。
     *
     * @return 套接字路径字符串
     */
    String authSocket() {
        try {
            var addr = (UnixDomainSocketAddress) channel.getLocalAddress();
            return addr == null ? "" : addr.getPath().toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 供 {@link SshAgentAuthProvider} 统一类型使用：本类即 {@link SshAgent}。
     *
     * @return 本实例（类型收窄）
     */
    SshAgent asAgent() {
        return this;
    }

    @Override
    public boolean isOpen() {
        return !closed.get() && channel.isOpen();
    }
}
