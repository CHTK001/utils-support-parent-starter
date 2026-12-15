package com.chua.ssh.support.client;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.agent.SshAgent;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.util.io.IoUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ssh-agent 认证（{@code SSH_AGENT}）：经本机 {@code ssh-agent} 套接字做公钥认证。
 *
 * <p>实现经 JDK AF_UNIX 通道连 agent（{@link JdkUnixAgentClient}，
 * 报文复用 MINA {@code AbstractAgentProxy}）：从 {@code SSH_AUTH_SOCK}
 * （或上下文显式给定的套接字路径）连 agent，枚举其身份公钥并以
 * {@link SshAgentPublicKeyIterator} 逐个尝试认证——私钥不出 agent，
 * 平台只做签名代理。agent 未启动、套接字不存在或 agent 里没有任何
 * 身份时抛可读异常，不静默回落到文件私钥/密码。</p>
 *
 * <p>已知边界：Windows 原生 {@code ssh-agent}（OpenSSH for Windows）走命名管道
 * 而非 Unix 域套接字，任何 AF_UNIX 客户端都连不上——此时上层会得到明确的
 * 「套接字不存在/连不上」错误；Windows 上请改用私钥文件认证，或在 Linux /
 * WSL 发行版内起 agent 后把 {@code SSH_AUTH_SOCK} 指向它（MSYS2/Git Bash 的
 * {@code /tmp/*.sock} 是普通文件 + 命名管道桥，JDK 直连同样被拒）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("ssh-agent")
public class SshAgentAuthProvider implements SshAuthProvider {

    /**
     * 环境变量名：agent 套接字路径。
     */
    public static final String ENV_AUTH_SOCK = SshAgent.SSH_AUTHSOCKET_ENV_NAME;

    /**
     * agent 客户端句柄缓存（按会话）：认证完成后由 {@link #close(ClientSession)} 释放；
     * 会话关闭时连接层兜底调用，避免句柄泄漏。
     */
    private final Map<ClientSession, SshAgent> agents = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "ssh-agent";
    }

    @Override
    public boolean supports(SshAuthContext auth) {
        return auth != null && auth.isSshAgent();
    }

    @Override
    public void apply(ClientSession session, SshAuthContext auth) throws IOException {
        SshAgent agent = connectAgent(session, auth.socketPath());
        agents.put(session, agent);
        int count = 0;
        for (var ignored : agent.getIdentities()) {
            count++;
        }
        if (count == 0) {
            close(session);
            throw new SshClient.SshClientException(
                    "ssh-agent 中没有可用身份（未执行 ssh-add 或 agent 未加载密钥）", null);
        }
        // MINA 装配期 UserAuthPublicKeyIterator 只从 FactoryManager.getAgentFactory()
        // 经 createClient 取 agent 身份（initializeAgentIdentities）；会话级
        // setKeyIdentityProvider(wrapIdentities(...)) 不在该路径上，agent 身份会被
        // 整体忽略（2026-12-15 Linux 真链路实证：已挂载 1 个身份仍 No more methods）。
        // 正解：把 JdkUnixAgentFactory 装到 session 的 FactoryManager 上，
        // 由工厂在迭代器构造时创建 agent 并经 KeyAgentIdentity.sign 走签名代理。
        var manager = session.getFactoryManager();
        if (manager instanceof org.apache.sshd.common.helpers.AbstractFactoryManager factoryManager) {
            factoryManager.setAgentFactory(new JdkUnixAgentFactory(auth.socketPath()));
        } else {
            throw new SshClient.SshClientException(
                    "当前会话工厂不支持注入 ssh-agent 工厂: " + manager.getClass().getName(), null);
        }
        log.info("ssh-agent 认证：已挂载 {} 个身份（工厂注入）", count);
    }

    @Override
    public void close(ClientSession session) {
        SshAgent agent = agents.remove(session);
        if (agent != null) {
            IoUtils.closeQuietly(agent);
        }
    }

    /**
     * 连本机 ssh-agent（Unix 域套接字）。
     *
     * @param session    客户端会话（工厂创建前端点用）
     * @param socketPath 显式套接字路径，空则读 {@code SSH_AUTH_SOCK}
     * @return 已连接的 agent 客户端
     * @throws IOException 连不上 agent
     */
    private SshAgent connectAgent(ClientSession session, String socketPath) throws IOException {
        String sock = StringUtils.isNotEmpty(socketPath) ? socketPath : System.getenv(ENV_AUTH_SOCK);
        if (sock == null || sock.isBlank()) {
            throw new SshClient.SshClientException(
                    "ssh-agent 未配置：未设置 SSH_AUTH_SOCK 环境变量，也没有显式套接字路径", null);
        }
        Path path = Path.of(sock);
        if (!java.nio.file.Files.exists(path)) {
            throw new SshClient.SshClientException(
                    "ssh-agent 套接字不存在: " + sock + "（agent 未启动，或当前平台不支持 Unix 域套接字）", null);
        }
        // UnixAgentFactory 只读 SSH_AUTH_SOCK，显式路径会被忽略并报 "No SSH_AUTH_SOCK value"；
        // MINA 的 AgentClient 又依赖 APR 原生库（Windows/Linux 默认无 APR 直接抛
        // "Error loading Apache Portable Runtime"）。改用 JDK AF_UNIX 通道实现
        // （JdkUnixAgentClient）让显式路径在真 Unix 域套接字上生效（2026-12-15 真链路实证）。
        return new JdkUnixAgentClient(sock).asAgent();
    }
}
