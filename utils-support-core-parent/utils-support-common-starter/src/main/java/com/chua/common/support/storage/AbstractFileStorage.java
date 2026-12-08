package com.chua.common.support.storage;

import com.chua.common.support.storage.request.MultipartUploadPartRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.MultipartPartResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import com.chua.common.support.storage.setting.BucketSetting;
import com.chua.common.support.utils.IdUtils;
import com.chua.common.support.utils.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 文件存储抽象基类。
 *
 * <p>提供 Bucket 初始化、检查等公共逻辑，简化具体实现的开发。</p>
 *
 * @since 1.0
 * @author CH
 */
public abstract class AbstractFileStorage implements FileStorage {

    /**
     * 存储桶设置
     */
    protected final BucketSetting bucketSetting;
    /**
     * 存储桶
     */
    protected final String bucket;
    /**
     * 区域
     */
    protected final String region;
    /**
     * 服务端点
     */
    protected final String endpoint;
    /**
     * 访问密钥 标识
     */
    protected final String accessKeyId;
    /**
     * 访问密钥 Secret
     */
    protected final String accessKeySecret;

    /**
     * 本实例创建的默认分片存储；{@link #close()} 时逐个 {@link MultipartStorage#cleanupPending()}，
     * 防止本地临时目录泄漏。
     */
    private final List<MultipartStorage> createdMultipartStorages = new CopyOnWriteArrayList<>();

    /**
     * 构造函数，接收 Bucket 配置。
     *
     * @param bucketSetting Bucket 配置
     */
    protected AbstractFileStorage(BucketSetting bucketSetting) {
        this.bucketSetting = bucketSetting;
        this.bucket = bucketSetting.getBucket();
        this.region = bucketSetting.getRegion();
        this.endpoint = bucketSetting.getEndpoint();
        this.accessKeyId = bucketSetting.getAccessKeyId();
        this.accessKeySecret = bucketSetting.getAccessKeySecret();
    }

    /**
     * 关闭。
     *
     * <p>释放本实例创建的默认分片存储（{@link #createMultipartStorage()}）中所有进行中的
     * 会话，避免本地临时目录泄漏；子类可覆盖并追加自身资源释放。</p>
     */
    @Override
    public void close() {
        for (MultipartStorage storage : createdMultipartStorages) {
            storage.cleanupPending();
        }
        createdMultipartStorages.clear();
    }

    /**
     * 按偏移/长度裁剪输入流（{@link GetObjectRequest} 的 Range 语义兜底实现）。
     *
     * <p>给不支持原生 seek 的存储实现使用：先 {@code skip} 掉前缀，再用长度
     * 上限包装，调用方读到的就是请求区间。若底层流自身已按 offset/length 定位
     * （如对象存储下推了 Range 头），**不要**再调用本方法，否则会二次跳过。</p>
     *
     * <p>{@code skip} 在本地文件上是廉价定位；在网络流上是白读，这正是
     * {@link com.chua.common.support.storage.FileStorage#supportsRange()} 存在的
     * 原因——只有支持原生区间读取的实现才应跳过前缀。</p>
     *
     * @param in     原始输入流（不为 null）
     * @param offset 起始偏移，≤0 表示从头
     * @param length 读取长度，&lt;0 表示读到末尾
     * @return 定位后的输入流（关闭返回值即关闭原始流）
     * @throws IOException skip 失败或提前 EOF 时抛出
     */
    protected static InputStream applyRange(InputStream in, long offset, long length) throws IOException {
        if (offset > 0) {
            long remaining = offset;
            while (remaining > 0) {
                long skipped = in.skip(remaining);
                if (skipped <= 0) {
                    // skip 返回 0 时读一字节推进，避免个别实现永远 skip 0 造成死循环
                    if (in.read() < 0) {
                        throw new IOException("偏移超出文件长度: " + offset);
                    }
                    skipped = 1;
                }
                remaining -= skipped;
            }
        }
        return length < 0 ? in : new BoundedInputStream(in, length);
    }

    /**
     * 长度受限的输入流包装：读满上限后表现为 EOF，关闭时关闭底层流。
     *
     * <p>用于 Range 读取——不预先分配 {@code length} 大小的数组，也不依赖
     * 底层流是否恰好在此处结束（部分存储的流会多吐字节或提前结束，两种都必须
     * 收敛到调用方声明的区间上界）。</p>
     */
    protected static final class BoundedInputStream extends java.io.FilterInputStream {

        /** 剩余可读字节数 */
        private long remaining;

