package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CLI 预算熔断判定逻辑探针（离线，不启子进程）。
 *
 * <p>直接驱动真实被 {@code execute} 调用的两个静态方法：
 * {@code accumulateUsage} 累计用量、{@code budgetExceeded} 判定越界。</p>
 *
 * <p><b>回归价值</b>：这两个方法一度误用 {@code JsonNode.path(..)}，而项目自带的
 * {@code path(..)} 走 JSONPath 引擎、对普通键名恒返回 MISSING，导致预算永不熔断、
 * 记忆永不回写。本探针第一条断言即可捕获该缺陷（tokens 恒为 0）。</p>
 *
 * <p>事件用项目自带 {@code Json.build()} 构造——{@code Json.parse} 对嵌套对象支持不全。</p>
 *
 * @author CH
 */
public final class CliBudgetLogicProbe {

    private static int checks;

    private CliBudgetLogicProbe() {
    }

    /**
     * 入口。
     *
     * @param args 未使用
     * @throws Exception 探针失败
     */
    public static void main(String[] args) throws Exception {
        Class<?> agent = com.chua.common.support.reflection.ReflectUtils.loadClass("com.chua.deeplearning.support.agent.cli.AbstractCliAgent");

        Method accumulate = agent.getDeclaredMethod("accumulateUsage",
                JsonNode.class, AtomicLong.class, AtomicLong.class);
        accumulate.setAccessible(true);

        Class<?> budgetType = com.chua.common.support.reflection.ReflectUtils.loadClass("com.chua.common.support.ai.agent.AgentBudget");
        Method exceeded = agent.getDeclaredMethod("budgetExceeded",
                budgetType, long.class, long.class, long.class);
        exceeded.setAccessible(true);

        var budget = budgetType.getConstructor(long.class, long.class, long.class,
                long.class, long.class, long.class).newInstance(1000L, 0L, 0L, 2L, 0L, 5000L);

        AtomicLong toolCalls = new AtomicLong();
        AtomicLong tokens = new AtomicLong();
        long started = System.currentTimeMillis();

        // 1) 单个事件累计 500 token（非工具事件）。修复前这里恒为 0。
        var event = Json.build().put("type", "message_delta")
                .startObject("usage").put("input_tokens", 250).put("output_tokens", 250)
                .end().end();
        accumulate.invoke(null, event, toolCalls, tokens);
        check(tokens.get() == 500L, "累计 500 token（实际 " + tokens.get() + "）");
        check(toolCalls.get() == 0L, "普通事件不计工具调用");
        check(exceeded.invoke(null, budget, started, toolCalls.get(), tokens.get()) == null,
                "500/1000 token 未越界");

        // 2) 再累计 -> 1000，仍未越界（阈值是 >）
        accumulate.invoke(null, event, toolCalls, tokens);
        check(tokens.get() == 1000L, "累计 1000 token");
        check(exceeded.invoke(null, budget, started, toolCalls.get(), tokens.get()) == null,
                "恰好等于上限不判越界");

        // 3) 第三次 -> 1500，越界
        accumulate.invoke(null, event, toolCalls, tokens);
        Object reason = exceeded.invoke(null, budget, started, toolCalls.get(), tokens.get());
        check(tokens.get() == 1500L, "累计 1500 token");
        check(reason != null && String.valueOf(reason).contains("Token"),
                "超 Token 上限时返回 Token 原因（实际：" + reason + "）");

        // 4) 工具调用越界
        AtomicLong calls = new AtomicLong();
        AtomicLong tok = new AtomicLong();
        var toolEvent = Json.build().put("type", "tool_use").end();
        accumulate.invoke(null, toolEvent, calls, tok);
        accumulate.invoke(null, toolEvent, calls, tok);
        check(calls.get() == 2L, "tool_use 事件计数 2");
        check(exceeded.invoke(null, budget, started, calls.get(), 0L) == null,
                "恰好 2 次工具调用不越界");
        accumulate.invoke(null, toolEvent, calls, tok);
        Object toolReason = exceeded.invoke(null, budget, started, calls.get(), 0L);
        check(toolReason != null && String.valueOf(toolReason).contains("工具调用"),
                "超工具调用上限时返回工具原因（实际：" + toolReason + "）");

        // 5) 耗时越界
        Object timeReason = exceeded.invoke(null, budget,
                System.currentTimeMillis() - 9999L, 0L, 0L);
        check(timeReason != null && String.valueOf(timeReason).contains("耗时"),
                "超时上限时返回耗时原因（实际：" + timeReason + "）");

        // 6) 全不限的预算永不越界
        var unlimited = budgetType.getMethod("unlimited").invoke(null);
        check(exceeded.invoke(null, unlimited, 0L, 999L, 999999L) == null,
                "不限预算不产生任何熔断");

        System.out.println("CLI_BUDGET_LOGIC_PASS checks=" + checks);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}