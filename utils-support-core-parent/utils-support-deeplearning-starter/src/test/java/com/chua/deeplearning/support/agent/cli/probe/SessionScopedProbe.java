package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.deeplearning.support.agent.cli.RecordingCliAgent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 会话连续性探针：验证 {@code sessionScoped} 适配器与 CLI 适配器的
 * 「多轮新建实例仍能延续原生会话」契约。
 *
 * <p>走真实执行路径（真子进程 + 真 stdout 解析），判据是
 * {@link RecordingCliAgent} 记录到的 {@code nativeSession}：</p>
 * <ul>
 *   <li>同 businessSession + 共享 stateProvider → 第二轮 resume 第一轮写入的 UUID；</li>
 *   <li>换 businessSession / 换 provider / 换 workspace / 不共享 stateProvider
 *       → 命名空间变化，第二轮一律拿到 {@code null}（新会话）；</li>
 *   <li>空 businessSession → {@link AgentBackedChatClient#sessionScoped} 前置拒绝。</li>
 * </ul>
 *
 * <p>运行前需提供：{@code -Dprobe.interpreter=<python.exe>}、
 * {@code -Dprobe.script=<fake-cli.py>}。缺 python 时跳过。</p>
 *
 * @author CH
 */
public final class SessionScopedProbe {

    private static int checks;

    private SessionScopedProbe() {
    }

    /**
     * 入口。
     *
     * @param args 未使用
     * @throws Exception 探针失败
     */
    public static void main(String[] args) throws Exception {
        String python = System.getProperty("probe.interpreter");
        String scriptPath = System.getProperty("probe.script");
        if (python == null || scriptPath == null
                || !Files.isRegularFile(Path.of(python)) || !Files.isRegularFile(Path.of(scriptPath))) {
            System.out.println("==== SKIP 未提供 -Dprobe.interpreter / -Dprobe.script 或文件不存在");
            return;
        }
        Path interpreter = Path.of(python);
        Path script = Path.of(scriptPath);
        Path workspace = Files.createTempDirectory("session-scoped-ws");
        Path stateBase = Files.createTempDirectory("session-scoped-state");
        try {
            sharedProviderResumesSameSession(interpreter, script, workspace, stateBase);
            newBusinessSessionStartsFresh(interpreter, script, workspace, stateBase);
            newProviderStartsFresh(interpreter, script, workspace, stateBase);
            originalSessionStillResumes(interpreter, script, workspace, stateBase);
            noBusinessSessionNeverResumes(interpreter, script, workspace, stateBase);
            separateStateProviderNeverResumes(interpreter, script, workspace, stateBase);
            newWorkspaceStartsFresh(interpreter, script, workspace, stateBase);
            adapterResumesAcrossTurns(interpreter, script, workspace, stateBase);
            adapterNewBusinessSessionStartsFresh(interpreter, script, workspace, stateBase);
            blankBusinessSessionRejectedUpfront();
        } finally {
            deleteTree(workspace);
            deleteTree(stateBase);
        }
        System.out.println("SESSION_SCOPED_PASS checks=" + checks);
    }

    /** 同 businessSession + 共享 provider：第一轮 null，第二轮 resume 第一轮 UUID。 */
    private static void sharedProviderResumesSameSession(Path interpreter, Path script, Path workspace,
                                                         Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent first = newAgent(interpreter, script, workspace);
        RecordingCliAgent second = newAgent(interpreter, script, workspace);
        AgentRuntimeStateProvider shared = provider(stateBase);
        try {
            first.sessionId("business-A").runtimeStateProvider(shared);
            first.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(0) == null,
                    "首轮 command 收到 null（新会话）");

            second.sessionId("business-A").runtimeStateProvider(shared);
            second.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(1) != null
                            && RecordingCliAgent.recordedSessions().get(1)
                            .equals("11111111-2222-3333-4444-555555555555"),
                    "第二轮 resume 第一轮写入的会话 UUID（实际："
                            + RecordingCliAgent.recordedSessions().get(1) + "）");
        } finally {
            first.close();
            second.close();
        }
    }

    /** 同实例两轮：第一轮 business-A，第二轮换 business-B，第二轮必须新会话。 */
    private static void newBusinessSessionStartsFresh(Path interpreter, Path script, Path workspace,
                                                      Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(interpreter, script, workspace);
        AgentRuntimeStateProvider shared = provider(stateBase);
        try {
            agent.sessionId("business-A").runtimeStateProvider(shared);
            agent.run("MODE=tokens");
            agent.sessionId("business-B");
            agent.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(1) == null,
                    "换 businessSession 后第二轮是新会话（null）");
        } finally {
            agent.close();
        }
    }

    /** 换 provider：provider 参与命名空间，第二轮拿到 null。 */
    private static void newProviderStartsFresh(Path interpreter, Path script, Path workspace,
                                               Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent providerA = newAgent(interpreter, script, workspace);
        RecordingCliAgent providerB = newAgent(interpreter, script, workspace);
        try {
            providerA.sessionId("business-A").runtimeStateProvider(provider(stateBase));
            providerA.run("MODE=tokens");
            providerB.sessionId("business-A").runtimeStateProvider(provider(stateBase));
            providerB.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(1) == null,
                    "换 provider 后第二轮是新会话（null）");
        } finally {
            providerA.close();
            providerB.close();
        }
    }

    /** 原 businessSession 不受其它变化影响，仍能 resume。 */
    private static void originalSessionStillResumes(Path interpreter, Path script, Path workspace,
                                                    Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent first = newAgent(interpreter, script, workspace);
        RecordingCliAgent third = newAgent(interpreter, script, workspace);
        AgentRuntimeStateProvider shared = provider(stateBase);
        try {
            first.sessionId("business-A").runtimeStateProvider(shared);
            first.run("MODE=tokens");
            third.sessionId("business-A").runtimeStateProvider(shared);
            third.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(1) != null,
                    "原 businessSession 未被其它变化污染，仍 resume");
        } finally {
            first.close();
            third.close();
        }
    }

    /** 无 businessSession：每轮随机命名空间，第二轮拿到 null。 */
    private static void noBusinessSessionNeverResumes(Path interpreter, Path script, Path workspace,
                                                      Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(interpreter, script, workspace);
        try {
            agent.runtimeStateProvider(provider(stateBase));
            agent.run("MODE=tokens");
            agent.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(0) == null
                            && RecordingCliAgent.recordedSessions().get(1) == null,
                    "无 businessSession 时每轮都是新会话（两次 null）");
        } finally {
            agent.close();
        }
    }

    /** 同 businessSession 但 stateProvider 不共享：租约目录不同，第二轮拿不到 UUID。 */
    private static void separateStateProviderNeverResumes(Path interpreter, Path script, Path workspace,
                                                          Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(interpreter, script, workspace);
        try {
            agent.sessionId("business-A").runtimeStateProvider(provider(stateBase));
            agent.run("MODE=tokens");
            agent.runtimeStateProvider(provider(stateBase)).sessionId("business-A");
            agent.run("MODE=tokens");
            check(RecordingCliAgent.recordedSessions().get(1) == null,
                    "每轮换新 stateProvider 时第二轮是新会话（null）");
        } finally {
            agent.close();
        }
    }

    /** 换 workspace：workspace 参与命名空间，第二轮拿到 null。 */
    private static void newWorkspaceStartsFresh(Path interpreter, Path script, Path workspace,
                                                Path stateBase) throws Exception {
        RecordingCliAgent.reset();
        Path other = Files.createTempDirectory("session-scoped-ws2");
        try {
            RecordingCliAgent first = newAgent(interpreter, script, workspace);
            RecordingCliAgent second = newAgent(interpreter, script, other);
            AgentRuntimeStateProvider shared = provider(stateBase);
            try {
                first.sessionId("business-A").runtimeStateProvider(shared);
                first.run("MODE=tokens");
                second.sessionId("business-A").runtimeStateProvider(shared);
                second.run("MODE=tokens");
                check(RecordingCliAgent.recordedSessions().get(1) == null,
                        "换 workspace 后第二轮是新会话（null）");
            } finally {
                first.close();
                second.close();
            }
        } finally {
            deleteTree(other);
        }
    }

    /** sessionScoped 适配器端到端：两轮 chatSync，第二轮 resume 第一轮 UUID。 */
    private static void adapterResumesAcrossTurns(Path interpreter, Path script, Path workspace,
                                                  Path stateBase) {
        RecordingCliAgent.reset();
        AgentRuntimeStateProvider shared = provider(stateBase);
        AgentBackedChatClient client = AgentBackedChatClient.sessionScoped(
                () -> newAgent(interpreter, script, workspace), shared, "business-A", "stub-model");
        client.chatSync("MODE=tokens");
        check(RecordingCliAgent.recordedSessions().get(0) == null,
                "适配器首轮 command 收到 null");
        client.chatSync("MODE=tokens");
        check(RecordingCliAgent.recordedSessions().get(1) != null
                        && RecordingCliAgent.recordedSessions().get(1)
                        .equals("11111111-2222-3333-4444-555555555555"),
                "适配器第二轮 resume 第一轮写入的会话 UUID（实际："
                        + RecordingCliAgent.recordedSessions().get(1) + "）");
    }

    /** sessionScoped 适配器换 businessSession：第二轮是新会话。 */
    private static void adapterNewBusinessSessionStartsFresh(Path interpreter, Path script, Path workspace,
                                                            Path stateBase) {
        RecordingCliAgent.reset();
        AgentBackedChatClient client = AgentBackedChatClient.sessionScoped(
                () -> newAgent(interpreter, script, workspace), provider(stateBase),
                "business-B", "stub-model");
        client.chatSync("MODE=tokens");
        check(RecordingCliAgent.recordedSessions().get(0) == null,
                "适配器换 businessSession 首轮是新会话（null）");
        client.chatSync("MODE=tokens");
        check(RecordingCliAgent.recordedSessions().get(1) != null
                        && RecordingCliAgent.recordedSessions().get(1)
                        .equals("11111111-2222-3333-4444-555555555555"),
                "适配器 business-B 第二轮 resume 自己的会话 UUID（实际："
                        + RecordingCliAgent.recordedSessions().get(1) + "）");
    }

    /** 空 businessSession：sessionScoped 前置拒绝，不进入执行。 */
    private static void blankBusinessSessionRejectedUpfront() {
        try {
            AgentBackedChatClient.sessionScoped(
                    () -> null, provider(Path.of(".")), "  ", "stub-model");
            check(false, "空 businessSession 应当被前置拒绝");
        } catch (IllegalArgumentException e) {
            check(e.getMessage() != null && e.getMessage().contains("businessSession"),
                    "空 businessSession 前置拒绝（实际：" + e.getMessage() + "）");
        }
    }

    /**
     * 构造一个已配好渠道的假 CLI Agent。
     *
     * @param interpreter 解释器
     * @param script      脚本
     * @param workspace   工作区
     * @return 未设会话的新 Agent
     */
    private static RecordingCliAgent newAgent(Path interpreter, Path script, Path workspace) {
        RecordingCliAgent agent = new RecordingCliAgent(interpreter, script);
        agent.workspace(workspace.toString());
        // 适配器需要显式渠道取模型名/凭据；不会真的调用这个客户端。
        agent.chatClient(ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model("stub-model")
                .baseUrl("http://127.0.0.1:1/v1").appKey("stub-key").build()));
        return agent;
    }

    /**
     * 探针自带的进程内状态 provider：namespace → 原生会话 UUID。
     *
     * @param base 状态根目录（每 namespace 一个子目录）
     * @return 共享 provider
     */
    private static AgentRuntimeStateProvider provider(Path base) {
        Map<String, String> sessions = new HashMap<>();
        return new AgentRuntimeStateProvider() {
            @Override
            public State open(String namespace) {
                try {
                    Path dir = base.resolve(namespace);
                    Files.createDirectories(dir);
                    String saved = sessions.get(namespace);
                    return new State() {
                        @Override
                        public Path directory() {
                            return dir;
                        }

                        @Override
                        public String loadSessionId() {
                            return saved;
                        }

                        @Override
                        public void saveSessionId(String sessionId) {
                            sessions.put(namespace, AgentRuntimeStateProvider.requireSessionId(sessionId));
                        }
                    };
                } catch (Exception e) {
                    throw new IllegalStateException("探针状态目录不可用", e);
                }
            }
        };
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 临时目录清理失败不影响结论
                }
            });
        } catch (Exception ignored) {
            // 同上
        }
    }
}
