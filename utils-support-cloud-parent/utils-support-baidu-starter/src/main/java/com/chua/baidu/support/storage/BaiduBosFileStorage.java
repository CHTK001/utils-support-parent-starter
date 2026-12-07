package com.chua.baidu.support.storage;

import com.chua.common.support.collection.wrap.Wraps;
import com.baidubce.auth.DefaultBceCredentials;
import com.baidubce.services.bos.BosClient;
import com.baidubce.services.bos.BosClientConfiguration;
import com.baidubce.services.bos.model.*;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.AbstractFileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.*;
import com.chua.common.support.storage.setting.BucketSetting;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;

/**
 * 百度云 BOS 文件存储实现。
 *
 * <p>基于百度云 BOS SDK 实现 {@link FileStorage} SPI 接口。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"bos", "baidu"})
public class BaiduBosFileStorage extends AbstractFileStorage {

    /**
     * 百度 BOS 客户端
    */
    private final BosClient bosClient;

    /**
     * 创建 baidubos文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public BaiduBosFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        var config = new BosClientConfiguration();
        config.setCredentials(new DefaultBceCredentials(accessKeyId, accessKeySecret));
        config.setEndpoint(endpoint);
        this.bosClient = new BosClient(config);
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
            // 大文件 OOM 规避：file 走 BOS PutObjectRequest(File) 流式，inputStream 走流式，不再整块入内存
            com.baidubce.services.bos.model.PutObjectRequest putRequest;
            if (request.getFile() != null) {
                putRequest = new com.baidubce.services.bos.model.PutObjectRequest(
                        bucket, key, request.getFile());
            } else if (request.getInputStream() != null) {
                putRequest = new com.baidubce.services.bos.model.PutObjectRequest(
                        bucket, key, request.getInputStream());
            } else if (request.getContent() != null) {
                putRequest = new com.baidubce.services.bos.model.PutObjectRequest(
                        bucket, key, new ByteArrayInputStream(request.getContent()));
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }
            bosClient.putObject(putRequest);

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
            // ④ Range 下推：BOS 的 Range 头恒为 bytes=start-end（end 不可为 -1），
            // 只有闭区间（length>0）可下推；开区间（读到末尾）只能整读后本地 skip 前缀
            com.baidubce.services.bos.model.GetObjectRequest getReq =
                    new com.baidubce.services.bos.model.GetObjectRequest(bucket, key);
            boolean openEndedSkip = false;
            if (request.getOffset() > 0 || request.getLength() > 0) {
                long start = request.getOffset();
                long len = request.getLength();
                if (len > 0) {
                    getReq.withRange(start, start + len - 1);
                } else if (start > 0) {
                    openEndedSkip = true;
                }
            }
            BosObject bosObject = bosClient.getObject(getReq);
            ObjectMetadata metadata = bosObject.getObjectMetadata();
            InputStream stream = bosObject.getObjectContent();
            if (openEndedSkip) {
                stream = applyRange(stream, request.getOffset(), -1);
            }

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(stream)
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
                            .size(metadata.getContentLength())
                            .contentType(metadata.getContentType())
                            .lastModified(metadata.getLastModified() != null
                                    ? metadata.getLastModified().getTime() : 0L)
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
            bosClient.deleteObject(bucket, key);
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
            boolean exists = bosClient.doesObjectExist(bucket, request.getKey());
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
            listReq.withPrefix(request.getFilePath());
            listReq.withMaxKeys(Math.max(1, Math.min(request.getLimit(), 1000)));
 // 设置分页 记号笔
            if (request.getMarker() != null) {
                listReq.withMarker(request.getMarker());
            }

            ListObjectsResponse listing = bosClient.listObjects(listReq);
            List<Metadata> metadataList = Wraps.list();
            for (BosObjectSummary summary : listing.getContents()) {
                metadataList.add(Metadata.builder()
                        .name(summary.getKey())
                        .size(summary.getSize())
                        .lastModified(summary.getLastModified() != null
                                ? summary.getLastModified().getTime() : 0L)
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
     * ④ Range 下推：BOS withRange 只支持闭区间，开区间整读后本地跳前缀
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
        if (bosClient != null) {
            bosClient.shutdown();
        }
    }
}
