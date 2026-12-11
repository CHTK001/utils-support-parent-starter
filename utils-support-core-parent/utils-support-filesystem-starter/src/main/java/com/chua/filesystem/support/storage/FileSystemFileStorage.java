package com.chua.filesystem.support.storage;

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
import lombok.extern.slf4j.Slf4j;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import com.chua.common.support.utils.StringUtils;

/**
 * 本地文件系统文件存储实现。
 *
 * <p>基于 {@link java.nio.file} 实现 {@link com.chua.common.support.storage.FileStorage} SPI 接口，
 * 将文件存储到本地磁盘目录，适合开发测试或单机部署场景。</p>
 *
 * <p>配置说明：</p>
 * <ul>
 *   <li>{@code bucket} — 本地存储根目录（必填），如 "/data/storage" 或 "C:/storage"</li>
 *   <li>{@code endpoint} — 可选，备用根目录（优先级低于 bucket）</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .bucket("/tmp/filestorage")
 *     .build();
 * FileStorage storage = FileStorage.createStorage("filesystem", setting);
 *
 * // 上传文件
 * storage.putObject(PutObjectRequest.builder()
 *     .fileName("test.txt")
 *     .filePath("docs")
 *     .content("hello".getBytes())
 *     .build());
 *
 * // 下载文件
 * GetObjectResult result = storage.getObject("docs/test.txt");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"filesystem", "file", "local"})
public class FileSystemFileStorage extends AbstractFileStorage {

    /**
     * 基础路径
    */
    private final Path basePath;

    /**
     * 创建 文件系统文件storage 实例
     * @param bucketSetting bucketsetting
     */
    public FileSystemFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        String root = bucket != null && !bucket.isEmpty() ? bucket
                : endpoint != null ? endpoint
                : System.getProperty("user.home") + File.separator + "filestorage";
        // 必须 normalize：resolvePath 里要做 startsWith(basePath) 的包含校验，
        // 而 toAbsolutePath() 不消除 ".." 与 "."。root 含 ".." 时 basePath 会保持
        // "/a/../b" 这种形态，而 resolvePath 返回的是已归一的 "/b"，两者字符串不等，
        // 结果是**合法 key 也被判成越界**。这正是加安全校验时最容易顺手弄坏的地方。
        this.basePath = Paths.get(root).toAbsolutePath().normalize();
        ensureBasePath();
    }

    /**
     * ensurebase路径
    */
    private void ensureBasePath() {
        try {
            Files.createDirectories(basePath);
        } catch (IOException e) {
            throw new RuntimeException("无法创建存储根目录: " + basePath, e);
        }
    }

    /**
     * 解析路径
     *
     * @param key 键
     * @return resolve路径的结果
     */
    private Path resolvePath(String key) {
        Path resolved = basePath.resolve(key).normalize();
        // 必须做根目录包含校验：normalize() 只做字面归一，不会消除开头的 ".."，
        // 所以 "../../../../etc/passwd" 归一后依然指向 basePath 之外 —— 少了这一句
        // 就是任意文件读，写与删同理。
        // 与 LocalFileStorage 的处理保持一致（那里越界返回 null）；这里选择抛异常，
        // 因为四个调用方（put/get/delete/list）都已把整段包在 catch (Exception) 里
        // 转成 ResultCode.FAILURE，抛出去既干净又是 fail-closed —— 将来新增调用方
        // 忘了处理也只会失败，不会漏出去。
        if (!resolved.startsWith(basePath)) {
            throw new IllegalArgumentException("键越出了存储根目录: " + key);
        }
        return resolved;
    }

    /**
     * 构建键
     *
     * @param request 请求
     * @return 构建键的结果
     */
    private String buildKey(PutObjectRequest request) {
        return joinKey(request.getFilePath(), request.getFileName());
    }

    /**
     * 拼装对象 key：只给 filePath 时它就是完整 key。
     *
     * <p>旧实现无条件拼 {@code path + "/" + name}，name 为 null 时会得到
     * {@code a/b.txt/null}，把对象写进一个字面名为 "null" 的文件，
     * 随后按 {@code a/b.txt} 读取/删除都对不上。</p>
     *
     * @param path 目录或完整 key
     * @param name 文件名，可为空
     * @return 对象 key
     */
    private static String joinKey(String path, String name) {
        if (StringUtils.isEmpty(path)) {
            return name;
        }
        String normalized = path.replace('\\', '/');
        if (StringUtils.isEmpty(name)) {
            return normalized;
        }
        return normalized.endsWith("/") ? normalized + name : normalized + "/" + name;
    }

    /**
     * 构建键
     *
     * @param request 请求
     * @return 构建键的结果
     */
    private String buildKey(GetObjectRequest request) {
        return joinKey(request.getFilePath(), request.getFileName());
    }

    /**
     * 放入对象
    */
    @Override
    public PutObjectResult putObject(PutObjectRequest request) {
        try {
            String key = buildKey(request);
            Path target = resolvePath(key);

            // 确保父目录存在
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }

            // 大文件 OOM 规避：file/inputStream 走 Files.copy 流式，仅 content 分支整块写；空内容显式拒绝
            if (request.getFile() != null) {
                Files.copy(request.getFile().toPath(), target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } else if (request.getInputStream() != null) {
                Files.copy(request.getInputStream(), target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } else if (request.getContent() != null) {
                Files.write(target, request.getContent());
            } else {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }

            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .key(key)
                    .url(target.toAbsolutePath().toString())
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
            String key = buildKey(request);
            Path source = resolvePath(key);

            if (!Files.exists(source)) {
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件不存在: " + key)
                        .build();
            }

            BasicFileAttributes attrs = Files.readAttributes(source, BasicFileAttributes.class);
            String fileName = source.getFileName().toString();
            String suffix = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1) : "";

            // Range 语义：本地文件用 skip 定位（FileInputStream.skip 是 posix lseek 级廉价操作），
            // 再按 length 限制上界。总长度仍以元数据里的完整 size 返回，供调用方生成
            // Content-Range；此处只在读取端裁剪。
            long offset = Math.max(0L, request.getOffset());
            long length = request.getLength();
            if (attrs.size() > 0 && offset >= attrs.size() && length != 0) {
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("偏移超出文件长度: " + offset + " >= " + attrs.size())
                        .build();
            }
            InputStream inputStream = applyRange(Files.newInputStream(source), offset, length);

            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(inputStream)
                    .metadata(Metadata.builder()
                            .name(fileName)
                            .path(source.getParent() != null ? source.getParent().toString() : "")
                            .size(attrs.size())
                            .suffix(suffix)
                            .lastModified(attrs.lastModifiedTime().toInstant().toEpochMilli())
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
     * 本地文件系统原生支持偏移读取（{@code skip} + 长度受限流），
     * 文件服务按 Range 请求只需读目标区间，不再整块载入内存。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsRange() {
        return true;
    }

    /**
     * 删除对象
    */
    @Override
    public DeleteObjectResult deleteObject(String key) {
        try {
            Path target = resolvePath(key);
            Files.deleteIfExists(target);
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
            String key = request.getKey();
            Path target = resolvePath(key);
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(Files.exists(target))
                    .build();
        } catch (IllegalArgumentException e) {
            // 键越出存储根目录（目录穿越）：该键对本存储无效，判「不存在」而非报错
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(false)
                    .build();
        } catch (Exception e) {
            // 其它异常（IO 故障等）不得吞成「不存在」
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
            String filePath = request.getFilePath();
            Path dir = StringUtils.isNotEmpty(filePath) ? resolvePath(filePath) : basePath;

            if (!Files.exists(dir) || !Files.isDirectory(dir)) {
                return ListObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .metadata(List.of())
                        .build();
            }

            List<Metadata> metadataList = Wraps.list();
            // limit 收敛到 1~1000，负值会使 Stream.limit 抛 IllegalArgumentException
            int limit = Math.max(1, Math.min(request.getLimit(), 1000));
            String marker = request.getMarker();

            try (Stream<Path> stream = Files.list(dir)) {
                Comparator<Path> comparator = Comparator.comparing(p -> p.getFileName().toString());

                stream.sorted(comparator)
                        .filter(p -> {
                            String name = p.getFileName().toString();
                            return marker == null || name.compareTo(marker) > 0;
                        })
                        .limit(limit)
                        .forEach(path -> {
                            try {
                                BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
                                String name = path.getFileName().toString();
                                String suffix = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
                                metadataList.add(Metadata.builder()
                                        .name(name)
                                        .path(filePath != null ? filePath : "")
                                        .size(attrs.isDirectory() ? 0 : attrs.size())
                                        .suffix(suffix)
                                        .directory(attrs.isDirectory())
                                        .lastModified(attrs.lastModifiedTime().toInstant().toEpochMilli())
                                        .build());
                            } catch (IOException e) {
                                log.debug("[fs] 读取文件属性失败，跳过该条目: {}", e.getMessage());
                            }
                        });
            }

            boolean hasMore = metadataList.size() >= limit;
            String nextMarker = hasMore && !metadataList.isEmpty()
                    ? metadataList.get(metadataList.size() - 1).getName() : null;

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
}
