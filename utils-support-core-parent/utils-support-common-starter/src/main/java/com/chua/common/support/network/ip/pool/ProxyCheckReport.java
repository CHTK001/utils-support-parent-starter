package com.chua.common.support.network.ip.pool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 一次代理校验的完整报告：逐条结果 + 汇总统计 + 校验口径。
 *
 * <p>供手动校验（调用方主动触发并查看过程）与自动校验（采集器定时执行后记录日志）共用同一份结构。</p>
 *
 * @param probeUrl   本次使用的校验地址
 * @param checks     逐条校验结果（与候选顺序一致）
 * @param totalMillis 整批耗时（毫秒）
 * @author CH
 * @since 4.0.0.51
 */
public record ProxyCheckReport(String probeUrl, List<ProxyCheck> checks, long totalMillis) {

    /**
     * 紧凑构造器：集合防御性拷贝。
     */
    public ProxyCheckReport {
        checks = checks == null ? List.of() : List.copyOf(checks);
    }

    /**
     * 构造报告。
     *
     * @param probeUrl    校验地址
     * @param checks      逐条结果
     * @param totalMillis 整批耗时
     * @return 报告
     */
    public static ProxyCheckReport of(String probeUrl, List<ProxyCheck> checks, long totalMillis) {
        return new ProxyCheckReport(probeUrl, checks, totalMillis);
    }

    /**
     * 候选总数。
     *
     * @return 总数
     */
    public int total() {
        return checks.size();
    }

    /**
     * 可用条数。
     *
     * @return 可用数
     */
    public int usableCount() {
        return (int) checks.stream().filter(ProxyCheck::usable).count();
    }

    /**
     * 不可用条数。
     *
     * @return 不可用数
     */
    public int failedCount() {
        return total() - usableCount();
    }

    /**
     * 可用率（0~1）。
     *
     * @return 可用率，无候选时为 0
     */
    public double usableRate() {
        return total() == 0 ? 0.0d : (double) usableCount() / total();
    }

    /**
     * 通过校验的条目。
     *
     * @return 可用条目
     */
    public List<IpEntry> usableEntries() {
        List<IpEntry> result = new ArrayList<>();
        for (ProxyCheck check : checks) {
            if (check.usable()) {
                result.add(check.entry());
            }
        }
        return result;
    }

    /**
     * 失败原因分布（原因 → 条数），用于展示「为什么这些 IP 被淘汰」。
     *
     * @return 原因分布
     */
    public Map<String, Long> failureReasons() {
        return checks.stream()
                .filter(c -> !c.usable())
                .collect(Collectors.groupingBy(ProxyCheck::reason, Collectors.counting()));
    }

    /**
     * 报告是否有效：校验地址非空、逐条结果全部自检通过、且条目数一致。
     *
     * @return true 表示报告可用于决策
     */
    public boolean valid() {
        if (probeUrl == null || probeUrl.isBlank() || totalMillis < 0) {
            return false;
        }
        for (ProxyCheck check : checks) {
            if (check == null || !check.valid()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 是否可用（语义同 {@link #valid()}）。
     *
     * @return true 表示报告有效
     */
    public boolean isValid() {
        return valid();
    }

    /**
     * 无效条目清单（报告本身有问题或条目自检失败时可用于定位）。
     *
     * @return 未通过自检的条目
     */
    public List<ProxyCheck> invalidChecks() {
        return checks.stream().filter(c -> c == null || !c.valid()).toList();
    }

    /**
     * 一句话汇总，供日志与接口直接返回。
     *
     * @return 汇总文本
     */
    public String summary() {
        return String.format("校验地址=%s 候选=%d 可用=%d 淘汰=%d 可用率=%.0f%% 耗时=%dms",
                probeUrl, total(), usableCount(), failedCount(), usableRate() * 100, totalMillis);
    }
}
