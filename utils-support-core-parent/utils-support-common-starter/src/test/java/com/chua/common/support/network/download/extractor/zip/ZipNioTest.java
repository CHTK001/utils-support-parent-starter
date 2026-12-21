package com.chua.common.support.network.download.extractor.zip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NIO {@link java.nio.file.FileSystem}（scheme = {@code zip}）门户验收测试。
 *
 * <p>所有断言都经真实 {@link java.nio.file.FileSystems}/{@link Files} API 落到业务结论
 * （条目内容、目录清单、属性、PathMatcher、写后 close 重写归档、加密与 Zip64 参数），
 * 不 mock。归档由自研 {@link ZipWriter} 或 JDK 先构造，再以普通文件系统语义操作。</p>
 *
 * <p>打开方式（与 JDK {@code jar:} 同款、scheme 换成 {@code zip}）：</p>
 * <pre>
 * FileSystems.newFileSystem(URI.create("zip:" + archive.toUri()), env)
 * </pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ZipNioTest {

    private static final String TEST_PASSWORD = "testsuite-secret-password";

    private static URI zipUri(Path archive) {
        return URI.create("zip:" + archive.toUri());
    }

    /**
     * 读侧：打开归档 → 逐条目 {@code Files.newInputStream} 读内容、目录流列子项、
     * {@code Files} 属性（size/目录/修改时间）、glob/regex PathMatcher。
     */
    @Test
    void readsArchiveThroughFilesApi(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("readme.zip");
        byte[] text = "hello nio 世界".getBytes(StandardCharsets.UTF_8);
        byte[] binary = new byte[4096];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (i * 17);
        }
        try (ZipWriter writer = new ZipWriter(archive.toFile())) {
            writer.add(text, "a.txt");
            writer.add(binary, "bin/e.bin");
            writer.addDirectory("bin/");
            writer.add(new byte[0], "empty.txt");
            writer.finish();
        }

        Map<String, Object> env = new HashMap<>();
        try (FileSystem fs = FileSystems.newFileSystem(zipUri(archive), env)) {
            assertEquals("zip", fs.provider().getScheme(), "provider scheme 必须为 zip");
            assertFalse(fs.isReadOnly(), "未指定 readonly 时归档可写");

            // 条目内容
            Path aTxt = fs.getPath("/a.txt");
            assertTrue(Files.exists(aTxt));
            assertArrayEquals(text, Files.readAllBytes(aTxt), "Files.readAllBytes 读条目");

            Path eBin = fs.getPath("/bin/e.bin");
            assertTrue(Files.isRegularFile(eBin));
            assertFalse(Files.isDirectory(eBin));
            assertEquals(4096, Files.size(eBin), "Files.size 必须等于未压缩尺寸");

            // 目录流
            List<String> rootChildren = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(fs.getPath("/"))) {
                for (Path child : stream) {
                    rootChildren.add(child.getFileName().toString());
                }
            }
            assertTrue(rootChildren.contains("a.txt"), "根目录必须含 a.txt：" + rootChildren);
            assertTrue(rootChildren.contains("bin"), "根目录必须含 bin 目录：" + rootChildren);

            // 属性
            BasicFileAttributes attrs = Files.readAttributes(aTxt, BasicFileAttributes.class);
            assertEquals(text.length, attrs.size());
            assertTrue(attrs.isRegularFile());
            assertFalse(attrs.isDirectory());
            assertNotNull(attrs.lastModifiedTime(), "DOS 时间必须映射为非空 FileTime");

            // PathMatcher
            PathMatcher glob = fs.getPathMatcher("glob:**/*.txt");
            assertTrue(glob.matches(fs.getPath("/a.txt")), "glob **/ *.txt 必须命中 /a.txt");
            assertFalse(glob.matches(fs.getPath("/bin/e.bin")), "glob 匹配 .txt 必须排除 .bin");
            PathMatcher regex = fs.getPathMatcher("regex:bin/.*");
            assertTrue(regex.matches(fs.getPath("/bin/e.bin")), "regex bin/.* 必须命中 /bin/e.bin");
            assertFalse(regex.matches(fs.getPath("/a.txt")));
        }
    }

    /**
     * 写侧：新建（create=true）→ 写文件、建目录、删除条目 → close 原子重写归档，
     * 结束后用自研 {@link ZipReader} 独立回读校验（新内容在、被删除条目不在、目录在）。
     */
    @Test
    void writeDeleteAndCloseRewritesArchive(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("writable.zip");
        Map<String, Object> env = new HashMap<>();
        env.put("create", true);
        try (FileSystem fs = FileSystems.newFileSystem(zipUri(archive), env)) {
            // 写入两个文件 + 一个目录
            Files.write(fs.getPath("/fresh.txt"), "fresh-data".getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            Files.write(fs.getPath("/sub/inner.txt"), "inner-data".getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            Files.createDirectory(fs.getPath("/keep-dir"));
            Files.write(fs.getPath("/keep-dir/f.txt"), "k".getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);

            // 当一个文件先创建再删除（DELETE_ON_CLOSE 之外的显式删除）
            Files.write(fs.getPath("/to-delete.txt"), "bye".getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            assertTrue(Files.exists(fs.getPath("/to-delete.txt")));
            Files.delete(fs.getPath("/to-delete.txt"));
            assertFalse(Files.exists(fs.getPath("/to-delete.txt")), "删除后条目必须消失");

            // 覆盖写已存在条目
            Files.write(fs.getPath("/fresh.txt"), "overwritten".getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }

        assertTrue(Files.exists(archive), "close 后归档必须落盘");
        try (ZipReader reader = new ZipReader(archive.toFile())) {
            List<String> names = reader.entries().stream().map(ZipEntryMeta::name).toList();
            assertTrue(names.contains("fresh.txt"), "覆盖写入的条目必须存在：" + names);
            assertTrue(names.contains("sub/inner.txt"), "子目录条目必须存在：" + names);
            assertTrue(names.contains("keep-dir/"), "显式空目录必须存在：" + names);
            assertFalse(names.contains("to-delete.txt"), "被删除的条目不得留存：" + names);
            for (ZipEntryMeta meta : reader.entries()) {
                if (meta.name().equals("fresh.txt")) {
                    assertArrayEquals("overwritten".getBytes(StandardCharsets.UTF_8),
                            reader.readAll(meta, null), "覆盖写内容必须落盘");
                }
                if (meta.name().equals("sub/inner.txt")) {
                    assertArrayEquals("inner-data".getBytes(StandardCharsets.UTF_8),
                            reader.readAll(meta, null), "子目录条目内容必须落盘");
                }
            }
        }
    }

    /**
     * 加密 + Zip64 参数：密码与强制 Zip64 通过 env 进文件系统，close 后归档必须带密码且
     * 可被带密码的 {@link ZipReader} 读回（Zip64 不影响条目内容）。
     */
    @Test
    void passwordAndZip64Params(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("secure.zip");
        Map<String, Object> env = new HashMap<>();
        env.put("create", true);
        env.put("password", TEST_PASSWORD);
        env.put("encryption", "aes256");
        env.put("zip64", true);
        byte[] payload = "encrypted-nio-payload".getBytes(StandardCharsets.UTF_8);
        try (FileSystem fs = FileSystems.newFileSystem(zipUri(archive), env)) {
            Files.write(fs.getPath("/secret.txt"), payload,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        }

        // 无密码必须读不出（拒绝），带密码必须读回原文
        try (ZipReader noPwd = new ZipReader(archive.toFile())) {
            ZipEntryMeta meta = noPwd.entries().get(0);
            assertThrows(IOException.class, () -> noPwd.readAll(meta, null), "AES 条目无密码必须拒绝");
        }
        try (ZipReader pwd = new ZipReader(archive.toFile())) {
            ZipEntryMeta meta = pwd.entries().get(0);
            assertArrayEquals(payload, pwd.readAll(meta, TEST_PASSWORD), "AES-256 条目带密码必须解出原文");
        }
        // JDK 也能带密码式读取保证互操作（ZipFile 密码式：打开时给 password 由自研校验；这里用 ZipReader 即可）
    }

    /**
     * readonly 打开：文件系统只读、写路径抛 {@link AccessDeniedException}。
     */
    @Test
    void readOnlyRejectsWrites(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("readonly.zip");
        try (ZipWriter writer = new ZipWriter(archive.toFile())) {
            writer.add("ro".getBytes(StandardCharsets.UTF_8), "ro.txt");
            writer.finish();
        }
        Map<String, Object> env = new HashMap<>();
        env.put("readonly", true);
        try (FileSystem fs = FileSystems.newFileSystem(zipUri(archive), env)) {
            assertTrue(fs.isReadOnly(), "readonly=true 时必须 isReadOnly");
            assertArrayEquals("ro".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(fs.getPath("/ro.txt")));
            assertThrows(AccessDeniedException.class,
                    () -> Files.write(fs.getPath("/x.txt"), "x".getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE),
                    "只读文件系统写必须被拒");
        }
    }
}
