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
        Files.createDirectories(dir);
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
     * 加密模式的数据完整性：密文行前缀被改坏、或密文正文被篡改，都必须 fail-fast，
     * 不能按「损坏行」静默跳过（那会把篡改/损坏伪装成「少一行」）。
     */
    @Test
    void encryptedCorruptionFailsFastInsteadOfSkipping(@TempDir Path dir) throws Exception {
        // ① 前缀损坏：enc1~ 被改掉后按旧明文兼容直读，JSON 解析失败必须抛错
        Path csv = seedCsv(dir.resolve("prefix"), 40);
        FileEngine engine = new FileEngine().segmentStore(true).rowsPerSegment(20)
                .segmentKey("integrity-key").flushInterval(0);
        engine.load("seg", csv.toString());
        assertEquals(40, engine.count(engine.query(Row.class)));
        engine.close();

        Path segDir = Path.of(csv.toString() + ".d");
        Path part = null;
        try (Stream<Path> files = Files.list(segDir)) {
            part = files.filter(p -> p.getFileName().toString().endsWith(".seg")).findFirst().orElse(null);
        }
        assertTrue(part != null, "加密模式应写出 .seg 段");
        String content = Files.readString(part, StandardCharsets.UTF_8);
        assertTrue(content.startsWith("enc1~"), "加密段行应以 enc1~ 开头");
        Files.writeString(part, "xxxx~" + content.substring(5), StandardCharsets.UTF_8);

        FileEngine reopened = new FileEngine().segmentStore(true).segmentKey("integrity-key");
        try {
            RuntimeException ex = assertThrows(RuntimeException.class, () -> {
                reopened.load("seg", csv.toString());
                reopened.querySql("select id from seg");
            }, "前缀损坏的密文行不得被静默跳过");
            String msg = String.valueOf(ex.getMessage()) + " " + String.valueOf(ex.getCause());
            assertTrue(msg.contains("损坏") || msg.contains("解密"),
                    "错误信息应指向完整性损坏，实际=" + msg);
        } finally {
            try {
                reopened.close();
            } catch (RuntimeException ignore) {
                // 已抛错时 close 可能重复报错，测试关注上面的 fail-fast 语义
            }
        }

        // ② 密文正文篡改：GCM tag 不匹配，同样必须抛错
        Path dir2 = Files.createDirectories(dir.resolve("body"));
        Path csv2 = seedCsv(dir2, 40);
        FileEngine engine2 = new FileEngine().segmentStore(true).rowsPerSegment(20)
                .segmentKey("integrity-key").flushInterval(0);
        engine2.load("seg", csv2.toString());
        engine2.close();

        Path segDir2 = Path.of(csv2.toString() + ".d");
        Path part2 = null;
        try (Stream<Path> files = Files.list(segDir2)) {
            part2 = files.filter(p -> p.getFileName().toString().endsWith(".seg")).findFirst().orElse(null);
        }
        assertTrue(part2 != null, "加密模式应写出 .seg 段");
        String[] lines = Files.readString(part2, StandardCharsets.UTF_8).split("\n");
        assertTrue(lines.length > 0 && lines[0].startsWith("enc1~"), "第一行应为密文行");
        String first = lines[0];
        char flipped = first.charAt(20) == 'A' ? 'B' : 'A';
        lines[0] = first.substring(0, 20) + flipped + first.substring(21);
        Files.writeString(part2, String.join("\n", lines), StandardCharsets.UTF_8);

        FileEngine reopened2 = new FileEngine().segmentStore(true).segmentKey("integrity-key");
        try {
            assertThrows(RuntimeException.class, () -> {
                reopened2.load("seg", csv2.toString());
                reopened2.querySql("select id from seg");
            }, "密文正文篡改不得被读取结果掩盖");
        } finally {
            try {
                reopened2.close();
            } catch (RuntimeException ignore) {
                // 同上
            }
        }
    }

    /**
     * 旧明文段兼容：给分段目录加上密钥后重开，已有明文段（无 enc1~ 前缀的合法 JSON 行）
     * 仍必须可读——完整性加固只针对「解不出明文」的行，不能把历史明文数据当损坏。
     */
    @Test
    void legacyPlaintextReadableWhenKeyConfigured(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 120);
        FileEngine plain = new FileEngine().segmentStore(true).rowsPerSegment(50).flushInterval(0);
        plain.load("seg", csv.toString());
        assertEquals(120, plain.count(plain.query(Row.class)));
        plain.close();

        FileEngine encrypted = new FileEngine().segmentStore(true).rowsPerSegment(50)
                .segmentKey("new-key").flushInterval(0);
        encrypted.load("seg", csv.toString());
        assertEquals(120, encrypted.count(encrypted.query(Row.class)),
                "已有明文段在配了密钥后仍必须可读（兼容路径）");
        encrypted.close();
    }

    /**
     * 重开时未显式给 segmentSize：必须沿用 meta 记录的字节上限，
     * 否则重启后追加写会静默退回「只按行数切段」，把配置丢掉。
     */
    @Test
    void segmentSizeInheritsFromMetaOnReopen(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 100);
        long limit = 1024;
        FileEngine first = new FileEngine().segmentStore(true).rowsPerSegment(100_000)
                .segmentSize(limit).flushInterval(0);
        first.load("seg", csv.toString());
        first.close();

        FileEngine reopened = new FileEngine().segmentStore(true).rowsPerSegment(100_000).flushInterval(0);
        reopened.load("seg", csv.toString());
        for (int i = 101; i <= 160; i++) {
            Row row = new Row();
            row.setId((long) i);
            row.setName("user" + i);
            row.setCity("city" + (i % 5));
            reopened.insert(Row.class, row);
        }
        assertEquals(160, reopened.count(reopened.query(Row.class)));
        reopened.close();

        Path segDir = Path.of(csv.toString() + ".d");
        long maxSize = 0;
        int count = 0;
        try (Stream<Path> files = Files.list(segDir)) {
            for (Path p : files.filter(x -> x.getFileName().toString().endsWith(".jsonl")).toList()) {
                count++;
                maxSize = Math.max(maxSize, Files.size(p));
            }
        }
        assertTrue(count > 2, "重开追加后仍应按字节切多段，实际=" + count);
        assertTrue(maxSize <= limit + 200, "沿用 meta 字节上限后单段不应显著超限，最大=" + maxSize);
    }

    /**
     * 重开时未显式给 rowsPerSegment：沿用 meta 里记录的每段行数，追加写继续按该行数切段。
     */
    @Test
    void rowsPerSegmentInheritsFromMetaOnReopen(@TempDir Path dir) throws Exception {
        Path csv = seedCsv(dir, 100);
        FileEngine first = new FileEngine().segmentStore(true).rowsPerSegment(10).flushInterval(0);
        first.load("seg", csv.toString());
        first.close();
        long before = segmentsOf(csv);

        FileEngine reopened = new FileEngine().segmentStore(true).flushInterval(0);
        reopened.load("seg", csv.toString());
        for (int i = 101; i <= 135; i++) {
            Row row = new Row();
            row.setId((long) i);
            row.setName("user" + i);
            row.setCity("city" + (i % 5));
            reopened.insert(Row.class, row);
        }
        assertEquals(135, reopened.count(reopened.query(Row.class)));
        reopened.close();
        long after = segmentsOf(csv);
        assertTrue(after >= before + 3, "沿用 meta 的每段 10 行后追加 35 行应新增至少 3 段，实际 " + before + "->" + after);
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