        /**
         * 构造长度受限流。
         *
         * @param in     底层流
         * @param length 最多可读字节数（&lt;0 表示不限制）
         */
        BoundedInputStream(InputStream in, long length) {
            super(in);
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = super.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int n = super.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(Math.min(n, remaining));
            if (skipped > 0) {
                remaining -= skipped;
            }
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }

        @Override
        public boolean markSupported() {
            return false;
        }
    }

    /**
     * 创建分片上传存储。
     *
     * <p>默认使用本地临时目录暂存分片，完成时按分片序号流式合并为临时文件后调用
     * {@link #putObject(PutObjectRequest)}；创建的实例由 {@link #close()} 统一清理。</p>
     *
     * @return 分片上传存储实例
     */
    @Override
    public MultipartStorage createMultipartStorage() {
        LocalTmpMultipartStorage multipart = new LocalTmpMultipartStorage(this);
        createdMultipartStorages.add(multipart);
        return multipart;
    }

    /**
     * 基于本地临时目录的分片上传存储实现。
     *
     * <p>分片暂存在本地临时目录，完成时按 partNumber 升序流式合并为临时文件后调用
     * {@link #putObject(PutObjectRequest)}（不整体入内存，避免大文件 OOM）；未完成的会话经
     * {@link #cleanupPending()} 与父存储 {@link FileStorage#close()} 清理。</p>
     * @author CH
     * @since 4.0.0
     */
    private static class LocalTmpMultipartStorage implements MultipartStorage {

        /**
         * 文件存储
         */
        private final FileStorage fileStorage;
        /**
         * 上下文
         */
        private final Map<String, MultipartContext> contexts;

        /**
         * 创建本地临时目录分片存储。
         *
         * @param fileStorage 目标文件存储（完成时经其 putObject 落盘）
         */
        LocalTmpMultipartStorage(FileStorage fileStorage) {
            this.fileStorage = fileStorage;
            this.contexts = new ConcurrentHashMap<>();
        }

