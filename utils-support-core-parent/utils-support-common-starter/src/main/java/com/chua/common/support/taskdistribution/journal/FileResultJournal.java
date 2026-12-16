package com.chua.common.support.taskdistribution.journal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件实现：一条记录一个 JSON 文件，重启后自动加载未写回记录。
 *
 * <p>写入使用「临时文件 + 原子替换」，避免进程崩溃留下半截 JSON。
 * 文件名取任务标识的安全形式，任务标识含 {@code /} 等字符时替换为 {@code _}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class FileResultJournal implements ResultJournal {

    /**
     * 文件后缀
     */
    private static final String SUFFIX = ".json";

    /**
     * 落盘目录
     */
    private final Path dir;

    /**
     * 内存索引：任务标识 → 记录
     */
    private final Map<String, ResultEnvelope> pending = new ConcurrentHashMap<>();

    /**
     * 构造：建目录并加载既有记录，坏文件跳过（不阻断启动）。
     *
     * @param dir 落盘目录
     */
    public FileResultJournal(Path dir) {
        if (dir == null) {
            throw new IllegalArgumentException("结果流水目录不能为空");
        }
        this.dir = dir.toAbsolutePath();
        try {
            Files.createDirectories(this.dir);
        } catch (IOException error) {
            throw new UncheckedIOException("创建结果流水目录失败: " + this.dir, error);
        }
        load();
    }

    /**
     * 加载既有记录。
     */
    private void load() {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*" + SUFFIX)) {
            for (Path file : stream) {
                try {
                    String json = Files.readString(file, StandardCharsets.UTF_8);
                    ResultEnvelope envelope = ResultEnvelope.fromJson(json);
                    pending.put(envelope.taskId(), envelope);
                } catch (RuntimeException | IOException ignored) {
                    // 坏文件跳过，避免一条脏数据阻断整个节点启动
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException("读取结果流水目录失败: " + dir, error);
        }
    }

    @Override
    public synchronized void save(ResultEnvelope envelope) {
        pending.put(envelope.taskId(), envelope);
        Path target = fileOf(envelope.taskId());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.writeString(tmp, envelope.toJson(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            throw new UncheckedIOException("写入结果流水失败: " + target, error);
        }
    }

    @Override
    public synchronized void remove(String taskId) {
        if (taskId == null) {
            return;
        }
        pending.remove(taskId);
        try {
            Files.deleteIfExists(fileOf(taskId));
        } catch (IOException error) {
            throw new UncheckedIOException("删除结果流水失败: " + taskId, error);
        }
    }

    @Override
    public List<ResultEnvelope> list() {
        List<ResultEnvelope> values = new ArrayList<>(pending.values());
        values.sort(Comparator.comparingLong(ResultEnvelope::nextAttemptAt));
        return values;
    }

    @Override
    public int size() {
        return pending.size();
    }

    @Override
    public synchronized void clear() {
        pending.keySet().forEach(taskId -> {
            try {
                Files.deleteIfExists(fileOf(taskId));
            } catch (IOException ignored) {
                // 清空时忽略单个文件删除失败
            }
        });
        pending.clear();
    }

    /**
     * 任务标识 → 文件路径。
     *
     * @param taskId 任务标识
     * @return 文件路径
     */
    private Path fileOf(String taskId) {
        String safe = taskId.replaceAll("[^A-Za-z0-9._-]", "_");
        return dir.resolve(safe + SUFFIX);
    }
}
