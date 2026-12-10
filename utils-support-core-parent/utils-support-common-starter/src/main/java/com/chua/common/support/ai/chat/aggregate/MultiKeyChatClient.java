package com.chua.common.support.ai.chat.aggregate;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.MemberCapacityException;
import com.chua.common.support.ai.chat.MemberConcurrency;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;
import lombok.extern.slf4j.Slf4j;

/**
 * 多 Key 对话客户端：同一个供应商、同一个模型、多个 API Key，Key 的维护全在本类内部。
 *
 * <p><b>为什么要它</b>：调用方（{@code ModelClientResolver}）现在自己收集 Key、
 * 自己判断有没有 Key、自己决定「开关关了就用第一个」、自己组装聚合。这些都属于
 * 「渠道怎么用它的 Key」，是客户端该管的事。本类把这段逻辑收进来：</p>
 *
 * <ul>
 *   <li>{@link #multiKey}：静态工厂，Key 列表为空时返回 {@code null}（唯一「没得用」的信号）；</li>
 *   <li>{@link Strategy}：{@code failover}（按顺序）、{@code round_robin}（轮换）、
 *       {@code least_used}（最少使用）；</li>
 *   <li>失败即换 Key：401/403/429/余额/网络错误把该 Key 记入
 *       {@link ClientCooldownRegistry} 冷却（60 秒起、连续失败翻倍、封顶 10 分钟），
 *       成功即解除；全部冷却时按半开放行，避免整组不可用；</li>
 *   <li>配置（model / history / tools / thinkingEffort …）广播给每个 Key 的客户端，
 *       调用方拿到的行为与单 Key 客户端完全一致。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class MultiKeyChatClient extends SwitchingChatClient {

    /**
     * 选 Key 的策略
     */
    public enum Strategy {
        /**
         * 按顺序：总是先试第一个，失败才换下一个（同账号优先，计费口径最稳定）
         */
        FAILOVER("failover"),
        /**
         * 轮换：每个请求换一个 Key，把配额摊平
         */
        ROUND_ROBIN("round_robin"),
        /**
         * 最少使用：优先给用得最少的 Key，失败重试也按此排序
         */
        LEAST_USED("least_used"),
        /**
         * 随机：在可用 Key 中等概率挑选
         */
        RANDOM("random"),
        /**
         * 智能：按「价格 × 延迟 × 成功率」给 Key 打分择优（与路由组智能策略同口径的 Key 版）
         */
        SMART("smart"),
        /**
         * 权重：按各 Key 配置的权重随机分配（weight，未配置视为 1）
         */
        WEIGHTED("weighted");

        /**
         * 配置里的写法
         */
        private final String code;

        Strategy(String code) {
            this.code = code;
        }

        /**
         * 配置字符串 → 枚举；未知值回落到 {@link #FAILOVER}。
         *
         * @param code 配置值（failover / round_robin / least_used）
         * @return 策略
         */
        public static Strategy of(String code) {
            if (StringUtils.isBlank(code)) {
                return FAILOVER;
            }
            String value = code.trim().toLowerCase();
            for (Strategy s : values()) {
                if (s.code.equals(value) || s.name().equalsIgnoreCase(value)) {
                    return s;
                }
            }
            return FAILOVER;
        }
    }

    /**
     * 是否允许在多 Key 之间自动切换；false 时只用第一个 Key
     */
    private final boolean autoSwitch;

    /**
     * 选 Key 策略
     */
    private final Strategy strategy;

    /**
     * 轮换游标
     */
    private final AtomicInteger cursor = new AtomicInteger();

    /**
     * 冷却键前缀：provider|model|key
     */
    private final String cooldownPrefix;

    /**
     * 每个 Key 的最近成功时间（毫秒）
     */
    private final Map<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>();

    /**
     * 每个 Key 的配额（AND 限制：并发 / 余额 / token）；键为掩码后的成员标签。
     * 未登记的 Key 视为不限额。
     */
    private final Map<String, MemberQuota> quotas = new ConcurrentHashMap<>();

    /**
     * 用量事实：累计 token / 成本 / 调用次数（供智能与限额判定）。
     */
    private final MemberUsageTracker usage = new MemberUsageTracker();

    /**
     * 每个成员的并发状态（仅配置了并发上限的成员才有）。
     */
    private final Map<String, MemberConcurrency> concurrencies = new ConcurrentHashMap<>();

    /**
     * 构造（请优先用 {@link #multiKey}）。
     *
     * @param cooldownPrefix 冷却键前缀（{@code provider|model}）
     * @param strategy       选 Key 策略
     * @param autoSwitch     是否允许自动切换
     */
    protected MultiKeyChatClient(String cooldownPrefix, Strategy strategy, boolean autoSwitch) {
        this.cooldownPrefix = cooldownPrefix == null ? "" : cooldownPrefix;
        this.strategy = strategy == null ? Strategy.FAILOVER : strategy;
        this.autoSwitch = autoSwitch;
    }

    /**
     * 登记某个 Key 的配额（AND 限制）。
     *
     * <p>标签用与成员一致的掩码口径（{@link #maskKey}），登记上限与成员一一对应；
     * 未登记的 Key 不限额。</p>
     *
     * @param key  原始 Key（内部自行掩码）
     * @param quota 配额；null 表示清除
     * @return 当前实例
     */
    public MultiKeyChatClient quota(String key, MemberQuota quota) {
        String label = maskKey(key);
        if (quota == null) {
            quotas.remove(label);
        } else {
            quotas.put(label, quota);
        }
        return this;
    }

    /**
     * 批量登记配额。
     *
     * @param keyedQuotas Key → 配额（null 值清除）
     * @return 当前实例
     */
    public MultiKeyChatClient quotas(Map<String, MemberQuota> keyedQuotas) {
        if (keyedQuotas == null) {
            return this;
        }
        for (Map.Entry<String, MemberQuota> en : keyedQuotas.entrySet()) {
            quota(en.getKey(), en.getValue());
        }
        return this;
    }

    /**
     * 创建一个多 Key 客户端。
     *
     * <p>调用方只管「把每个 Key 对应的客户端给我」——Key 的收集、去重、
     * 开关与冷却都由本类处理，因此 Key 列表为空时按「没得用」返回 null。</p>
     *
     * @param provider       供应商标识（日志与冷却键）
     * @param model          裸模型名（冷却键；可空）
     * @param strategy       选 Key 策略（可空，默认按顺序）
     * @param autoSwitch     是否允许自动切换（供应商的「自动限流」开关）
     * @param keyedClients   每个 Key → 已绑定模型的客户端（可空元素：免费渠道允许无 Key）
     * @return 客户端；没有任何可用 Key 时返回 {@code null}
     */
    public static MultiKeyChatClient multiKey(String provider, String model, Strategy strategy,
                                              boolean autoSwitch, Map<String, ChatClient> keyedClients) {
        if (CollectionUtils.isEmpty(keyedClients)) {
            return null;
        }
        String prefix = (provider == null ? "" : provider) + "|" + (model == null ? "" : model);
        MultiKeyChatClient client = new MultiKeyChatClient(prefix, strategy, autoSwitch);
        for (Map.Entry<String, ChatClient> entry : keyedClients.entrySet()) {
            client.addMember(maskKey(entry.getKey()), 1, entry.getValue());
        }
        if (client.isEmpty()) {
            return null;
        }
        return client;
    }

    /**
     * Key 在日志与冷却键里的写法：只留末 4 位，避免整串 Key 落进日志。
     *
     * @param key 原始 Key
     * @return 掩码后的标签
     */
    private static String maskKey(String key) {
        if (StringUtils.isBlank(key)) {
            return "keyless";
        }
        String trimmed = key.trim();
        return trimmed.length() <= 4 ? "****" : "****" + trimmed.substring(trimmed.length() - 4);
    }

    /**
     * 冷却键：provider|model|key 摘要
     *
     * @param member 成员
     * @return 冷却键
     */
    private String cooldownKey(SwitchingMember member) {
        return cooldownPrefix + "|" + member.label();
    }

    @Override
    protected String kind() {
        return "MultiKey";
    }

    @Override
    protected List<SwitchingMember> available(List<SwitchingMember> all) {
        List<SwitchingMember> result = super.available(all);
        if (!autoSwitch && result.size() > 1) {
            // 开关关闭：固定第一个 Key，不横向切换账号
            return new ArrayList<>(result.subList(0, 1));
        }
        if (result.size() <= 1) {
            return result;
        }
        // 先按冷却过滤
        var healthy = new ArrayList<SwitchingMember>(result.size());
        for (SwitchingMember m : result) {
            if (!ClientCooldownRegistry.isCooling(cooldownKey(m))) {
                healthy.add(m);
            }
        }
        if (healthy.isEmpty()) {
            healthy = new ArrayList<>(result);
        }
        // 再按成员配额（AND 条件）过滤：token/余额 用尽或并发额度不足都算不可用
        var quotaOk = new ArrayList<SwitchingMember>(healthy.size());
        for (SwitchingMember m : healthy) {
            if (!exhausted(m)) {
                quotaOk.add(m);
            }
        }
        if (quotaOk.isEmpty()) {
            log.warn("[MultiKey] 全部成员配额用尽，半开放行 provider={} 数量={}", cooldownPrefix, healthy.size());
            return healthy;
        }
        return quotaOk;
    }

    /**
     * 成员配额是否已用尽（token 累计或余额累计达到上限）。
     *
     * @param member 成员
     * @return true 表示该成员不应再派新请求
     */
    private boolean exhausted(SwitchingMember member) {
        MemberQuota quota = quotas.get(member.label());
        return quota != null && usage.of(member.label()).exhausted(quota);
    }

    @Override
    protected SwitchingMember select(List<SwitchingMember> candidates, String prompt, int attempt) {
        if (candidates.isEmpty()) {
            return null;
        }
        if (strategy == Strategy.ROUND_ROBIN && attempt == 0) {
            return candidates.get(Math.floorMod(cursor.getAndIncrement(), candidates.size()));
        }
        if (strategy == Strategy.LEAST_USED) {
            SwitchingMember best = null;
            for (SwitchingMember m : candidates) {
                if (best == null
                        || m.used().get() < best.used().get()
                        || (m.used().get() == best.used().get() && recent(best) < recent(m))) {
                    best = m;
                }
            }
            return best;
        }
        if (strategy == Strategy.RANDOM) {
            return candidates.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(candidates.size()));
        }
        if (strategy == Strategy.WEIGHTED) {
            return pickWeighted(candidates);
        }
        if (strategy == Strategy.SMART) {
            return pickSmart(candidates);
        }
        // 按顺序（failover）：选剩下里的第一个；重试时依次往后
        return candidates.get(0);
    }

    /**
     * 按权重随机挑选（未配置权重的成员按 1 计）。
     *
     * @param candidates 候选
     * @return 选中成员
     */
    private SwitchingMember pickWeighted(List<SwitchingMember> candidates) {
        int total = 0;
        for (SwitchingMember m : candidates) {
            total += weightOf(m);
        }
        if (total <= 0) {
            return candidates.get(0);
        }
        int hit = java.util.concurrent.ThreadLocalRandom.current().nextInt(total);
        for (SwitchingMember m : candidates) {
            hit -= weightOf(m);
            if (hit < 0) {
                return m;
            }
        }
        return candidates.get(candidates.size() - 1);
    }

    /**
     * 智能挑选：优先「额度未大量消耗 + 近期成功」，同分时选用得少的。
     *
     * <p>不引入模型智慧分（那是路由组的成员模型信息，Key 上没有），Key 侧的智能
     * 只看「配额余量 + 成功率 + 使用次数」，保证不会把请求压在快用尽的 Key 上。</p>
     *
     * @param candidates 候选
     * @return 选中成员
     */
    private SwitchingMember pickSmart(List<SwitchingMember> candidates) {
        SwitchingMember best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (SwitchingMember m : candidates) {
            MemberUsageTracker.MemberUsage use = usage.of(m.label());
            MemberQuota quota = quotas.get(m.label());
            double remainRatio = 1.0D;
            if (quota != null) {
                if (quota.limitsTokens() && quota.tokenLimit() > 0) {
                    remainRatio = Math.min(remainRatio, 1.0D - (double) use.tokens() / quota.tokenLimit());
                }
                if (quota.limitsBalance()) {
                    java.math.BigDecimal remain = use.remainingBalance(quota);
                    if (remain != null && quota.balanceLimit().signum() > 0) {
                        double ratio = remain.doubleValue() / quota.balanceLimit().doubleValue();
                        remainRatio = Math.min(remainRatio, ratio);
                    }
                }
            }
            long total = use.calls() + use.failures();
            double successRate = total == 0 ? 1.0D : (double) use.calls() / total;
            double score = remainRatio * 0.6D + successRate * 0.3D
                    + 1.0D / (1.0D + m.used().get()) * 0.1D;
            if (score > bestScore) {
                bestScore = score;
                best = m;
            }
        }
        return best == null ? candidates.get(0) : best;
    }

    /**
     * 成员权重：配置了配额就用配额里的权重，否则 1。
     *
     * @param member 成员
     * @return 权重（至少 1）
     */
    private int weightOf(SwitchingMember member) {
        MemberQuota quota = quotas.get(member.label());
        return quota == null ? 1 : Math.max(1, quota.weight());
    }

    /**
     * 成员的最近成功时间
     *
     * @param member 成员
     * @return 毫秒时间戳；从未成功为 0
     */
    private long recent(SwitchingMember member) {
        AtomicLong stamp = lastSuccess.get(member.label());
        return stamp == null ? 0L : stamp.get();
    }

    @Override
    protected void onSuccess(SwitchingMember member, String prompt, long costMs) {
        lastSuccess.computeIfAbsent(member.label(), k -> new AtomicLong()).set(System.currentTimeMillis());
        ClientCooldownRegistry.success(cooldownKey(member));
    }

    @Override
    protected void recordUsage(SwitchingMember member, String prompt, com.chua.common.support.ai.AiUsage reported) {
        if (member == null || reported == null) {
            return;
        }
        usage.record(member.label(), reported.getTotalTokens(), reported.getTotalCost());
    }

    /**
     * 记录一次成功调用的用量（token 与成本），供限额判定与智能策略。
     *
     * @param member 成员
     * @param usage  用量（可为 null）
     */
    public void recordUsage(SwitchingMember member, com.chua.common.support.ai.AiUsage usage) {
        if (member == null || usage == null) {
            return;
        }
        this.usage.record(member.label(), usage.getTotalTokens(), usage.getTotalCost());
    }

    /**
     * 成员用量（只读快照，供外部监控）。
     *
     * @param label 成员标签（掩码后）
     * @return 用量；未知成员返回空用量
     */
    public MemberUsageTracker.MemberUsage usageOf(String label) {
        return usage.of(label);
    }

    @Override
    protected void onFailure(SwitchingMember member, String prompt, Throwable error) {
        usage.of(member.label()).fail();
        // 传 error：400/参数错误与「连不上」不应被当成限流事件（见 ClientCooldownRegistry）
        ClientCooldownRegistry.failure(cooldownKey(member), error);
    }

    /**
     * 成员失败次数（只读，供外部监控）。
     *
     * @param label 成员标签
     * @return 失败次数
     */
    public long failuresOf(String label) {
        return usage.of(label).failures();
    }

    @Override
    protected AutoCloseable enter(SwitchingMember member) throws Exception {
        MemberQuota quota = quotas.get(member.label());
        if (quota == null || !quota.limitsConcurrency()) {
            return null;
        }
        MemberConcurrency gate = concurrencies.computeIfAbsent(member.label(),
                ignored -> MemberConcurrency.of(quota.concurrency()));
        if (!gate.tryAcquire()) {
            throw new MemberCapacityException(quota.concurrency());
        }
        return gate::release;
    }

    /**
     * 成员当前并发快照（{@code active/limit}），供监控与排障。
     *
     * @param label 成员标签（掩码后）
     * @return 快照文本；未配置并发上限时返回 {@code -/0}
     */
    public String concurrencySnapshot(String label) {
        MemberConcurrency gate = concurrencies.get(label);
        return gate == null ? "-/0" : gate.snapshot();
    }
}
