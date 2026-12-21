package com.chua.common.support.network.download.extractor.zip;

import java.io.IOException;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileStoreAttributeView;

/**
 * ZIP 文件系统的 {@link java.nio.file.FileStore}（只读归档，占用=当前归档逻辑流长度）。
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ChuaZipFileStore extends java.nio.file.FileStore {

    private final ChuaZipFileSystem fs;

    ChuaZipFileStore(ChuaZipFileSystem fs) {
        this.fs = fs;
    }

    @Override
    public String name() {
        return fs.archive().toString();
    }

    @Override
    public String type() {
        return "zipfs";
    }

    @Override
    public boolean isReadOnly() {
        return false; // ZIP 文件系统在 close 时可写回，是否只读由打开时的 readonly 参数决定
    }

    /**
     * 归档逻辑流总长度（未写回前不反映工作区增量）。
     */
    @Override
    public long getTotalSpace() {
        return fs.archiveLogicalSize();
    }

    @Override
    public long getUsableSpace() {
        return 0L;
    }

    @Override
    public long getUnallocatedSpace() {
        return 0L;
    }

    @Override
    public boolean supportsFileAttributeView(Class<? extends FileAttributeView> type) {
        return type == BasicFileAttributeView.class;
    }

    @Override
    public boolean supportsFileAttributeView(String name) {
        return "basic".equals(name);
    }

    @Override
    public <V extends FileStoreAttributeView> V getFileStoreAttributeView(Class<V> type) {
        return null;
    }

    @Override
    public Object getAttribute(String attribute) throws IOException {
        if ("basic:size".equals(attribute) || "size".equals(attribute)) {
            return getTotalSpace();
        }
        throw new UnsupportedOperationException("不支持的文件存储属性：" + attribute);
    }
}
