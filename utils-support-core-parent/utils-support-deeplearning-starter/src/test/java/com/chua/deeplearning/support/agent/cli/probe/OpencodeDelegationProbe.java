package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.spi.ServiceProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 验证 opencode-server 的 AUTO / ROUTER 是否真的落到原生配置。
 *
 * <p>本探针为纠正一次误判而写：静态搜 `AgentMode.AUTO` 字面量会得出「opencode 未实现
 * AUTO/ROUTER」的错误结论，实际它把子 Agent 写成 opencode.json 里的 AgentSpec、
 * 由原生 task 工具委派。这里直接读 `projectConfig(..)` 的产出验证。</p>
 *
 * @author CH
 */
public final class OpencodeDelegationProbe {

    private static int checks;

    public static void main(String[] args) throws Exception {
        Agent agent = ServiceProvider.of(Agent.class).getExtension("opencode-server");
        if (agent == null) {
            throw new AssertionError("opencode-server 不在 SPI 索引");
        }
        Object nativeAgent = agent;

        // 绑定主客户端与两个子 Agent（子 Agent 需各自 ChatClient 才会进 AgentSpec）
        set(nativeAgent, "chatClient", ChatClient.class, stubClient("primary"));
        Method chatClientOfAgent = nativeAgent.getClass()
                .getMethod("chatClient", String.class, ChatClient.class);
        chatClientOfAgent.invoke(nativeAgent, "researcher", stubClient("researcher"));
        chatClientOfAgent.invoke(nativeAgent, "writer", stubClient("writer"));

        Method subAgent = nativeAgent.getClass().getMethod("subAgent", AgentDefinition.class);
        subAgent.invoke(nativeAgent, AgentDefinition.builder().id("researcher").name("researcher").build());
        subAgent.invoke(nativeAgent, AgentDefinition.builder().id("writer").name("writer").build());

        Method mode = nativeAgent.getClass().getMethod("mode", AgentMode.class);
        mode.invoke(nativeAgent, AgentMode.ROUTER);

        // 委派开关：开着才允许原生 task 工具
        Method delegation = nativeAgent.getClass().getMethod("delegation", boolean.class);
        delegation.invoke(nativeAgent, true);

        Path workspace = Files.createTempDirectory("oc-delegation");
        try {
            Method projectConfig = nativeAgent.getClass()
                    .getDeclaredMethod("projectConfig", Path.class, java.util.List.class);
            projectConfig.setAccessible(true);
            String json = String.valueOf(projectConfig.invoke(nativeAgent, workspace, java.util.List.of()));

            check(json != null && !json.isBlank(), "projectConfig 产出非空配置");
            check(json.contains("\"researcher\""), "配置含子 Agent researcher");
            check(json.contains("\"writer\""), "配置含子 Agent writer");
            // 委派开启时不应禁用 task 工具（禁用会写 "task": false）
            check(!json.contains("\"task\":false") && !json.contains("\"task\": false"),
                    "委派开启时不写 task=false");
        } finally {
            deleteTree(workspace);
            agent.close();
        }

        System.out.println("OPENCODE_DELEGATION_PASS checks=" + checks);
    }

    private static ChatClient stubClient(String name) {
        return ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model("stub-" + name)
                .baseUrl("http://127.0.0.1:1/v1").appKey("stub-key").build());
    }

    private static void set(Object target, String field, Class<?> type, Object value) throws Exception {
        Field f = findField(target.getClass(), field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // 继续向上找
            }
        }
        throw new NoSuchFieldException(name);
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