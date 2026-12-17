package com.chua.common.support.config.loader;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.ExistObjectResult;
import com.chua.common.support.storage.result.GetObjectResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import com.chua.common.support.storage.setting.BucketSetting;
import com.chua.common.support.utils.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * 基于统一文件存储（{@link FileStorage}）的配置保存/加载器。
 *
 * <p>把配置字节当作对象写入任意文件存储后端：本地文件系统、S3、MinIO、
 * 阿里 OSS、腾讯 COS、华为 OBS、七牛、百度 BOS、WebDAV、SMB 等，
 * 后端由 {@link ConfigSaveLoadSetting#getProvider()} 指定（{@code FileStorage}
 * 的 SPI 名），缺省 {@code filesystem}。</p>
 *
 * <p>配置项映射：{@code basePath} 为对象前缀，配置 {@code key} 作为对象名，
 * 两者拼成最终对象键；{@code endpoint} / {@code rootPath} / {@code username} /
 * {@code password} 分别对应 {@link BucketSetting} 的端点、桶（本地根目录）、
 * AccessKey 与 SecretKey。</p>
 *
 * <p>SPI 名 {@code storage}；也可以通过构造函数直接接管调用方已经创建的
 * {@link FileStorage}（此时本类不负责关闭它）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see ConfigSaveOrLoader
 * @see FileConfigSaveOrLoader
 */
@Spi("storage")
public class FileStorageConfigSaveOrLoader extends AbstractConfigSaveOrLoader {

    /**
     * 缺省文件存储后端（本地文件系统实现）
     */
    public static final String DEFAULT_PROVIDER = "filesystem";

    /**
     * 目标文件存储（不通过 SPI 创建时由调用方注入）
     */
    private final FileStorage storage;

    /**
     * 是否由本实例创建 {@link #storage}（只有自建实例才在 {@link #close()} 中关闭）
     */
    private final boolean ownsStorage;

    /**
     * 对象键前缀
     */
    private final String basePath;

    /**
     * 按配置创建文件存储实现。
     *
     * @param setting 配置（可空，空值使用默认配置）
     */
    public FileStorageConfigSaveOrLoader(ConfigSaveLoadSetting setting) {
        this(setting, createStorage(setting), true);
    }

    /**
     * 直接接管调用方已有的文件存储。
     *
     * <p>本类不关闭注入的存储，生命周期由调用方管理。</p>
     *
     * @param storage 文件存储实例，不可为空
     */
    public FileStorageConfigSaveOrLoader(FileStorage storage) {
        this(null, storage, false);
    }

    /**
     * 直接接管调用方已有的文件存储，并指定对象键前缀。
     *
     * @param setting 配置（可空，仅用于字符集与键前缀）
     * @param storage 文件存储实例，不可为空
     */
    public FileStorageConfigSaveOrLoader(ConfigSaveLoadSetting setting, FileStorage storage) {
        this(setting, storage, false);
    }

    /**
     * 创建文件存储配置保存/加载器。
     *
     * @param setting     配置，可空
     * @param storage     文件存储实例，不可为空
     * @param ownsStorage 是否由本实例负责关闭存储
     */
    private FileStorageConfigSaveOrLoader(ConfigSaveLoadSetting setting, FileStorage storage, boolean ownsStorage) {
        super(setting);
        if (storage == null) {
            throw new IllegalArgumentException("file storage must not be null");
        }
        this.storage = storage;
        this.ownsStorage = ownsStorage;
        this.basePath = this.setting.getBasePath();
    }

    /**
     * 通过 SPI 按 provider 创建文件存储。
     *
     * @param setting 配置，可空
     * @return 文件存储实例（非空）
     * @throws IllegalArgumentException 后端名未注册时抛出
     */
    private static FileStorage createStorage(ConfigSaveLoadSetting setting) {
        ConfigSaveLoadSetting actual = setting == null ? ConfigSaveLoadSetting.builder().build() : setting;
        String provider = StringUtils.isBlank(actual.getProvider())
                ? DEFAULT_PROVIDER : actual.getProvider().trim();
        BucketSetting bucketSetting = BucketSetting.builder()
                .bucket(actual.getRootPath())
                .endpoint(actual.getEndpoint())
                .accessKeyId(actual.getUsername())
                .accessKeySecret(actual.getPassword())
                .connectionTimeoutMills(actual.getConnectTimeoutMillis())
                .sessionTimeoutMills(actual.getReadTimeoutMillis())
                .build();
        FileStorage storage = FileStorage.createStorage(provider, bucketSetting);
        if (storage == null) {
            throw new IllegalArgumentException("未注册的文件存储实现: " + provider
                    + "，请检查 META-INF/extensions/" + FileStorage.class.getName()
                    + " 或对应后端 starter 是否在 classpath");
        }
        return storage;
    }

    /**
     * 把配置键解析为对象键（前缀 + 键）。
     *
     * @param key 已规范化的配置键
     * @return 最终对象键
     */
    private String objectKey(String key) {
        return StringUtils.isBlank(basePath) ? key : joinPath(basePath, key);
    }

    /**
     * 保存配置字节。
     */
    @Override
    public ConfigSaveResult saveBytes(String key, byte[] content) {
        String normalizedKey = normalizeKey(key);
        byte[] bytes = content == null ? new byte[0] : content;
        String objectKey = objectKey(normalizedKey);
        try {
            PutObjectResult result = storage.putObject(PutObjectRequest.builder()
                    .fileName(objectKey)
                    .content(bytes)
                    .metadata(Metadata.builder()
                            .name(objectKey)
                            .size(bytes.length)
                            .contentType(setting.getContentType())
                            .build())
                    .build());
            if (result != null && result.getResultCode() == ObjectResult.ResultCode.SUCCESS) {
                String location = StringUtils.isBlank(result.getKey()) ? objectKey : result.getKey();
                return success(normalizedKey, location, bytes.length);
            }
            return failure(normalizedKey, result == null ? "file storage returned no result" : result.getMessage());
        } catch (RuntimeException e) {
            return failure(normalizedKey, e.getMessage());
        }
    }

    /**
     * 加载配置字节；对象不存在或读取失败时返回空。
     */
    @Override
    public Optional<byte[]> loadBytes(String key) {
        String normalizedKey = normalizeKey(key);
        try {
            GetObjectResult result = storage.getObject(GetObjectRequest.builder()
                    .fileName(objectKey(normalizedKey))
                    .build());
            if (result == null || result.getResultCode() != ObjectResult.ResultCode.SUCCESS
                    || result.getInputStream() == null) {
                return Optional.empty();
            }
            try (InputStream in = result.getInputStream()) {
                return Optional.of(in.readAllBytes());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load config: " + normalizedKey, e);
        }
    }

    /**
     * 删除配置对象。
     *
     * <p>返回值与 {@link FileConfigSaveOrLoader} 对齐：对象本就不存在时返回 false。
     * 个别后端的存在性检查不可用时只能以删除调用是否成功为准。</p>
     */
    @Override
    public boolean delete(String key) {
        String normalizedKey = normalizeKey(key);
        String objectKey = objectKey(normalizedKey);
        try {
            ExistObjectResult exists = storage.existObject(ExistObjectRequest.builder()
                    .fileName(objectKey)
                    .build());
            if (exists != null && exists.getResultCode() == ObjectResult.ResultCode.SUCCESS && !exists.isExists()) {
                return false;
            }
            DeleteObjectResult result = storage.deleteObject(objectKey);
            return result != null && result.getResultCode() == ObjectResult.ResultCode.SUCCESS;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 关闭由本实例创建的文件存储；注入的存储由调用方负责关闭。
     */
    @Override
    public void close() {
        if (!ownsStorage) {
            return;
        }
        try {
            storage.close();
        } catch (Exception e) {
            // 关闭失败不影响已完成的保存/加载结果
        }
    }
}
