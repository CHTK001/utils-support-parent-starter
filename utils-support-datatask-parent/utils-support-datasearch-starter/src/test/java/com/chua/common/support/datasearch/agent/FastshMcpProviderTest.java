package com.chua.common.support.datasearch.agent;

import com.chua.common.support.ai.mcp.McpClient;
import com.chua.common.support.ai.mcp.McpProvider;
import com.chua.common.support.ai.mcp.McpToolCall;
import com.chua.common.support.ai.mcp.McpToolDescriptor;
import com.chua.common.support.ai.mcp.McpToolResult;
import com.chua.common.support.ai.mcp.StdioMcpClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FastshMcpProvider} 的门户测试（挂在 SPI 门户
 * {@code ServiceProvider.of(McpProvider.class)} 上）：
 * 注册可解析、命令拼装、工具目录结构与真实 fastsh 链路（本机装有
 * {@code %LOCALAPPDATA%\fastsh\fastsh.exe} 时真拉起、真握手、真调 {@code run/run_batch/session}）。
 *
 * <p>真实链路段在本机无 fastsh 时以 {@code assumeTrue} 计 skipped，不伪造通过；
 * 解析与拼装建议断言不依赖本机安装状态。</p>
 *
 * @author CH
 */
class FastshMcpProviderTest {

    /**
     * SPI 注册：fastsh 可按名解析且 name() 自洽。
     */
    @Test
    void spiRegistration() {
        McpProvider provider = ServiceProvider.of(McpProvider.class).getExtension("fastsh");
        assertNotNull(provider, "fastsh 应可按 SPI 名解析");
        assertEquals("fastsh", provider.name());
        assertTrue(provider instanceof FastshMcpProvider, "解析到的应是 FastshMcpProvider 实现");
    }

    /**
     * 命令拼装：固定 {@code mcp} 子命令，根目录非空才追加 {@code --root}。
     */
    @Test
    void commandArguments() {
        assertEquals(List.of("mcp"), FastshMcpProvider.commandArguments(null));
        assertEquals(List.of("mcp"), FastshMcpProvider.commandArguments("  "));
        assertEquals(List.of("mcp", "--root", "D:\\repo"),
                FastshMcpProvider.commandArguments(" D:\\repo "));
        List<String> command = FastshMcpProvider.command();
        assertFalse(command.isEmpty(), "command() 不应为空");
        assertEquals("mcp", command.get(1), "第二参应固定为 mcp 子命令");
        assertTrue(String.valueOf(command.get(0)).contains("fastsh"),
                "首元素应指向 fastsh 可执行文件: " + command.get(0));
    }

    /**
     * 工具目录：run/run_batch/session 三件套，run 必填 cmd，session 必填 action 且枚举五动作。
     */
    @Test
    @SuppressWarnings("unchecked")
    void toolDescriptorsShape() {
        List<McpToolDescriptor> tools = FastshMcpProvider.toolDescriptors();
        Map<String, McpToolDescriptor> byName = tools.stream()
                .collect(Collectors.toMap(McpToolDescriptor::getName, tool -> tool));
        assertEquals(Set.of("run", "run_batch", "session"), byName.keySet());
        assertEquals(List.of("cmd"),
                byName.get("run").getInputSchema().get("required"));
        assertEquals(List.of("action"),
                byName.get("session").getInputSchema().get("required"));
        Map<String, Object> sessionProps = (Map<String, Object>) byName.get("session")
                .getInputSchema().get("properties");
        Map<String, Object> actionSchema = (Map<String, Object>) sessionProps.get("action");
        assertEquals(List.of("start", "read", "write", "kill", "list"), actionSchema.get("enum"));
    }

    /**
     * 真实链路：本机装有 fastsh 时经门户客户端拉起、握手、列工具并真实执行 run/run_batch/session。
     */
    @Test
    void liveFastshRoundTrip() {
        Assumptions.assumeTrue(FastshMcpProvider.isInstalled(),
                "本机未安装 fastsh 可执行文件，跳过真实链路段");
        FastshMcpProvider provider = new FastshMcpProvider();
        assertTrue(provider.probe(), "fastsh mcp 握手探测应成功");
        try (McpClient client = provider.create()) {
            assertTrue(client instanceof StdioMcpClient, "create() 应返回真实 stdio 客户端");
            List<McpToolDescriptor> liveTools = client.listTools();
            assertTrue(client.isInitialized(), "真实客户端应已初始化");
            Set<String> names = liveTools.stream()
                    .map(McpToolDescriptor::getName).collect(Collectors.toSet());
            assertEquals(Set.of("run", "run_batch", "session"), names,
                    "真实 tools/list 应为三件套，实得: " + names);

            McpToolResult run = client.callTool(new McpToolCall("run", Map.of("cmd", "echo portal-ok")));
            assertTrue(run.isSuccess(), "run 应成功: " + run.getErrorMessage());
            assertTrue(String.valueOf(run.getContent()).contains("portal-ok"),
                    "run 输出应含回显: " + run.getContent());

            McpToolResult batch = client.callTool(new McpToolCall("run_batch",
                    Map.of("cmds", List.of("echo b1", "echo b2"))));
            assertTrue(batch.isSuccess(), "run_batch 应成功: " + batch.getErrorMessage());
            String batchText = String.valueOf(batch.getContent());
            assertTrue(batchText.contains("b1") && batchText.contains("b2"),
                    "run_batch 输出应含两条回显: " + batchText);

            McpToolResult session = client.callTool(new McpToolCall("session", Map.of("action", "list")));
            assertTrue(session.isSuccess(), "session list 应成功: " + session.getErrorMessage());
        }
    }
}