        /**
         * 初始化分片上传：创建本地临时目录。
         *
         * @param request 上传请求（fileName 不能为空，完成时用于拼对象键）
         */
        @Override
        public MultipartPartResult initiate(PutObjectRequest request) {
            if (request == null || StringUtils.isBlank(request.getFileName())) {
                return MultipartPartResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("初始化失败: 文件名为空")
                        .build();
            }
            String uploadId = IdUtils.simpleUuid();
            try {
                Path tempDir = Files.createTempDirectory("multipart-" + uploadId + "-");
                contexts.put(uploadId, new MultipartContext(request, tempDir));
                return MultipartPartResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.SUCCESS)
                        .uploadId(uploadId)
                        .build();
            } catch (IOException e) {
                return MultipartPartResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.FAILURE)
                        .message("创建临时目录失败: " + e.getMessage())
                        .build();
            }
        }

        /**
         * 上传单个分片（partNumber 必须 1-based 且内容非 null）。
         *
         * @param request 分片上传请求
         */
        @Override
        public MultipartPartResult uploadPart(MultipartUploadPartRequest request) {
            MultipartContext ctx = contexts.get(request.getUploadId());
            if (ctx == null) {
                return MultipartPartResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("上传任务不存在: " + request.getUploadId())
                        .build();
            }
            Integer partNumber = request.getPartNumber();
            if (partNumber == null || partNumber < 1) {
                return MultipartPartResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("分片号非法: " + partNumber)
                        .build();
            }
            if (request.getContent() == null) {
                return MultipartPartResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("分片内容为空: part " + partNumber)
                        .build();
            }
            try {
                Path partFile = ctx.tempDir.resolve(String.valueOf(partNumber));
                Files.write(partFile, request.getContent());
                return MultipartPartResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.SUCCESS)
                        .uploadId(request.getUploadId())
                        .partNumber(request.getPartNumber())
                        .partSize((long) request.getContent().length)
                        .build();
            } catch (IOException e) {
                return MultipartPartResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.FAILURE)
                        .message("写入分片失败: " + e.getMessage())
                        .build();
            }
        }

        /**
         * 完成分片上传。
         *
         * <p>校验 parts 非空后，按 partNumber 升序校验并流式合并为临时文件，再经
         * {@link FileStorage#putObject(PutObjectRequest)} 的 file 通道落盘（不整体入内存）；
         * 无论成败 finally 都删除临时目录。本实现不校验 etag。</p>
         *
         * @param uploadId 上传任务 标识
         * @param parts 分片标签列表（非空）
         */
        @Override
        public PutObjectResult complete(String uploadId, List<PartETag> parts) {
            MultipartContext ctx = contexts.remove(uploadId);
            if (ctx == null) {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("上传任务不存在: " + uploadId)
                        .build();
            }
            try {
                if (parts == null || parts.isEmpty()) {
                    return PutObjectResult.builder()
                            .resultCode(ObjectResult.ResultCode.FAILURE)
                            .message("分片列表为空")
                            .build();
                }
                Path mergedFile = mergeParts(ctx, parts);
                PutObjectRequest putRequest = PutObjectRequest.builder()
                        .fileName(ctx.request.getFileName())
                        .filePath(ctx.request.getFilePath())
                        .metadata(com.chua.common.support.storage.metadata.Metadata.builder()
                                .contentType(ctx.request.getMetadata() != null
                                        ? ctx.request.getMetadata().getContentType()
                                        : null)
                                .build())
                        .file(mergedFile.toFile())
                        .build();
                return fileStorage.putObject(putRequest);
            } catch (Exception e) {
                return PutObjectResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.FAILURE)
                        .message("合并上传失败: " + e.getMessage())
                        .build();
            } finally {
                deleteTempDir(ctx.tempDir);
            }
        }

        /**
         * 取消分片上传并清理临时目录（未知 uploadId 幂等返回成功）。
         *
         * @param uploadId 上传任务 标识
         */
        @Override
        public DeleteObjectResult abort(String uploadId) {
            MultipartContext ctx = contexts.remove(uploadId);
            if (ctx == null) {
                return DeleteObjectResult.builder()
                        .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.SUCCESS)
                        .build();
            }
            deleteTempDir(ctx.tempDir);
            return DeleteObjectResult.builder()
                    .resultCode(com.chua.common.support.storage.result.ObjectResult.ResultCode.SUCCESS)
                    .build();
        }

        /**
         * 按 partNumber 升序把各分片文件流式合并为单个临时文件。
         *
         * <p>不修改调用方传入的 parts 列表（排序在副本上进行）；分片文件缺失、
         * partNumber 缺失/非法或重复时抛出 {@link IOException}，由 complete 转为 FAILURE。</p>
         *
         * @param ctx 会话上下文
         * @param parts 分片标签列表（非空）
         * @return 合并后的临时文件（位于 ctx 临时目录内，随目录一并清理）
         * @throws IOException 分片缺失、序号非法或合并失败时抛出
         */
        private Path mergeParts(MultipartContext ctx, List<PartETag> parts) throws IOException {
            List<PartETag> ordered = new ArrayList<>(parts);
            ordered.sort(Comparator.comparing(PartETag::getPartNumber, Comparator.nullsLast(Integer::compare)));
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            for (PartETag part : ordered) {
                Integer no = part.getPartNumber();
                if (no == null || no < 1) {
                    throw new IOException("分片号缺失或非法: " + no);
                }
                if (!seen.add(no)) {
                    throw new IOException("分片号重复: " + no);
                }
                Path partFile = ctx.tempDir.resolve(String.valueOf(no));
                if (!Files.exists(partFile)) {
                    throw new IOException("分片缺失: part " + no);
                }
            }
            Path mergedFile = ctx.tempDir.resolve("merged.bin");
            try (OutputStream out = Files.newOutputStream(mergedFile, StandardOpenOption.CREATE_NEW)) {
                for (PartETag part : ordered) {
                    Files.copy(ctx.tempDir.resolve(String.valueOf(part.getPartNumber())), out);
                }
            }
            return mergedFile;
        }

        /**
         * 释放所有进行中的会话（逐个删除其临时目录）。
         */
        @Override
        public void cleanupPending() {
            for (MultipartContext ctx : contexts.values()) {
                deleteTempDir(ctx.tempDir());
            }
            contexts.clear();
        }

        /**
         * 递归删除临时目录（逐条尽力删除，失败忽略）。
         *
         * @param tempDir 临时目录
         */
        private void deleteTempDir(Path tempDir) {
            try {
                if (Files.exists(tempDir)) {
                    // 目录流必须显式关闭：Windows 下未关闭的 walk 句柄会让随后删除的
                    // 目录报 AccessDenied，进而被下面的 catch 静默吞掉、临时目录残留。
                    try (java.util.stream.Stream<Path> walk = Files.walk(tempDir)) {
                        walk.sorted(java.util.Comparator.reverseOrder())
                                .forEach(path -> {
                                    try {
                                        Files.deleteIfExists(path);
                                    } catch (IOException e) {
                                        // ignore
                                    }
                                });
                    }
                }
            } catch (IOException e) {
                // ignore
            }
        }
        /**
         * 分片会话：初始上传请求 + 分片暂存临时目录。
         *
         * @param request 初始上传请求（文件名、路径、元数据）
         * @param tempDir 分片暂存临时目录
         */

        private record MultipartContext(PutObjectRequest request, Path tempDir) {
        }
    }
}
