package com.chua.minio.support.storage;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.AbstractFileStorage;
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.*;
import com.chua.common.support.storage.setting.BucketSetting;
import io.minio.*;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Objects;

/**
 * 最小io 文件存储实现。
 *
 * <p>基于 MinIO Java SDK（{@code io.minio:minio}）实现 {@link FileStorage} SPI 接口，<br>
 * 提供对 最小io 对象存储的完整操作支持。</p>
 *
 * <p>MinIO 是一个高性能的 S3 兼容对象存储服务器，可在本地通过 Docker 快速部署，<br>
 * 非常适合开发测试环境使用。</p>
 *
 * <p><b>本地快速启动（Docker）：</b></p>
 * <pre>{@code
 * docker run -d --name minio \
 *   -p 9000:9000 -p 9001:9001 \
 *   -e MINIO_ROOT_USER=minioadmin \
 *   -e MINIO_ROOT_PASSWORD=minioadmin \
 *   minio/minio server /data --console-address ":9001"
 * }</pre>
 *
 * <p>启动后访问 http://127.0.0.1:9001（控制台）或通过 9000 端口（API）进行操作。</p>
 *
 * <p>配置示例：</p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .endpoint("http://127.0.0.1:9000")
 *     .bucket("test-bucket")
 *     .accessKeyId("minioadmin")
 *     .accessKeySecret("minioadmin")
 *     .region("us-east-1")
 *     .build();
 * FileStorage storage = FileStorage.createStorage("minio", setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"minio"})
public class MinioFileStorage extends AbstractFileStorage {

    /**
     * Minio客户端
    */
    private final MinioClient minioClient;

    /**
     * 创建 minio文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public MinioFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        this.minioClient = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKeyId, accessKeySecret)
                .region(region)
                .build();
        ensureBucket();
    }

    /**
     * ensurebucket
    */
    private void ensureBucket() {
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!exists) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
        } catch (Exception e) {
            log.debug("[minio] 校验或创建存储桶失败，已忽略: {}", e.getMessage());
        }
    }

    /**
     * 放入对象
    */
    @Override
    public PutObjectResult putObject(PutObjectRequest request) {
        String key = request.getKey();
        if (key == null) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message("无法解析对象键")
                    .build();
        }
        try {
            // 大文件 OOM 规避：file 走 MinIO 分片直传，不再经 getContentBytes() 整块入内存
            String ct = request.getMetadata() != null && request.getMetadata().getContentType() != null
                    ? request.getMetadata().getContentType() : "application/octet-stream";
            if (request.getFile() != null) {
                try (java.io.InputStream fis = new java.io.FileInputStream(request.getFile())) {
                    minioClient.putObject(PutObjectArgs.builder()
                            .bucket(bucket)
                            .object(key)
                            .contentType(ct)
                            .stream(fis, request.getFile().length(), -1)
                            .build());
                }
            } else if (request.getInputStream() != null) {
                minioClient.putObject(PutObjectArgs.builder()
                        .bucket(bucket)
                        .object(key)
                        .contentType(ct)
                        .stream(request.getInputStream(), -1, -1)
                        .build());
            } else if (request.getContent() != null) {
                byte[] content = request.getContent();
                minioClient.putObject(PutObjectArgs.builder()
                        .bucket(bucket)
                        .object(key)
                        .contentType(ct)
                        .stream(new ByteArrayInputStream(content), content.length, -1)
                        .build());
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }

            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .key(key)
                    .url(endpoint + "/" + bucket + "/" + key)
                    .build();
        } catch (Exception e) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 获取对象
    */
    @Override
    public GetObjectResult getObject(GetObjectRequest request) {
        String key = request.getKey();
        GetObjectResponse response = null;
        try {
            // 获取对象内容流（获取对象响应 本身携带了对象元数据）
            // ④ Range 下推：offset=0 & length=-1 即整读，否则按区间取
            response = minioClient.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .offset(request.getOffset())
                    .length(request.getLength())
                    .build());

            String contentType = response.headers().get("Content-Type");
            String contentLength = response.headers().get("Content-Length");

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(response)
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
                            .size(contentLength != null && !contentLength.isEmpty()
                                            ? Long.parseLong(contentLength)
                                            : 0L)
                            .contentType(contentType)
                            .etag(response.headers().get("ETag") != null
                                    ? Objects.requireNonNull(response.headers().get("ETag")).replace("\"", "") : null)
                            .build())
                    .build();
        } catch (Exception e) {
            // 失败路径关闭已打开的响应流，避免连接泄漏
            if (response != null) {
                try {
                    response.close();
                } catch (Exception ignored) {
                    // 忽略关闭时的异常
                }
            }
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 获取对象
    */
    @Override
    public GetObjectResult getObject(String key) {
        String name = key.contains("/") ? key.substring(key.lastIndexOf('/') + 1) : key;
        String path = key.contains("/") ? key.substring(0, key.lastIndexOf('/')) : "";
        return getObject(GetObjectRequest.builder().fileName(name).filePath(path).build());
    }

    /**
     * 删除对象
    */
    @Override
    public DeleteObjectResult deleteObject(String key) {
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .build());
            return DeleteObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .build();
        } catch (Exception e) {
            return DeleteObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * exist对象
    */
    @Override
    public ExistObjectResult existObject(ExistObjectRequest request) {
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(bucket)
                    .object(request.getKey())
                    .build());
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(true)
                    .build();
        } catch (ErrorResponseException e) {
            // NoSuchKey（对象不存在）才是「不存在」；其它服务端错误不得吞成不存在
            String code = e.errorResponse() != null ? e.errorResponse().code() : null;
            if ("NoSuchKey".equals(code) || "NoSuchBucket".equals(code)) {
                return ExistObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .exists(false)
                        .build();
            }
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        } catch (Exception e) {
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 列表对象
    */
    @Override
    public ListObjectResult listObject(ListObjectRequest request) {
        try {
            List<Metadata> metadataList = Wraps.list();

            // S3 协议限定 MaxKeys 为 1~1000，越界值会被服务端直接拒绝；封顶后与分页封顶、终止标记同口径
            int limit = Math.max(1, Math.min(1000, request.getLimit()));
            ListObjectsArgs.Builder argsBuilder = ListObjectsArgs.builder()
                    .bucket(bucket)
                    .prefix(request.getFilePath())
                    .maxKeys(limit);
            // 分页：从上次返回的记号笔（上一个对象键）之后续列，避免每次从头重复列出
            if (request.getMarker() != null) {
                argsBuilder.startAfter(request.getMarker());
            }

            Iterable<Result<Item>> results = minioClient.listObjects(argsBuilder.build());

            String lastKey = null;
            int count = 0;
            for (Result<Item> result : results) {
                Item item = result.get();
                lastKey = item.objectName();
                count++;
                metadataList.add(Metadata.builder()
                        .name(item.objectName())
                        .size(item.size())
                        .lastModified(item.lastModified() != null
                                ? item.lastModified().toInstant().toEpochMilli() : 0)
                        .etag(item.etag())
                        .build());
                // minio SDK 的可迭代对象会跨页自动续拉，必须按 limit 显式封顶成一页
                if (count >= limit) {
                    break;
                }
            }

            // 取满一页说明可能还有下一页，以最后一条对象的键作为下一页记号笔；
            // 消费方续列时若取不满 limit（空页或半页）则记号笔为 null，翻页终止。
            boolean hasMore = count >= limit;
            String nextMarker = hasMore ? lastKey : null;

            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .marker(nextMarker)
                    .metadata(metadataList)
                    .build();
        } catch (Exception e) {
            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * ④ Range 下推：GetObjectArgs.offset/length 原生支持区间读
     */
    @Override
    public boolean supportsRange() {
        return true;
    }

    /**
     * 关闭
     */
    @Override
    public void close() {
        super.close();
 // minio客户端 实现了 auto关闭，调用其 关闭 方法释放资源
        if (minioClient != null) {
            try {
                minioClient.close();
            } catch (Exception ignored) {
                // 忽略关闭时的异常
            }
        }
    }
}
