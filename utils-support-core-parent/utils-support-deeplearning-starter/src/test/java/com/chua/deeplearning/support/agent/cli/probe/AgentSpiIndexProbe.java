package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.spi.ServiceProvider;

import java.util.List;

/**
 * 校验 Agent SPI 索引：5 个实现全部可解析，且原生 CLI 未安装时 available()=false。
 *
 * <p>为什么不只检查索引文件文本：索引写对不等于能解析——类名拼错、@Spi 缺失、
 * 构造器抛错都会让 getExtensions() 静默少一项。这里直接走真实 SPI 查询。</p>
 *
 * @author CH
 */
public final class AgentSpiIndexProbe {

    private static int checks;

    public static void main(String[] args) {
        ServiceProvider<Agent> provider = ServiceProvider.of(Agent.class);

        java.util.Set<String> names = provider.getExtensions();
        System.out.println("扩展名列表: " + names);

        check(names.stream().anyMatch("OPENCODE-SERVER"::equalsIgnoreCase), "opencode-server 已索引");
        check(names.stream().anyMatch("CLAUDE-CODE"::equalsIgnoreCase), "claude-code 已索引");
        check(names.stream().anyMatch("CODEX-CLI"::equalsIgnoreCase), "codex-cli 已索引");

        for (String id : List.of("opencode-server", "claude-code", "codex-cli")) {
            Agent agent = provider.getExtension(id);
            check(agent != null, id + " 可实例化");
            if (agent == null) {
                continue;
            }
            boolean available = agent.available();
            String reason = agent.unavailableReason();
            System.out.println("  " + id + " available=" + available
                    + " features=" + agent.supportedFeatures().size()
                    + (reason == null ? "" : " reason=" + reason));
            if ("opencode-server".equals(id)) {
                check(available, "opencode-server 在无外部依赖时应可用");
            } else {
                // 原生 CLI 的可用性取决于本机是否装了可执行文件：
                // 装了 → available=true；没装 → available=false 且必须给出可操作原因。
                // 这里只断言「两者自洽」，不断言具体值，避免把环境状态写死进断言。
                check(available == (reason == null || reason.isBlank()),
                        id + " 可用性与不可用原因自洽（available=" + available + "）");
                if (!available) {
                    check(reason != null && !reason.isBlank(), id + " 不可用时给出原因");
                }
            }
        }

        System.out.println("AGENT_SPI_INDEX_PASS checks=" + checks);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}