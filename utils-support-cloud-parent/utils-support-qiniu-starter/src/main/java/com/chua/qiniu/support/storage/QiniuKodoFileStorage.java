package com.chua.qiniu.support.storage;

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
import com.qiniu.common.QiniuException;
import com.qiniu.storage.BucketManager;
import com.qiniu.storage.Configuration;
import com.qiniu.storage.Region;
import com.qiniu.storage.UploadManager;
import com.qiniu.storage.model.FileInfo;
import com.qiniu.util.Auth;

import java.io.ByteArrayInputStream;
import java.util.List;

/**
 * 七牛云 Kodo 文件存储实现。
 *
 * <p>基于七牛云 Java SDK 实现 {@link FileStorage} SPI 接口。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"kodo", "qiniu"})
public class QiniuKodoFileStorage extends AbstractFileStorage {

    /**
     * 鉴权客户端
    */
    private final Auth auth;
    /**
     * 上传管理器
    */
    private final UploadManager uploadManager;
    /**
     * Bucket 管理器
    */
    private final BucketManager bucketManager;

    /**
     * 创建 qiniukodo文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public QiniuKodoFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        var cfg = new Configuration(Region.autoRegion());
        this.auth = Auth.create(accessKeyId, accessKeySecret);
        this.uploadManager = new UploadManager(cfg);
        this.bucketManager = new BucketManager(auth, cfg);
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
            // 大文件 OOM 规避：file 走七牛 put(File) 分片直传，inputStream 走流式 put，不再整块入内存
            String upToken = auth.uploadToken(bucket);
            com.qiniu.http.Response response;
            if (request.getFile() != null) {
                response = uploadManager.put(request.getFile(), key, upToken);
            } else if (request.getInputStream() != null) {
                response = uploadManager.put(request.getInputStream(), key, upToken, null, null);
            } else if (request.getContent() != null) {
                response = uploadManager.put(request.getContent(), key, upToken);
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }
            if (response.isOK()) {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .key(key)
                        .build();
            }
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(response.error)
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
            String downloadUrl = auth.privateDownloadUrl(
                    endpoint + "/" + key, 3600);
            // 单次 GET：从响应头取 content-type / size，避免额外 HEAD 请求 + 未关闭连接
            java.net.HttpURLConnection con =
                    (java.net.HttpURLConnection) new java.net.URL(downloadUrl).openConnection();
            con.setRequestMethod("GET");
            con.connect();
            int code = con.getResponseCode();
            if (code != 200) {
                con.disconnect();
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("获取对象失败 HTTP " + code + ": " + key)
                        .build();
            }
            String contentType = con.getContentType();
            long len = con.getContentLengthLong();

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(con.getInputStream())
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
                            .size(len > 0 ? len : 0L)
                            .contentType(contentType)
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
            bucketManager.delete(bucket, key);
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
            com.qiniu.storage.model.FileInfo info = bucketManager.stat(bucket, request.getKey());
            boolean exists = info != null;
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(exists)
                    .build();
        } catch (Exception e) {
            if (e instanceof QiniuException && ((QiniuException) e).code() == 612) {
                return ExistObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .exists(false)
                        .build();
            }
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
 // 使用 记号笔 作为分页起始（七牛用空字符串表示从头开始）
            String marker = request.getMarker() != null ? request.getMarker() : "";
            BucketManager.FileListIterator iterator = bucketManager.createFileListIterator(
                    bucket, request.getFilePath(), Math.max(1, Math.min(request.getLimit(), 1000)), marker);
            List<Metadata> metadataList = Wraps.list();
            String nextMarker = null;

 // 只获取一页数据（不循环所有页），以支持 记号笔 分页
            if (iterator.hasNext()) {
                FileInfo[] items = iterator.next();
                if (items != null) {
                    for (FileInfo item : items) {
                        metadataList.add(Metadata.builder()
                                .name(item.key)
                                .size(item.fsize)
                                .lastModified(item.putTime / 10000)
                                .build());
                    }
                    // 取满一页（条数 >= limit）才可能还有下一页，以最后一条键作为记号笔；
                    // 取不满（含空页）即最后一页，记号笔为 null，消费方据此终止翻页
                    if (items.length >= request.getLimit()) {
                        nextMarker = metadataList.get(metadataList.size() - 1).getName();
                    }
                }
            }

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
     * 关闭
    */
    @Override
    public void close() {
        // 七牛云客户端无需显式关闭；仍须清理本实例的默认分片临时目录
        super.close();
    }
}