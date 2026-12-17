package com.chua.common.support.task.clean;

import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 清理编排器：按策略调用各 {@link CleanProvider}，并按配置启用多个 {@link CleanTrigger}。
 *
 * <p>编排器本身不做任何存储判断——「清理什么」在 provider，「何时清理」在 trigger。
 * 有状态 provider（绑定数据源的存储）由宿主经 {@link #register(CleanProvider)} 显式注册；
 * 无参可实例化的 provider/trigger 经 SPI 自动发现，实例化失败只跳过该项，不打断整批。</p>
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * CleanFlow flow = CleanFlow.create(CleanPolicy.of(30, 10000), Map.of("scheduled", "interval-ms=3600000"));
 * flow.register(travelCleanProvider);
 * CleanSummary summary = flow.cleanAll(1000);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Slf4j
public final class CleanFlow {

    /**
     * 已注册提供方（名称 → 提供方）。
     */
    private final Map<String, CleanProvider> providers = new ConcurrentHashMap<>();

    /**
     * 已启用触发器。
     */
    private final List<CleanTrigger> triggers = new CopyOnWriteArrayList<>();

    /**
     * 当前策略。
     */
    private volatile CleanPolicy policy;

    /**
     * 单次清理上限。
     */
    private final int limit;

    /**
     * 内部构造：统一走静态工厂。
     *
     * @param policy 策略
     * @param limit  单次清理上限（非正表示不限）
     */
    private CleanFlow(CleanPolicy policy, int limit) {
        this.policy = policy == null ? CleanPolicy.none() : policy;
        this.limit = limit <= 0 ? Integer.MAX_VALUE : limit;
    }

    /**
     * 创建编排器：自动发现 SPI 提供方，不启动触发器。
     *
     * @param policy 策略
     * @param limit  单次清理上限（非正表示不限）
     * @return 编排器
     */
    public static CleanFlow create(CleanPolicy policy, int limit) {
        CleanFlow flow = new CleanFlow(policy, limit);
        flow.discoverProviders();
        return flow;
    }

    /**
     * 创建编排器并按配置启动触发器（多个名字可同时启用）。
     *
     * @param policy  策略
     * @param limit   单次清理上限（非正表示不限）
     * @param options 触发器配置：键为触发器名，值为该触发器的参数串
     * @return 编排器
     */
    public static CleanFlow start(CleanPolicy policy, int limit, Map<String, String> options) {
        CleanFlow flow = create(policy, limit);
        flow.startTriggers(options);
        return flow;
    }

    /**
     * 发现 SPI 提供方（无参可建的那些）。
     */
    private void discoverProviders() {
        try {
            for (Map.Entry<String, CleanProvider> entry : ServiceProvider.of(CleanProvider.class).list().entrySet()) {
                if (entry.getValue() != null) {
                    providers.putIfAbsent(entry.getValue().name(), entry.getValue());
                }
            }
        } catch (Throwable t) {
            log.warn("[clean] 扫描 CleanProvider 扩展失败: {}", t.getMessage());
        }
    }

    /**
     * 注册提供方（覆盖同名）。
     *
     * @param provider 提供方，null 忽略
     * @return 当前编排器
     */
    public CleanFlow register(CleanProvider provider) {
        if (provider != null) {
            providers.put(provider.name(), provider);
        }
        return this;
    }

    /**
     * 当前提供方名称列表（含不可用项，调用方按 {@code available()} 过滤）。
     *
     * @return 名称列表
     */
    public List<String> providers() {
        return List.copyOf(new LinkedHashSet<>(providers.keySet()));
    }

    /**
     * 更新策略（运行期可调）。
     *
     * @param policy 新策略
     * @return 当前编排器
     */
    public CleanFlow policy(CleanPolicy policy) {
        this.policy = policy == null ? CleanPolicy.none() : policy;
        return this;
    }

    /**
     * 当前策略。
     *
     * @return 策略
     */
    public CleanPolicy policy() {
        return policy;
    }

    /**
     * 按当前策略预览所有提供方的可清理量。
     *
     * @return 预览列表
     */
    public List<CleanPlan> plan() {
        List<CleanPlan> plans = new ArrayList<>();
        for (CleanProvider provider : providers.values()) {
            try {
                if (!provider.available()) {
                    continue;
                }
                plans.add(new CleanPlan(provider.name(), provider.cleanable(policy), 0L));
            } catch (Throwable t) {
                log.warn("[clean] 提供方 {} 预览失败: {}", provider.name(), t.getMessage());
            }
        }
        return plans;
    }

    /**
     * 对所有可用提供方执行清理。
     *
     * @return 汇总
     */
    public CleanSummary cleanAll() {
        List<CleanReport> reports = new ArrayList<>();
        for (CleanProvider provider : providers.values()) {
            reports.add(cleanOne(provider));
        }
        return CleanSummary.of(reports);
    }

    /**
     * 对指定提供方执行清理（名称大小写不敏感）。
     *
     * @param name 提供方名称
     * @return 结果；未注册时返回带原因的失败结果，不抛异常
     */
    public CleanReport clean(String name) {
        CleanProvider provider = find(name);
        if (provider == null) {
            return CleanReport.failed(name == null ? "" : name, "清提供方未注册: " + name, 0L);
        }
        return cleanOne(provider);
    }

    /**
     * 执行单个提供方的清理，异常收敛成失败结果。
     *
     * @param provider 提供方
     * @return 结果
     */
    private CleanReport cleanOne(CleanProvider provider) {
        long started = System.currentTimeMillis();
        try {
            if (!provider.available()) {
                return CleanReport.failed(provider.name(), "提供方不可用（资源未装配或已关闭）",
                        System.currentTimeMillis() - started);
            }
            CleanReport report = provider.clean(policy, limit);
            return report == null
                    ? CleanReport.failed(provider.name(), "提供方未返回清理结果", System.currentTimeMillis() - started)
                    : report;
        } catch (Throwable t) {
            log.warn("[clean] 提供方 {} 清理失败: {}", provider.name(), t.getMessage());
            return CleanReport.failed(provider.name(), String.valueOf(t.getMessage()),
                    System.currentTimeMillis() - started);
        }
    }

    /**
     * 按名称查找提供方（大小写不敏感）。
     *
     * @param name 名称
     * @return 提供方，未找到返回 null
     */
    private CleanProvider find(String name) {
        if (name == null) {
            return null;
        }
        CleanProvider direct = providers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, CleanProvider> entry : providers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 按配置启动触发器：options 的键为触发器名，值形如 {@code interval-ms=60000}（可空）。
     *
     * @param options 触发器配置，可为 null
     * @return 已启动的触发器名称
     */
    public List<String> startTriggers(Map<String, String> options) {
        Map<String, String> cfg = options == null ? Map.of() : new LinkedHashMap<>(options);
        List<String> started = new ArrayList<>();
        for (Map.Entry<String, String> entry : cfg.entrySet()) {
            CleanTrigger trigger = triggerOf(entry.getKey());
            if (trigger == null) {
                log.warn("[clean] 未找到触发器实现: {}", entry.getKey());
                continue;
            }
            startOne(trigger, parseOptions(entry.getValue()));
            started.add(trigger.name());
        }
        return started;
    }

    /**
     * 启动指定名称的触发器（显式调用，忽略 autoStart 标记）。
     *
     * @param name    触发器名称
     * @param options 参数
     * @return 是否启动成功
     */
    public boolean startTrigger(String name, Map<String, String> options) {
        CleanTrigger trigger = triggerOf(name);
        if (trigger == null) {
            return false;
        }
        startOne(trigger, options == null ? Map.of() : options);
        return true;
    }

    /**
     * 启动单个触发器并记录。
     *
     * @param trigger 触发器
     * @param options 参数
     */
    private void startOne(CleanTrigger trigger, Map<String, String> options) {
        try {
            trigger.start(this, policy, options);
            triggers.add(trigger);
        } catch (Throwable t) {
            log.warn("[clean] 触发器 {} 启动失败: {}", trigger.name(), t.getMessage());
        }
    }

    /**
     * 按名称取触发器（大小写不敏感，SPI 名按大写登记）。
     *
     * @param name 名称
     * @return 触发器，未找到返回 null
     */
    private CleanTrigger triggerOf(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        ServiceProvider<CleanTrigger> spi = ServiceProvider.of(CleanTrigger.class);
        CleanTrigger direct = spi.getExtension(name);
        if (direct != null) {
            return direct;
        }
        for (String alias : spi.getExtensions()) {
            if (alias.equalsIgnoreCase(name)) {
                return spi.getExtension(alias);
            }
        }
        return null;
    }

    /**
     * 解析 {@code k=v,k2=v2} 形式的参数串。
     *
     * @param raw 原始串，可为空
     * @return 参数
     */
    private static Map<String, String> parseOptions(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split("[,;]")) {
            int idx = part.indexOf('=');
            if (idx <= 0) {
                out.put(part.trim(), "");
                continue;
            }
            out.put(part.substring(0, idx).trim(), part.substring(idx + 1).trim());
        }
        return out;
    }

    /**
     * 写入回调：把条数转给所有触发器。
     *
     * @param written 本次写入条数
     */
    public void noteWrite(int written) {
        for (CleanTrigger trigger : triggers) {
            try {
                trigger.onWrite(this, policy, written);
            } catch (Throwable t) {
                log.warn("[clean] 触发器 {} 写入回调失败: {}", trigger.name(), t.getMessage());
            }
        }
    }

    /**
     * 查询回调：把查询事件转给所有触发器。
     */
    public void noteQuery() {
        for (CleanTrigger trigger : triggers) {
            try {
                trigger.onQuery(this, policy);
            } catch (Throwable t) {
                log.warn("[clean] 触发器 {} 查询回调失败: {}", trigger.name(), t.getMessage());
            }
        }
    }

    /**
     * 停止全部触发器（幂等）。
     */
    public void stop() {
        for (CleanTrigger trigger : triggers) {
            try {
                trigger.stop();
            } catch (Throwable t) {
                log.warn("[clean] 触发器 {} 停止失败: {}", trigger.name(), t.getMessage());
            }
        }
        triggers.clear();
    }

    /**
     * 已启动的触发器名称。
     *
     * @return 名称列表
     */
    public Set<String> startedTriggers() {
        Set<String> names = new LinkedHashSet<>();
        for (CleanTrigger trigger : triggers) {
            names.add(trigger.name());
        }
        return names;
    }
}
