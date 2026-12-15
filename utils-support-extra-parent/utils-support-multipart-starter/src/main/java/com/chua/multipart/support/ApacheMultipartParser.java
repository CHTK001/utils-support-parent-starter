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
                if (item.isFormField()) {
                    continue;
                }
                String fieldName = item.getFieldName();
                String fileName = item.getName();
                String fileContentType = item.getContentType();
                byte[] data = readAllBytes(item.getInputStream());
                files.add(new FormFile(fieldName, fileName, fileContentType, data));
            }
        } catch (IOException e) {
            // 解析失败返回已解析的部分结果，异常必须留痕，避免上传静默丢失
            log.warn("multipart 文件解析失败, contentType={}, 已解析 {} 个文件", contentType, files.size(), e);
        }
        return files;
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
