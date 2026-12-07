package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentShellTool;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.spi.ServiceProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 验证 langchain4j 的 shell 工具按「最严格策略」落地。
 *
 * <p>这是新增的攻击面，每条约束都必须有断言，不能只看「工具挂上了」：</p>
 * <ol>
 *   <li>默认禁用——未显式开启时工具不在工具表里；</li>
 *   <li>显式开启——{@code shellTool(true)} 后才出现；</li>
 *   <li>限工作目录——{@code cd ..} 之类越界写法被拒；</li>
 *   <li>高危拒绝——{@code rm -rf} 之类危险级命令不进入执行器；</li>
 *   <li>正常命令可执行——确认闸门不是「一律拒绝」；</li>
 *   <li>输出可读——返回 exitCode 与 stdout/stderr。</li>
 * </ol>
 *
 * @author CH
 */
public final class LangChain4jShellProbe {

    private static int checks;

    public static void main(String[] args) throws Exception {
        Path workspace = Files.createTempDirectory("lc-shell-ws");
        try {
            // 0) 工具工厂本身的参数校验
            boolean rejectedBlank = false;
            try {
                AgentShellTool.create("", 1000L);
            } catch (IllegalArgumentException e) {
                rejectedBlank = true;
            }
            check(rejectedBlank, "工作目录为空时拒绝创建工具");
            boolean rejectedMissing = false;
            try {
                AgentShellTool.create(workspace.resolve("nope").toString(), 1000L);
            } catch (IllegalArgumentException e) {
                rejectedMissing = true;
            }
            check(rejectedMissing, "工作目录不存在时拒绝创建工具");

            // 1) 默认禁用：未开启时工具表里没有 shell
            Agent agent = ServiceProvider.of(Agent.class).getExtension("langchain4j");
            if (agent == null) {
                throw new AssertionError("langchain4j 不在 SPI 索引");
            }
            agent.workspace(workspace.toString());
            Map<String, AgentTool> before = tools(agent);
            check(!before.containsKey(AgentShellTool.NAME), "默认不装配 shell 工具");

            // 2) 显式开启后才出现
            agent.shellTool(true);
            Map<String, AgentTool> after = tools(agent);
            check(after.containsKey(AgentShellTool.NAME), "shellTool(true) 后装配 shell 工具");
            check(after.get(AgentShellTool.NAME) != null, "取到的 shell 工具非空");

            AgentTool shell = after.get(AgentShellTool.NAME);

            // 3) 高危拒绝：rm -rf 不应被执行
            String denied = String.valueOf(shell.getExecutor().execute(Map.of("command", "rm -rf " + workspace)));
            check(denied.startsWith("DENIED"), "rm -rf 被拒绝（实际=" + head(denied) + "）");

            // 4) 越界拒绝：cd ..
            String escaped = String.valueOf(shell.getExecutor().execute(Map.of("command", "cd ..")));
            check(escaped.startsWith("DENIED"), "cd .. 被拒绝（实际=" + head(escaped) + "）");

            // 5) 空参数拒绝
            String empty = String.valueOf(shell.getExecutor().execute(Map.of()));
            check(empty.startsWith("ERROR"), "缺少 command 被拒（实际=" + head(empty) + "）");

            // 6) 正常命令可执行（证明不是一律拒绝）
            String ok = String.valueOf(shell.getExecutor().execute(Map.of("command",
                    "echo shell-probe-ok")));
            check(ok.contains("exitCode: 0"), "正常命令返回 exitCode 0（实际=" + head(ok) + "）");
            check(ok.contains("shell-probe-ok"), "正常命令的 stdout 可见");

            // 7) 关闭后工具消失（回到默认禁用）
            agent.shellTool(false);
            Map<String, AgentTool> off = tools(agent);
            check(!off.containsKey(AgentShellTool.NAME), "shellTool(false) 后工具被移除");

            agent.close();
        } finally {
            deleteTree(workspace);
        }
        System.out.println("LANGCHAIN4J_SHELL_PASS checks=" + checks);
    }

    /**
     * 反射取工具表，避免依赖公开方法（该方法是私有的）。
     *
     * @param agent Agent 实例
     * @return 工具名到工具的映射
     */
    @SuppressWarnings("unchecked")
    private static Map<String, AgentTool> tools(Agent agent) throws Exception {
        Method m = agent.getClass().getDeclaredMethod("effectiveLocalTools");
        m.setAccessible(true);
        return (Map<String, AgentTool>) m.invoke(agent);
    }

    private static String head(String text) {
        if (text == null) {
            return "null";
        }
        String one = text.replace('\n', ' ').trim();
        return one.length() > 70 ? one.substring(0, 70) + "..." : one;
    }

    private static void deleteTree(Path root) {
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 清理失败不影响结论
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