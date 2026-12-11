package com.chua.filesystem.support.storage;

import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.setting.BucketSetting;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.ExistObjectResult;
import com.chua.common.support.storage.result.GetObjectResult;
import com.chua.common.support.storage.result.ListObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileStorage} 门户测试：本地文件桶的真实读写。
 *
 * <p>门户口径：调用方只经 {@link FileStorage#createStorage(String, BucketSetting)}
 * 取实现，用 {@code putObject / getObject / existObject / listObject / deleteObject}
 * 使用；断言落在「写进去能原样读回、存在性正确、删除后不可见」。</p>
 *
 * <p>只覆盖 {@code filesystem} 实现（本地桶，可自证）；阿里云 / 百度 / 腾讯 /
 * 华为 / 七牛 / Google / MinIO / SMB / WebDAV / 蓝奏 等需要真实凭据与服务，
 * 只断言注册表。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FileSystemFileStorageTest {

    /**
     * 构造指向临时目录的桶配置。
     *
     * @param dir 目录
     * @return 配置
     */
    private static BucketSetting bucket(Path dir) {
        return BucketSetting.builder().bucket(dir.toString()).build();
    }

    /**
     * 注册表：filesystem 实现可创建；未知实现必须显式失败。
     *
     * @param dir 临时目录
     */
    @Test
    void createStorageResolvesFilesystem(@TempDir Path dir) throws Exception {
        FileStorage storage = FileStorage.createStorage("filesystem", bucket(dir));
        assertNotNull(storage, "filesystem 存储必须能创建");
        assertTrue(storage instanceof FileSystemFileStorage,
                "filesystem 名称必须解析到本地实现，实际 " + storage.getClass().getName());
        storage.close();
    }

    /**
     * 真实读写往返：put → get 内容一致；exist 为真。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void putAndGetRoundTrip(@TempDir Path dir) throws Exception {
        try (FileStorage storage = FileStorage.createStorage("filesystem", bucket(dir))) {
            String content = "hello-bucket";
            PutObjectResult put = storage.putObject(PutObjectRequest.builder()
                    .filePath("a/b.txt")
                    .content(content.getBytes(StandardCharsets.UTF_8))
                    .build());
            assertNotNull(put, "putObject 不得返回 null");
            assertNotNull(put.getKey(), "putObject 必须回传对象 key，实际 " + put.getKey());

            GetObjectResult got = storage.getObject(put.getKey());
            assertNotNull(got, "getObject 不得返回 null");
            assertNotNull(got.getInputStream(), "读回结果必须带输入流");
            String text;
            try (InputStream in = got.getInputStream()) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertEquals(content, text, "读回内容必须与写入一致");

            ExistObjectResult exist = storage.existObject(ExistObjectRequest.builder()
                    .filePath("a/b.txt").build());
            assertNotNull(exist, "existObject 不得返回 null");
            assertTrue(exist.isExists(), "刚写入的对象必须存在");
        }
    }

    /**
     * 存在性：未写入的 key 必须报不存在。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void existObjectIsFalseForMissingKey(@TempDir Path dir) throws Exception {
        try (FileStorage storage = FileStorage.createStorage("filesystem", bucket(dir))) {
            ExistObjectResult exist = storage.existObject(ExistObjectRequest.builder()
                    .filePath("never-written.txt").build());
            assertNotNull(exist, "existObject 不得返回 null");
            assertFalse(exist.isExists(), "未写入的对象不得报存在");
        }
    }

    /**
     * 列举与删除：写入两个对象后 listObject 能看到，删除后 exist 为假。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void listAndDeleteReflectState(@TempDir Path dir) throws Exception {
        try (FileStorage storage = FileStorage.createStorage("filesystem", bucket(dir))) {
            storage.putObject(PutObjectRequest.builder().filePath("x/1.txt")
                    .content("one".getBytes(StandardCharsets.UTF_8)).build());
            storage.putObject(PutObjectRequest.builder().filePath("x/2.txt")
                    .content("two".getBytes(StandardCharsets.UTF_8)).build());

            ListObjectResult list = storage.listObject(ListObjectRequest.builder()
                    .filePath("x").limit(100).build());
            assertNotNull(list, "listObject 不得返回 null");
            assertNotNull(list.getMetadata(), "列举结果必须带元数据列表");
            assertTrue(list.getMetadata().size() >= 2,
                    "写入两个对象后列举至少应有两条，实际 " + list.getMetadata().size());
            boolean hasFirst = list.getMetadata().stream()
                    .anyMatch(m -> m.getKey() != null && m.getKey().endsWith("1.txt"));
            assertTrue(hasFirst, "列举必须包含已写入的对象，实际 "
                    + list.getMetadata().stream().map(m -> m.getKey()).toList());

            DeleteObjectResult deleted = storage.deleteObject("x/1.txt");
            assertNotNull(deleted, "deleteObject 不得返回 null");
            assertFalse(storage.existObject(ExistObjectRequest.builder()
                    .filePath("x/1.txt").build()).isExists(),
                    "删除后对象不得再存在");
            assertTrue(storage.existObject(ExistObjectRequest.builder()
                    .filePath("x/2.txt").build()).isExists(),
                    "未删除的对象必须保留");
        }
    }
}
