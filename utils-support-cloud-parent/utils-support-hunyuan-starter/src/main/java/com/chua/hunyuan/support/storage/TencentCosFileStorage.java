package com.chua.hunyuan.support.storage;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.AbstractFileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.*;
import com.chua.common.support.storage.setting.BucketSetting;
import com.chua.common.support.utils.StringUtils;
import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectSummary;
import com.qcloud.cos.model.ListObjectsRequest;
import com.qcloud.cos.model.ObjectListing;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.region.Region;

import java.io.ByteArrayInputStream;
import java.util.List;

/**
 * 腾讯云 COS（Cloud 对象 Storage）文件存储实现。
 *
 * <p>基于腾讯云 COS Java SDK 实现 {@link FileStorage} SPI 接口，
 * 提供对象存储的上传、下载、删除、存在性检查、列表等操作。</p>
 *
 * <p>配置说明：</p>
 * <ul>
 *   <li>endpoint — COS 访问域名，如 {@code https://cos.ap-guangzhou.myqcloud.com}（仅用于拼接 putObject 返回 url，SDK 实际连接地址由 region 决定）</li>
 *   <li>region — 地域，如 {@code ap-guangzhou}（广州）、{@code ap-beijing}（北京）；缺失时可从 endpoint 提取</li>
 *   <li>bucket — 存储桶名称（COS 桶名需含 APPID 后缀，如 my-bucket-1250000000，SDK 不会自动拼接）</li>
 *   <li>accessKeyId / accessKeySecret — 腾讯云 API 密钥（SecretId / SecretKey）</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .endpoint("https://cos.ap-guangzhou.myqcloud.com")
 *     .bucket("my-bucket-1250000000")
 *     .accessKeyId("AKID...")
 *     .accessKeySecret("...")
 *     .region("ap-guangzhou")
 *     .build();
 * FileStorage storage = FileStorage.createStorage("cos", setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"cos", "tencent"})
public class TencentCosFileStorage extends AbstractFileStorage {

    /**
     * 腾讯云 COS 客户端
    */
    private final COSClient cosClient;

    /**
     * 创建 tencentcos文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public TencentCosFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        var credentials = new BasicCOSCredentials(accessKeyId, accessKeySecret);
        var clientConfig = new ClientConfig(new Region(resolveCosRegion()));
        this.cosClient = new COSClient(credentials, clientConfig);
    }

    /**
     * COS SDK 要求非空 region 才能构造端点：优先取配置 region；
     * 缺失时尝试从全域名 endpoint（如 https://cos.ap-guangzhou.myqcloud.com）提取；
     * 仍失败则快速失败并给出明确错误。
     */
    private String resolveCosRegion() {
        if (StringUtils.isNotBlank(region)) {
            return region;
        }
        if (StringUtils.isNotBlank(endpoint)) {
            String host = endpoint.trim().toLowerCase();
            if (host.startsWith("https://")) {
                host = host.substring(8);
            } else if (host.startsWith("http://")) {
                host = host.substring(7);
            }
            int slash = host.indexOf('/');
            if (slash > 0) {
                host = host.substring(0, slash);
            }
            if (host.startsWith("cos.") && host.endsWith(".myqcloud.com")) {
                String extracted = host.substring(4, host.length() - ".myqcloud.com".length());
                if (!extracted.isEmpty()) {
                    return extracted;
                }
            }
        }
        throw new IllegalArgumentException("COS 要求非空 region：请设置 BucketSetting.region，或提供可解析出 region 的 endpoint（如 https://cos.ap-guangzhou.myqcloud.com）");
    }

    /**
     * 放入对象
    */
    @Override
    public PutObjectResult putObject(com.chua.common.support.storage.request.PutObjectRequest request) {
        String key = request.getKey();
        if (key == null) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message("无法解析对象键")
                    .build();
        }
        try {
            // 大文件 OOM 规避：file 走 FileInputStream 流式（COS 无 File 构造），inputStream 直传，不再整块入内存
            ObjectMetadata meta = new ObjectMetadata();
            if (request.getMetadata() != null && request.getMetadata().getContentType() != null) {
                meta.setContentType(request.getMetadata().getContentType());
            }
            if (request.getFile() != null) {
                meta.setContentLength(request.getFile().length());
                try (java.io.InputStream fis = new java.io.FileInputStream(request.getFile())) {
                    cosClient.putObject(new com.qcloud.cos.model.PutObjectRequest(bucket, key, fis, meta));
                }
            } else if (request.getInputStream() != null) {
                cosClient.putObject(new com.qcloud.cos.model.PutObjectRequest(bucket, key,
                        request.getInputStream(), meta));
            } else if (request.getContent() != null) {
                meta.setContentLength(request.getContent().length);
                cosClient.putObject(new com.qcloud.cos.model.PutObjectRequest(bucket, key,
                        new ByteArrayInputStream(request.getContent()), meta));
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
        try {
            String key = request.getKey();
            com.qcloud.cos.model.GetObjectRequest cosGetReq = new com.qcloud.cos.model.GetObjectRequest(bucket, key);
            // ④ Range 下推：offset/length 生效时按区间读，end=-1 表示读到末尾
            if (request.getOffset() > 0 || request.getLength() > 0) {
                long start = request.getOffset();
                long len = request.getLength();
                cosGetReq.withRange(start, len > 0 ? start + len - 1 : -1);
            }
            COSObject cosObject = cosClient.getObject(cosGetReq);
            try {
                ObjectMetadata meta = cosObject.getObjectMetadata();

                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .inputStream(cosObject.getObjectContent())
                        .metadata(Metadata.builder()
                                .name(request.getFileName())
                                .size(meta.getContentLength())
                                .contentType(meta.getContentType())
                                .lastModified(meta.getLastModified() != null ? meta.getLastModified().getTime() : 0L)
                                .build())
                        .build();
            } catch (Exception e) {
                closeQuietly(cosObject);
                throw e;
            }
        } catch (Exception e) {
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
            cosClient.deleteObject(bucket, key);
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
            boolean exists = cosClient.doesObjectExist(bucket, request.getKey());
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(exists)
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
            ListObjectsRequest listReq = new ListObjectsRequest();
            listReq.setBucketName(bucket);
            if (request.getFilePath() != null) {
                listReq.setPrefix(request.getFilePath());
            }
            // 将 limit 收敛到 1~1000 合法区间（COS 服务端约束），避免 0/负数/超大值被拒
            listReq.setMaxKeys(Math.max(1, Math.min(request.getLimit(), 1000)));
            if (request.getMarker() != null) {
                listReq.setMarker(request.getMarker());
            }

            ObjectListing listing = cosClient.listObjects(listReq);
            List<Metadata> metadataList = Wraps.list();
            for (COSObjectSummary summary : listing.getObjectSummaries()) {
                metadataList.add(Metadata.builder()
                        .name(summary.getKey())
                        .size(summary.getSize())
                        .lastModified(summary.getLastModified().getTime())
                        .build());
            }

 // 分页：如果结果被截断，返回下一页的 记号笔
            boolean truncated = listing.isTruncated();
            String nextMarker = truncated ? listing.getNextMarker() : null;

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
     * 尽力关闭对象流（失败路径兜底，避免连接泄漏）
     */
    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * ④ Range 下推：COS GetObjectRequest.withRange 支持区间读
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
        if (cosClient != null) {
            cosClient.shutdown();
        }
    }
}
