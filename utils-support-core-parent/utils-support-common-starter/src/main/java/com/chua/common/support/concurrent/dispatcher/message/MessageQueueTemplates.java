package com.chua.common.support.concurrent.dispatcher.message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 多实例分发模板注册表。
 * <p>
 * 一个宿主可同时启用多个传输实例（memory / redis-bean / kafka …），默认实例用于普通发送，
 * 其余实例可按名指定或全部广播。所有写入与读取都在同一把锁内完成，注册发生在启动期，
 * 读取是廉价的内存操作。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class MessageQueueTemplates {

    private final Map<String, MessageQueueTemplate> templates = new LinkedHashMap<>();

    private String defaultName;

    /**
     * 注册实例；第一个注册的实例自动成为默认（未显式指定时）。
     *
     * @param name     实例名
     * @param template 模板
     * @return this
     */
    public synchronized MessageQueueTemplates register(String name, MessageQueueTemplate template) {
        if (name == null || name.isBlank() || template == null) {
            return this;
        }
        templates.put(name, template);
        if (defaultName == null) {
            defaultName = name;
        }
        return this;
    }

    /**
     * 指定默认实例。
     *
     * @param name 实例名
     * @return this
     */
    public synchronized MessageQueueTemplates defaultName(String name) {
        if (name != null && !name.isBlank() && templates.containsKey(name)) {
            defaultName = name;
        }
        return this;
    }

    /**
     * 默认实例模板。
     *
     * @return 模板，未注册任何实例返回 null
     */
    public synchronized MessageQueueTemplate defaultTemplate() {
        return defaultName == null ? null : templates.get(defaultName);
    }

    /**
     * 默认实例名。
     *
     * @return 名称
     */
    public synchronized String defaultNameValue() {
        return defaultName;
    }

    /**
     * 按名取实例。
     *
     * @param name 实例名
     * @return 模板，不存在返回 null
     */
    public synchronized MessageQueueTemplate get(String name) {
        return name == null ? null : templates.get(name);
    }

    /**
     * 全部实例名（按注册顺序）。
     *
     * @return 不可变名称集合
     */
    public synchronized Set<String> names() {
        return Collections.unmodifiableSet(templates.keySet());
    }

    /**
     * 全部实例（按注册顺序）。
     *
     * @return 不可变视图
     */
    public synchronized Map<String, MessageQueueTemplate> all() {
        return Collections.unmodifiableMap(templates);
    }

    /**
     * 指定实例发送。
     *
     * @param instance    实例名
     * @param destination 目的地
     * @param payload     负载
     * @return 发送结果；实例不存在时返回失败
     */
    public SendResult send(String instance, String destination, Object payload) {
        MessageQueueTemplate template = get(instance);
        if (template == null) {
            return SendResult.failure(destination,
                    new IllegalStateException("分发实例不存在: " + instance));
        }
        return template.send(destination, payload);
    }

    /**
     * 向全部实例广播。
     *
     * @param destination 目的地
     * @param payload     负载
     * @return 每个实例的结果（按注册顺序）
     */
    public List<SendResult> sendAll(String destination, Object payload) {
        List<MessageQueueTemplate> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(templates.values());
        }
        List<SendResult> results = new ArrayList<>(snapshot.size());
        for (MessageQueueTemplate template : snapshot) {
            results.add(template.send(destination, payload));
        }
        return results;
    }

    /**
     * 关闭全部实例。
     */
    public void close() {
        List<MessageQueueTemplate> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(templates.values());
            templates.clear();
            defaultName = null;
        }
        for (MessageQueueTemplate template : snapshot) {
            try {
                template.close();
            } catch (Exception ignored) {
                // 单个实例关闭失败不影响其它实例
            }
        }
    }
}
