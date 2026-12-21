package com.chua.common.support.network.download.extractor.zip;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * ZIP 文件系统的 {@link Path}（与 {@code jdk.nio.zipfs.ZipPath} 同款：绝对路径、以 '/' 分隔）。
 *
 * <p>内部用规范化的相对字符串表示（根为 {@code ""}，{@code toString()} 返回 {@code "/" + 内部串}），
 * 拒绝相对路径与 {@code ..} 逃逸段——归档内路径必须是规范化的绝对路径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ChuaZipPath implements Path {

    private final ChuaZipFileSystem fs;
    /**
     * 规范化内部路径：根为空串，普通路径如 {@code "a/b"}（无首尾斜杠、无 . 与 .. 段）。
     */
    private final String internal;
    /** 是否绝对路径（由 getPath/getParent/getRoot 产生）；getName/getFileName 产出的名字段相对。 */
    private final boolean absolute;

    ChuaZipPath(ChuaZipFileSystem fs, String internal) {
        this(fs, internal, true);
    }

    ChuaZipPath(ChuaZipFileSystem fs, String internal, boolean absolute) {
        this.fs = Objects.requireNonNull(fs, "fs");
        this.internal = internal;
        this.absolute = absolute;
    }

    @Override
    public ChuaZipFileSystem getFileSystem() {
        return fs;
    }

    @Override
    public boolean isAbsolute() {
        return absolute;
    }

    @Override
    public Path getRoot() {
        if (!absolute) {
            return null; // 相对名字段无根，与 jdk.zipfs 一致
        }
        return fs.getRootPath();
    }

    @Override
    public Path getFileName() {
        if (isRoot()) {
            return null;
        }
        int slash = internal.lastIndexOf('/');
        return fs.fromInternal(slash < 0 ? internal : internal.substring(slash + 1), false);
    }

    @Override
    public Path getParent() {
        if (!absolute || isRoot()) {
            return null;
        }
        int slash = internal.lastIndexOf('/');
        return fs.fromInternal(slash < 0 ? "" : internal.substring(0, slash));
    }

    @Override
    public int getNameCount() {
        if (isRoot()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < internal.length(); i++) {
            if (internal.charAt(i) == '/') {
                count++;
            }
        }
        return count;
    }

    @Override
    public Path getName(int index) {
        int count = getNameCount();
        if (index < 0 || index >= count) {
            throw new IllegalArgumentException("index out of range: " + index);
        }
        int start = 0;
        int found = 0;
        for (int i = 0; i <= internal.length(); i++) {
            if (i == internal.length() || internal.charAt(i) == '/') {
                if (found == index) {
                    return fs.fromInternal(internal.substring(start, i), false);
                }
                found++;
                start = i + 1;
            }
        }
        throw new AssertionError();
    }

    @Override
    public Path subpath(int beginIndex, int endIndex) {
        int count = getNameCount();
        if (beginIndex < 0 || beginIndex >= count || endIndex <= beginIndex || endIndex > count) {
            throw new IllegalArgumentException("subpath range: [" + beginIndex + ", " + endIndex + ")");
        }
        StringBuilder builder = new StringBuilder();
        for (int i = beginIndex; i < endIndex; i++) {
            if (i > beginIndex) {
                builder.append('/');
            }
            builder.append(((ChuaZipPath) getName(i)).internal());
        }
        return fs.fromInternal(builder.toString(), false);
    }

    @Override
    public boolean startsWith(Path other) {
        if (other == null || other.getFileSystem() != fs || !(other instanceof ChuaZipPath)) {
            return false;
        }
        return startsWith((ChuaZipPath) other);
    }

    private boolean startsWith(ChuaZipPath other) {
        String prefix = other.internal;
        if (prefix.isEmpty()) {
            return true; // 根是任何路径的前缀
        }
        return internal.equals(prefix) || internal.startsWith(prefix + "/");
    }

    @Override
    public boolean startsWith(String other) {
        return startsWith(fs.getPath(other));
    }

    @Override
    public boolean endsWith(Path other) {
        if (other == null || other.getFileSystem() != fs || !(other instanceof ChuaZipPath)) {
            return false;
        }
        return endsWithInternal(((ChuaZipPath) other).internal);
    }

    private boolean endsWithInternal(String suffix) {
        if (suffix.isEmpty()) {
            return false; // 非根路径不以根结尾
        }
        return internal.equals(suffix) || internal.endsWith("/" + suffix);
    }

    @Override
    public boolean endsWith(String other) {
        return endsWith(fs.getPath(other));
    }

    @Override
    public Path normalize() {
        return this; // 内部路径总是规范化的
    }

    @Override
    public Path resolve(Path other) {
        if (other == null) {
            return this;
        }
        if (!(other instanceof ChuaZipPath) || ((ChuaZipPath) other).getFileSystem() != fs) {
            throw new IllegalArgumentException("不同文件系统的路径不能 resolve：" + other);
        }
        if (((ChuaZipPath) other).isAbsolute()) {
            return other; // 目标已是绝对路径，直接返回
        }
        return resolveInternal(((ChuaZipPath) other).internal);
    }

    private Path resolveInternal(String otherInternal) {
        if (otherInternal == null || otherInternal.isEmpty()) {
            return this;
        }
        if (internal.isEmpty()) {
            return fs.fromInternal(otherInternal, absolute);
        }
        return fs.fromInternal(internal + "/" + otherInternal, absolute);
    }

    @Override
    public Path resolve(String other) {
        if (other == null || other.isEmpty()) {
            return this;
        }
        if (other.startsWith("/")) {
            return fs.getPath(other); // 绝对串直接规范化
        }
        return resolveInternal(other.replace('\\', '/'));
    }

    @Override
    public Path resolveSibling(Path other) {
        Objects.requireNonNull(other, "other");
        Path parent = getParent();
        return parent == null ? other : parent.resolve(other);
    }

    @Override
    public Path resolveSibling(String other) {
        return resolveSibling(fs.getPath(other));
    }

    @Override
    public Path relativize(Path other) {
        if (other == null || !(other instanceof ChuaZipPath) || other.getFileSystem() != fs) {
            throw new IllegalArgumentException("不同文件系统的路径不能 relativize：" + other);
        }
        String target = ((ChuaZipPath) other).internal;
        if (internal.isEmpty()) {
            return fs.fromInternal(target);
        }
        String[] sourceSegments = internal.split("/");
        String[] targetSegments = target.isEmpty() ? new String[0] : target.split("/");
        int common = 0;
        while (common < sourceSegments.length && common < targetSegments.length
                && sourceSegments[common].equals(targetSegments[common])) {
            common++;
        }
        StringBuilder builder = new StringBuilder();
        for (int i = common; i < sourceSegments.length; i++) {
            if (builder.length() > 0) {
                builder.append('/');
            }
            builder.append("..");
        }
        for (int i = common; i < targetSegments.length; i++) {
            if (builder.length() > 0) {
                builder.append('/');
            }
            builder.append(targetSegments[i]);
        }
        return fs.fromInternal(builder.toString(), false);
    }

    @Override
    public URI toUri() {
        return fs.uriFor(this);
    }

    @Override
    public Path toAbsolutePath() {
        return absolute ? this : fs.fromInternal(internal);
    }

    @Override
    public Path toRealPath(LinkOption... options) throws IOException {
        fs.checkPath(this); // 不存在则抛 NoSuchFileException
        return this;
    }

    @Override
    public File toFile() {
        throw new UnsupportedOperationException("ZIP 文件系统不支持 toFile");
    }

    @Override
    public WatchKey register(WatchService watcher, WatchEvent.Kind<?>... events) {
        throw new UnsupportedOperationException("ZIP 文件系统不支持 WatchService");
    }

    @Override
    public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
        throw new UnsupportedOperationException("ZIP 文件系统不支持 WatchService");
    }

    @Override
    public Iterator<Path> iterator() {
        List<Path> names = new ArrayList<>();
        for (int i = 0; i < getNameCount(); i++) {
            names.add(getName(i));
        }
        return names.iterator();
    }

    @Override
    public int compareTo(Path other) {
        if (other == null || !(other instanceof ChuaZipPath)) {
            throw new ClassCastException("无法比较的路径：" + other);
        }
        return internal.compareTo(((ChuaZipPath) other).internal);
    }

    /**
     * 是否为根目录。
     */
    boolean isRoot() {
        return internal.isEmpty();
    }

    /**
     * 内部规范化字符串。
     */
    String internal() {
        return internal;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ChuaZipPath
                && fs == ((ChuaZipPath) other).fs
                && internal.equals(((ChuaZipPath) other).internal);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(new Object[]{fs, internal});
    }

    @Override
    public String toString() {
        return absolute ? "/" + internal : internal;
    }
}
