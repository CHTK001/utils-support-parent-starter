package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.common.support.spi.annotations.Spi;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 文件引擎的 CDC 实现：追尾分段文件（{@code <源文件>.d/part-*.jsonl}）的追加行。
 *
 * <p>语义边界（务必按此使用）：</p>
 * <ul>
 *   <li><b>只捕获追加（INSERT）</b>：{@code FileEngine} 的更新/删除是整段重写或落盘整表，
 *       没有变更日志，因此本实现只把「新追加的行」当作 INSERT 投递；重写会让文件变短，
 *       此时偏移归零重读，把<b>重写后的当前内容</b>再按 INSERT 投递一次（实测 `REWRITE_IDS=[1]`），
 *       不产出 UPDATE/DELETE 事件——消费侧要按主键幂等。</li>
 *   <li><b>加密段跳过</b>：配了密钥的分段是 {@code enc1~} 前缀的密文行，本实现不持密钥，
 *       只累计跳过计数，不投递事件（{@link #skippedEncrypted()} 可读）。</li>
 *   <li><b>只读</b>：不写文件、不加锁，可与 {@code FileEngine} 并行运行。</li>
 * </ul>
 *
 * <p>位点形如 {@code {"file":"part-000000001.jsonl","offset":123}}，可直接回灌 {@code fromPosition} 续读。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("file")
public class FileCdcEngine implements CdcEngine {

    /**
     * 分段文件前缀（与 {@code FileSegmentStore} 一致）。
     */
    private static final String PART_PREFIX = "part-";

    /**
     * 分段文件后缀（与 {@code FileSegmentStore} 一致）。
     */
    private static final String PART_SUFFIX = ".jsonl";

    /**
     * 加密行的行前缀（与 {@code FileSegmentStore} 一致）。
     */
    private static final String ENC_LINE_PREFIX = "enc1~";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 轮询间隔（毫秒）：分段文件由 FileEngine 定时刷盘，200ms 足够跟上。
     */
    private static final long POLL_INTERVAL_MS = 200L;

    /**
     * 单次读取上限，避免一次把超大段读进内存。
     */
    private static final int MAX_READ_BYTES = 8 * 1024 * 1024;

    private final AtomicBoolean running = new AtomicBoolean(false);

    private final Map<String, Long> offsets = new ConcurrentHashMap<>();

    private final AtomicLong encryptedSkipped = new AtomicLong();

    private volatile Thread worker;

    private volatile String position;

    private volatile String table;

    /**
     * 回灌位点指向的段文件名：早于它的段视为已消费（否则续读会把旧段重放一遍）。
     */
    private volatile String seededPart;

    @Override
    public String kind() {
        return "file-tail";
    }

    @Override
    public boolean supports(String protocol) {
        return protocol != null
                && ("file".equalsIgnoreCase(protocol) || "filesegment".equalsIgnoreCase(protocol));
    }

    @Override
    public CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options) {
        Path dir = segmentDir(jdbcUrl);
        List<CdcCapability.Check> checks = new ArrayList<>();
        if (dir == null) {
            checks.add(new CdcCapability.Check("segment.dir", false, "null", "源文件路径"));
            return CdcCapability.unavailable("文件引擎 CDC 需要源文件路径", List.of("路径为空"),
                    List.of("传入源文件路径或已有 <.d> 分段目录"), checks);
        }
        boolean exists = Files.isDirectory(dir);
        checks.add(new CdcCapability.Check("segment.dir", exists, dir.toString(), "已存在的分段目录"));
        int partCount = 0;
        if (exists) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, PART_PREFIX + "*" + PART_SUFFIX)) {
                for (Path ignored : stream) {
                    partCount++;
                }
            } catch (IOException e) {
                checks.add(new CdcCapability.Check("segment.list", false, e.getMessage(), "可列举分段文件"));
                return CdcCapability.unavailable("无法列举分段文件: " + e.getMessage(), List.of(e.getMessage()),
                        List.of("检查目录读权限"), checks);
            }
        }
        checks.add(new CdcCapability.Check("segment.parts", true, String.valueOf(partCount), "分段文件数（0 表示尚无刷盘）"));
        if (!exists) {
            return CdcCapability.unavailable("分段目录不存在（表还未以分段模式落盘）", List.of(dir.toString()),
                    List.of("先用 FileEngine.segmentStore(true) 写入触发刷盘，或传入已存在的 <.d> 目录"), checks);
        }
        return CdcCapability.available(kind(), "分段文件追加可追尾: " + dir, checks);
    }

    @Override
    public void subscribe(String jdbcUrl, String username, String password,
                          Set<String> tables, String fromPosition, CdcHandler handler) throws Exception {
        if (handler == null) {
            throw new IllegalArgumentException("事件回调不能为空");
        }
        stop();
        Path dir = segmentDir(jdbcUrl);
        if (dir == null || !Files.isDirectory(dir)) {
            throw new IllegalStateException("分段目录不存在: " + dir);
        }
        this.table = resolveTable(tables, dir);
        this.offsets.clear();
        this.seededPart = null;
        seedPosition(fromPosition);
        skipPartsBefore(dir);
        this.position = null;
        this.running.set(true);
        Thread thread = new Thread(() -> loop(dir, handler), "file-cdc-" + table);
        thread.setDaemon(true);
        this.worker = thread;
        thread.start();
    }

    @Override
    public void stop() {
        running.set(false);
        Thread current = worker;
        worker = null;
        if (current != null) {
            current.interrupt();
            try {
                current.join(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public String position() {
        return position;
    }

    /**
     * 累计跳过的加密行数（配了密钥的分段无法解密）。
     *
     * @return 跳过行数
     */
    public long skippedEncrypted() {
        return encryptedSkipped.get();
    }

    /**
     * 轮询循环。
     *
     * @param dir     分段目录
     * @param handler 事件回调
     */
    private void loop(Path dir, CdcHandler handler) {
        while (running.get()) {
            try {
                pollOnce(dir, handler);
            } catch (RuntimeException | IOException e) {
                // 单轮失败不影响后续轮次：文件可能正在被 FileEngine 原子改名
                if (running.get()) {
                    try {
                        Thread.sleep(POLL_INTERVAL_MS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                continue;
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * 单轮扫描：按文件名顺序读取各段新增的完整行。
     *
     * @param dir     分段目录
     * @param handler 事件回调
     * @throws IOException 读文件失败
     */
    private void pollOnce(Path dir, CdcHandler handler) throws IOException {
        List<Path> parts = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, PART_PREFIX + "*" + PART_SUFFIX)) {
            for (Path part : stream) {
                parts.add(part);
            }
        }
        parts.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (Path part : parts) {
            String name = part.getFileName().toString();
            try (FileChannel channel = FileChannel.open(part, StandardOpenOption.READ)) {
                long size = channel.size();
                long offset = offsets.getOrDefault(name, 0L);
                if (size < offset) {
                    // 段被重写（update/delete 整段重落）：偏移归零重读，不产出变更事件
                    offset = 0L;
                }
                if (size <= offset) {
                    continue;
                }
                int want = (int) Math.min(size - offset, MAX_READ_BYTES);
                ByteBuffer buffer = ByteBuffer.allocate(want);
                channel.position(offset);
                int read = channel.read(buffer);
                if (read <= 0) {
                    continue;
                }
                byte[] bytes = buffer.array();
                int lastNewline = -1;
                for (int i = read - 1; i >= 0; i--) {
                    if (bytes[i] == '\n') {
                        lastNewline = i;
                        break;
                    }
                }
                if (lastNewline < 0) {
                    // 没有完整行，等下一次追加
                    continue;
                }
                String text = new String(bytes, 0, lastNewline + 1, StandardCharsets.UTF_8);
                offsets.put(name, offset + lastNewline + 1);
                position = "{\"file\":\"" + name + "\",\"offset\":" + (offset + lastNewline + 1) + "}";
                for (String line : text.split("\n")) {
                    emit(line, handler);
                }
            }
        }
    }

    /**
     * 投递一行。
     *
     * @param line    原始行
     * @param handler 事件回调
     */
    private void emit(String line, CdcHandler handler) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        if (trimmed.startsWith(ENC_LINE_PREFIX)) {
            // 密文段需要密钥，本实现不持密钥：只计数，不伪造内容
            encryptedSkipped.incrementAndGet();
            return;
        }
        Map<String, Object> row;
        try {
            row = MAPPER.readValue(trimmed, Map.class);
        } catch (IOException e) {
            return;
        }
        try {
            handler.handle(new CdcEvent("INSERT", "", table, Map.of(), row,
                    System.currentTimeMillis(), trimmed));
        } catch (Exception e) {
            // 回调异常不打断追尾（位点已按行推进），由调用方自行记录
        }
    }
    /**
     * 由源文件路径或分段目录推出 {@code <.d>} 目录。
     *
     * @param jdbcUrl 源文件路径或分段目录
     * @return 分段目录；路径为空返回 null
     */
    private Path segmentDir(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return null;
        }
        Path path = Paths.get(jdbcUrl);
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (name.endsWith(".d")) {
            return path;
        }
        return path.resolveSibling(name + ".d");
    }

    /**
     * 解析订阅表名：优先取调用方给的第一张（裸名），否则用分段目录去掉 {@code .d}。
     *
     * @param tables 订阅表集合，可空
     * @param dir    分段目录
     * @return 表名
     */
    private String resolveTable(Set<String> tables, Path dir) {
        if (tables != null && !tables.isEmpty()) {
            String first = tables.iterator().next();
            int dot = first.lastIndexOf('.');
            return dot >= 0 ? first.substring(dot + 1) : first;
        }
        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
        return name.endsWith(".d") ? name.substring(0, name.length() - 2) : name;
    }

    /**
     * 回灌位点。
     *
     * @param fromPosition 位点 JSON，可空
     */
    private void seedPosition(String fromPosition) {
        if (fromPosition == null || fromPosition.isBlank()) {
            return;
        }
        try {
            Map<?, ?> node = MAPPER.readValue(fromPosition.trim(), Map.class);
            Object file = node.get("file");
            Object offset = node.get("offset");
            if (file != null && offset != null) {
                String part = String.valueOf(file);
                offsets.put(part, Long.parseLong(String.valueOf(offset)));
                this.seededPart = part;
            }
        } catch (IOException | NumberFormatException ignored) {
            // 位点不可解析时从 0 开始，不阻断订阅
        }
    }

    /**
     * 把位点段之前的段标记为已消费。
     *
     * <p>位点只记录「某个段读到哪」，早于它的段必然已读完；不跳过就会在续读时把旧段重放
     * 成一批重复 INSERT（2026-12-17 实测修正）。</p>
     *
     * @param dir 分段目录
     */
    private void skipPartsBefore(Path dir) {
        String seeded = seededPart;
        if (seeded == null) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, PART_PREFIX + "*" + PART_SUFFIX)) {
            for (Path part : stream) {
                String name = part.getFileName().toString();
                if (name.compareTo(seeded) < 0 && !offsets.containsKey(name)) {
                    offsets.put(name, Files.size(part));
                }
            }
        } catch (IOException ignored) {
            // 列不出就按 0 开始，最坏是多投递，不会丢
        }
    }
}
