package com.chua.common.support.network.download.extractor.zip;

import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

/**
 * ZIP 文件系统条目的 {@link BasicFileAttributes}（size/类型/时间）。
 *
 * <p>ZIP 只有修改时间（DOS 字段），{@code lastAccessTime}/{@code creationTime} 与修改时间一致；
 * {@code isRegularFile}/{@code isDirectory} 按条目是文件还是目录判定；无符号链接、无 fileKey。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ChuaZipFileAttributes implements BasicFileAttributes {

    private final long size;
    private final FileTime lastModifiedTime;
    private final boolean directory;

    ChuaZipFileAttributes(boolean directory, long size, FileTime lastModifiedTime) {
        this.directory = directory;
        this.size = size;
        this.lastModifiedTime = lastModifiedTime;
    }

    @Override
    public FileTime lastModifiedTime() {
        return lastModifiedTime;
    }

    @Override
    public FileTime lastAccessTime() {
        return lastModifiedTime;
    }

    @Override
    public FileTime creationTime() {
        return lastModifiedTime;
    }

    @Override
    public boolean isRegularFile() {
        return !directory;
    }

    @Override
    public boolean isDirectory() {
        return directory;
    }

    @Override
    public boolean isSymbolicLink() {
        return false;
    }

    @Override
    public boolean isOther() {
        return false;
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    public Object fileKey() {
        return null;
    }

    @Override
    public String toString() {
        return (directory ? "dir " : "file ") + size + " bytes @ " + lastModifiedTime;
    }
}
