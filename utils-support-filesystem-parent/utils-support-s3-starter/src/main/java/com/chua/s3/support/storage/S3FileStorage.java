package com.chua.s3.support.storage;

import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3ClientBuilder;
import com.amazonaws.services.s3.model.AmazonS3Exception;
import com.amazonaws.services.s3.model.ListObjectsV2Request;
import com.amazonaws.services.s3.model.ListObjectsV2Result;
import com.amazonaws.services.s3.model.ObjectMetadata;
import com.amazonaws.services.s3.model.S3Object;
import com.amazonaws.services.s3.model.S3ObjectSummary;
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
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import com.chua.common.support.storage.setting.BucketSetting;
import com.chua.common.support.utils.StringUtils;

import java.io.ByteArrayInputStream;
import java.util.List;

/**
 * S3 文件存储实现（S3 专用模块，基于官方 AWS SDK for Java S3）。
 *
 * <p>基于 {@code com.amazonaws:aws-java-sdk-s3} 实现 {@link com.chua.common.support.storage.FileStorage} SPI，
 * 通过 {@code withEndpointConfiguration} + 路径风格访问兼容所有 S3 协议端点
 * （Backblaze B2、Ceph、自建 S3 等）。与 minio 实现（{@code utils-support-minio-starter}）完全独立，
 * 本模块只注册 SPI 名 {@code s3}。</p>
 *
 * <p><b>配置示例（Backblaze B2 S3 兼容端点）：</b></p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .endpoint("https://s3.us-east-005.backblazeb2.com")
 *     .bucket("driverdef")
 *     .accessKeyId("<B2 Application Key ID>")
 *     .accessKeySecret("<B2 Application Key>")
 *     .build();
 * FileStorage storage = FileStorage.createStorage("s3", setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("s3")
public class S3FileStorage extends AbstractFileStorage {

    /**
     * S3 客户端（官方 AWS SDK）
     */
    private final AmazonS3 s3Client;

    /**
     * 创建 s3文件storage 实例
     *
     * <p>region 未配置时签名区域回落 {@code us-east-1}（S3 兼容端点如 B2 的签名区域口径），
     * 不影响实际请求端点（端点由 {@code endpoint} 显式指定）。</p>
     *
     * @param bucketSetting bucketsetting
     */
    public S3FileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        String signingRegion = StringUtils.isBlank(region) ? "us-east-1" : region;
        var credentials = new BasicAWSCredentials(accessKeyId, accessKeySecret);
        // 注意：withRegion 与 withEndpointConfiguration 互斥（AWS SDK 只允许设其一），
        // 签名区域由 EndpointConfiguration 的第二个参数承担，不再单独 withRegion。
        this.s3Client = AmazonS3ClientBuilder.standard()
                .withCredentials(new AWSStaticCredentialsProvider(credentials))
                .withEndpointConfiguration(new AwsClientBuilder.EndpointConfiguration(endpoint, signingRegion))
                .withPathStyleAccessEnabled(true)
                .build();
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
            // 大文件 OOM 规避：file 走 S3 putObject(File) 分片上传，不再经 getContentBytes() 整块入内存
            ObjectMetadata meta = new ObjectMetadata();
            String contentType = request.getMetadata() != null
                    ? request.getMetadata().getContentType() : null;
            if (StringUtils.isNotBlank(contentType)) {
                meta.setContentType(contentType);
            }
            if (request.getFile() != null) {
                meta.setContentLength(request.getFile().length());
                try (java.io.InputStream fis = new java.io.FileInputStream(request.getFile())) {
                    s3Client.putObject(bucket, key, fis, meta);
                }
            } else if (request.getInputStream() != null) {
                s3Client.putObject(bucket, key, request.getInputStream(), meta);
            } else if (request.getContent() != null) {
                meta.setContentLength(request.getContent().length);
                s3Client.putObject(bucket, key, new ByteArrayInputStream(request.getContent()), meta);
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
        S3Object s3Object = null;
        try {
            String key = request.getKey();
            com.amazonaws.services.s3.model.GetObjectRequest ar =
                    new com.amazonaws.services.s3.model.GetObjectRequest(bucket, key);
            // ④ Range 下推：offset/length 生效时按 long 区间下推（S3 SDK 无 setRange(String)，单参=读到末尾）
            if (request.getOffset() > 0 || request.getLength() > 0) {
                long start = request.getOffset();
                long len = request.getLength();
                if (len > 0) {
                    ar.setRange(start, start + len - 1);
                } else {
                    ar.setRange(start);
                }
            }
            s3Object = s3Client.getObject(ar);
            ObjectMetadata meta = s3Object.getObjectMetadata();

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(s3Object.getObjectContent())
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
                            .size(meta.getContentLength())
                            .contentType(meta.getContentType())
                            .lastModified(meta.getLastModified() != null
                                    ? meta.getLastModified().getTime() : 0L)
                            .etag(meta.getETag())
                            .build())
                    .build();
        } catch (Exception e) {
            // 失败路径关闭已打开的对象流，避免连接泄漏
            if (s3Object != null) {
                try {
                    s3Object.close();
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
            s3Client.deleteObject(bucket, key);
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
            // 不用 SDK 的 doesObjectExist：其实现把 404（不存在）与 403（无权限）都返回 false，会把无权限误判成对象不存在；改用 HEAD（getObjectMetadata）区分
            s3Client.getObjectMetadata(bucket, request.getKey());
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(true)
                    .build();
        } catch (AmazonS3Exception e) {
            // 404 才判不存在；403（无读取权限）与其它服务端错误一律 FAILURE，避免把无权限误判成不存在
            if (e.getStatusCode() == 404) {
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
            // S3 协议限定 MaxKeys 为 1~1000，越界值会被服务端直接拒绝，这里封顶
            int maxKeys = Math.max(1, Math.min(1000, request.getLimit()));
            ListObjectsV2Request listReq = new ListObjectsV2Request()
                    .withBucketName(bucket)
                    .withPrefix(request.getFilePath())
                    .withMaxKeys(maxKeys);
            // S3 V2 API 使用 continuation令牌 代替 记号笔
            if (request.getMarker() != null) {
                listReq.withContinuationToken(request.getMarker());
            }

            ListObjectsV2Result listing = s3Client.listObjectsV2(listReq);

            List<Metadata> metadataList = Wraps.list();
            for (S3ObjectSummary summary : listing.getObjectSummaries()) {
                metadataList.add(Metadata.builder()
                        .name(summary.getKey())
                        .size(summary.getSize())
                        .lastModified(summary.getLastModified() != null
                                ? summary.getLastModified().getTime() : 0L)
                        .build());
            }

            // 分页：如果结果被截断，返回下一页的 continuation令牌
            boolean truncated = listing.isTruncated();
            String nextMarker = truncated ? listing.getNextContinuationToken() : null;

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
     * ④ Range 下推：S3 GetObjectRequest.setRange 支持 HTTP 区间读，offset/length 真正生效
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
        if (s3Client != null) {
            s3Client.shutdown();
        }
    }
}
