package com.chua.common.support.ai.memory;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.utils.PathContainment;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 基于工作间文件的记忆存储实现
 *
 * <p>将记忆条目以 JSON 文件形式存储在工作间目录下。
 * 每条记忆一个 JSON 文件，按 ID 命名，便于增删改查。
 * ID 只能包含字母、数字、下划线、短横线及内部单点；不接受路径和链接别名。
 *
 * <p>目录结构：
 * <pre>
 * {workspace}/
 * ├── memory/
 * │   ├── {id1}.json
 * │   ├── {id2}.json
 * │   └── ...
 * └── backup/
 *     └── memory-{timestamp}.json
 * </pre>
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class FileMemoryStore implements MemoryStore {

    /**
     * 配置对象
     */
    private final MemoryConfig config;

    /** 宿主显式选择的真实工作目录，后续访问不得重定向。 */
    private final Path workspace;

    /**
     * 内存存储目录
     */
    private final Path memoryDir;

    /**
     * 创建 FileMemoryStore 实例
     * @param config config
     */
    public FileMemoryStore(MemoryConfig config) {
        this.config = Objects.requireNonNull(config, "记忆配置不能为 null").toBuilder().build();
        if (StringUtils.isBlank(this.config.getWorkspace()) || this.config.getMaxContentLength() < 0
                || this.config.getMaxEntries() < 0) {
            throw new IllegalArgumentException("记忆目录不能为空，长度和条目限制必须为非负整数");
        }
        Path declaredWorkspace = Paths.get(this.config.getWorkspace()).toAbsolutePath().normalize();
        Path directory = PathContainment.requireUnaliased(declaredWorkspace, declaredWorkspace.resolve("memory"));
        try {
            Files.createDirectories(directory);
            PathContainment.requireUnaliased(declaredWorkspace, directory);
            this.workspace = declaredWorkspace.toRealPath();
            this.memoryDir = PathContainment.requireUnaliased(workspace, workspace.resolve("memory"));
            checkedDirectory();
        } catch (IOException e) {
            throw new RuntimeException("创建记忆目录失败: " + directory, e);
        }
    }

    /**
     * 保存
     */
    @Override
    public synchronized void save(MemoryEntry entry) {
        MemoryEntry finalEntry = prepareEntry(entry);
        try {
            writeEntry(finalEntry);
        } catch (IOException e) {
            throw new RuntimeException("保存记忆失败: " + finalEntry.getId(), e);
        }
        // 超出上限时淘汰最旧的
        evictIfNeeded();
    }

    /**
     * 搜索
     */
    @Override
    public List<MemoryEntry> search(String keyword, int limit) {
        requireLimit(limit);
        if (limit == 0) {
            return List.of();
        }
        if (StringUtils.isBlank(keyword)) {
            return listAll(limit);
        }
        String lowerKeyword = keyword.toLowerCase(Locale.ROOT);
        return listAll(Integer.MAX_VALUE).stream()
                .filter(e -> e.getContent() != null && e.getContent().toLowerCase(Locale.ROOT).contains(lowerKeyword))
                .sorted(Comparator.comparingDouble((MemoryEntry e) -> e.importance() == null ? 0.0d : e.importance()).reversed()
                        .thenComparing(MemoryEntry::createdAt, Comparator.reverseOrder()))
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * ListByType
     */
    @Override
    public List<MemoryEntry> listByType(String type, int limit) {
        requireLimit(limit);
        if (limit == 0) {
            return List.of();
        }
        return listAll(Integer.MAX_VALUE).stream()
                .filter(e -> Objects.equals(type, e.getType()))
                .sorted(Comparator.comparing(MemoryEntry::createdAt, Comparator.reverseOrder()))
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * ListBySession
     */
    @Override
    public List<MemoryEntry> listBySession(String sessionId) {
        return listAll(Integer.MAX_VALUE).stream()
                .filter(e -> Objects.equals(sessionId, e.getSessionId()))
                .sorted(Comparator.comparing(MemoryEntry::createdAt, Comparator.reverseOrder()))
                .collect(Collectors.toList());
    }

    /**
     * 删除
     */
    @Override
    public synchronized boolean delete(String id) {
        try {
            Path file = entryPath(id);
            return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.deleteIfExists(file);
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return false;
        }
    }

    /**
     * 计算数量
     */
    @Override
    public int count() {
        try (Stream<Path> files = Files.list(checkedDirectory())) {
            return (int) files.filter(this::isEntryFile)
                    .count();
        } catch (IOException | SecurityException e) {
            return 0;
        }
    }

    /**
     * Backup
     */
    @Override
    public void backup(String backupPath) {
        try {
            Path target = Paths.get(backupPath).toAbsolutePath().normalize();
            Files.createDirectories(target.getParent());
            List<MemoryEntry> all = listAll(Integer.MAX_VALUE);
            String json = Json.toJson(all);
            Files.writeString(target, json);
        } catch (IOException e) {
            throw new RuntimeException("备份记忆失败", e);
        }
    }

    /**
     * Restore
     */
    @Override
    public synchronized void restore(String backupPath) {
        try {
            String json = Files.readString(Paths.get(backupPath));
            List<?> list = Json.fromJson(json, List.class);
            if (list == null) {
                throw new IllegalArgumentException("记忆备份必须是条目列表");
            }
            List<MemoryEntry> entries = Wraps.list();
            for (Object value : list) {
                if (!(value instanceof Map<?, ?>)) {
                    throw new IllegalArgumentException("记忆备份包含无效条目");
                }
                MemoryEntry entry = prepareEntry(Json.fromJson(Json.toJson(value), MemoryEntry.class));
                entryPath(entry.id());
                entries.add(entry);
            }
            // 全批身份与路径通过校验后才开始写入，避免恶意后续条目造成部分恢复。
            for (MemoryEntry entry : entries) {
                save(entry);
            }
        } catch (IOException e) {
            throw new RuntimeException("恢复记忆失败", e);
        }
    }

    /**
     * ListAll
     * @param limit 上限，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    private List<MemoryEntry> listAll(int limit) {
        List<MemoryEntry> result = Wraps.list();
        requireLimit(limit);
        if (limit == 0) {
            return result;
        }
        try (Stream<Path> files = Files.list(checkedDirectory())) {
            files.filter(this::isEntryFile)
                    .sorted(Comparator.comparing(this::lastModified, Comparator.reverseOrder()))
                    .limit(limit)
                    .forEach(p -> {
                        try (var input = Files.newInputStream(entryPath(idFromPath(p)), LinkOption.NOFOLLOW_LINKS)) {
                            String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                            MemoryEntry entry = Json.fromJson(json, MemoryEntry.class);
                            if (entry != null) {
                                if (entry.id() != null) {
                                    requireId(entry.id());
                                }
                                result.add(entry);
                            }
                        } catch (Exception e) {
                            log.warn("读取记忆文件失败: {}", p, e);
                        }
                    });
        } catch (IOException | SecurityException e) {
            log.warn("遍历记忆目录失败: {}", memoryDir, e);
        }
        return result;
    }

    /**
     * EvictIfNeeded
     */
    private void evictIfNeeded() {
        int current = count();
        if (current <= config.getMaxEntries()) {
            return;
        }
        int toRemove = current - config.getMaxEntries();
        try (Stream<Path> files = Files.list(checkedDirectory())) {
            files.filter(this::isEntryFile)
                    .sorted(Comparator.comparing(this::lastModified))
                    .limit(toRemove)
                    .forEach(p -> delete(idFromPath(p)));
        } catch (IOException | SecurityException e) {
            log.warn("遍历记忆目录淘汰时失败", e);
        }
    }

    /** @param entry 调用方条目 @return 补齐身份、时间及文本限制后的不可变条目 */
    private MemoryEntry prepareEntry(MemoryEntry entry) {
        Objects.requireNonNull(entry, "记忆条目不能为 null");
        String id = requireId(entry.id() == null ? UUID.randomUUID().toString() : entry.id());
        String content = entry.content();
        if (content != null && content.length() > config.getMaxContentLength()) {
            content = content.substring(0, config.getMaxContentLength());
        }
        return entry.toBuilder().id(id).content(content)
                .createdAt(entry.createdAt() == 0 ? System.currentTimeMillis() : entry.createdAt()).build();
    }

    /** @param entry 已校验条目 @throws IOException 原子替换失败 */
    private void writeEntry(MemoryEntry entry) throws IOException {
        entryPath(entry.id());
        Path pending = Files.createTempFile(checkedDirectory(), "memory-", ".pending");
        try {
            PathContainment.requireUnaliased(checkedDirectory(), pending);
            Files.writeString(pending, Json.toJson(entry), StandardCharsets.UTF_8,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
            replaceEntry(pending, entry.id());
        } finally {
            Files.deleteIfExists(PathContainment.requireUnaliased(checkedDirectory(), pending));
        }
    }

    /** @param pending 同目录完整临时文件 @param id 目标身份 @throws IOException 无法完成替换 */
    private void replaceEntry(Path pending, String id) throws IOException {
        for (int attempt = 0; ; attempt++) {
            Path target = entryPath(id);
            PathContainment.requireUnaliased(checkedDirectory(), pending);
            try {
                try {
                    Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(pending, entryPath(id), StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException busy) {
                // Windows 的短暂读取句柄可能阻止原子替换；保留完整旧文件并有界重试。
                if (attempt >= 8) {
                    throw busy;
                }
                try {
                    Thread.sleep(5L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    InterruptedIOException failure = new InterruptedIOException("记忆替换等待已中断");
                    failure.initCause(interrupted);
                    throw failure;
                }
            }
        }
    }

    /** @return 未被替换或链接重定向的记忆根 @throws IOException 根不可读取 */
    private Path checkedDirectory() throws IOException {
        if (!workspace.toRealPath().equals(workspace)) {
            throw new SecurityException("记忆工作目录已被重定向");
        }
        Path directory = PathContainment.requireUnaliased(workspace, memoryDir);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("记忆目录不是普通目录");
        }
        return directory;
    }

    /** @param id 安全条目身份 @return 未经链接重定向的目标 @throws IOException 目录不可读取 */
    private Path entryPath(String id) throws IOException {
        Path directory = checkedDirectory();
        Path file = PathContainment.requireUnaliased(directory, directory.resolve(requireId(id) + ".json"));
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("记忆条目不是普通文件");
        }
        return file;
    }

    /** @param file 枚举到的路径 @return 只接受安全身份对应的普通 JSON 文件 */
    private boolean isEntryFile(Path file) {
        if (!file.getFileName().toString().endsWith(".json")) {
            return false;
        }
        try {
            return Files.isRegularFile(entryPath(idFromPath(file)), LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return false;
        }
    }

    /** @param file JSON 条目路径 @return 不含后缀的身份 */
    private static String idFromPath(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - ".json".length());
    }

    /** @param file 枚举到的普通条目 @return 文件时间，无法读取时排在最旧位置 */
    private FileTime lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(entryPath(idFromPath(file)), LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return FileTime.fromMillis(0);
        }
    }

    /** @param id 不透明文件身份 @return 原身份 @throws IllegalArgumentException 包含路径或平台特殊名称 */
    private static String requireId(String id) {
        if (id == null || id.isEmpty() || id.length() > 250 || !id.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*")
                || id.endsWith(".") || id.contains("..")
                || id.toUpperCase(Locale.ROOT).matches("(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")) {
            throw new IllegalArgumentException("记忆 ID 必须是安全的不透明文件身份");
        }
        return id;
    }

    /** @param limit 检索上限 @throws IllegalArgumentException 负数与其它存储适配器保持一致 */
    private static void requireLimit(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("检索上限不能为负");
        }
    }
}
