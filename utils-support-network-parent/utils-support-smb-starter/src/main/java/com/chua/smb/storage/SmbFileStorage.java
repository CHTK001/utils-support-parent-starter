package com.chua.smb.storage;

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
import com.chua.smb.client.SmbClient;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * SMB 文件存储实现。
 *
 * <p>基于 smb-jna 实现 {@link com.chua.common.support.storage.FileStorage} SPI 接口。</p>
 *
 * <p>{@link BucketSetting} 映射规则：</p>
 * <ul>
 *   <li>endpoint     → SMB 服务器地址（如 "192.168.1.10" 或 "smb://192.168.1.10:445"）</li>
 *   <li>bucket       → share 名称</li>
 *   <li>accessKeyId  → SMB 用户名</li>
 *   <li>accessKeySecret → SMB 密码</li>
 * </ul>
 *
 * <p>配置示例：</p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .endpoint("192.168.1.10")
 *     .bucket("shared")
 *     .accessKeyId("admin")
 *     .accessKeySecret("password")
 *     .build();
 *
 * FileStorage storage = FileStorage.createStorage("smb", setting);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("smb")
public class SmbFileStorage extends AbstractFileStorage {

    /**
     * smb 客户端
     */
    private final SmbClient smbClient;

    /**
     * 创建 smb文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public SmbFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);

        String host = endpoint != null ? endpoint.replaceFirst("^smb://", "") : "127.0.0.1";
        String shareName = bucket != null ? bucket : "smbshare";
        String user = accessKeyId != null ? accessKeyId : "guest";
        String pass = accessKeySecret != null ? accessKeySecret : "";
        // 凭据拼进 smb://user:pass@host 后，若含 URI 保留字符（@ : 斜杠）解析即歧义，
        // 直接快速失败而不是拼出错误的连接串
        if (user.contains("@") || user.contains(":") || pass.contains("@") || pass.contains(":")) {
            throw new IllegalArgumentException(
                    "SMB 用户名/密码含 URI 保留字符（@ 或 :），无法拼入 smb:// 连接串: " + user + " / " + pass);
        }

        int port = 445;
        int slash = host.indexOf('/');
        if (slash > 0) {
            host = host.substring(0, slash);
        }
        int colon = host.indexOf(':');
        if (colon > 0) {
            port = Integer.parseInt(host.substring(colon + 1));
            host = host.substring(0, colon);
        }

        String uri = String.format("smb://%s:%s@%s:%d/%s",
                user, pass, host, port, shareName);
        this.smbClient = SmbClient.create(uri);
    }

    /**
     * ensure连接
    */
    private void ensureConnected() {
        if (smbClient != null) {
            smbClient.connect().login().openShare();
        }
    }

    /**
     * 放入对象
    */
    @Override
    public PutObjectResult putObject(PutObjectRequest request) {
        try {
            String key = normalizeKey(request.getKey());
            ensureConnected();
            // 大文件 OOM 规避：file 走 FileInputStream 流式上传，inputStream 直传，不再整块入内存
            if (request.getFile() != null) {
                try (java.io.InputStream fis = new java.io.FileInputStream(request.getFile())) {
                    smbClient.upload(fis, key);
                }
            } else if (request.getInputStream() != null) {
                smbClient.upload(request.getInputStream(), key);
            } else if (request.getContent() != null) {
                smbClient.upload(new java.io.ByteArrayInputStream(request.getContent()), key);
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
            String key = normalizeKey(request.getKey());
            ensureConnected();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            smbClient.download(key, baos);
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(new java.io.ByteArrayInputStream(baos.toByteArray()))
                    .metadata(Metadata.builder().name(extractName(key)).build())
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
        String name = extractName(key);
        String path = extractPath(key);
        return getObject(GetObjectRequest.builder().fileName(name).filePath(path).build());
    }

    /**
     * 删除对象
    */
    @Override
    public DeleteObjectResult deleteObject(String key) {
        try {
            ensureConnected();
            smbClient.delete(normalizeKey(key));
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
            ensureConnected();
            String key = normalizeKey(request.getKey());
            String dir = extractPath(key);
            String name = extractName(key);
            // 列父目录按名匹配，不再为了判存在而整对象下载
            List<SmbClient.SmbFileEntry> entries = smbClient.listFiles(dir);
            boolean exists = entries.stream().anyMatch(en -> en.name().equals(name));
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(exists)
                    .build();
        } catch (Exception e) {
            // 列目录失败（断连/权限/父目录缺失）不得吞成「不存在」，回 FAILURE 让调用方判读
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
            String path = request.getFilePath() != null ? request.getFilePath() : "/";
            ensureConnected();
            List<SmbClient.SmbFileEntry> entries = smbClient.listFiles(path);
            List<Metadata> metadata = Wraps.list();
            for (SmbClient.SmbFileEntry entry : entries) {
                metadata.add(Metadata.builder()
                        .name(entry.name())
                        .size(entry.size())
                        .directory(entry.isDirectory())
                        .lastModified(entry.lastModified())
                        .path(entry.path())
                        .build());
            }
            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .metadata(metadata)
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
        super.close();
        try {
            if (smbClient != null) {
                smbClient.close();
            }
        } catch (Exception e) {
            log.debug("[smb] 关闭 SMB 客户端失败，已忽略: {}", e.getMessage());
        }
    }

    /**
     * normalize键
     *
     * @param key 键
     * @return normalize键的结果
     */
    private static String normalizeKey(String key) {
        if (key == null) {
            return "/";
        }
        return key.replace('\\', '/').replaceAll("^/+", "/");
    }

    /**
     * extract名称
     *
     * @param key 键
     * @return extract名称的结果
     */
    private static String extractName(String key) {
        int i = key.lastIndexOf('/');
        return i >= 0 ? key.substring(i + 1) : key;
    }

    /**
     * extract路径
     *
     * @param key 键
     * @return extract路径的结果
     */
    private static String extractPath(String key) {
        int i = key.lastIndexOf('/');
        return i > 0 ? key.substring(0, i) : "/";
    }
}
