package com.chua.google.support.storage;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.AbstractFileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.ExistObjectResult;
import com.chua.common.support.storage.result.GetObjectResult;
import com.chua.common.support.storage.result.ListObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.setting.BucketSetting;
import com.google.auth.Credentials;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.storage.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.nio.charset.StandardCharsets;
import com.chua.common.support.utils.StringUtils;

/**
 * Google Cloud Storage 文件存储实现。
 *
 * <p>基于 Google Cloud Storage SDK 实现 {@link FileStorage} SPI 接口。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"gcs", "google"})
public class GoogleCloudFileStorage extends AbstractFileStorage {

    private static final Logger log = LoggerFactory.getLogger(GoogleCloudFileStorage.class);

    /**
     * 对象存储客户端
    */
    private final Storage storage;

    /**
     * 创建 googlecloud文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public GoogleCloudFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
 // 凭据解析策略：优先使用 access键secret 作为服务账号 JSON 密钥，失败时降级为 ADC
        Credentials credentials = resolveCredentials(accessKeySecret);
        this.storage = StorageOptions.newBuilder()
                .setCredentials(credentials)
                .build()
                .getService();
    }

    /**
     * 解析 GCS 凭据。
     *
     * <p>解析优先级：
     * <ol>
     *   <li>将 {@code secret} 作为服务账号 JSON 密钥内容解析</li>
     *   <li>若解析失败，降级为 {@link GoogleCredentials#getApplicationDefault()}（ADC 凭据链）</li>
     * </ol>
     *
     * <p>ADC 凭据链包括：
     * <ul>
     *   <li>{@code GOOGLE_APPLICATION_CREDENTIALS} 环境变量指向的 JSON 文件</li>
     *   <li>Google Cloud SDK 默认凭据（{@code gcloud auth application-default login}）</li>
     *   <li>GCE/GKE 元数据服务（运行在 Google Cloud 上时自动获取）</li>
     * </ul>
     *
     * @param secret 密钥内容（JSON 字符串或任意字符串）
     * @return 解析后的凭据，不会为 空
     */
    private static Credentials resolveCredentials(String secret) {
        // 尝试将 secret 作为服务账号 JSON 密钥解析
        if (StringUtils.isNotEmpty(secret)) {
            try {
                // 快速检查：是否以 JSON 对象开头
                String trimmed = secret.trim();
                if (trimmed.startsWith("{")) {
                    return ServiceAccountCredentials
                            .fromStream(new ByteArrayInputStream(secret.getBytes(StandardCharsets.UTF_8)));
                }
            } catch (Exception ex) {
                log.debug("Google 服务账号 JSON 解析失败，降级到 ADC: {}", ex.getMessage());
            }
        }

 // 降级：使用 Application 默认 凭证
        try {
            return GoogleCredentials.getApplicationDefault();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "无法创建 GCS 凭据：accessKeySecret 不是有效的服务账号 JSON，且 ADC 也未配置。" +
                    "请设置 GOOGLE_APPLICATION_CREDENTIALS 环境变量或运行 gcloud auth application-default login。", e);
        }
    }

    /**
     * 放入对象
     * @param request 请求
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
            // 大文件 OOM 规避：file 走 GCS createFrom(File) 流式上传，不再经 getContentBytes() 整块入内存
            BlobId blobId = BlobId.of(bucket, key);
            BlobInfo blobInfo = BlobInfo.newBuilder(blobId)
                    .setContentType(request.getMetadata() != null ? request.getMetadata().getContentType() : null)
                    .build();
            if (request.getFile() != null) {
                storage.createFrom(blobInfo, request.getFile().toPath());
            } else {
                byte[] content = request.getContentBytes();
                if (content == null) {
                    return PutObjectResult.builder()
                            .resultCode(ObjectResult.ResultCode.FAILURE)
                            .message("文件内容为空")
                            .build();
                }
                storage.create(blobInfo, content);
            }

            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .key(key)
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
     * @param request 请求
     */
    @Override
    public GetObjectResult getObject(GetObjectRequest request) {
        try {
            String key = request.getKey();
            Blob blob = storage.get(BlobId.of(bucket, key));
            if (blob == null) {
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件不存在: " + key)
                        .build();
            }

            // ④ Range 下推 + 流式读：经 GCS ReadChannel（seek/limit）只取请求区间，避免 getContent() 整块入内存
            com.google.cloud.ReadChannel channel = blob.reader();
            long offset = request.getOffset();
            long len = request.getLength();
            if (offset > 0) {
                channel.seek(offset);
            }
            if (len > 0) {
                channel.limit(len);
            }
            java.io.InputStream in = java.nio.channels.Channels.newInputStream(channel);
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(in)
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
                            .size(blob.getSize() != null ? blob.getSize() : 0L)
                            .contentType(blob.getContentType())
                            .lastModified(blob.getUpdateTime() != null ? blob.getUpdateTime() : 0L)
                            .build())
                    .build();
        } catch (Exception e) {
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 获取对象
     * @param key 键
     */
    @Override
    public GetObjectResult getObject(String key) {
        String name = key.contains("/") ? key.substring(key.lastIndexOf('/') + 1) : key;
        String path = key.contains("/") ? key.substring(0, key.lastIndexOf('/')) : "";
        return getObject(GetObjectRequest.builder().fileName(name).filePath(path).build());
    }

    /**
     * 删除对象
     * @param key 键
     */
    @Override
    public DeleteObjectResult deleteObject(String key) {
        try {
            storage.delete(BlobId.of(bucket, key));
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
     * @param request 请求
     */
    @Override
    public ExistObjectResult existObject(ExistObjectRequest request) {
        try {
            Blob blob = storage.get(BlobId.of(bucket, request.getKey()));
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(blob != null)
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
     * @param request 请求
     */
    @Override
    public ListObjectResult listObject(ListObjectRequest request) {
        try {
            // 构建 GCS 列表选项：前缀 + 页大小
            Storage.BlobListOption[] options;
            String marker = request.getMarker();
            // 将 limit 收敛到 1~1000（GCS 页大小上限），避免 0/负数/超大值被拒
            int pageSize = Math.max(1, Math.min(request.getLimit(), 1000));
            if (StringUtils.isNotEmpty(marker)) {
                options = new Storage.BlobListOption[]{
                        Storage.BlobListOption.prefix(request.getFilePath()),
                        Storage.BlobListOption.pageSize(pageSize),
                        Storage.BlobListOption.pageToken(marker)
                };
            } else {
                options = new Storage.BlobListOption[]{
                        Storage.BlobListOption.prefix(request.getFilePath()),
                        Storage.BlobListOption.pageSize(pageSize)
                };
            }

            var result = storage.list(bucket, options);
            List<Metadata> metadataList = Wraps.list();
            for (Blob blob : result.getValues()) {
                metadataList.add(Metadata.builder()
                        .name(blob.getName())
                        .size(blob.getSize() != null ? blob.getSize() : 0L)
                        .contentType(blob.getContentType())
                        .lastModified(blob.getUpdateTime() != null ? blob.getUpdateTime() : 0L)
                        .build());
            }

 // 分页：返回下一页的 page令牌
            String nextMarker = result.getNextPageToken();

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
     * ④ Range 下推：GCS ReadChannel 的 seek/limit 支持区间读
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
        // Google Cloud Storage 客户端由 SDK 内部管理连接池；仍须清理本实例的默认分片临时目录
        super.close();
    }
}
