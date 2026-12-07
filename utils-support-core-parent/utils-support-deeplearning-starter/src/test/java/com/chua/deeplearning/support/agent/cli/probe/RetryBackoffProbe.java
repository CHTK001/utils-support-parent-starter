package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.AgentRetryConfig;

/**
 * 验证重试退避的真实计算结果。
 *
 * <p>`retry` 被四个实现声明，退避策略由公共 {@link AgentRetryConfig} 提供。
 * 这里直接断言三种策略的数值曲线，确认「配置的退避」真的会转成「等待多久」——
 * 退避算错不会报错，只会让重试要么打满上游、要么慢到不可用。</p>
 *
 * <p>同时校验封顶：超过 maxDelayMillis 必须被压回，否则指数退避几轮后
 * 会算出几小时的等待。</p>
 *
 * @author CH
 */
public final class RetryBackoffProbe {

    private static int checks;

    public static void main(String[] args) {
        // FIXED：每轮固定 baseDelay
        AgentRetryConfig fixed = AgentRetryConfig.builder()
                .maxRetries(3).baseDelayMillis(100L).maxDelayMillis(10_000L)
                .backoffStrategy(AgentRetryConfig.BackoffStrategy.FIXED).build();
        check(fixed.calculateDelayMillis(0) == 100L, "FIXED 第 0 次 = baseDelay(100)");
        check(fixed.calculateDelayMillis(1) == 100L, "FIXED 第 1 次仍为 100");
        check(fixed.calculateDelayMillis(5) == 100L, "FIXED 不随次数增长");

        // LINEAR：baseDelay * (attempt + 1)
        AgentRetryConfig linear = AgentRetryConfig.builder()
                .maxRetries(3).baseDelayMillis(100L).maxDelayMillis(10_000L)
                .backoffStrategy(AgentRetryConfig.BackoffStrategy.LINEAR).build();
        check(linear.calculateDelayMillis(0) == 100L, "LINEAR 第 0 次 = 100");
        check(linear.calculateDelayMillis(1) == 200L, "LINEAR 第 1 次 = 200（线性递增）");
        check(linear.calculateDelayMillis(2) == 300L, "LINEAR 第 2 次 = 300");

        // EXPONENTIAL：baseDelay * 2^attempt，受 maxDelay 封顶
        AgentRetryConfig exp = AgentRetryConfig.builder()
                .maxRetries(10).baseDelayMillis(100L).maxDelayMillis(1_000L)
                .backoffStrategy(AgentRetryConfig.BackoffStrategy.EXPONENTIAL).build();
        check(exp.calculateDelayMillis(0) == 100L, "EXPONENTIAL 第 0 次 = 100");
        check(exp.calculateDelayMillis(1) == 200L, "EXPONENTIAL 第 1 次 = 200");
        check(exp.calculateDelayMillis(2) == 400L, "EXPONENTIAL 第 2 次 = 400");
        check(exp.calculateDelayMillis(3) == 800L, "EXPONENTIAL 第 3 次 = 800");
        check(exp.calculateDelayMillis(4) == 1_000L,
                "EXPONENTIAL 第 4 次被封顶到 maxDelay(1000)，实际 " + exp.calculateDelayMillis(4));
        check(exp.calculateDelayMillis(100) == 1_000L, "极大次数不会溢出，仍为 maxDelay");

        // 配置默认值：未设置时应有限且非负
        AgentRetryConfig defaults = AgentRetryConfig.builder().maxRetries(0).build();
        check(defaults.getBaseDelayMillis() >= 0, "默认 baseDelay 非负");
        check(defaults.getMaxDelayMillis() >= defaults.getBaseDelayMillis(), "默认 maxDelay 不小于 baseDelay");

        System.out.println("RETRY_BACKOFF_PASS checks=" + checks);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}