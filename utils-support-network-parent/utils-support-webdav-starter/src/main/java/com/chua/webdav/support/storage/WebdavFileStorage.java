package com.chua.webdav.support.storage;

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
import com.github.sardine.DavResource;
import com.github.sardine.Sardine;
import com.github.sardine.SardineFactory;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * 简单 webdav 文件存储实现。
 *
 * <p>基于 Sardine WebDAV 库实现 {@link FileStorage} SPI 接口。
 * 支持通过 webdav 协议与各种 webdav 服务器（如 Nginx webdav、Apache mod_dav、
 * 下一个cloud、owncloud 等）进行文件存储操作。</p>
 *
 * <p>配置示例：</p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .endpoint("https://webdav.example.com")
 *     .accessKeyId("username")
 *     .accessKeySecret("password")
 *     .bucket("remote-path")
 *     .build();
 *
 * FileStorage storage = new WebdavFileStorage(setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"webdav", "swebdav"})
public class WebdavFileStorage extends AbstractFileStorage {

    /**
     * sardine
     */
    private final Sardine sardine;
    /**
     * 基础地址
     */
    private final String baseUrl;

    /**
     * 创建 webdav文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public WebdavFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        this.sardine = SardineFactory.begin(accessKeyId, accessKeySecret);
        String url = endpoint.endsWith("/") ? endpoint : endpoint + "/";
        this.baseUrl = bucket != null && !bucket.isEmpty() ? url + bucket + "/" : url;
    }

    /**
     * 完整url
     *
     * @param key 键
     * @return 完整url的结果
     */
    private String fullUrl(String key) {
        return baseUrl + key;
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
        // 先判定是否有内容，再建父目录，避免空请求白建目录
        boolean hasSource = request.getFile() != null || request.getInputStream() != null
                || request.getContent() != null;
        if (!hasSource) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message("文件内容为空")
                    .build();
        }
        try {
            String url = fullUrl(key);
            String ct = request.getMetadata() != null
                    ? request.getMetadata().getContentType() : "application/octet-stream";
            ensureParentPath(key);
            // 大文件 OOM 规避：file 走 FileInputStream 流式 put，inputStream 直接流式，不再整块入内存
            if (request.getFile() != null) {
                try (java.io.InputStream fis = new java.io.FileInputStream(request.getFile())) {
                    sardine.put(url, fis, ct);
                }
            } else if (request.getInputStream() != null) {
                sardine.put(url, request.getInputStream(), ct);
            } else {
                sardine.put(url, request.getContent(), ct);
            }

            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .key(key)
                    .url(url)
                    .build();
        } catch (Exception e) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 确保父目录存在，不存在则递归创建。
     * @param key 键
     * @return 返回值
     * @throws IOException 异常
    */
    private void ensureParentPath(String key) throws IOException {
        if (!key.contains("/")) {
            return;
        }
        String parent = key.substring(0, key.lastIndexOf('/'));
        String[] parts = parent.split("/");
        var path = new StringBuilder(baseUrl);
        for (String part : parts) {
            path.append(part).append("/");
            if (!sardine.exists(path.toString())) {
                sardine.createDirectory(path.toString());
            }
        }
    }

    /**
     * 获取对象
    */
    @Override
    public GetObjectResult getObject(GetObjectRequest request) {
        try {
            String key = request.getKey();
            // ④ Range 未下推：sardine 5.13 无 Range 读取支持（无 Range 类），WebDAV 整读；后续引入支持 Range 的 sardine 版本再切换区间读
            InputStream is = sardine.get(fullUrl(key));

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(is)
                    .metadata(Metadata.builder()
                            .name(request.getFileName())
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
            sardine.delete(fullUrl(key));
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
            boolean exists = sardine.exists(fullUrl(request.getKey()));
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
            String path = request.getFilePath() != null ? request.getFilePath() : "";
 // webdav 协议原生不支持分页，忽略 记号笔 参数
            List<DavResource> resources = sardine.list(fullUrl(path));
            List<Metadata> metadataList = Wraps.list();

            for (DavResource resource : resources) {
                // 跳过当前目录引用
                if (".".equals(resource.getName()) || resource.getName() == null) {
                    continue;
                }
                metadataList.add(Metadata.builder()
                        .name(resource.getName())
                        .size(resource.getContentLength())
                        .contentType(resource.getContentType())
                        .lastModified(resource.getModified() != null ?
                                resource.getModified().getTime() : 0)
                        .directory(resource.isDirectory())
                        .path(request.getFilePath())
                        .build());
            }

            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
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
     
    */
    /**
     * ④ Range：sardine 5.13 无 Range 读取支持（无 Range 类），WebDAV 整读，不支持区间读
     */
    @Override
    public boolean supportsRange() {
        return false;
    }

    @Override
    /**
     * 关闭
     */
    public void close() {
        super.close();
        try {
            sardine.shutdown();
        } catch (Exception e) {
            log.debug("[webdav] 关闭 WebDAV 客户端失败，已忽略: {}", e.getMessage());
        }
    }
}
