package com.chua.datasource.support.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FileEngine 分段存储两个增强的门户测试：{@code segmentSize}（每段字节上限）与
 * {@code segmentCipher}（段加解密算法走 SPI）。
 *
 * <p>测试一律从 {@link FileEngine} 门户进入（load/query/count/close），不直接 new 存储类；
 * 断言落在业务结论上：段数/段大小受控、数据在重启后可读、换算法后旧算法读不出来。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FileSegmentSizeAndCipherTest {

    /**
     * 造一份 CSV 种子（表头 id,name,city）。
     *
     * @param dir  临时目录
     * @param rows 数据行数
     * @return CSV 路径
     */
    private Path seedCsv(Path dir, int rows) throws IOException {
        Path csv = dir.resolve("seg.csv");
        try (BufferedWriter w = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
            w.write("id,name,city\n");
            for (int i = 1; i <= rows; i++) {
                w.write(i + ",user" + i + ",city" + (i % 5) + "\n");
            }
        }
        return csv;
    }

    /**
     * 统计段目录里的段文件数（明文 {@code .jsonl} 与加密 {@code .seg} 都算）。
     *
     * @param csv 种子 CSV
     * @return 段文件数
     */
    private long segmentsOf(Path csv) throws IOException {
        Path dir = Path.of(csv.toString() + ".d");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".jsonl") || n.endsWith(".seg");
            }).count();
        }
    }

    /**
     * 段字节上限：行数远未达 rowsPerSegment 时就应按字节切出多段，
     * 且每段大小不超过上限（允许最后一行把该段顶过上限，不超过上限 + 单行）。
     */
    @Test
    void segmentSizeSplitsByBytes(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 800);
        long limit = 2 * 1024L;
        FileEngine engine = new FileEngine()
                .segmentStore(true)
                .rowsPerSegment(100_000)
                .segmentSize(limit)
                .flushInterval(0);
        engine.load("seg", csv.toString());
        assertEquals(800, engine.count(engine.query(Row.class)), "800 行应完整可数");
        engine.close();

        long segments = segmentsOf(csv);
        assertTrue(segments > 1, "给出 2KB 上限后应切出多段，实际=" + segments);

        Path segDir = Path.of(csv.toString() + ".d");
        long maxLine = 0;
        try (Stream<Path> files = Files.list(segDir)) {
            List<Path> list = files.filter(p -> p.getFileName().toString().endsWith(".jsonl")).toList();
            assertTrue(list.size() > 1, "应有多个明文段");
            for (Path part : list) {
                long size = Files.size(part);
                maxLine = Math.max(maxLine, size);
            }
        }
        assertTrue(maxLine <= limit + 200, "单段不应显著超过字节上限，最大段=" + maxLine);

        // 重开：段字节水位与行数一致，数据不丢
        FileEngine reopened = new FileEngine().segmentStore(true).segmentSize(limit).flushInterval(0);
        reopened.load("seg", csv.toString());
        assertEquals(800, reopened.count(reopened.query(Row.class)), "重开后行数应一致");
        reopened.close();
    }

    /**
     * 行数上限与字节上限同时给出时取先到者：行数上限更小则按行数切。
     */
    @Test
    void rowsLimitWinsWhenSmaller(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 500);
        FileEngine engine = new FileEngine()
                .segmentStore(true)
                .rowsPerSegment(100)
                .segmentSize(1024 * 1024)
                .flushInterval(0);
        engine.load("seg", csv.toString());
        assertEquals(500, engine.count(engine.query(Row.class)));
        engine.close();
        long segments = segmentsOf(csv);
        assertTrue(segments >= 5, "100 行/段 应切出至少 5 段，实际=" + segments);
    }

    /**
     * 默认算法（aes-gcm）加密：段文件不透明，重开可读；未注册算法名直接拒绝。
     */
    @Test
    void defaultCipherEncryptsAndReopens(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 300);
        FileEngine engine = new FileEngine()
                .segmentStore(true)
                .rowsPerSegment(100)
                .segmentSize(8 * 1024)
                .segmentKey("portal-secret")
                .flushInterval(0);
        engine.load("seg", csv.toString());
        assertEquals(300, engine.count(engine.query(Row.class)));
        engine.close();

        Path segDir = Path.of(csv.toString() + ".d");
        try (Stream<Path> files = Files.list(segDir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().endsWith(".seg")),
                    "加密模式应写出 .seg 段");
        }
        try (Stream<Path> files = Files.list(segDir)) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().endsWith(".jsonl")),
                    "加密模式不应留下明文段");
        }

        FileEngine reopened = new FileEngine().segmentStore(true).segmentKey("portal-secret");
        reopened.load("seg", csv.toString());
        assertEquals(300, reopened.count(reopened.query(Row.class)), "同密钥重开应可读");
        reopened.close();

        // 未注册算法名：必须抛错，不能静默回落默认算法（强制分段，否则 10 行不会进分段链路）
        Path badDir = Files.createDirectories(dir.resolve("bad"));
        Path badCsv = seedCsv(badDir, 10);
        FileEngine bad = new FileEngine().segmentStore(true).segmentKey("bad-key").segmentCipher("no-such-cipher");
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> bad.load("segBad", badCsv.toString()));
            assertTrue(String.valueOf(ex.getMessage()).contains("no-such-cipher")
                            || String.valueOf(ex.getCause()).contains("no-such-cipher"),
                    "错误信息应点出未注册的算法名，实际=" + ex.getMessage());
        } finally {
            try {
                bad.close();
            } catch (RuntimeException ignore) {
                // 打开失败时 close 可能重复报错，测试关注的是上面的抛错语义
            }
        }
    }

    /**
     * 自定义算法（test-xor，测试资源里注册的 SPI 实现）：能写能读，
     * 且换成默认算法重开同一目录读不出来——证明引擎真的按名换实现。
     */
    @Test
    void customCipherSwitchesImplementation(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 200);
        FileEngine engine = new FileEngine()
                .segmentStore(true)
                .rowsPerSegment(100)
                .segmentKey("xor-key")
                .segmentCipher("test-xor")
                .flushInterval(0);
        engine.load("seg", csv.toString());
        assertEquals(200, engine.count(engine.query(Row.class)));
        engine.close();

        FileEngine reopened = new FileEngine().segmentStore(true)
                .segmentKey("xor-key").segmentCipher("test-xor");
        reopened.load("seg", csv.toString());
        assertEquals(200, reopened.count(reopened.query(Row.class)), "同算法重开应可读");
        reopened.close();

        // 用默认算法打开同一目录：文件名解不出 → 打开即失败（不能静默当空表）
        FileEngine wrongAlgo = new FileEngine().segmentStore(true)
                .segmentKey("xor-key").segmentCipher("aes-gcm");
        assertThrows(RuntimeException.class, () -> wrongAlgo.load("seg", csv.toString()));
    }

    /**
     * 测试实体（列顺序与种子 CSV 一致）。
     */
    public static class Row {
        private Long id;
        private String name;
        private String city;

        /**
         * 默认构造（框架反射实例化用）。
         */
        public Row() {
        }

        /**
         * @return 主键
         */
        public Long getId() {
            return id;
        }

        /**
         * @param value 主键
         */
        public void setId(Long value) {
            this.id = value;
        }

        /**
         * @return 名称
         */
        public String getName() {
            return name;
        }

        /**
         * @param value 名称
         */
        public void setName(String value) {
            this.name = value;
        }

        /**
         * @return 城市
         */
        public String getCity() {
            return city;
        }

        /**
         * @param value 城市
         */
        public void setCity(String value) {
            this.city = value;
        }
    }
}
