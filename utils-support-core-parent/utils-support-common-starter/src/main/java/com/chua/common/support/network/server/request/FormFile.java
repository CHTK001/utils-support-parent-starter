package com.chua.common.support.network.server.request;


import java.io.IOException;
import java.nio.file.Files;

/**
 * 上传文件描述，包含字段名、文件名、内容类型和文件数据。
 *
 * <p>{@code data} 与 {@code file} 二选一：小文件（低于阈值）携带 {@code data}；超阈值落盘时
 * {@code data} 为 null、{@code file} 指向临时文件，{@link #getData()} 按需懒加载。两类形态
 * 对调用方透明（{@code getData()/getSize()} 都可用），4 参构造器与旧版完全兼容。</p>
 *
 * @author CH
 * @since 2026/07/17
 */
public record FormFile(String fieldName, String fileName, String contentType, byte[] data, java.io.File file) {

    /**
     * 创建 FormFile 实例
     * @param fieldName fieldName
     * @param data data
     * @param fileName 文件名称，不允许为 null
     * @param contentType 内容类型，不允许为 null
     */
    public FormFile(String fieldName, String fileName, String contentType, byte[] data) {
        this(fieldName, fileName, contentType, data, null);
    }

    /**
     * 获取FieldName
     * @return 返回值
    */
    public String getFieldName() {
        return fieldName;
    }
    /**
     * 获取FileName
     * @return 返回值
    */
    public String getFileName() {
        return fileName;
    }
    /**
     * 获取ContentType
     * @return 返回值
    */
    public String getContentType() {
        return contentType;
    }
    /**
     * 获取Data
     *
     * <p>落盘形态（{@code data == null}）下懒加载：每次调用都从 {@link #file()} 读盘，
     * 不缓存。调用方应只读一次。</p>
     *
     * @return 文件内容字节数组
    */
    public byte[] getData() {
        if (data != null) {
            return data;
        }
        java.io.File f = file;
        if (f != null && f.isFile()) {
            try {
                return Files.readAllBytes(f.toPath());
            } catch (IOException e) {
                // 落盘文件被清理/读取失败：按空内容处理，不使整条请求失败
                return new byte[0];
            }
        }
        return new byte[0];
    }
    /**
     * 获取获取大小
     * @return 返回值
    */
    public long getSize() {
        if (data != null) {
            return data.length;
        }
        java.io.File f = file;
        return f != null && f.isFile() ? f.length() : 0;
    }
}
