package com.chua.common.support.network.download.extractor.zip;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonReadableChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.ClosedDirectoryStreamException;
import java.nio.file.ClosedFileSystemException;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.ProviderMismatchException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.Deflater;

/**
 * NIO {@link java.nio.file.FileSystem} 的 ZIP 实现（scheme = {@code zip}），以自研
 * {@link ZipReader}/{@link ZipWriter} 为读写引擎，纯 JDK、零三方压缩库。
 *
 * <p>读侧：打开时用 {@link ZipReader} 快照中央目录，条目按需解压（store/deflate、
 * ZipCrypto、WinZip AES、Zip64、分卷、CRC 校验都走读者内核）。</p>
 *
 * <p>写侧：{@link Files#newOutputStream} 等写入先落到进程内工作区（内存缓冲），
 * {@link #close()} 时用 {@link ZipWriter} 把「未删除的存量条目 + 新写条目」重建到
 * 目标归档（同目录临时文件 + 原子替换），写后归档即是最新形态。</p>
 *
 * <p>路径语义与 {@code jdk.zipfs} 一致：只有绝对路径（{@code fs.getPath("/a/b")}），
 * 目录 = 显式 {@code xxx/} 条目或某个条目的隐式父目录；{@code lastAccessTime}/{@code creationTime}
 * 与修改时间一致；只支持 basic 视图中可写的 {@code lastModifiedTime}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ChuaZipFileSystem extends FileSystem {

    static final String ENV_CHARSET = "charset";
    static final String ENV_PASSWORD = "password";
    static final String ENV_LEVEL = "compressionLevel";
    static final String ENV_ENCRYPTION = "encryption";
    static final String ENV_ZIP64 = "zip64";
    static final String ENV_SPLIT = "splitSize";
    static final String ENV_READONLY = "readonly";
    static final String ENV_CREATE = "create";

    private final ZipFileSystemProvider provider;
    private final Path archive;
    private final Charset charset;
    private final String password;
    private final int level;
    private final ZipWriter.Encryption encryption;
    private final boolean zip64;
    private final long splitSize;
    private final boolean readOnly;
    private final boolean create;

    private final FileTime fsTime = FileTime.fromMillis(System.currentTimeMillis());
    private final FileTime epoch = FileTime.fromMillis(0L);

    /** 打开的归档读取器（归档不存在时为空）。 */
    private ZipReader reader;
    /** 归档存量文件条目：规范名 → 元数据。 */
    private final Map<String, ZipEntryMeta> archiveFiles = new HashMap<>();
    /** 归档存量目录条目：规范名 → 元数据。 */
    private final Map<String, ZipEntryMeta> archiveDirs = new HashMap<>();
    /** 工作区新写/覆盖的文件条目。 */
    private final Map<String, byte[]> workingFiles = new HashMap<>();
    /** 工作区显式创建的空目录：规范名 → 时间。 */
    private final Map<String, FileTime> createdDirs = new HashMap<>();
    /** 被删除的条目（存量或工作区）。 */
    private final Set<String> deleted = new HashSet<>();
    /** 显式覆盖的修改时间（setLastModifiedTime / commit 带时间）。 */
    private final Map<String, FileTime> times = new HashMap<>();

    private volatile boolean closed;

    ChuaZipFileSystem(ZipFileSystemProvider provider, Path archive, Map<String, ?> env) throws IOException {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.archive = Objects.requireNonNull(archive, "archive");
        Map<String, ?> options = env == null ? Collections.emptyMap() : env;
        String encoding = ZipFileSystemProvider.envString(options, ENV_CHARSET);
        this.charset = encoding == null || encoding.isEmpty() ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        this.password = ZipFileSystemProvider.envString(options, ENV_PASSWORD);
        this.level = ZipFileSystemProvider.envInt(options, ENV_LEVEL, Deflater.DEFAULT_COMPRESSION);
        if (level < Deflater.DEFAULT_COMPRESSION || level > Deflater.BEST_COMPRESSION) {
            throw new IllegalArgumentException("compressionLevel 必须是 -1..9：" + level);
        }
        this.encryption = parseEncryption(ZipFileSystemProvider.envString(options, ENV_ENCRYPTION));
        this.zip64 = ZipFileSystemProvider.envBoolean(options, ENV_ZIP64, false);
        this.splitSize = ZipFileSystemProvider.envLong(options, ENV_SPLIT, 0L);
        this.readOnly = ZipFileSystemProvider.envBoolean(options, ENV_READONLY, false);
        this.create = ZipFileSystemProvider.envBoolean(options, ENV_CREATE, false);
        openArchive();
    }

    private void openArchive() throws IOException {
        if (!Files.exists(archive)) {
            if (readOnly || !create) {
                throw new NoSuchFileException(archive.toString());
            }
            return; // 新归档：空文件系统，close 时按工作区写入
        }
        if (readOnly && !Files.isRegularFile(archive)) {
            throw new IOException("归档不是普通文件：" + archive);
        }
        try {
            this.reader = new ZipReader(archive.toFile(), charset);
        } catch (IOException e) {
            throw new IOException("无法以 zip 文件系统打开 " + archive + "：" + e.getMessage(), e);
        }
        for (ZipEntryMeta meta : reader.entries()) {
            index(meta);
        }
    }

    /**
     * 索引一个存量条目（把 \\ 归一为 /，拒绝 .. 逃逸段）。
     */
    private void index(ZipEntryMeta meta) {
        String raw = meta.name().replace('\\', '/');
        if (raw.isEmpty()) {
            return;
        }
        if (containsDotDot(raw)) {
            throw new IllegalArgumentException("归档包含非法路径（拒绝 .. 逃逸）：" + meta.name());
        }
        String key = canonicalPath(raw);
        if (meta.directory()) {
            archiveDirs.put(key, meta);
        } else {
            archiveFiles.put(key, meta);
        }
    }

    private static boolean containsDotDot(String raw) {
        for (String part : raw.split("/")) {
            if ("..".equals(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把用户输入的路径规范化成内部键（绝对、无首尾斜杠、合并 . 与合法 ..）。
     */
    String canonicalize(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("路径不能为空");
        }
        String normalized = raw.replace('\\', '/');
        if (!normalized.startsWith("/")) {
            throw new IllegalArgumentException("ZIP 文件系统只支持绝对路径：" + raw);
        }
        return canonicalPath(normalized);
    }

    /**
     * 去掉首尾斜杠、合并空段/`.`，合法 `..` 段向上回退（逃逸根则拒绝）。
     */
    private static String canonicalPath(String normalized) {
        List<String> stack = new ArrayList<>();
        for (String part : normalized.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (stack.isEmpty()) {
                    throw new IllegalArgumentException("路径不能逃逸归档根：" + normalized);
                }
                stack.remove(stack.size() - 1);
            } else {
                stack.add(part);
            }
        }
        return String.join("/", stack);
    }

    private static ZipWriter.Encryption parseEncryption(String value) {
        if (value == null || value.isEmpty() || "none".equalsIgnoreCase(value)) {
            return ZipWriter.Encryption.NONE;
        }
        switch (value.toLowerCase()) {
            case "zip-crypto":
            case "zipcrypto":
            case "traditional":
                return ZipWriter.Encryption.ZIP_CRYPTO;
            case "aes128":
                return ZipWriter.Encryption.AES128;
            case "aes192":
                return ZipWriter.Encryption.AES192;
            case "aes256":
            case "aes":
                return ZipWriter.Encryption.AES256;
            default:
                throw new IllegalArgumentException("不支持的 encryption：" + value);
        }
    }

    // ---------------------------------------------------------------------
    // 路径工厂
    // ---------------------------------------------------------------------

    ChuaZipPath getRootPath() {
        return new ChuaZipPath(this, "");
    }

    ChuaZipPath fromInternal(String internal) {
        return new ChuaZipPath(this, internal);
    }

    /**
     * 按显式绝对/相对记号构造路径（getName/getFileName/subpath 产出相对名字段）。
     */
    ChuaZipPath fromInternal(String internal, boolean absolute) {
        return new ChuaZipPath(this, internal, absolute);
    }

    /**
     * 取路径：只能绝对（/ 开头），支持多个段。
     */
    public Path getPath(String first, String... more) {
        if (first == null) {
            throw new NullPointerException("first");
        }
        if (!first.startsWith("/")) {
            throw new IllegalArgumentException("ZIP 文件系统只支持绝对路径：" + first);
        }
        StringBuilder raw = new StringBuilder(first);
        if (more != null) {
            for (String segment : more) {
                raw.append('/').append(segment);
            }
        }
        return fromInternal(canonicalize(raw.toString()));
    }

    String keyOf(Path path) {
        if (!(path instanceof ChuaZipPath) || ((ChuaZipPath) path).getFileSystem() != this) {
            throw new ProviderMismatchException("非本文件系统的路径：" + path);
        }
        ensureOpen();
        return ((ChuaZipPath) path).internal();
    }

    void ensureOpen() {
        if (closed) {
            throw new ClosedFileSystemException();
        }
    }

    Path archive() {
        return archive;
    }

    long archiveLogicalSize() {
        return reader == null ? 0L : reader.size();
    }

    // ---------------------------------------------------------------------
    // 内部状态判定
    // ---------------------------------------------------------------------

    boolean exists(String key) {
        if (key.isEmpty()) {
            return true;
        }
        if (deleted.contains(key)) {
            return false;
        }
        if (workingFiles.containsKey(key) || createdDirs.containsKey(key)) {
            return true;
        }
        return archiveFiles.containsKey(key) || archiveDirs.containsKey(key);
    }

    boolean isDirectory(String key) {
        if (key.isEmpty()) {
            return true;
        }
        if (deleted.contains(key)) {
            return false;
        }
        if (createdDirs.containsKey(key)) {
            return true;
        }
        if (workingFiles.containsKey(key) || archiveFiles.containsKey(key)) {
            return false; // 文件条目优先
        }
        if (archiveDirs.containsKey(key)) {
            return true;
        }
        return hasAnyKeyStartingWith(key + "/");
    }

    private boolean hasAnyKeyStartingWith(String prefix) {
        for (String k : workingFiles.keySet()) {
            if (k.startsWith(prefix)) {
                return true;
            }
        }
        for (String k : createdDirs.keySet()) {
            if (k.startsWith(prefix)) {
                return true;
            }
        }
        for (String k : archiveFiles.keySet()) {
            if (k.startsWith(prefix)) {
                return true;
            }
        }
        for (String k : archiveDirs.keySet()) {
            if (k.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 目录的直接子项（规范名），按字典序。
     */
    List<String> children(String dirKey) {
        String prefix = dirKey.isEmpty() ? "" : dirKey + "/";
        TreeSet<String> result = new TreeSet<>();
        collectChildren(prefix, archiveFiles.keySet(), result);
        collectChildren(prefix, archiveDirs.keySet(), result);
        collectChildren(prefix, workingFiles.keySet(), result);
        collectChildren(prefix, createdDirs.keySet(), result);
        result.removeAll(deleted);
        return new ArrayList<>(result);
    }

    private static void collectChildren(String prefix, Collection<String> keys, Set<String> into) {
        for (String key : keys) {
            if (!key.startsWith(prefix)) {
                continue;
            }
            String rest = key.substring(prefix.length());
            if (rest.isEmpty()) {
                continue;
            }
            int slash = rest.indexOf('/');
            into.add(slash < 0 ? rest : rest.substring(0, slash));
        }
    }

    /**
     * 条目内容（工作区优先，否则从归档解压）。
     */
    byte[] contentOf(String key) throws IOException {
        byte[] working = workingFiles.get(key);
        if (working != null) {
            return working;
        }
        ZipEntryMeta meta = archiveFiles.get(key);
        if (meta == null) {
            throw new NoSuchFileException("/" + key);
        }
        try {
            return reader.readAll(meta, password);
        } catch (IOException e) {
            throw new IOException("读取条目失败 /" + key + "：" + e.getMessage(), e);
        }
    }

    /**
     * 条目内容长度（目录为 0）。
     */
    long sizeOf(String key) throws IOException {
        if (isDirectory(key)) {
            return 0L;
        }
        if (workingFiles.containsKey(key)) {
            return workingFiles.get(key).length;
        }
        ZipEntryMeta meta = archiveFiles.get(key);
        return meta == null ? 0L : meta.size();
    }

    FileTime lastModifiedOf(String key) {
        FileTime override = times.get(key);
        if (override != null) {
            return override;
        }
        if (workingFiles.containsKey(key)) {
            return fsTime;
        }
        if (createdDirs.containsKey(key)) {
            return createdDirs.get(key);
        }
        ZipEntryMeta meta = archiveFiles.get(key);
        if (meta != null) {
            return FileTime.fromMillis(dosTimeToMillis(meta.dosTime()));
        }
        ZipEntryMeta dirMeta = archiveDirs.get(key);
        if (dirMeta != null) {
            return FileTime.fromMillis(dosTimeToMillis(dirMeta.dosTime()));
        }
        return epoch;
    }

    ChuaZipFileAttributes readAttributes(String key) throws IOException {
        boolean directory = isDirectory(key);
        long size = directory ? 0L : sizeOf(key);
        return new ChuaZipFileAttributes(directory, size, lastModifiedOf(key));
    }

    // ---------------------------------------------------------------------
    // 文件系统操作（供 provider 委托）
    // ---------------------------------------------------------------------

    SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                                       FileAttribute<?>[] attrs) throws IOException {
        String key = keyOf(path);
        Set<? extends OpenOption> opts = options == null ? Collections.emptySet() : options;
        // JDK 契约：Files.readAllBytes 等以「空选项」打开 = 只读；空集合按 READ 理解为 JDK 内置provider 同款
        boolean read = opts.isEmpty() || ZipFileSystemProvider.containsOption(opts, StandardOpenOption.READ);
        boolean write = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.WRITE);
        boolean createNew = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.CREATE_NEW);
        boolean create = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.CREATE);
        boolean truncate = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.TRUNCATE_EXISTING);
        boolean append = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.APPEND);
        boolean deleteOnClose = ZipFileSystemProvider.containsOption(opts, StandardOpenOption.DELETE_ON_CLOSE);
        FileTime attrTime = attributeTime(attrs);
        if (readOnly && write) {
            throw new AccessDeniedException(path.toString(), null, "文件系统只读打开");
        }
        if (read && write) {
            throw new UnsupportedOperationException("ZIP 文件系统不支持同时读写一个通道：" + path + " " + opts);
        }
        if (read) {
            if (!exists(key)) {
                throw new NoSuchFileException(path.toString());
            }
            if (isDirectory(key)) {
                throw new FileSystemException(path.toString(), null, "是个目录");
            }
            return new ZipReadChannel(contentOf(key));
        }
        if (!write) {
            throw new UnsupportedOperationException("newByteChannel 需要 READ 或 WRITE 选项：" + opts);
        }
        checkUnsupportedOption(opts);
        if (isDirectory(key)) {
            throw new FileAlreadyExistsException(path.toString(), null, "目标是一个目录");
        }
        if (createNew) {
            if (exists(key)) {
                throw new FileAlreadyExistsException(path.toString());
            }
            // Files.createFile 语义：立即占位，即使之后不写也是空文件
            commitFile(key, new byte[0], attrTime);
            return new ZipWriteChannel(this, key, deleteOnClose, 0, new byte[0]);
        }
        if (!create && !truncate && !append && !exists(key)) {
            throw new NoSuchFileException(path.toString());
        }
        byte[] seed = null;
        long initial = 0L;
        if (append && exists(key) && !isDirectory(key)) {
            seed = contentOf(key);
            initial = seed.length;
        }
        return new ZipWriteChannel(this, key, deleteOnClose, initial, seed);
    }

    private static void checkUnsupportedOption(Set<? extends OpenOption> opts) throws IOException {
        for (OpenOption option : opts) {
            if (!(option instanceof StandardOpenOption)) {
                throw new UnsupportedOperationException("不支持的 OpenOption：" + option);
            }
        }
    }

    private static FileTime attributeTime(FileAttribute<?>[] attrs) {
        if (attrs == null) {
            return null;
        }
        FileTime time = null;
        for (FileAttribute<?> attr : attrs) {
            if ("basic:lastModifiedTime".equals(attr.name())) {
                if (attr.value() instanceof FileTime) {
                    time = (FileTime) attr.value();
                }
            } else {
                throw new UnsupportedOperationException("不支持的 FileAttribute：" + attr.name());
            }
        }
        return time;
    }

    DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
            throws IOException {
        String key = keyOf(dir);
        if (!exists(key)) {
            throw new NoSuchFileException(dir.toString());
        }
        if (!isDirectory(key)) {
            throw new NotDirectoryException(dir.toString());
        }
        ChuaZipFileSystem fs = this;
        List<Path> snapshot = new ArrayList<>();
        for (String child : children(key)) {
            Path childPath = fromInternal(key.isEmpty() ? child : key + "/" + child);
            if (filter == null || filter.accept(childPath)) {
                snapshot.add(childPath);
            }
        }
        snapshot.sort(java.util.Comparator.comparing(Path::toString));
        return new DirectoryStream<Path>() {
            private boolean streamClosed;

            @Override
            public synchronized Iterator<Path> iterator() {
                if (streamClosed) {
                    throw new ClosedDirectoryStreamException();
                }
                return snapshot.iterator();
            }

            @Override
            public synchronized void close() {
                streamClosed = true;
            }
        };
    }

    void createDirectory(Path dir, FileAttribute<?>[] attrs) throws IOException {
        String key = keyOf(dir);
        if (exists(key)) {
            throw new FileAlreadyExistsException(dir.toString());
        }
        createdDirs.put(key, attributeTime(attrs) == null ? fsTime : attributeTime(attrs));
    }

    void delete(Path path) throws IOException {
        String key = keyOf(path);
        if (key.isEmpty()) {
            throw new FileSystemException(path.toString(), null, "根目录不能删除");
        }
        if (!exists(key)) {
            throw new NoSuchFileException(path.toString());
        }
        if (isDirectory(key)) {
            if (!children(key).isEmpty()) {
                throw new DirectoryNotEmptyException(path.toString());
            }
            if (createdDirs.containsKey(key)) {
                createdDirs.remove(key);
            } else {
                deleted.add(key); // 存量目录条目（含隐式目录）打删除标记
            }
            times.remove(key);
            return;
        }
        if (workingFiles.containsKey(key)) {
            workingFiles.remove(key);
        } else {
            deleted.add(key);
        }
        times.remove(key);
    }

    /**
     * 供写通道 DELETE_ON_CLOSE 使用的删除（不存在时静默）。
     */
    void deleteQuietly(String key) {
        if (!exists(key)) {
            return;
        }
        try {
            delete(fromInternal(key));
        } catch (IOException ignored) {
            // DELETE_ON_CLOSE 尽力而为
        }
    }

    /**
     * 提交（覆盖/新建）一个文件条目。
     */
    void commitFile(String key, byte[] data, FileTime time) {
        ensureOpen();
        deleted.remove(key);
        workingFiles.put(key, data);
        if (time != null) {
            times.put(key, time);
        }
    }

    void setLastModifiedTime(String key, FileTime time) throws IOException {
        if (!exists(key)) {
            throw new NoSuchFileException("/" + key);
        }
        times.put(key, time);
    }

    void checkAccess(Path path, AccessMode[] modes) throws IOException {
        String key = keyOf(path);
        if (!exists(key)) {
            throw new NoSuchFileException(path.toString());
        }
        for (AccessMode mode : modes) {
            if (mode == AccessMode.WRITE && readOnly) {
                throw new AccessDeniedException(path.toString(), null, "文件系统只读打开");
            }
        }
    }

    void checkPath(Path path) throws IOException {
        String key = keyOf(path);
        if (!exists(key)) {
            throw new NoSuchFileException(path.toString());
        }
    }

    void copy(Path source, Path target, CopyOption[] options) throws IOException {
        String sourceKey = keyOf(source);
        String targetKey = keyOf(target);
        if (sourceKey.equals(targetKey)) {
            return;
        }
        boolean replace = false;
        for (CopyOption option : options) {
            if (option == StandardCopyOption.REPLACE_EXISTING) {
                replace = true;
            } else if (option == StandardCopyOption.COPY_ATTRIBUTES || option == LinkOption.NOFOLLOW_LINKS) {
                // 无符号链接；属性按最佳努力带修改时间
            } else {
                throw new UnsupportedOperationException("不支持的 copy 选项：" + option);
            }
        }
        if (!exists(sourceKey)) {
            throw new NoSuchFileException(source.toString());
        }
        if (isDirectory(sourceKey)) {
            // Files.copy 对目录是浅拷贝：只建目标目录，不递归
            if (exists(targetKey) && !replace) {
                throw new FileAlreadyExistsException(target.toString());
            }
            createDirectory(target, new FileAttribute<?>[0]);
            return;
        }
        if (exists(targetKey) && isDirectory(targetKey)) {
            throw new FileSystemException(target.toString(), null, "目标是一个目录");
        }
        if (exists(targetKey) && !replace) {
            throw new FileAlreadyExistsException(target.toString());
        }
        commitFile(targetKey, contentOf(sourceKey), lastModifiedOf(sourceKey));
    }

    void move(Path source, Path target, CopyOption[] options) throws IOException {
        String sourceKey = keyOf(source);
        String targetKey = keyOf(target);
        if (sourceKey.equals(targetKey)) {
            return;
        }
        boolean replace = false;
        for (CopyOption option : options) {
            if (option == StandardCopyOption.REPLACE_EXISTING) {
                replace = true;
            } else if (option == StandardCopyOption.ATOMIC_MOVE) {
                // 同一文件系统内移动天然原子
            } else {
                throw new UnsupportedOperationException("不支持的 move 选项：" + option);
            }
        }
        if (!exists(sourceKey)) {
            throw new NoSuchFileException(source.toString());
        }
        if (exists(targetKey) && !replace) {
            throw new FileAlreadyExistsException(target.toString());
        }
        if (isDirectory(sourceKey)) {
            createDirectory(target, new FileAttribute<?>[0]);
            for (String child : children(sourceKey)) {
                ChuaZipPath sourceChild = fromInternal(sourceKey.isEmpty() ? child : sourceKey + "/" + child);
                ChuaZipPath targetChild = fromInternal(targetKey.isEmpty() ? child : targetKey + "/" + child);
                move(sourceChild, targetChild, new CopyOption[]{StandardCopyOption.REPLACE_EXISTING});
            }
            delete(source);
            return;
        }
        if (exists(targetKey) && isDirectory(targetKey)) {
            throw new FileSystemException(target.toString(), null, "目标是一个目录");
        }
        commitFile(targetKey, contentOf(sourceKey), lastModifiedOf(sourceKey));
        delete(source);
    }

    boolean isSameFile(Path path, Path path2) throws IOException {
        String a = keyOf(path);
        String b = keyOf(path2);
        if (a.equals(b)) {
            return true;
        }
        if (exists(a) && exists(b) && !isDirectory(a) && !isDirectory(b)) {
            return Arrays.equals(contentOf(a), contentOf(b));
        }
        return false;
    }

    ChuaZipFileStore getFileStore() {
        return new ChuaZipFileStore(this);
    }

    <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type) {
        String key = keyOf(path);
        if (type == BasicFileAttributeView.class || type.isAssignableFrom(ChuaBasicFileAttributeView.class)) {
            return type.cast(new ChuaBasicFileAttributeView(this, key));
        }
        return null;
    }

    <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type) {
        if (type != BasicFileAttributes.class && !type.isAssignableFrom(ChuaZipFileAttributes.class)) {
            throw new UnsupportedOperationException("只支持 basic 属性：" + type.getName());
        }
        try {
            return type.cast(readAttributes(keyOf(path)));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> readAttributes(Path path, String attributes) {
        String key = keyOf(path);
        String names = attributes;
        if (names.startsWith("basic:")) {
            names = names.substring("basic:".length());
        }
        if (names.isEmpty() || "*".equals(names)) {
            names = "size,lastModifiedTime,lastAccessTime,creationTime,isDirectory,isRegularFile,"
                    + "isSymbolicLink,isOther,fileKey";
        }
        ChuaZipFileAttributes attrs;
        try {
            attrs = readAttributes(key);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Map<String, Object> result = new HashMap<>();
        for (String name : names.split(",")) {
            switch (name.trim()) {
                case "size":
                    result.put(name.trim(), attrs.size());
                    break;
                case "lastModifiedTime":
                    result.put(name.trim(), attrs.lastModifiedTime());
                    break;
                case "lastAccessTime":
                    result.put(name.trim(), attrs.lastAccessTime());
                    break;
                case "creationTime":
                    result.put(name.trim(), attrs.creationTime());
                    break;
                case "isDirectory":
                    result.put(name.trim(), attrs.isDirectory());
                    break;
                case "isRegularFile":
                    result.put(name.trim(), attrs.isRegularFile());
                    break;
                case "isSymbolicLink":
                    result.put(name.trim(), attrs.isSymbolicLink());
                    break;
                case "isOther":
                    result.put(name.trim(), attrs.isOther());
                    break;
                case "fileKey":
                    result.put(name.trim(), attrs.fileKey());
                    break;
                default:
                    throw new UnsupportedOperationException("不支持的属性：" + name);
            }
        }
        return result;
    }

    void setAttribute(Path path, String attribute, Object value) throws IOException {
        String key = keyOf(path);
        String name = attribute.startsWith("basic:") ? attribute.substring("basic:".length()) : attribute;
        if (!"lastModifiedTime".equals(name)) {
            throw new UnsupportedOperationException("ZIP 文件系统只支持 lastModifiedTime：" + attribute);
        }
        if (!(value instanceof FileTime)) {
            throw new IllegalArgumentException("lastModifiedTime 需要 FileTime：" + value);
        }
        setLastModifiedTime(key, (FileTime) value);
    }

    // ---------------------------------------------------------------------
    // FileSystem 接口
    // ---------------------------------------------------------------------

    @Override
    public FileSystemProvider provider() {
        return provider;
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        IOException failure = null;
        try {
            if (!readOnly) {
                saveArchive();
            }
        } catch (IOException e) {
            failure = e;
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException e) {
                    if (failure == null) {
                        failure = e;
                    }
                }
                reader = null;
            }
            closed = true;
            provider.unregister(archive);
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public boolean isOpen() {
        return !closed;
    }

    @Override
    public boolean isReadOnly() {
        return readOnly;
    }

    @Override
    public String getSeparator() {
        return "/";
    }

    @Override
    public Iterable<Path> getRootDirectories() {
        ensureOpen();
        return Collections.singletonList(getRootPath());
    }

    @Override
    public Iterable<FileStore> getFileStores() {
        ensureOpen();
        return Collections.singletonList(getFileStore());
    }

    @Override
    public Set<String> supportedFileAttributeViews() {
        return Collections.singleton("basic");
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        if (syntaxAndPattern == null || syntaxAndPattern.isEmpty()) {
            throw new IllegalArgumentException("syntaxAndPattern 不能为空");
        }
        ChuaZipFileSystem fs = this;
        if (syntaxAndPattern.startsWith("glob:")) {
            Pattern pattern = Pattern.compile(globToRegex(syntaxAndPattern.substring("glob:".length())));
            return p -> pattern.matcher(((ChuaZipPath) p).internal()).matches();
        }
        if (syntaxAndPattern.startsWith("regex:")) {
            Pattern pattern = Pattern.compile(syntaxAndPattern.substring("regex:".length()));
            return p -> pattern.matcher(((ChuaZipPath) p).internal()).matches();
        }
        throw new UnsupportedOperationException("不支持的 path matcher，只支持 glob:/regex:：" + syntaxAndPattern);
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        return new UserPrincipalLookupService() {
            @Override
            public UserPrincipal lookupPrincipalByName(String name) {
                return new ChuaPrincipal(ChuaZipFileSystem.this, name);
            }

            @Override
            public GroupPrincipal lookupPrincipalByGroupName(String group) {
                return new ChuaGroup(ChuaZipFileSystem.this, group);
            }
        };
    }

    @Override
    public WatchService newWatchService() {
        throw new UnsupportedOperationException("ZIP 文件系统不支持 WatchService");
    }

    /**
     * 归档内路径的 URI（{@code zip:file:///...!/a/b}）。
     */
    URI uriFor(ChuaZipPath path) {
        return URI.create("zip:" + archive.toUri().toString() + "!" + path);
    }

    // ---------------------------------------------------------------------
    // 写回归档
    // ---------------------------------------------------------------------

    /**
     * 把工作区重建写回目标归档（同目录临时文件 + 原子替换）。
     *
     * <p>只处理发生变更的归档：删除打标、新写/覆盖文件、显式创建的空目录、显式改时间。
     * 存量条目按原压缩方法/时间/注释/外部属性尽量保真重写；写后读者随 close 一并关闭。</p>
     */
    private void saveArchive() throws IOException {
        if (!isDirty()) {
            return;
        }
        File target = archive.toFile();
        File parent = target.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("归档父目录不存在：" + archive);
        }
        File temp = File.createTempFile(target.getName() + ".", ".tmp", parent);
        boolean success = false;
        // 保留条目的数据需要一个独立读取器（避免与写临时文件共用同一文件句柄后无法原子替换）
        ZipReader writeSource = null;
        try {
            if (reader != null) {
                writeSource = new ZipReader(target, charset);
            }
            entryBits bits = collectEntryBits(writeSource);
            try (ZipWriter writer = new ZipWriter(temp, charset)) {
                configure(writer);
                for (String dir : bits.dirs) {
                    ZipEntryMeta meta = bits.dirMetas.get(dir);
                    ZipWriter.EntryOptions options = meta == null
                            ? ZipWriter.EntryOptions.defaults()
                            : new ZipWriter.EntryOptions(nonEmpty(meta.comment()), meta.dosTime(),
                                    new byte[0], meta.externalAttributes(), ZipFormat.METHOD_STORE);
                    writer.addDirectory(dir, options);
                }
                for (String file : bits.files) {
                    if (bits.fileData.containsKey(file)) {
                        ZipEntryMeta meta = bits.fileMetas.get(file);
                        FileTime time = bits.fileTimes.get(file);
                        Integer method = meta == null ? null
                                : (meta.actualMethod() == ZipFormat.METHOD_STORE ? ZipFormat.METHOD_STORE : null);
                        // 显式分支避免 javac 对「int : int : null」三元把 null 分支装箱后再次拆箱（NPE）
                        Integer dosTime;
                        if (time != null) {
                            dosTime = millisToDos(time.toMillis());
                        } else if (meta != null) {
                            dosTime = meta.dosTime();
                        } else {
                            dosTime = null;
                        }
                        ZipWriter.EntryOptions options = new ZipWriter.EntryOptions(
                                meta == null ? null : nonEmpty(meta.comment()),
                                dosTime,
                                new byte[0],
                                meta == null ? 0L : meta.externalAttributes(),
                                method);
                        writer.add(bits.fileData.get(file), file, options);
                    }
                }
                writer.finish();
            }
            if (writeSource != null) {
                writeSource.close();
                writeSource = null;
            }
            closeReaderQuietly();
            moveReplace(temp.toPath(), archive);
            success = true;
        } finally {
            if (writeSource != null) {
                try {
                    writeSource.close();
                } catch (IOException ignored) {
                    // 保存失败路径的清理
                }
            }
            if (!success && !temp.delete()) {
                temp.deleteOnExit();
            }
        }
    }

    private void closeReaderQuietly() {
        if (reader != null) {
            try {
                reader.close();
            } catch (IOException ignored) {
                // 替换归档前释放句柄，失败不影响主流程
            }
            reader = null;
        }
    }

    private void configure(ZipWriter writer) {
        writer.level(level);
        if (password != null && !password.isEmpty()) {
            writer.password(password, encryption);
        }
        if (zip64) {
            writer.zip64(true);
        }
        if (splitSize > 0) {
            writer.splitSize(splitSize);
        }
    }

    private boolean isDirty() {
        return !deleted.isEmpty() || !workingFiles.isEmpty() || !createdDirs.isEmpty() || !times.isEmpty();
    }

    /**
     * 收集要写出的条目：文件（含数据/元数据/时间）+ 目录（含隐式父目录），字典序。
     */
    private entryBits collectEntryBits(ZipReader writeSource) throws IOException {
        TreeSet<String> files = new TreeSet<>();
        TreeSet<String> dirs = new TreeSet<>();
        Map<String, ZipEntryMeta> fileMetas = new HashMap<>();
        Map<String, byte[]> fileData = new HashMap<>();
        Map<String, FileTime> fileTimes = new HashMap<>();
        Map<String, ZipEntryMeta> dirMetas = new HashMap<>();

        for (String key : workingFiles.keySet()) {
            if (!deleted.contains(key)) {
                files.add(key);
                fileData.put(key, workingFiles.get(key));
                if (times.containsKey(key)) {
                    fileTimes.put(key, times.get(key));
                }
            }
        }
        for (String key : archiveFiles.keySet()) {
            if (!deleted.contains(key) && !workingFiles.containsKey(key)) {
                files.add(key);
                fileMetas.put(key, archiveFiles.get(key));
            }
        }
        for (String key : createdDirs.keySet()) {
            if (!deleted.contains(key)) {
                dirs.add(key);
                dirMetas.put(key, null);
            }
        }
        for (String key : archiveDirs.keySet()) {
            if (!deleted.contains(key) && !createdDirs.containsKey(key)) {
                dirs.add(key);
                dirMetas.put(key, archiveDirs.get(key));
            }
        }
        // 隐式父目录补齐（目录不以任何文件同名）
        TreeSet<String> allKeys = new TreeSet<>();
        allKeys.addAll(files);
        allKeys.addAll(dirs);
        for (String key : allKeys) {
            addImplicitParents(key, files, dirs);
        }
        dirs.removeAll(files); // 同名时文件优先，避免包内同名冲突
        return new entryBits(files, dirs, fileMetas, fileData, fileTimes, dirMetas);
    }

    private void addImplicitParents(String key, Set<String> files, Set<String> dirs) {
        int slash = key.indexOf('/');
        while (slash > 0) {
            String parent = key.substring(0, slash);
            if (!files.contains(parent) && !dirs.contains(parent)) {
                dirs.add(parent);
            }
            slash = key.indexOf('/', slash + 1);
        }
    }

    private static String nonEmpty(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private record entryBits(TreeSet<String> files, TreeSet<String> dirs,
                             Map<String, ZipEntryMeta> fileMetas, Map<String, byte[]> fileData,
                             Map<String, FileTime> fileTimes, Map<String, ZipEntryMeta> dirMetas) {
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---------------------------------------------------------------------
    // 时间转换
    // ---------------------------------------------------------------------

    /**
     * DOS 时间戳（低 16 位时间 + 高 16 位日期）→ 毫秒；非法 DOS 时间回退 0。
     */
    static long dosTimeToMillis(int dos) {
        int time = dos & 0xFFFF;
        int date = (dos >>> 16) & 0xFFFF;
        int second = (time & 0x1F) * 2;
        int minute = (time >>> 5) & 0x3F;
        int hour = (time >>> 11) & 0x1F;
        int day = date & 0x1F;
        int month = (date >>> 5) & 0x0F;
        int year = 1980 + ((date >>> 9) & 0x7F);
        if (year < 1980 || year > 2107 || month < 1 || month > 12 || day < 1 || day > 31
                || hour > 23 || minute > 59 || second > 59) {
            return 0L;
        }
        return LocalDateTime.of(year, month, day, hour, minute, second)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * 毫秒 → DOS 时间戳（取本地时区）。
     */
    static int millisToDos(long millis) {
        return ZipFormat.dosDateTime(
                LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), ZoneId.systemDefault()));
    }

    /**
     * glob → 正则：{@code **}→{@code .*}、{@code *}→{@code [^/]*}、{@code ?}→{@code [^/]}、
     * {@code {a,b}}→{@code (a|b)}，其余按字面转义。
     */
    private static String globToRegex(String glob) {
        StringBuilder out = new StringBuilder("^");
        int i = 0;
        int length = glob.length();
        while (i < length) {
            char c = glob.charAt(i);
            switch (c) {
                case '*':
                    if (i + 1 < length && glob.charAt(i + 1) == '*') {
                        if (i + 2 < length && glob.charAt(i + 2) == '/') {
                            // **/ = 零或多个目录组分（可命中根级文件），与 jdk.zipfs 语义一致
                            out.append("(?:[^/]*/)*");
                            i += 3;
                        } else {
                            out.append(".*");
                            i++;
                        }
                    } else {
                        out.append("[^/]*");
                        i++;
                    }
                    break;
                case '?':
                    out.append("[^/]");
                    i++;
                    break;
                case '[':
                    int close = glob.indexOf(']', i + 1);
                    if (close < 0) {
                        out.append("\\[");
                        i++;
                    } else {
                        out.append('[').append(glob, i + 1, close).append(']');
                        i = close + 1;
                    }
                    break;
                case '{':
                    int end = glob.indexOf('}', i + 1);
                    if (end < 0) {
                        out.append("\\{");
                        i++;
                    } else {
                        out.append("(?:");
                        String[] alts = glob.substring(i + 1, end).split(",", -1);
                        for (int a = 0; a < alts.length; a++) {
                            if (a > 0) {
                                out.append('|');
                            }
                            out.append(alts[a].replace(".", "\\.").replace("+", "\\+")
                                    .replace("(", "\\(").replace(")", "\\)").replace("^", "\\^")
                                    .replace("$", "\\$"));
                        }
                        out.append(')');
                        i = end + 1;
                    }
                    break;
                case '\\':
                    out.append("\\\\");
                    i++;
                    break;
                default:
                    if (".+^$()|".indexOf(c) >= 0) {
                        out.append('\\');
                    }
                    out.append(c);
                    i++;
                    break;
            }
        }
        return out.append('$').toString();
    }

    /**
     * 只读通道：整个条目解压进内存后的随机访问读。
     */
    static final class ZipReadChannel implements SeekableByteChannel {
        private final byte[] data;
        private int position;
        private boolean open = true;

        ZipReadChannel(byte[] data) {
            this.data = data;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            ensureOpen();
            if (!dst.hasRemaining()) {
                return 0;
            }
            if (position >= data.length) {
                return -1;
            }
            int n = Math.min(dst.remaining(), data.length - position);
            dst.put(data, position, n);
            position += n;
            return n;
        }

        @Override
        public int write(ByteBuffer src) {
            throw new NonWritableChannelException();
        }

        @Override
        public long position() throws IOException {
            ensureOpen();
            return position;
        }

        @Override
        public SeekableByteChannel position(long newPosition) throws IOException {
            ensureOpen();
            if (newPosition < 0) {
                throw new IllegalArgumentException("position 不能为负：" + newPosition);
            }
            position = (int) Math.min(newPosition, Integer.MAX_VALUE);
            return this;
        }

        @Override
        public long size() throws IOException {
            ensureOpen();
            return data.length;
        }

        @Override
        public SeekableByteChannel truncate(long size) {
            throw new NonWritableChannelException();
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
            position = data.length;
        }

        private void ensureOpen() throws IOException {
            if (!open) {
                throw new ClosedChannelException();
            }
        }
    }

    /**
     * 写通道：内存缓冲直到 {@code close()} 提交给文件系统（覆盖/新建）。
     */
    static final class ZipWriteChannel implements SeekableByteChannel {
        private final ChuaZipFileSystem fs;
        private final String key;
        private final boolean deleteOnClose;
        private byte[] data;
        private int size;
        private long position;
        private boolean open = true;

        ZipWriteChannel(ChuaZipFileSystem fs, String key, boolean deleteOnClose, long initialPosition, byte[] seed) {
            this.fs = fs;
            this.key = key;
            this.deleteOnClose = deleteOnClose;
            int seedLength = seed == null ? 0 : seed.length;
            this.data = new byte[Math.max(1024, seedLength * 2)];
            if (seedLength > 0) {
                System.arraycopy(seed, 0, this.data, 0, seedLength);
            }
            this.size = seedLength;
            this.position = initialPosition;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            ensureOpen();
            throw new NonReadableChannelException();
        }

        @Override
        public int write(ByteBuffer src) throws IOException {
            ensureOpen();
            int n = src.remaining();
            if (n == 0) {
                return 0;
            }
            long need = position + n;
            if (need > Integer.MAX_VALUE) {
                throw new IOException("单条目超过 2GB，超出 ZIP 文件系统内存写上限：" + key);
            }
            ensureCapacity((int) need);
            if (position > size) {
                Arrays.fill(data, size, (int) position, (byte) 0);
            }
            src.get(data, (int) position, n);
            position += n;
            if (position > size) {
                size = (int) position;
            }
            return n;
        }

        @Override
        public long position() throws IOException {
            ensureOpen();
            return position;
        }

        @Override
        public SeekableByteChannel position(long newPosition) throws IOException {
            ensureOpen();
            if (newPosition < 0) {
                throw new IllegalArgumentException("position 不能为负：" + newPosition);
            }
            if (newPosition > Integer.MAX_VALUE) {
                throw new IOException("超出 int 容量：" + newPosition);
            }
            position = newPosition;
            return this;
        }

        @Override
        public long size() throws IOException {
            ensureOpen();
            return size;
        }

        @Override
        public SeekableByteChannel truncate(long newSize) throws IOException {
            ensureOpen();
            if (newSize < 0) {
                throw new IllegalArgumentException("truncate 不能为负：" + newSize);
            }
            if (newSize < size) {
                size = (int) newSize;
            }
            if (position > size) {
                position = size;
            }
            return this;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() throws IOException {
            if (!open) {
                return;
            }
            open = false;
            if (deleteOnClose) {
                fs.deleteQuietly(key);
            } else {
                fs.commitFile(key, Arrays.copyOf(data, size), null);
            }
        }

        private void ensureCapacity(int required) {
            if (data.length >= required) {
                return;
            }
            int grown = Math.max(required, data.length * 2);
            if (grown < 0) {
                grown = Integer.MAX_VALUE;
            }
            data = Arrays.copyOf(data, grown);
        }

        private void ensureOpen() throws IOException {
            if (!open) {
                throw new ClosedChannelException();
            }
        }
    }

    /**
     * 只读用户主体（getUserPrincipalLookupService 的占位实现）。
     */
    record ChuaPrincipal(ChuaZipFileSystem fs, String name) implements UserPrincipal {
        @Override
        public String getName() {
            return name;
        }
    }

    /**
     * 只读组主体（getUserPrincipalLookupService 的占位实现）。
     */
    record ChuaGroup(ChuaZipFileSystem fs, String name) implements GroupPrincipal {
        @Override
        public String getName() {
            return name;
        }
    }
}

