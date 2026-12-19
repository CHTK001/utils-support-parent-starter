package com.chua.common.support.network.download.extractor.zip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自研 ZIP 实现与 JDK 自带 {@code java.util.zip} 的能力全覆盖对齐测试。
 *
 * <p>覆盖口径：JDK 能读能写的所有 ZIP 形态，自研实现都必须等价覆盖——</p>
 * <ul>
 *   <li>读方向：{@link ZipReader} 对齐 {@link ZipFile}（中央目录、元数据、注释、extra、Zip64、
 *       损坏 CRC、未知压缩方法）；{@link ZipStreamReader} 对齐 {@link ZipInputStream}
 *       （本地头顺序读、data descriptor、无中央目录流、空流、中途切换条目）。</li>
 *   <li>写方向：{@link ZipWriter} 产出由 JDK 的 {@link ZipFile}/{@link ZipInputStream} 读回
 *       （STORED 不能带 descriptor 的约束、DEFLATE、Zip64、UTF-8 名称/注释、自定义 extra、
 *       DOS 时间、目录/空条目）。</li>
 * </ul>
 * <p>断言全部落在「条目名 / 解压后字节 / CRC / 尺寸 / 元数据 / 双方都接受或拒绝」这些业务结论上，
 * 不使用桩，全部是本机文件与内存流。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ZipJdkParityTest {

    /**
     * JDK 写的混合归档（STORED + DEFLATE，中文名/目录/空条目/注释/extra）→ 自研读，
     * 并把每个条目的元数据逐项与 JDK {@link ZipFile} 对齐。
     */
    @Test
    void readsArchiveWrittenByJdk(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("jdk-mixed.zip").toFile();
        byte[] text = "hello 世界".getBytes(StandardCharsets.UTF_8);
        byte[] binary = new byte[4096];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (i * 31);
        }
        byte[] extra = {(byte) 0xCA, (byte) 0xFE, 0x04, 0x00, 0x01, 0x02, 0x03, 0x04};
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            out.setComment("中文归档注释");
            out.putNextEntry(new ZipEntry("plain.txt"));
            out.write(text);
            out.closeEntry();

            ZipEntry stored = new ZipEntry("stored.bin");
            stored.setMethod(ZipEntry.STORED);
            stored.setSize(binary.length);
            stored.setCompressedSize(binary.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(binary);
            stored.setCrc(crc.getValue());
            stored.setComment("entry comment");
            stored.setExtra(extra);
            out.putNextEntry(stored);
            out.write(binary);
            out.closeEntry();

            out.putNextEntry(new ZipEntry("中文目录/"));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("中文目录/内容.txt"));
            out.write("中文内容".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();

            out.putNextEntry(new ZipEntry("empty.txt"));
            out.closeEntry();
        }

        List<String> jdkNames = new ArrayList<>();
        try (ZipFile zip = new ZipFile(archive)) {
            assertEquals("中文归档注释", zip.getComment());
            List<ZipEntryMeta> entries;
            try (ZipReader reader = new ZipReader(archive)) {
                entries = reader.entries();
                assertEquals("中文归档注释", reader.comment(), "归档注释必须与 JDK getComment() 一致");
                assertTrue(reader.entries().stream().anyMatch(ZipEntryMeta::directory), "必须识别目录条目");

                zip.stream().forEach(entry -> jdkNames.add(entry.getName()));
                assertEquals(jdkNames, entries.stream().map(ZipEntryMeta::name).toList(),
                        "条目顺序与名称必须和 JDK 一致");
                assertEquals(jdkNames.size(), entries.size());

                for (ZipEntryMeta meta : entries) {
                    ZipEntry jdk = zip.getEntry(meta.name());
                    assertNotNull(jdk, "JDK 必须存在条目：" + meta.name());
                    assertEquals(jdk.getMethod(), meta.actualMethod(), "压缩方法：" + meta.name());
                    assertEquals(jdk.getSize(), meta.size(), "未压缩尺寸：" + meta.name());
                    assertEquals(jdk.getCompressedSize(), meta.compressedSize(), "压缩后尺寸：" + meta.name());
                    assertEquals(jdk.getCrc(), meta.crc(), "CRC：" + meta.name());
                    assertEquals(jdk.getComment() == null ? "" : jdk.getComment(), meta.comment(),
                            "条目注释：" + meta.name());
                    byte[] jdkExtra = jdk.getExtra() == null ? new byte[0] : jdk.getExtra();
                    assertArrayEquals(jdkExtra, meta.extra(), "extra field：" + meta.name());
                    assertEquals(jdk.isDirectory(), meta.directory(), "目录判定：" + meta.name());
                    assertEquals(ZipFormat.dosDateTime(jdk.getTimeLocal()), meta.dosTime(),
                            "DOS 时间必须与 JDK getTimeLocal 往返一致：" + meta.name());

                    byte[] expected = jdk.isDirectory() ? new byte[0] : jdkRead(zip, meta.name());
                    assertArrayEquals(expected, reader.readAll(meta, null), "条目内容：" + meta.name());
                }
                ZipEntryMeta storedMeta = entries.stream()
                        .filter(item -> item.name().equals("stored.bin")).findFirst().orElse(null);
                assertNotNull(storedMeta, "必须能定位 stored.bin");
                assertEquals("entry comment", storedMeta.comment(), "条目注释必须被读到");
                assertArrayEquals(extra, storedMeta.extra(), "自定义 extra field 必须被读到");
            }
        }
    }

    /**
     * JDK 流式写（数据描述符：条目不预设 size/CRC，含 DEFLATE/UTF-8/目录/空条目/大块数据）→ 自研读。
     */
    @Test
    void readsJdkDataDescriptorArchive(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("jdk-descriptor.zip").toFile();
        byte[] payload = "streamed with data descriptor 流式数据".getBytes(StandardCharsets.UTF_8);
        byte[] big = new byte[200_000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 251);
        }
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            out.setMethod(ZipOutputStream.DEFLATED);
            out.putNextEntry(new ZipEntry("streamed.txt"));
            out.write(payload);
            out.closeEntry();
            out.putNextEntry(new ZipEntry("big.bin"));
            out.write(big);
            out.closeEntry();
            out.putNextEntry(new ZipEntry("dir/"));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("empty.txt"));
            out.closeEntry();
        }
        // 确认 JDK 确实写了 data descriptor 标志位（本地头 flags 在 offset 6..7）
        byte[] raw = Files.readAllBytes(archive.toPath());
        int flags = (raw[6] & 0xFF) | ((raw[7] & 0xFF) << 8);
        assertTrue((flags & 8) != 0, "夹具必须带 data descriptor 标志");
        try (ZipReader reader = new ZipReader(archive)) {
            assertEquals(4, reader.entries().size());
            for (ZipEntryMeta meta : reader.entries()) {
                if (meta.directory() || meta.name().equals("empty.txt")) {
                    assertEquals(0, reader.readAll(meta, null).length);
                    continue;
                }
                byte[] expected = meta.name().equals("big.bin") ? big : payload;
                assertArrayEquals(expected, reader.readAll(meta, null), "数据描述符条目内容：" + meta.name());
            }
        }
    }

    /**
     * JDK 写的 Zip64（条目数 &gt; 65535）→ 自研读。
     */
    @Test
    void readsJdkZip64Archive(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("jdk-zip64.zip").toFile();
        int count = 70_000;
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            for (int i = 0; i < count; i++) {
                out.putNextEntry(new ZipEntry("e/" + i + ".txt"));
                out.closeEntry();
            }
        }
        try (ZipReader reader = new ZipReader(archive)) {
            assertEquals(count, reader.entries().size(), "Zip64 归档条目数必须与 JDK 一致");
            assertEquals("e/0.txt", reader.entries().get(0).name());
            ZipEntryMeta last = reader.entries().get(count - 1);
            assertEquals("e/" + (count - 1) + ".txt", last.name());
            assertEquals(0, reader.readAll(last, null).length, "Zip64 最后一条必须能定位并读出空内容");
        }
    }

    /**
     * 自研流式读（{@code ZipStreamReader}）顺序读 JDK 写的归档（STORED + DEFLATE + 目录 + 空 +
     * 中文名 + data descriptor），与 {@link ZipInputStream} 完全一致。
     */
    @Test
    void streamReaderMatchesJdkZipInputStream(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("jdk-stream.zip").toFile();
        byte[] storedPayload = "stored-in-jdk".getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            ZipEntry stored = new ZipEntry("0-stored.txt");
            stored.setMethod(ZipEntry.STORED);
            stored.setSize(storedPayload.length);
            stored.setCompressedSize(storedPayload.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(storedPayload);
            stored.setCrc(crc.getValue());
            out.putNextEntry(stored);
            out.write(storedPayload);
            out.closeEntry();
            for (int i = 1; i <= 4; i++) {
                out.putNextEntry(new ZipEntry("n" + i + ".txt"));
                out.write(("value-" + i).getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            out.putNextEntry(new ZipEntry("中文/目录/"));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("empty.bin"));
            out.closeEntry();
        }

        Map<String, byte[]> expected = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                expected.put(entry.getName(), readAll(in));
            }
        }

        Map<String, byte[]> actual = new LinkedHashMap<>();
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(archive.toPath()))) {
            ZipEntryMeta meta;
            while ((meta = reader.nextEntry()) != null) {
                actual.put(meta.name(), readAllStream(reader));
            }
        }

        assertEquals(expected.keySet(), actual.keySet(), "顺序读条目名必须与 ZipInputStream 一致");
        for (String name : expected.keySet()) {
            assertArrayEquals(expected.get(name), actual.get(name), "条目内容必须一致：" + name);
        }
    }

    /**
     * 流式读中途切换到下一条目：JDK {@code getNextEntry()} 会先读完并校验当前条目，
     * 自研 {@link ZipStreamReader#nextEntry()} 必须一致（部分读后跳过，不损后续条目）。
     */
    @Test
    void streamReaderSkipsPartialEntryLikeJdk(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("partial.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            out.putNextEntry(new ZipEntry("a.txt"));
            out.write("alpha-payload".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("b.txt"));
            out.write("beta-payload".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        byte[] firstTwo = new byte[2];
        String jdkSecond;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            assertEquals("a.txt", in.getNextEntry().getName());
            assertEquals(2, in.read(firstTwo));
            ZipEntry next = in.getNextEntry();
            assertNotNull(next);
            jdkSecond = next.getName();
            assertEquals("beta-payload", new String(readAll(in), StandardCharsets.UTF_8));
        }

        String ourSecond;
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(archive.toPath()))) {
            ZipEntryMeta first = reader.nextEntry();
            assertEquals("a.txt", first.name());
            byte[] buf = new byte[2];
            assertEquals(2, reader.read(buf, 0, 2));
            ZipEntryMeta second = reader.nextEntry();
            assertNotNull(second);
            ourSecond = second.name();
            assertEquals("beta-payload", new String(readAllStream(reader), StandardCharsets.UTF_8));
        }
        assertEquals(jdkSecond, ourSecond, "部分读后切条目，下一条目名必须与 JDK 一致");
    }

    /**
     * 自研写（STORED/DEFLATE + 中文名 + 目录 + 空条目 + 注释 + extra + DOS 时间）→ JDK 读回。
     */
    @Test
    void jdkReadsArchiveWrittenByOurs(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("ours.zip").toFile();
        byte[] text = "ours 内容".getBytes(StandardCharsets.UTF_8);
        byte[] dirContent = "空".getBytes(StandardCharsets.UTF_8);
        byte[] extra = {(byte) 0xCA, (byte) 0xFE, 0x04, 0x00, 0x11, 0x22, 0x33, 0x44};
        LocalDateTime localTime = LocalDateTime.of(2024, 5, 6, 7, 8, 10);
        int dosTime = ZipFormat.dosDateTime(localTime);
        try (ZipWriter writer = new ZipWriter(archive)) {
            writer.comment("ours 归档注释");
            writer.add(text, "text.txt",
                    new ZipWriter.EntryOptions("ours 条目注释", dosTime, extra, 0x81A40000L));
            writer.addDirectory("子目录/");
            writer.add(dirContent, "子目录/空.txt");
            writer.add(new byte[0], "empty.bin");
            writer.finish();
        }

        try (ZipFile zip = new ZipFile(archive)) {
            assertEquals("ours 归档注释", zip.getComment(), "中文归档注释必须被 JDK 读到");
            ZipEntry textEntry = zip.getEntry("text.txt");
            assertNotNull(textEntry);
            assertEquals("ours 条目注释", textEntry.getComment(), "条目注释必须被 JDK 读到");
            assertEquals(text.length, textEntry.getSize());
            assertEquals(localTime, textEntry.getTimeLocal(), "DOS 时间必须被 JDK 还原成同一本地时间");
            assertArrayEquals(extra, textEntry.getExtra(), "自定义 extra 必须被 JDK 读到");
            assertArrayEquals(text, jdkRead(zip, "text.txt"), "JDK 必须能解出我们的文本条目");
            assertArrayEquals(new byte[0], jdkRead(zip, "empty.bin"), "空条目必须一致");
            ZipEntry dirEntry = zip.getEntry("子目录/");
            assertNotNull(dirEntry, "目录条目必须被 JDK 识别");
            assertTrue(dirEntry.isDirectory(), "目录条目 isDirectory 必须为 true");
            assertEquals("子目录/空.txt", zip.getEntry("子目录/空.txt").getName(), "中文条目名必须保持原样");
            assertArrayEquals(dirContent, jdkRead(zip, "子目录/空.txt"),
                    "中文条目名与内容必须被 JDK 正确读到");
        }
    }

    /**
     * 自研写（OutputStream 形态）→ JDK {@code ZipInputStream} 顺序读回。
     */
    @Test
    void jdkStreamReadsArchiveWrittenToOutputStream(@TempDir Path dir) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipWriter writer = new ZipWriter(buffer)) {
            writer.add("one".getBytes(StandardCharsets.UTF_8), "one.txt");
            writer.addDirectory("目录/");
            writer.add("two".getBytes(StandardCharsets.UTF_8), "目录/two.txt");
            writer.finish();
        }
        Map<String, byte[]> expected = new LinkedHashMap<>();
        expected.put("one.txt", "one".getBytes(StandardCharsets.UTF_8));
        expected.put("目录/", new byte[0]);
        expected.put("目录/two.txt", "two".getBytes(StandardCharsets.UTF_8));
        Map<String, byte[]> actual = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(buffer.toByteArray()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                actual.put(entry.getName(), readAll(in));
            }
        }
        assertEquals(expected.keySet(), actual.keySet(), "JDK 顺序读条目名必须与写入一致");
        for (String name : expected.keySet()) {
            assertArrayEquals(expected.get(name), actual.get(name), "条目内容必须一致：" + name);
        }
    }

    /**
     * STORE 归档必须能被 JDK {@link ZipInputStream} 顺序读（JDK 明确拒绝 STORE + data descriptor）；
     * 含 Zip64 STORE（本地头 0xFFFFFFFF + 本地 Zip64 extra 真实尺寸）），自研流式读也必须能读。
     */
    @Test
    void storeArchivesAreSequentiallyReadableByJdkAndOurs(@TempDir Path dir) throws Exception {
        byte[] payload = "store-sequential-payload".getBytes(StandardCharsets.UTF_8);
        byte[] binary = new byte[70_000];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (i * 7);
        }
        Map<String, byte[]> expected = new LinkedHashMap<>();
        expected.put("s.txt", payload);
        expected.put("中文.bin", binary);
        expected.put("empty.bin", new byte[0]);

        for (boolean zip64 : new boolean[]{false, true}) {
            File archive = dir.resolve(zip64 ? "store-zip64.zip" : "store.zip").toFile();
            try (ZipWriter writer = new ZipWriter(archive)) {
                writer.level(0);
                if (zip64) {
                    writer.zip64(true);
                }
                writer.add(payload, "s.txt");
                writer.add(binary, "中文.bin");
                writer.add(new byte[0], "empty.bin");
                writer.finish();
            }
            try (ZipReader reader = new ZipReader(archive)) {
                for (ZipEntryMeta meta : reader.entries()) {
                    assertEquals(ZipFormat.METHOD_STORE, meta.actualMethod(), "level=0 必须是 STORE：" + meta.name());
                }
            }
            byte[] raw = Files.readAllBytes(archive.toPath());
            // 本地头 flags 在 offset 6..7：STORE 条目不能带 0x0008（data descriptor）
            int flags = (raw[6] & 0xFF) | ((raw[7] & 0xFF) << 8);
            assertEquals(0, flags & 8, "STORE 条目本地头不得带 data descriptor 标志（JDK ZipInputStream 拒绝）：zip64=" + zip64);

            // JDK ZipFile
            try (ZipFile zip = new ZipFile(archive)) {
                for (Map.Entry<String, byte[]> e : expected.entrySet()) {
                    assertArrayEquals(e.getValue(), jdkRead(zip, e.getKey()), "JDK ZipFile 读 STORE：" + e.getKey());
                }
            }
            // JDK ZipInputStream
            Map<String, byte[]> jdkStream = new LinkedHashMap<>();
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
                ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    jdkStream.put(entry.getName(), readAll(in));
                }
            }
            assertEntries(expected, jdkStream, "JDK ZipInputStream 读 STORE：zip64=" + zip64);

            // 自研 ZipStreamReader
            Map<String, byte[]> oursStream = new LinkedHashMap<>();
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(archive.toPath()))) {
                ZipEntryMeta meta;
                while ((meta = reader.nextEntry()) != null) {
                    oursStream.put(meta.name(), readAllStream(reader));
                }
            }
            assertEntries(expected, oursStream, "ZipStreamReader 读 STORE：zip64=" + zip64);

            // 自研 ZipReader
            try (ZipReader reader = new ZipReader(archive)) {
                for (ZipEntryMeta meta : reader.entries()) {
                    assertArrayEquals(expected.get(meta.name()), reader.readAll(meta, null),
                            "ZipReader 读 STORE：" + meta.name());
                }
            }
        }
    }

    /**
     * 强制 Zip64（DEFLATE + 8 字节 data descriptor + Zip64 EOCD）→ JDK 与自研都能读。
     */
    @Test
    void zip64ForcedArchiveIsReadableByJdkAndOurs(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("forced-zip64.zip").toFile();
        byte[] payload = "zip64-forced-payload".getBytes(StandardCharsets.UTF_8);
        try (ZipWriter writer = new ZipWriter(archive)) {
            writer.zip64(true).add(payload, "z.txt");
            writer.addDirectory("dir/");
            writer.add("second".getBytes(StandardCharsets.UTF_8), "dir/second.txt");
            writer.finish();
        }
        // JDK ZipFile
        try (ZipFile zip = new ZipFile(archive)) {
            assertArrayEquals(payload, jdkRead(zip, "z.txt"));
            assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), jdkRead(zip, "dir/second.txt"));
        }
        // JDK ZipInputStream
        Map<String, byte[]> jdkStream = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (!entry.getName().endsWith("/")) {
                    jdkStream.put(entry.getName(), readAll(in));
                }
            }
        }
        assertEquals(payload.length, jdkStream.get("z.txt").length);
        assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), jdkStream.get("dir/second.txt"));

        // 自研 ZipStreamReader + ZipReader
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(archive.toPath()))) {
            ZipEntryMeta meta = reader.nextEntry();
            assertEquals("z.txt", meta.name());
            assertArrayEquals(payload, readAllStream(reader));
            assertEquals("dir/", reader.nextEntry().name());
            ZipEntryMeta second = reader.nextEntry();
            assertEquals("dir/second.txt", second.name());
            assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), readAllStream(reader));
            assertNull(reader.nextEntry());
        }
        try (ZipReader reader = new ZipReader(archive)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null));
            assertArrayEquals("second".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(2), null));
        }
    }

    /**
     * 归档注释里出现 PK\x05\x06（EOCD 签名）时不能误判：JDK 与自研都要以「注释长度正好到文件末」为准。
     */
    @Test
    void archiveCommentContainingFakeEocdSignature(@TempDir Path dir) throws Exception {
        String fakeComment = "prefix PK\u0005\u0006 suffix-more-than-22-bytes-0123456789";
        File ours = dir.resolve("ours-fake-eocd.zip").toFile();
        try (ZipWriter writer = new ZipWriter(ours)) {
            writer.comment(fakeComment);
            writer.add("data-ours".getBytes(StandardCharsets.UTF_8), "a.txt");
            writer.finish();
        }
        try (ZipFile jdk = new ZipFile(ours); ZipReader reader = new ZipReader(ours)) {
            assertEquals(1, jdk.size());
            assertEquals(fakeComment, jdk.getComment(), "JDK 必须原样读回包含假 EOCD 签名的注释");
            assertEquals(1, reader.entries().size(), "自研读不得把注释中的假 EOCD 当结束标记");
            assertEquals(fakeComment, reader.comment());
            assertArrayEquals("data-ours".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(0), null));
        }

        File jdkArchive = dir.resolve("jdk-fake-eocd.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jdkArchive.toPath()))) {
            out.setComment(fakeComment);
            out.putNextEntry(new ZipEntry("b.txt"));
            out.write("data-jdk".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (ZipFile jdk = new ZipFile(jdkArchive); ZipReader reader = new ZipReader(jdkArchive)) {
            assertEquals(fakeComment, jdk.getComment());
            assertEquals(1, reader.entries().size(), "JDK 写的假 EOCD 注释也必须能解析");
            assertEquals(fakeComment, reader.comment());
            assertArrayEquals("data-jdk".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(0), null));
        }
    }

    /**
     * 只有本地头的流（无中央目录/EOCD）与空流：JDK {@link ZipInputStream} 能顺序读完并在结束时返回 null，
     * 自研 {@link ZipStreamReader} 必须同口径（不能把干净的流结束抛成 EOFException）。
     */
    @Test
    void emptyAndLocalOnlyStreamsMatchJdkZipInputStream(@TempDir Path dir) throws Exception {
        // 空流
        byte[] empty = new byte[0];
        String jdkEmpty;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(empty))) {
            jdkEmpty = in.getNextEntry() == null ? "null" : "not-null";
        }
        String ourEmpty;
        try (ZipStreamReader reader = new ZipStreamReader(new ByteArrayInputStream(empty))) {
            ourEmpty = reader.nextEntry() == null ? "null" : "not-null";
        }
        assertEquals("null", jdkEmpty);
        assertEquals(jdkEmpty, ourEmpty, "空流必须返回 null 而不是抛异常");

        // 只有本地头 + data descriptor 的流
        File archive = dir.resolve("local-only.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            out.putNextEntry(new ZipEntry("x.txt"));
            out.write("local-one".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("y.txt"));
            out.write("local-two".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        byte[] all = Files.readAllBytes(archive.toPath());
        int eocd = lastIndexOf(all, new byte[]{0x50, 0x4b, 0x05, 0x06});
        assertTrue(eocd > 0);
        long cdOffset = (all[eocd + 16] & 0xFFL) | ((all[eocd + 17] & 0xFFL) << 8)
                | ((all[eocd + 18] & 0xFFL) << 16) | ((all[eocd + 19] & 0xFFL) << 24);
        byte[] localOnly = Arrays.copyOf(all, (int) cdOffset);

        Map<String, byte[]> jdkRead = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(localOnly))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                jdkRead.put(entry.getName(), readAll(in));
            }
        }
        Map<String, byte[]> ourRead = new LinkedHashMap<>();
        try (ZipStreamReader reader = new ZipStreamReader(new ByteArrayInputStream(localOnly))) {
            ZipEntryMeta meta;
            while ((meta = reader.nextEntry()) != null) {
                ourRead.put(meta.name(), readAllStream(reader));
            }
        }
        assertEquals(jdkRead.keySet(), ourRead.keySet(), "无中央目录流必须和 JDK 流式读给出相同条目");
        assertEquals("local-one", new String(jdkRead.get("x.txt"), StandardCharsets.UTF_8));
        for (String name : jdkRead.keySet()) {
            assertArrayEquals(jdkRead.get(name), ourRead.get(name), "无中央目录流内容：" + name);
        }

        // 垃圾流/尾随垃圾：JDK ZipInputStream 返回 null（不抛异常），自研流式读同口径
        byte[] garbage = new byte[40];
        garbage[0] = 0x11;
        ZipEntry jdkGarbage;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(garbage))) {
            jdkGarbage = in.getNextEntry();
        }
        ZipEntryMeta ourGarbage;
        try (ZipStreamReader reader = new ZipStreamReader(new ByteArrayInputStream(garbage))) {
            ourGarbage = reader.nextEntry();
        }
        assertNull(jdkGarbage, "JDK ZipInputStream 对垃圾流应返回 null");
        assertNull(ourGarbage, "自研 ZipStreamReader 对垃圾流必须与 JDK 一致返回 null");
    }

    /**
     * 未知压缩方法：JDK {@code ZipFile} 打开即拒绝；自研 {@link ZipReader} 也必须拒绝，不能把未知方法当 STORE 读。
     */
    @Test
    void unsupportedCompressionMethodIsRejected(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("method12.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            out.putNextEntry(new ZipEntry("a.txt"));
            out.write("method-probe".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        byte[] raw = Files.readAllBytes(archive.toPath());
        // 本地头方法字段在 8..9
        raw[8] = 12;
        raw[9] = 0;
        // 中央目录方法字段在 CD + 10..11
        int cd = indexOf(raw, new byte[]{0x50, 0x4b, 0x01, 0x02});
        assertTrue(cd > 0);
        raw[cd + 10] = 12;
        raw[cd + 11] = 0;
        File patched = dir.resolve("method12-patched.zip").toFile();
        Files.write(patched.toPath(), raw);

        assertThrows(ZipException.class, () -> new ZipFile(patched), "JDK ZipFile 必须拒绝方法 12");
        IOException ours = assertThrows(IOException.class, () -> new ZipReader(patched),
                "自研 ZipReader 必须拒绝未知压缩方法（不能当 STORE 读）");
        assertTrue(ours.getMessage() != null && !ours.getMessage().isEmpty());

        assertThrows(ZipException.class, () -> {
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(patched.toPath()))) {
                in.getNextEntry();
                readAll(in);
            }
        }, "JDK ZipInputStream 必须拒绝方法 12");
        assertThrows(IOException.class, () -> {
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(patched.toPath()))) {
                reader.nextEntry();
            }
        }, "自研 ZipStreamReader 必须拒绝方法 12");
    }

    /**
     * 损坏 CRC 的数据：JDK 与自研的 ZipFile 式、ZipInputStream 式读都要报错（不能静默返回脏数据）。
     */
    @Test
    void corruptedCrcIsRejectedByJdkAndOurs(@TempDir Path dir) throws Exception {
        File archive = dir.resolve("crc.zip").toFile();
        byte[] payload = "crc-payload-content".getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            ZipEntry entry = new ZipEntry("c.txt");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(payload.length);
            entry.setCompressedSize(payload.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(payload);
            entry.setCrc(crc.getValue());
            out.putNextEntry(entry);
            out.write(payload);
            out.closeEntry();
        }
        byte[] raw = Files.readAllBytes(archive.toPath());
        int position = indexOf(raw, payload);
        assertTrue(position > 0, "STORE 条目应能定位明文数据");
        raw[position] ^= 0x01;
        File corrupted = dir.resolve("crc-corrupted.zip").toFile();
        Files.write(corrupted.toPath(), raw);

        // 注：JDK 25 的 ZipFile.getInputStream 不校验 CRC（只有 ZipInputStream 校验）；
        // 自研 ZipReader 额外做了 CRC 校验（更严格），这里断言双方都拒绝的层次：
        // JDK ZipInputStream 与自研 ZipStreamReader/ZipReader 都必须检测到损坏。
        try (ZipReader reader = new ZipReader(corrupted)) {
            assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), null),
                    "自研 ZipReader 必须检测 CRC 损坏");
        }
        assertThrows(ZipException.class, () -> {
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(corrupted.toPath()))) {
                in.getNextEntry();
                readAll(in);
            }
        }, "JDK ZipInputStream 必须检测 CRC 损坏");
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(corrupted.toPath()))) {
            reader.nextEntry();
            assertThrows(IOException.class, () -> readAllStream(reader), "自研 ZipStreamReader 必须检测 CRC 损坏");
        }
    }

    /**
     * 非 UTF-8 字符集（GBK）读写：对齐 JDK {@code ZipFile(File, Charset)} /
     * {@code ZipInputStream(InputStream, Charset)} / {@code ZipOutputStream(OutputStream, Charset)}，
     * 且非 UTF-8 时不置 EFS（0x0800）标志位。
     */
    @Test
    void charsetArchivesMatchJdk(@TempDir Path dir) throws Exception {
        java.nio.charset.Charset gbk = java.nio.charset.Charset.forName("GBK");
        byte[] content = "中文内容".getBytes(StandardCharsets.UTF_8);

        // JDK 用 GBK 写 → JDK/自研读
        File jdkArchive = dir.resolve("jdk-gbk.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jdkArchive.toPath()), gbk)) {
            out.setComment("归档注释");
            ZipEntry entry = new ZipEntry("中文.txt");
            entry.setComment("条目注释");
            out.putNextEntry(entry);
            out.write(content);
            out.closeEntry();
        }
        try (ZipFile jdk = new ZipFile(jdkArchive, gbk); ZipReader ours = new ZipReader(jdkArchive, gbk)) {
            assertEquals(1, ours.entries().size());
            ZipEntryMeta meta = ours.entries().get(0);
            ZipEntry jdkEntry = jdk.getEntry("中文.txt");
            assertNotNull(jdkEntry, "JDK(GBK) 必须能定位中文条目");
            assertEquals(jdkEntry.getName(), meta.name(), "GBK 条目名必须与 JDK 一致");
            assertEquals(jdkEntry.getComment(), meta.comment(), "GBK 条目注释必须与 JDK 一致");
            assertEquals(jdk.getComment(), ours.comment(), "GBK 归档注释必须与 JDK 一致");
            assertArrayEquals(jdkRead(jdk, "中文.txt"), ours.readAll(meta, null));
        }
        try (ZipInputStream jdkIn = new ZipInputStream(Files.newInputStream(jdkArchive.toPath()), gbk);
             ZipStreamReader oursIn = new ZipStreamReader(Files.newInputStream(jdkArchive.toPath()), gbk)) {
            ZipEntry jdkEntry = jdkIn.getNextEntry();
            ZipEntryMeta oursMeta = oursIn.nextEntry();
            assertEquals(jdkEntry.getName(), oursMeta.name(), "GBK 流式读条目名必须与 JDK 一致");
            assertArrayEquals(readAll(jdkIn), readAllStream(oursIn));
        }

        // 自研用 GBK 写 → JDK(GBK) / 自研读，且不得置 EFS
        File oursArchive = dir.resolve("ours-gbk.zip").toFile();
        try (ZipWriter writer = new ZipWriter(oursArchive, gbk)) {
            writer.comment("归档注释");
            writer.add(content, "中文.txt", new ZipWriter.EntryOptions("条目注释", null, null, 0));
        }
        byte[] raw = Files.readAllBytes(oursArchive.toPath());
        int flags = (raw[6] & 0xFF) | ((raw[7] & 0xFF) << 8);
        assertEquals(0, flags & ZipFormat.FLAG_UTF8, "非 UTF-8 字符集不得置 UTF-8(EFS) 标志位");
        try (ZipFile jdk = new ZipFile(oursArchive, gbk)) {
            ZipEntry entry = jdk.getEntry("中文.txt");
            assertNotNull(entry, "JDK(GBK) 必须能读自研的 GBK 归档");
            assertEquals("条目注释", entry.getComment());
            assertEquals("归档注释", jdk.getComment());
            assertArrayEquals(content, jdkRead(jdk, "中文.txt"));
        }
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(oursArchive.toPath()), gbk)) {
            ZipEntry entry = in.getNextEntry();
            assertEquals("中文.txt", entry.getName());
            assertArrayEquals(content, readAll(in));
        }
        try (ZipReader own = new ZipReader(oursArchive, gbk)) {
            assertEquals("中文.txt", own.entries().get(0).name());
            assertEquals("条目注释", own.entries().get(0).comment());
            assertEquals("归档注释", own.comment());
            assertArrayEquals(content, own.readAll(own.entries().get(0), null));
        }
    }

    /**
     * 单归档内按条目混用 STORE / DEFLATE（对齐 JDK {@code ZipEntry#setMethod}），
     * 以及全局 level=0 但显式要求 DEFLATE 的条目；JDK 与自研的所有读法都要能读。
     */
    @Test
    void perEntryMethodsAreMixedLikeJdk(@TempDir Path dir) throws Exception {
        byte[] storedData = "stored-entry-payload".getBytes(StandardCharsets.UTF_8);
        byte[] deflateData = "deflated-entry-payload-中文".getBytes(StandardCharsets.UTF_8);
        File archive = dir.resolve("mixed-methods.zip").toFile();
        try (ZipWriter writer = new ZipWriter(archive)) {
            writer.level(6);
            writer.add(storedData, "stored.bin",
                    new ZipWriter.EntryOptions(null, null, null, 0, ZipFormat.METHOD_STORE));
            writer.add(deflateData, "deflated.bin");
            writer.add("zero-deflate".getBytes(StandardCharsets.UTF_8), "deflated-zero.bin",
                    new ZipWriter.EntryOptions(null, null, null, 0, ZipFormat.METHOD_DEFLATE));
        }
        try (ZipFile jdk = new ZipFile(archive)) {
            assertEquals(ZipFormat.METHOD_STORE, jdk.getEntry("stored.bin").getMethod(), "显式 STORE 条目方法必须为 0");
            assertEquals(ZipFormat.METHOD_DEFLATE, jdk.getEntry("deflated.bin").getMethod(), "默认条目方法必须为 8");
            assertEquals(ZipFormat.METHOD_DEFLATE, jdk.getEntry("deflated-zero.bin").getMethod());
            assertArrayEquals(storedData, jdkRead(jdk, "stored.bin"));
            assertArrayEquals(deflateData, jdkRead(jdk, "deflated.bin"));
            assertArrayEquals("zero-deflate".getBytes(StandardCharsets.UTF_8), jdkRead(jdk, "deflated-zero.bin"));
        }
        Map<String, byte[]> expected = new LinkedHashMap<>();
        expected.put("stored.bin", storedData);
        expected.put("deflated.bin", deflateData);
        expected.put("deflated-zero.bin", "zero-deflate".getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> jdkStream = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                jdkStream.put(entry.getName(), readAll(in));
            }
        }
        assertEntries(expected, jdkStream, "JDK ZipInputStream 读混合方法归档");

        Map<String, byte[]> oursStream = new LinkedHashMap<>();
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(archive.toPath()))) {
            ZipEntryMeta meta;
            while ((meta = reader.nextEntry()) != null) {
                oursStream.put(meta.name(), readAllStream(reader));
            }
        }
        assertEntries(expected, oursStream, "ZipStreamReader 读混合方法归档");

        try (ZipReader reader = new ZipReader(archive)) {
            for (ZipEntryMeta meta : reader.entries()) {
                assertArrayEquals(expected.get(meta.name()), reader.readAll(meta, null),
                        "ZipReader 读混合方法归档：" + meta.name());
            }
        }

        // 全局 level=0 但显式要求 DEFLATE：必须按 DEFLATE(0) 写，不得退化成 STORE
        File zeroDeflate = dir.resolve("zero-deflate.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zeroDeflate)) {
            writer.level(Deflater.NO_COMPRESSION);
            writer.add("level-zero-deflate".getBytes(StandardCharsets.UTF_8), "z.txt",
                    new ZipWriter.EntryOptions(null, null, null, 0, ZipFormat.METHOD_DEFLATE));
        }
        try (ZipFile jdk = new ZipFile(zeroDeflate)) {
            assertEquals(ZipFormat.METHOD_DEFLATE, jdk.getEntry("z.txt").getMethod(),
                    "level=0 + 显式 DEFLATE 仍必须是 DEFLATE 方法");
            assertArrayEquals("level-zero-deflate".getBytes(StandardCharsets.UTF_8), jdkRead(jdk, "z.txt"));
        }
    }

    /**
     * 文件来源条目（{@code add(File)}）的 STORE/DEFLATE 写入都能被 JDK 读回。
     */
    @Test
    void fileEntriesRoundTripWithJdk(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("source.bin");
        byte[] data = new byte[20_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 13 + 7);
        }
        Files.write(source, data);
        for (boolean store : new boolean[]{true, false}) {
            File archive = dir.resolve(store ? "file-store.zip" : "file-deflate.zip").toFile();
            try (ZipWriter writer = new ZipWriter(archive)) {
                writer.level(6).add(source.toFile(), "src.bin",
                        new ZipWriter.EntryOptions(null, null, null, 0,
                                store ? ZipFormat.METHOD_STORE : ZipFormat.METHOD_DEFLATE));
            }
            try (ZipFile jdk = new ZipFile(archive)) {
                assertEquals(store ? ZipFormat.METHOD_STORE : ZipFormat.METHOD_DEFLATE,
                        jdk.getEntry("src.bin").getMethod(), "文件条目方法必须与选项一致");
                assertArrayEquals(data, jdkRead(jdk, "src.bin"), "JDK 必须能读回文件条目");
            }
            try (ZipReader own = new ZipReader(archive)) {
                assertArrayEquals(data, own.readAll(own.entries().get(0), null), "自研读文件条目必须一致");
            }
        }
    }

    /**
     * 前置数据（自解压头等附加字节）：JDK {@code ZipFile} 支持，自研 {@link ZipReader} 也必须能读
     * （含强制 Zip64 的前置归档）。
     */
    @Test
    void prefixedArchiveIsReadableLikeJdk(@TempDir Path dir) throws Exception {
        for (boolean zip64 : new boolean[]{false, true}) {
            File plain = dir.resolve(zip64 ? "plain-z64.zip" : "plain.zip").toFile();
            byte[] payload = "prefixed-content".getBytes(StandardCharsets.UTF_8);
            try (ZipWriter writer = new ZipWriter(plain)) {
                if (zip64) {
                    writer.zip64(true);
                }
                writer.comment("prefixed");
                writer.add(payload, "p.txt");
            }
            byte[] zipBytes = Files.readAllBytes(plain.toPath());
            byte[] prefix = new byte[123];
            Arrays.fill(prefix, (byte) 'X');
            byte[] prefixed = new byte[prefix.length + zipBytes.length];
            System.arraycopy(prefix, 0, prefixed, 0, prefix.length);
            System.arraycopy(zipBytes, 0, prefixed, prefix.length, zipBytes.length);
            File archive = dir.resolve(zip64 ? "prefixed-z64.zip" : "prefixed.zip").toFile();
            Files.write(archive.toPath(), prefixed);

            if (!zip64) {
                // JDK 25 的 ZipFile 支持普通前置数据归档（Zip64 前置归档 JDK 自身报 bad central directory size，不要求对齐）
                byte[] jdkContent;
                try (ZipFile jdk = new ZipFile(archive)) {
                    assertEquals(1, jdk.size());
                    assertEquals("prefixed", jdk.getComment());
                    jdkContent = jdkRead(jdk, "p.txt");
                }
                assertArrayEquals(payload, jdkContent, "JDK 读前置数据归档必须先对齐");
            }
            try (ZipReader ours = new ZipReader(archive)) {
                assertEquals(1, ours.entries().size(), "前置数据归档必须能定位中央目录（zip64=" + zip64 + "）");
                assertEquals("prefixed", ours.comment());
                assertArrayEquals(payload, ours.readAll(ours.entries().get(0), null),
                        "前置数据归档内容必须一致（zip64=" + zip64 + "）");
            }
        }
    }

    private static void assertEntries(Map<String, byte[]> expected, Map<String, byte[]> actual, String message) {
        assertEquals(expected.keySet(), actual.keySet(), message + " 条目名");
        for (Map.Entry<String, byte[]> entry : expected.entrySet()) {
            assertArrayEquals(entry.getValue(), actual.get(entry.getKey()), message + " 内容：" + entry.getKey());
        }
    }

    private static Map<String, byte[]> jdkReadAll(File archive) throws Exception {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(archive)) {
            zip.stream().forEach(entry -> {
                try {
                    result.put(entry.getName(), entry.isDirectory() ? new byte[0] : jdkRead(zip, entry.getName()));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        return result;
    }

    private static byte[] jdkRead(ZipFile zip, String name) throws Exception {
        try (InputStream in = zip.getInputStream(zip.getEntry(name))) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] readAllStream(ZipStreamReader reader) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = reader.read(buffer, 0, buffer.length)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static int indexOf(byte[] data, byte[] pattern) {
        outer:
        for (int i = 0; i + pattern.length <= data.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, byte[] pattern) {
        outer:
        for (int i = data.length - pattern.length; i >= 0; i--) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
