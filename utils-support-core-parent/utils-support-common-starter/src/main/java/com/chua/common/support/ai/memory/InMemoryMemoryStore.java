package com.chua.common.support.ai.memory;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 单个管理器拥有的进程内记忆，不创建目录或文件。
 *
 * <p>条目数量及文本长度沿用通用记忆配置。备份和恢复须显式选用存储适配器。</p>
 * @author CH
 */
public final class InMemoryMemoryStore implements MemoryStore {
    /** 当前存活的条目，插入顺序用于相同时刻的稳定淘汰。 */
    private final Map<String, MemoryEntry> entries = new LinkedHashMap<>();
    /** 单条文本上限。 */
    private final int maxContentLength;
    /** 最大条目数。 */
    private final int maxEntries;
    /** 最新条目优先的排序。 */
    private static final Comparator<MemoryEntry> NEWEST = Comparator.comparingLong(MemoryEntry::createdAt).reversed();

    /** @param config 通用限制，null 使用默认限制 */
    public InMemoryMemoryStore(MemoryConfig config) {
        MemoryConfig effective = config != null ? config : MemoryConfig.builder().build();
        maxContentLength = effective.getMaxContentLength();
        maxEntries = effective.getMaxEntries();
        if (maxContentLength < 0 || maxEntries < 0) {
            throw new IllegalArgumentException("记忆长度和条目限制必须为非负整数");
        }
    }

    /** @param entry 不可变条目，缺失身份和时间时在存储前补齐 */
    @Override
    public synchronized void save(MemoryEntry entry) {
        Objects.requireNonNull(entry, "记忆条目不能为 null");
        String id = entry.id() == null ? UUID.randomUUID().toString() : entry.id();
        String content = entry.content();
        if (content != null && content.length() > maxContentLength) {
            content = content.substring(0, maxContentLength);
        }
        entries.put(id, entry.toBuilder().id(id).content(content)
                .createdAt(entry.createdAt() == 0 ? System.currentTimeMillis() : entry.createdAt()).build());
        while (entries.size() > maxEntries) {
            String oldest = entries.values().stream().min(Comparator.comparingLong(MemoryEntry::createdAt))
                    .orElseThrow().id();
            entries.remove(oldest);
        }
    }

    /** @param keyword 关键词，空值检索全部 @param limit 上限 @return 独立列表 */
    @Override
    public synchronized List<MemoryEntry> search(String keyword, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("检索上限不能为负");
        }
        String needle = keyword == null ? "" : keyword.toLowerCase(Locale.ROOT);
        return entries.values().stream()
                .filter(entry -> needle.isBlank() || (entry.content() != null
                        && entry.content().toLowerCase(Locale.ROOT).contains(needle)))
                .sorted(Comparator.comparingDouble((MemoryEntry entry) -> entry.importance() == null
                        ? 0.0d : entry.importance()).reversed().thenComparing(NEWEST))
                .limit(limit).toList();
    }

    /** @param type 类型 @param limit 上限 @return 最新条目优先的列表 */
    @Override
    public synchronized List<MemoryEntry> listByType(String type, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("检索上限不能为负");
        }
        return entries.values().stream().filter(entry -> Objects.equals(type, entry.type()))
                .sorted(NEWEST).limit(limit).toList();
    }

    /** @param sessionId 会话身份 @return 最新条目优先的列表 */
    @Override
    public synchronized List<MemoryEntry> listBySession(String sessionId) {
        return entries.values().stream().filter(entry -> Objects.equals(sessionId, entry.sessionId()))
                .sorted(NEWEST).toList();
    }

    /** @param id 条目身份 @return 是否存在并删除 */
    @Override
    public synchronized boolean delete(String id) { return entries.remove(id) != null; }

    /** @return 当前条目数 */
    @Override
    public synchronized int count() { return entries.size(); }

    /** @param backupPath 目标路径；进程内实现不提供文件备份 */
    @Override
    public void backup(String backupPath) {
        throw new UnsupportedOperationException("进程内记忆不提供文件备份，请显式使用存储适配器");
    }

    /** @param backupPath 来源路径；进程内实现不读取文件 */
    @Override
    public void restore(String backupPath) {
        throw new UnsupportedOperationException("进程内记忆不读取文件备份，请显式使用存储适配器");
    }
}
