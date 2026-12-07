package com.chua.alibaba.support.storage;

import com.chua.common.support.collection.wrap.Wraps;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.*;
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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;

/**
 * 阿里云 对象存储 文件存储实现。
 *
 * <p>基于阿里云 OSS SDK 实现 {@link FileStorage} SPI 接口，提供对象存储的上传、下载、删除、列表等操作。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("oss")
public class AliYunFileStorage extends AbstractFileStorage {

    /**
     * 阿里云 对象存储 客户端
    */
    private final OSS ossClient;

    /**
     * 创建 aliyun文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public AliYunFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        this.ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);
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
            // 大文件 OOM 规避：file/inputStream 走 OSS 流式/文件通道，不再经 getContentBytes() 整块入内存
            com.aliyun.oss.model.PutObjectRequest putReq;
            if (request.getFile() != null) {
                putReq = new com.aliyun.oss.model.PutObjectRequest(bucket, key, request.getFile());
            } else if (request.getInputStream() != null) {
                putReq = new com.aliyun.oss.model.PutObjectRequest(bucket, key, request.getInputStream());
            } else if (request.getContent() != null) {
                putReq = new com.aliyun.oss.model.PutObjectRequest(bucket, key,
                        new ByteArrayInputStream(request.getContent()));
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }
            ossClient.putObject(putReq);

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
            com.aliyun.oss.model.GetObjectRequest getReq = new com.aliyun.oss.model.GetObjectRequest(bucket, key);
            // ④ Range 下推：offset/length 生效时按区间读，end=-1 表示读到末尾
            if (request.getOffset() > 0 || request.getLength() > 0) {
                long start = request.getOffset();
                long len = request.getLength();
                getReq.setRange(start, len > 0 ? start + len - 1 : -1);
            }
            OSSObject ossObject = ossClient.getObject(getReq);
            try {
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .inputStream(ossObject.getObjectContent())
                        .metadata(Metadata.builder()
                                .name(request.getFileName())
                                .size(ossObject.getObjectMetadata().getContentLength())
                                .contentType(ossObject.getObjectMetadata().getContentType())
                                .build())
                        .build();
            } catch (Exception e) {
                closeQuietly(ossObject);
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
            ossClient.deleteObject(bucket, key);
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
            boolean exists = ossClient.doesObjectExist(bucket, request.getKey());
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
            ListObjectsRequest listReq = new ListObjectsRequest(bucket);
            listReq.setPrefix(request.getFilePath());
            // 将 limit 收敛到 1~1000 合法区间（OSS 服务端约束），避免 0/负数/超大值被 SDK 或服务端拒绝
            listReq.setMaxKeys(Math.max(1, Math.min(request.getLimit(), 1000)));
            if (request.getMarker() != null) {
                listReq.setMarker(request.getMarker());
            }

            ObjectListing listing = ossClient.listObjects(listReq);
            List<Metadata> metadataList = Wraps.list();
            for (OSSObjectSummary summary : listing.getObjectSummaries()) {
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
     * ④ Range 下推：OSS GetObjectRequest.setRange 支持区间读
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
        if (ossClient != null) {
            ossClient.shutdown();
        }
    }
}
