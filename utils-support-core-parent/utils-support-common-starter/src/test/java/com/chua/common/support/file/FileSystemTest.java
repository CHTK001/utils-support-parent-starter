package com.chua.common.support.file;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileSystem} 门户测试：格式化的真实读写往返。
 *
 * <p>门户口径：调用方只经 {@link FileSystem#create(String)} / {@link FileSystem#auto(File)}
 * 取实现，用 {@code write(file).write(data).finish()} 写、{@code read(file).read()} 读；
 * 因此断言落在「写出去的文件能被读回原数据」，不测各实现的内部解析器。</p>
 *
 * <p>覆盖 common 自带的 6 个本地格式（csv / json / xml / txt / zip / tar）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FileSystemTest {

    /**
     * 两行测试数据。
     *
     * @return 行
     */
    private static List<Map<String, Object>> rows() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("id", 1);
        first.put("name", "张三");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("id", 2);
        second.put("name", "李四");
        return List.of(first, second);
    }

    /**
     * 注册表：本地格式全部可按名取到，类型名自洽，未知格式返回 null。
     */
    @Test
    void createResolvesLocalFormats() {
        for (String type : new String[]{"csv", "json", "xml", "txt", "zip", "tar"}) {
            FileSystem fileSystem = FileSystem.create(type);
            assertNotNull(fileSystem, "格式未注册: " + type);
            assertNotNull(fileSystem.getType(), "getType 不得为 null: " + type);
            assertFalse(fileSystem.getType().isBlank(), "getType 不得为空白: " + type);
        }

        // zip 与 archive 共用同一实现，getType 仍报自身格式
        assertEquals("zip", FileSystem.create("archive").getType(),
                "archive 别名必须解析到 zip 实现");

        assertNull(FileSystem.create("no-such-format"));
        assertNull(FileSystem.create(""));
    }

    /**
     * 扩展名自动匹配：已知别名映射到对应实现，未知/缺失必须显式报错而不是返回 null。
     */
    @Test
    void autoMapsExtensionAndRejectsUnsupported() {
        assertEquals("csv", FileSystem.auto(new File("data.tsv")).getType(), "tsv 必须映射到 csv");
        assertEquals("json", FileSystem.auto(new File("data.json5")).getType(), "json5 必须映射到 json");
        assertEquals("csv", FileSystem.auto(new File("data.csv")).getType());

        UnsupportedOperationException unknown = assertThrows(UnsupportedOperationException.class,
                () -> FileSystem.auto(new File("data.no-such-ext")),
                "未注册扩展名必须显式报错");
        assertTrue(unknown.getMessage().contains("data.no-such-ext"),
                "错误信息必须带出文件名: " + unknown.getMessage());

        assertThrows(UnsupportedOperationException.class,
                () -> FileSystem.auto(new File("noextension")),
                "无扩展名必须显式报错");
    }

    /**
     * CSV 往返：单行写入不得被静默丢弃（历史 bug：产出 0 字节文件）。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void csvRoundTripKeepsEveryRow(@TempDir Path dir) throws Exception {
        File file = dir.resolve("rows.csv").toFile();
        FileSystem csv = FileSystem.create("csv");
        csv.write(file).withHeader(true)
                .write(rows().get(0))
                .write(rows().get(1))
                .finish();

        assertTrue(file.length() > 0, "CSV 写入不得产出空文件");
        String text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        assertTrue(text.contains("id"), "必须写出表头: " + text);
        assertTrue(text.contains("张三") && text.contains("李四"), "必须写出全部数据行: " + text);

        Object read = csv.read(file).read();
        assertNotNull(read, "读回结果不得为 null");
        List<?> list = (List<?>) read;
        assertEquals(2, list.size(), "读回行数必须等于写入行数，实际 " + list);
        assertEquals("张三", ((Map<?, ?>) list.get(0)).get("name"));
        assertEquals("李四", ((Map<?, ?>) list.get(1)).get("name"));
    }

    /**
     * JSON / XML / TXT 三种结构化文本的往返：类型与值都要还原。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void structuredTextFormatsRoundTrip(@TempDir Path dir) throws Exception {
        for (String type : new String[]{"json", "xml", "txt"}) {
            File file = dir.resolve("rows." + type).toFile();
            FileSystem fileSystem = FileSystem.create(type);
            assertNotNull(fileSystem);

            var builder = fileSystem.write(file);
            builder.withHeader(true);
            for (Map<String, Object> row : rows()) {
                builder.write(row);
            }
            builder.finish();
            assertTrue(file.length() > 0, type + " 写入不得产出空文件");

            Object read = fileSystem.read(file).read();
            assertNotNull(read, type + " 读回结果不得为 null");
            List<?> list = (List<?>) read;
            assertEquals(2, list.size(), type + " 读回行数不符，实际 " + list);
            assertEquals("1", String.valueOf(((Map<?, ?>) list.get(0)).get("id")),
                    type + " 首行 id 不符（XML 无类型信息，按文本还原属预期）");
            assertEquals("李四", String.valueOf(((Map<?, ?>) list.get(1)).get("name")), type + " 次行 name 不符");
        }
    }

    /**
     * 能力边界：纯文本格式不支持列表/解压类操作时必须显式报错，而不是返回空数据。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void unsupportedOperationsFailExplicitly(@TempDir Path dir) throws Exception {
        File csv = dir.resolve("rows.csv").toFile();
        FileSystem csvFs = FileSystem.create("csv");
        csvFs.write(csv).withHeader(true).write(rows().get(0)).finish();

        assertThrows(UnsupportedOperationException.class, () -> csvFs.read(csv).listEntries(),
                "CSV 不支持压缩包条目枚举");
        assertThrows(UnsupportedOperationException.class, () -> csvFs.read(csv).toMap(),
                "CSV 不支持整文件转 Map");

        File zip = dir.resolve("empty.zip").toFile();
        FileSystem zipFs = FileSystem.create("zip");
        assertNotNull(zipFs);
        assertEquals("zip", zipFs.getType());
    }
}
