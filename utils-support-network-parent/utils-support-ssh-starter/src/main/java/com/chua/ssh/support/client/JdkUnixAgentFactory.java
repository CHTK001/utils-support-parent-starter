package com.chua.ssh.support.client;

import org.apache.sshd.agent.SshAgent;
import org.apache.sshd.agent.SshAgentFactory;
import org.apache.sshd.agent.SshAgentServer;
import org.apache.sshd.common.FactoryManager;
import org.apache.sshd.common.RuntimeSshException;
import org.apache.sshd.common.channel.ChannelFactory;
import org.apache.sshd.common.session.ConnectionService;
import org.apache.sshd.common.session.Session;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * {@link SshAgentFactory} 的 JDK AF_UNIX 实现（客户端侧）。
 *
 * <p>会话装配期 {@code UserAuthPublicKeyIterator} 经
 * {@code FactoryManager.getAgentFactory().createClient(session, manager)}
 * 取 agent——工厂为空则 agent 身份整体为空、只剩文件身份。
 * 本工厂把显式套接字路径（或 {@code SSH_AUTH_SOCK}）带进
 * {@link JdkUnixAgentClient}，让工厂注入路径真正生效；服务端
 * {@link #createServer} 不支持（客户端工厂），直接抛可读异常。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class JdkUnixAgentFactory implements SshAgentFactory {

    /**
     * Unix 域套接字路径（空则读 {@code SSH_AUTH_SOCK}）。
     */
    private final String socketPath;

    /**
     * @param socketPath 套接字路径（可空）
     */
    JdkUnixAgentFactory(String socketPath) {
        this.socketPath = socketPath;
    }

    @Override
    public List<ChannelFactory> getChannelForwardingFactories(FactoryManager manager) {
        return Collections.emptyList();
    }

    @Override
    public SshAgent createClient(Session session, FactoryManager manager) throws IOException {
        String sock = socketPath;
        if (sock == null || sock.isBlank()) {
            sock = System.getenv(SshAgent.SSH_AUTHSOCKET_ENV_NAME);
        }
        if (sock == null || sock.isBlank()) {
            throw new IOException("ssh-agent 未配置：未设置 SSH_AUTH_SOCK 环境变量，也没有显式套接字路径");
        }
        if (!java.nio.file.Files.exists(java.nio.file.Path.of(sock))) {
            throw new IOException("ssh-agent 套接字不存在: " + sock
                    + "（agent 未启动，或当前平台不支持 Unix 域套接字）");
        }
        return new JdkUnixAgentClient(sock).asAgent();
    }

    @Override
    public SshAgentServer createServer(ConnectionService connectionService) throws IOException {
        throw new RuntimeSshException("JdkUnixAgentFactory 仅支持客户端，不支持服务端");
    }

    /**
     * 通道转发工厂占位（会话装配需要非空时返回空列表语义由调用方处理）。
     */
    static List<ChannelFactory> dummyForwardingFactories() {
        return Collections.emptyList();
    }
}
