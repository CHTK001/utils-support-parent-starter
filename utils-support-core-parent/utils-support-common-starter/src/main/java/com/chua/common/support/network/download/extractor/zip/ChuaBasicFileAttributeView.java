package com.chua.common.support.network.download.extractor.zip;

import java.io.IOException;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

/**
 * ZIP 文件系统条目的 BasicFileAttributeView：读属性、设修改时间。
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ChuaBasicFileAttributeView implements BasicFileAttributeView {

    private final ChuaZipFileSystem fs;
    private final String key;

    ChuaBasicFileAttributeView(ChuaZipFileSystem fs, String key) {
        this.fs = fs;
        this.key = key;
    }

    @Override
    public String name() {
        return "basic";
    }

    @Override
    public BasicFileAttributes readAttributes() throws IOException {
        return fs.readAttributes(key);
    }

    @Override
    public void setTimes(FileTime lastModifiedTime, FileTime lastAccessTime, FileTime createTime)
            throws IOException {
        // ZIP 只有修改时间可写；访问/创建时间无对应字段，忽略
        if (lastModifiedTime != null) {
            fs.setLastModifiedTime(key, lastModifiedTime);
        }
    }
}
