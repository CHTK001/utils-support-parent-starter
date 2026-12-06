package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentBudget;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.memory.InMemoryMemoryStore;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.memory.MemoryEntry;
import com.chua.deeplearning.support.agent.cli.FakeCliAgent;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * CLI 适配器端到端探针：**真的启动子进程**跑通完整执行路径。
 *
 * <p>用解释器 + 假 CLI 脚本模拟原生运行时（输出 Claude Code 的 stream-json），
 * 验证下列行为在真实链路上生效，而不只是「配置能设」：</p>
 * <ul>
 *   <li>预算熔断：token 超限时本轮被中止并报预算原因</li>
 *   <li>记忆注入：命中记忆时子进程收到的提示词含记忆段</li>
 *   <li>记忆回写：轮次结束后存储里能取回本轮问答</li>
 *   <li>系统提示约束：规划/工具轮数写进 system prompt</li>
 *   <li>正常轮次：拿到子进程输出</li>
 * </ul>
 *
 * <p>运行前需提供：{@code -Dprobe.interpreter=<python.exe>}、
 * {@code -Dprobe.script=<fake-cli.py>}、
 * {@code -Ddeeplearning.cli.fake-cli.bin=<python.exe>}（第二个属性让
 * {@code CliModelRunner.probe} 定位到可执行文件）。本机无 python 时跳过。</p>
 *
 * @author CH
 */
public final class CliProcessE2EProbe {

    private static int checks;
    private static Path interpreter;
    private static Path script;

    private CliProcessE2EProbe() {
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
        interpreter = Path.of(python);
        script = Path.of(scriptPath);

        Path workspace = Files.createTempDirectory("cli-proc-ws");
        try {
            budgetCutoff(workspace);
            memoryInjection(workspace);
            memoryWriteBack(workspace);
            systemPromptDelivery(workspace);
            successfulRun(workspace);
        } finally {
            deleteTree(workspace);
        }
        System.out.println("CLI_PROCESS_E2E_PASS checks=" + checks);
    }

    /** 预算熔断：maxTotalTokens=1000，子进程吐 10000 token。 */
    private static void budgetCutoff(Path workspace) {
        Agent agent = newFakeAgent();
        try {
            agent.workspace(workspace.toString());
            agent.budget(new AgentBudget(1000, 0, 0, 0, 0, 0));
            String error = null;
            try {
                agent.run("MODE=budget");
            } catch (RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            check(error != null, "超预算时本轮被中止");
            check(error != null && error.contains("预算上限"),
                    "中止原因是预算（实际：" + error + "）");
        } finally {
            agent.close();
        }
    }

    /** 记忆注入：命中的记忆必须出现在子进程实际收到的提示词里。 */
    private static void memoryInjection(Path workspace) {
        Agent agent = newFakeAgent();
        try {
            agent.workspace(workspace.toString());
            agent.memoryConfig(MemoryConfig.builder().store(store()).build());
            var manager = agent.getMemoryManager();
            manager.save(MemoryEntry.builder().id("m1").content("偏好：先给结论").build());

            String output = agent.run("偏好").getOutput();
            check(output != null && output.contains("【相关长期记忆】"),
                    "子进程收到的提示词含记忆段");
            check(output != null && output.contains("偏好：先给结论"),
                    "记忆正文透传到子进程");
        } finally {
            agent.close();
        }
    }

    /** 记忆回写：轮次结束后存储里应有一条含本轮问答的记录。 */
    private static void memoryWriteBack(Path workspace) {
        Agent agent = newFakeAgent();
        try {
            agent.workspace(workspace.toString());
            agent.memoryConfig(MemoryConfig.builder().store(store()).build());
            var manager = agent.getMemoryManager();
            int before = manager.count();
            agent.run("回写测试");
            check(manager.count() == before + 1,
                    "轮次结束后回写一条记忆（" + before + " -> " + manager.count() + "）");
            var found = manager.search("回写测试", 5);
            check(!found.isEmpty() && found.get(0).content().contains("用户:"),
                    "回写正文含用户输入");
        } finally {
            agent.close();
        }
    }

    /** 系统提示约束：规划/工具轮数必须真的进入系统提示语。 */
    private static void systemPromptDelivery(Path workspace) {
        Agent agent = newFakeAgent();
        try {
            agent.workspace(workspace.toString());
            agent.plan(true);
            agent.planMaxTask(4);
            agent.maxToolIterations(6);
            String output = agent.run("看提示").getOutput();
            String prompt = agent.getSystemPrompt();
            check(prompt != null && prompt.contains("最多拆分为 4 个子任务"),
                    "规划上限进入系统提示语");
            check(prompt != null && prompt.contains("工具调用最多 6 轮"),
                    "工具轮数进入系统提示语");
            check(output != null && output.contains("PROMPT<<"),
                    "子进程正常回显输入（证明真实进程已跑通）");
        } finally {
            agent.close();
        }
    }

    /** 正常一轮：能拿到子进程输出。 */
    private static void successfulRun(Path workspace) {
        Agent agent = newFakeAgent();
        try {
            agent.workspace(workspace.toString());
            String output = agent.run("MODE=tokens").getOutput();
            check(output != null && output.contains("TOKENS-OK"),
                    "正常轮次拿到子进程输出（实际：" + snippet(output) + "）");
        } finally {
            agent.close();
        }
    }

    private static Agent newFakeAgent() {
        FakeCliAgent agent = new FakeCliAgent(interpreter, script);
        // 适配器需要显式渠道取模型名/凭据；不会真的调用这个客户端。
        agent.chatClient(ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model("stub-model")
                .baseUrl("http://127.0.0.1:1/v1").appKey("stub-key").build()));
        return agent;
    }

    private static InMemoryMemoryStore store() {
        return new InMemoryMemoryStore(
                MemoryConfig.builder().maxContentLength(Integer.MAX_VALUE).build());
    }

    private static String snippet(String text) {
        if (text == null) {
            return "null";
        }
        String flat = text.replace("\n", " ").trim();
        return flat.length() > 160 ? flat.substring(0, 160) + "..." : flat;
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

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}