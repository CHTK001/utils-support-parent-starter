package com.chua.multipart.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.MultipartParser;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import org.apache.commons.fileupload2.core.DiskFileItem;
import org.apache.commons.fileupload2.core.DiskFileItemFactory;
import org.apache.commons.fileupload2.core.FileItemInput;
import org.apache.commons.fileupload2.core.FileItemInputIterator;
import org.apache.commons.fileupload2.core.RequestContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.fileupload2.jakarta.JakartaServletFileUpload;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 基于 Apache Commons 文件upload2 的 multipart/form-数据 解析器。
 *
 * @author CH
 * @since 2026/07/17
 */
@Spi("fileupload")
@SpiDescribe("Apache Commons FileUpload2 解析器")
@Slf4j
public class ApacheMultipartParser implements MultipartParser {

    /**
     * S4 落盘阈值：单文件部分累计超过该字节数即写临时文件（默认 1 MiB，
     * {@code -Dplugin.multipart.spill-threshold} 覆盖，单位字节）。
     */
    private static final long SPILL_THRESHOLD =
            Long.getLong("plugin.multipart.spill-threshold", 1024L * 1024L);

    /**
     * 支持
    */
    @Override
    public boolean support(String contentType) {
        return contentType != null && startsWithIgnoreCase(contentType, "multipart/form-data");
    }

