package com.chua.huawei.support.storage;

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
import com.chua.common.support.utils.StringUtils;
import com.obs.services.ObsClient;
import com.obs.services.model.ListObjectsRequest;
import com.obs.services.model.ObjectListing;
import com.obs.services.model.ObjectMetadata;
import com.obs.services.model.ObsObject;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.util.List;

/**
 * 华为云 OBS 文件存储实现。
 *
 * <p>基于华为云 OBS SDK 实现 {@link FileStorage} SPI 接口。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"obs", "huawei"})
public class HuaweiObsFileStorage extends AbstractFileStorage {

    /**
     * 华为云 OBS 客户端
    */
    private final ObsClient obsClient;

    /**
     * 创建 huaweiobs文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public HuaweiObsFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        if (StringUtils.isBlank(endpoint)) {
            throw new IllegalArgumentException("OBS endpoint 不能为空，示例: obs.cn-north-4.myhuaweicloud.com");
        }
        this.obsClient = new ObsClient(accessKeyId, accessKeySecret, endpoint);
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
            // 大文件 OOM 规避：file/inputStream 走 OBS 流式/文件通道，不再经 getContentBytes() 整块入内存
            if (request.getFile() != null) {
                obsClient.putObject(bucket, key, request.getFile());
            } else if (request.getInputStream() != null) {
                obsClient.putObject(bucket, key, request.getInputStream());
            } else if (request.getContent() != null) {
                obsClient.putObject(bucket, key, new ByteArrayInputStream(request.getContent()));
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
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
    */
    @Override
    public GetObjectResult getObject(GetObjectRequest request) {
        try {
            String key = request.getKey();
            // ④ Range 下推：offset/length 生效时按区间读（OBS GetObjectRequest 的 rangeStart/rangeEnd 均非负；不写 end 即 bytes=start- 读到末尾）
            com.obs.services.model.GetObjectRequest obsGetReq =
                    new com.obs.services.model.GetObjectRequest(bucket, key);
            if (request.getOffset() > 0 || request.getLength() > 0) {
                long start = request.getOffset();
                long len = request.getLength();
                obsGetReq.setRangeStart(start);
                if (len > 0) {
                    obsGetReq.setRangeEnd(start + len - 1);
                }
            }
            ObsObject obsObject = obsClient.getObject(obsGetReq);
            try {
                ObjectMetadata meta = obsObject.getMetadata();

                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .inputStream(obsObject.getObjectContent())
                        .metadata(Metadata.builder()
                                .name(request.getFileName())
                                .size(meta.getContentLength())
                                .contentType(meta.getContentType())
                                .build())
                        .build();
            } catch (Exception e) {
                closeQuietly(obsObject);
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
    /**
     * 尽力关闭对象流（失败路径兜底，避免连接泄漏）
     */
    private static void closeQuietly(com.obs.services.model.ObsObject obsObject) {
        if (obsObject != null) {
            try {
                java.io.InputStream in = obsObject.getObjectContent();
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
                // 忽略关闭时的异常
            }
        }
    }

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
            obsClient.deleteObject(bucket, key);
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
            boolean exists = obsClient.doesObjectExist(bucket, request.getKey());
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
            var listReq = new ListObjectsRequest(bucket);
            listReq.setPrefix(request.getFilePath());
            listReq.setMaxKeys(Math.max(1, Math.min(request.getLimit(), 1000)));
 // 设置分页 记号笔
            if (request.getMarker() != null) {
                listReq.setMarker(request.getMarker());
            }

            ObjectListing listing = obsClient.listObjects(listReq);
            List<Metadata> metadataList = Wraps.list();
            for (ObsObject obj : listing.getObjects()) {
                metadataList.add(Metadata.builder()
                        .name(obj.getObjectKey())
                        .size(obj.getMetadata().getContentLength())
                        .lastModified(obj.getMetadata().getLastModified() != null
                                ? obj.getMetadata().getLastModified().getTime() : 0L)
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
     * ④ Range 下推：OBS GetObjectRequest.setRangeStart/End 支持区间读（end 缺省=读到末尾）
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
        if (obsClient != null) {
            try {
                obsClient.close();
            } catch (Exception e) {
                log.debug("[huawei] 关闭 OBS 客户端失败: {}", e.getMessage());
            }
        }
    }
}
