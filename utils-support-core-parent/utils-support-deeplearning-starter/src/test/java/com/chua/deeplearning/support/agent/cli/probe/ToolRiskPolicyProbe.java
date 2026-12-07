package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.ToolRiskPolicy;

/**
 * 验证工具风险分级的真实行为。
 *
 * <p>`decision-risk` 被三家实现声明，其判定内核是公共的 {@link ToolRiskPolicy}。
 * 分级错了后果是实质性的：读操作被判成高危会让正常流程处处要确认；
 * 危险操作被判成低危则是安全事故。而分级函数本身不抛异常、不打日志，
 * 错了外部完全看不出来，所以必须直接断言判定结果。</p>
 *
 * @author CH
 */
public final class ToolRiskPolicyProbe {

    private static int checks;

    public static void main(String[] args) {
        // 只读类 → 低危，不需要确认
        String read = ToolRiskPolicy.classify("read_file", "path=/tmp/a.txt");
        check("LOW".equalsIgnoreCase(read) || "low".equalsIgnoreCase(read),
                "只读操作判为低危（实际=" + read + "）");
        check(!ToolRiskPolicy.requiresConfirmation(read), "低危无需人工确认");
        check(!ToolRiskPolicy.isDangerous(read), "低危不是危险级");

        // 普通写 → 中危，需要确认
        String write = ToolRiskPolicy.classify("write_file", "path=/tmp/a.txt");
        check("MEDIUM".equalsIgnoreCase(write) || "medium".equalsIgnoreCase(write),
                "普通写入判为中危（实际=" + write + "）");
        check(ToolRiskPolicy.requiresConfirmation(write), "中危需要人工确认");

        // shell + 破坏性资源 → 危险级
        String shellSafe = ToolRiskPolicy.classify("execute_shell", "ls -la");
        check("HIGH".equalsIgnoreCase(shellSafe) || "high".equalsIgnoreCase(shellSafe),
                "普通 shell 判为高危（实际=" + shellSafe + "）");

        String rm = ToolRiskPolicy.classify("execute_shell", "rm -rf /tmp/data");
        check("DANGEROUS".equalsIgnoreCase(rm) || "dangerous".equalsIgnoreCase(rm),
                "shell 含 rm -rf 判为危险级（实际=" + rm + "）");
        check(ToolRiskPolicy.isDangerous(rm), "危险级被识别为 dangerous");

        // 删除/安装类 → 高危及以上
        String delete = ToolRiskPolicy.classify("delete_file", "path=/tmp/a.txt");
        check("HIGH".equalsIgnoreCase(delete) || "DANGEROUS".equalsIgnoreCase(delete)
                        || "high".equalsIgnoreCase(delete) || "dangerous".equalsIgnoreCase(delete),
                "删除操作至少高危（实际=" + delete + "）");
        check(ToolRiskPolicy.requiresConfirmation(delete), "删除操作需要确认");

        // 未知操作 → 保守按中危（不能默认放行）
        String unknown = ToolRiskPolicy.classify("some_unknown_tool", "");
        check(ToolRiskPolicy.requiresConfirmation(unknown),
                "未知操作默认需要确认（实际=" + unknown + "）");

        // 空输入不崩
        String empty = ToolRiskPolicy.classify(null, null);
        check(empty != null && !empty.isBlank(), "空输入返回有效等级而不是 null/空");

        System.out.println("TOOL_RISK_POLICY_PASS checks=" + checks);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}