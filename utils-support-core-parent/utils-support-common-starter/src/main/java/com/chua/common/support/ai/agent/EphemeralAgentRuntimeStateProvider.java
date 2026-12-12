package com.chua.common.support.ai.agent;

import com.chua.common.support.utils.PathContainment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * 进程内 {@link AgentRuntimeStateProvider} 默认实现。
 *
 * <p>不选择平台映射文件或用户主目录的长期策略：原生文件放在独占的临时目录中，
 * 会话标识只保存在内存里，Agent 关闭时一并释放。宿主需要持久化（长期目录、
 * 保留策略）时注入自己的 provider，本实现只是缺省兜底。</p>
 *
 * <p>与 CLI 侧 {@code EphemeralCliRuntimeStateProvider} 的差异只在包可见性与
 * 命名：三个进程内 Agent 实现（opencode-server / agentscope / langchain4j）
 * 都引用本类，属于公共契约层。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class EphemeralAgentRuntimeStateProvider implements AgentRuntimeStateProvider, AutoCloseable {

    /** 每个命名空间的会话标识，本实现不做任何序列化。 */
    private final Map<String, String> sessions = new HashMap<>();

    /** 独占的临时根目录，仅在首次原生调用时创建。 */
    private Path root;

    /** 删除独占临时根前核对的父目录。 */
    private Path temporaryParent;

    /** 已关闭的 provider 不能再创建产物。 */
    private boolean closed;

    /**
     * 打开一个命名空间的状态租约。
     *
     * @param namespace 不透明的运行时键
     * @return 本次调用的状态租约
     * @throws IOException 临时产物无法创建
     */
    @Override
    public synchronized State open(String namespace) throws IOException {
        AgentRuntimeStateProvider.requireNamespace(namespace);
        if (closed) {
            throw new IllegalStateException("Native runtime state is closed");
        }
        if (root == null) {
            temporaryParent = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
            root = Files.createTempDirectory(temporaryParent, "chua-agent-state-").toAbsolutePath().normalize();
        }
        Path directory = PathContainment.requireUnaliased(root, root.resolve(namespace));
        Files.createDirectories(directory);
        return new State() {
            /** @return 私有原生产物目录 */
            @Override
            public Path directory() {
                return directory;
            }

            /** @return 内存中的原生 UUID */
            @Override
            public String loadSessionId() {
                synchronized (EphemeralAgentRuntimeStateProvider.this) {
                    return sessions.get(namespace);
                }
            }

            /**
             * @param sessionId 成功完成的原生 UUID
             */
            @Override
            public void saveSessionId(String sessionId) {
                String canonical = AgentRuntimeStateProvider.requireSessionId(sessionId);
                synchronized (EphemeralAgentRuntimeStateProvider.this) {
                    if (closed) {
                        throw new IllegalStateException("Native runtime state is closed");
                    }
                    if (canonical == null) {
                        sessions.remove(namespace);
                    }
                    else {
                        sessions.put(namespace, canonical);
                    }
                }
            }
        };
    }

    /**
     * 只删除本实例独占并核对过的临时产物树。
     *
     * <p>符号链接按链接删除，遍历不跟随链接。</p>
     *
     * @throws IOException 独占产物无法删除
     */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        sessions.clear();
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (temporaryParent == null || root.equals(temporaryParent) || !root.getParent().equals(temporaryParent)
                || !root.getFileName().toString().startsWith("chua-agent-state-")
                || Files.isSymbolicLink(root)) {
            throw new IOException("Native temporary state root failed ownership validation");
        }
        PathContainment.requireUnaliased(temporaryParent, root);
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Path normalized = path.toAbsolutePath().normalize();
                if (!normalized.startsWith(root)) {
                    throw new IOException("Native temporary artifact escaped its owned root");
                }
                Files.deleteIfExists(normalized);
            }
        }
    }
}