    /**
     * ASCII 大小写不敏感前缀判定（零分配；与 {@code s.toLowerCase().startsWith(prefix)} 等价，prefix 须为小写 ASCII）。
     */
    private static boolean startsWithIgnoreCase(String s, String prefixLower) {
        if (s == null || prefixLower == null || prefixLower.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < prefixLower.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if (c != prefixLower.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析
    */
    @Override
    public List<FormFile> parse(byte[] body, String contentType) {
        if (body == null || body.length == 0 || contentType == null) {
            return List.of();
        }
        // S4：统一走流式解析（超阈值落盘）；byte[] 包装成流即可获得同样的不整块缓冲收益
        return parse(new java.io.ByteArrayInputStream(body), contentType);
    }

    /**
     * 流式解析（S4）：从 {@code InputStream} 增量读，超阈值（默认 1 MiB，可用
     * {@code -Dplugin.multipart.spill-threshold} 覆盖）的文件部分直接落临时文件，
     * 返回的 {@link FormFile} 携带磁盘路径、{@code data} 为 null（getData() 懒加载）；
     * 小文件仍驻内存。
     *
     * @param in          请求体流，不允许为 null
     * @param contentType 内容类型，不允许为 null
     * @return 文件列表，无文件或解析失败时为空列表
     */
    @Override
    public List<FormFile> parse(java.io.InputStream in, String contentType) {
        if (in == null || contentType == null) {
            return List.of();
        }
        List<FormFile> files = Wraps.list();
        try {
            DiskFileItemFactory factory = DiskFileItemFactory.builder()
                    .setPath(new java.io.File(System.getProperty("java.io.tmpdir")).toPath())
                    .setCharset(StandardCharsets.UTF_8)
                    .get();
            JakartaServletFileUpload<DiskFileItem, DiskFileItemFactory> upload =
                    new JakartaServletFileUpload<>(factory);
            RequestContext ctx = new RequestContext() {
                /**
                 * 获取内容类型
                */
                @Override
                public String getContentType() {
                    return contentType;
                }
                /**
                 * 获取character编码
                */
                @Override
                public String getCharacterEncoding() {
                    return StandardCharsets.UTF_8.name();
                }
                /**
                 * 获取内容获取长度（流式未知，返回 -1）
                */
                @Override
                public long getContentLength() {
                    return -1L;
                }
                /**
                 * 获取输入流
                */
                @Override
                public InputStream getInputStream() {
                    return in;
                }
            };
            FileItemInputIterator iter = upload.getItemIterator(ctx);
            while (iter.hasNext()) {
                FileItemInput item = iter.next();
                if (item.isFormField()) {
                    continue;
                }
                String fieldName = item.getFieldName();
                String fileName = item.getName();
                String fileContentType = item.getContentType();
                FormFile formFile;
                try (InputStream part = item.getInputStream()) {
                    formFile = spillOrBuffer(part, fieldName, fileName, fileContentType);
                }
                files.add(formFile);
            }
        } catch (IOException e) {
            // 解析失败返回已解析的部分结果，异常必须留痕，避免上传静默丢失
            log.warn("multipart 流式文件解析失败, contentType={}, 已解析 {} 个文件", contentType, files.size(), e);
        }
        return files;
    }

    /**
     * 单文件部分：先驻内存，累计超过阈值则转入临时文件，返回文件携带磁盘路径的 {@link FormFile}。
     *
     * @param part         该部分的内容流，不允许为 null
     * @param fieldName    字段名
     * @param fileName     文件名
     * @param contentType  内容类型
     * @return 文件描述；小文件 {@code data} 非 null，大文件 {@code data} 为 null 且 {@code file} 指向临时文件
     * @throws IOException 读流/落盘失败
     */
    private FormFile spillOrBuffer(InputStream part, String fieldName, String fileName, String contentType)
            throws IOException {
        java.io.ByteArrayOutputStream mem = new java.io.ByteArrayOutputStream(8192);
        java.io.File temp = null;
        java.io.OutputStream tempOut = null;
        byte[] buf = new byte[8192];
        int n;
        long size = 0;
        try {
            while ((n = part.read(buf)) != -1) {
                if (n == 0) {
                    continue;
                }
                size += n;
                if (temp != null) {
                    tempOut.write(buf, 0, n);
                } else if (size > SPILL_THRESHOLD) {
                    // 阈值触发：把已累计的部分挪进临时文件，随后继续直接写文件（不再进内存）
                    temp = java.io.File.createTempFile("chua-upload-", ".tmp", spillDir());
                    temp.deleteOnExit();
                    tempOut = new java.io.BufferedOutputStream(new java.io.FileOutputStream(temp));
                    mem.writeTo(tempOut);
                    mem.reset();
                    tempOut.write(buf, 0, n);
                } else {
                    mem.write(buf, 0, n);
                }
            }
        } finally {
            if (tempOut != null) {
                try {
                    tempOut.close();
                } catch (IOException ignored) {
                    // 落盘收尾失败不影响已读内容判定
                }
            }
        }
        if (temp != null) {
            return new FormFile(fieldName, fileName, contentType, null, temp);
        }
        return new FormFile(fieldName, fileName, contentType, mem.toByteArray(), null);
    }

    /**
     * 落盘目录（默认 {@code java.io.tmpdir}，可用 {@code -Dplugin.multipart.spill-dir} 覆盖）。
     *
     * @return 目录，保证存在
     */
    private static java.io.File spillDir() {
        String custom = System.getProperty("plugin.multipart.spill-dir");
        java.io.File dir = custom == null || custom.isBlank()
                ? new java.io.File(System.getProperty("java.io.tmpdir"))
                : new java.io.File(custom);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * 解析form字段
    */
    @Override
    public Map<String, String> parseFormFields(byte[] body, String contentType) {
        if (body == null || body.length == 0 || contentType == null) {
            return Map.of();
        }
        Map<String, String> fields = Wraps.linkedMap();
        try {
            DiskFileItemFactory factory = DiskFileItemFactory.builder()
                    .setPath(new java.io.File(System.getProperty("java.io.tmpdir")).toPath())
                    .setCharset(StandardCharsets.UTF_8)
                    .get();
            JakartaServletFileUpload<DiskFileItem, DiskFileItemFactory> upload =
                    new JakartaServletFileUpload<>(factory);
            RequestContext ctx = new RequestContext() {
                /**
                 * 获取内容类型
                */
                @Override
                public String getContentType() {
                    return contentType;
                }
                /**
                 * 获取character编码
                */
                @Override
                public String getCharacterEncoding() {
                    return StandardCharsets.UTF_8.name();
                }
                /**
                 * 获取内容获取长度
                */
                @Override
                public long getContentLength() {
                    return body.length;
                }
                /**
                 * 获取输入流
                */
                @Override
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(body);
                }
            };
            FileItemInputIterator iter = upload.getItemIterator(ctx);
            while (iter.hasNext()) {
                FileItemInput item = iter.next();
                if (!item.isFormField()) {
                    continue;
                }
                fields.put(item.getFieldName(),
                        new String(readAllBytes(item.getInputStream()), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            // 解析失败返回已解析的部分字段，异常必须留痕，避免表单静默丢失
            log.warn("multipart 表单字段解析失败, contentType={}, 已解析 {} 个字段", contentType, fields.size(), e);
        }
        return fields;
    }

    /**
     * 读取全部bytes
     * @param in 入
     * @return 读取全部bytes的结果
     * @throws IOException 异常
    */
    private byte[] readAllBytes(InputStream in) throws IOException {
        // 读取失败时也必须关闭底层流，避免文件项句柄泄漏
        try (InputStream source = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = source.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
