package com.chua.multipart.support;

import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.MultipartParser;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;
import com.chua.common.support.spi.annotations.SpiDescribe;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 纯 JDK 实现的 multipart/form-data 解析器。
 *
 * <p>不依赖任何第三方解析库，按字节定位 boundary，文件内容原样保留；普通表单字段与文件名
 * 统一按 UTF-8 解码，全过程不写临时文件。兼容 {@code filename*}（RFC 5987）与
 * {@code Content-Transfer-Encoding} 的 {@code base64} / {@code quoted-printable} 编码。
 * 该实现是 {@link MultipartParser} 的默认实现（{@link SpiDefault}），SPI 名称为
 * {@code jdk}。</p>
 *
 * @author CH
 * @since 2026/11/30
 */
@Spi("jdk")
@SpiDefault
@SpiDescribe("纯 JDK multipart/form-data 解析器")
public class JdkMultipartParser implements MultipartParser {

    /**
     * multipart/form-data 类型
     */
    private static final String MULTIPART_FORM_DATA = "multipart/form-data";
    /**
     * boundary 参数名
     */
    private static final String PARAM_BOUNDARY = "boundary";
    /**
     * name 参数名
     */
    private static final String PARAM_NAME = "name";
    /**
     * filename 参数名
     */
    private static final String PARAM_FILENAME = "filename";
    /**
     * RFC 5987 扩展 filename 参数名
     */
    private static final String PARAM_FILENAME_STAR = "filename*";
    /**
     * Content-Disposition 头名
     */
    private static final String HEADER_CONTENT_DISPOSITION = "content-disposition";
    /**
     * Content-Type 头名
     */
    private static final String HEADER_CONTENT_TYPE = "content-type";
    /**
     * Content-Transfer-Encoding 头名
     */
    private static final String HEADER_CONTENT_TRANSFER_ENCODING = "content-transfer-encoding";
    /**
     * base64 传输编码
     */
    private static final String TRANSFER_ENCODING_BASE64 = "base64";
    /**
     * quoted-printable 传输编码
     */
    private static final String TRANSFER_ENCODING_QUOTED_PRINTABLE = "quoted-printable";
    /**
     * CRLF
     */
    private static final byte[] CRLF = {'\r', '\n'};
    /**
     * LF
     */
    private static final byte[] LF = {'\n'};
    /**
     * 头部结束标记
     */
    private static final byte[] HEADER_END = {'\r', '\n', '\r', '\n'};
    /**
     * 仅 LF 的头部结束标记
     */
    private static final byte[] LF_HEADER_END = {'\n', '\n'};
    /**
     * 结束分隔符
     */
    private static final byte[] CLOSE_DELIMITER = {'-', '-'};
    /**
     * 头部行分隔
     */
    private static final String LINE_BREAK = "\r\n";

    /**
     * 判断是否支持指定内容类型。
     *
     * @param contentType 内容类型
     * @return 是否支持
     */
    @Override
    public boolean support(String contentType) {
        return isMultipart(contentType);
    }

    /**
     * 解析上传文件部分。
     *
     * @param body        请求体
     * @param contentType 内容类型
     * @return 文件列表，无文件或解析失败时为空列表
     */
    @Override
    public List<FormFile> parse(byte[] body, String contentType) {
        List<Part> parts = parseParts(body, contentType);
        if (parts.isEmpty()) {
            return List.of();
        }
        List<FormFile> files = new ArrayList<>(parts.size());
        for (Part part : parts) {
            if (part.fileName() == null) {
                continue;
            }
            files.add(new FormFile(part.name(), part.fileName(), part.contentType(), part.data()));
        }
        return files;
    }

    /**
     * 解析普通表单字段。
     *
     * @param body        请求体
     * @param contentType 内容类型
     * @return 字段名到值的映射，无字段或解析失败时为空映射
     */
    @Override
    public Map<String, String> parseFormFields(byte[] body, String contentType) {
        List<Part> parts = parseParts(body, contentType);
        if (parts.isEmpty()) {
            return Map.of();
        }
        Map<String, String> fields = new LinkedHashMap<>();
        for (Part part : parts) {
            if (part.fileName() != null || part.name() == null) {
                continue;
            }
            fields.put(part.name(), new String(part.data(), StandardCharsets.UTF_8));
        }
        return fields;
    }

    /**
     * 解析请求体中的全部 part。
     *
     * @param body        请求体
     * @param contentType 内容类型
     * @return part 列表
     */
    private static List<Part> parseParts(byte[] body, String contentType) {
        if (body == null || body.length == 0 || !isMultipart(contentType)) {
            return List.of();
        }
        String boundary = boundaryOf(contentType);
        if (boundary == null) {
            return List.of();
        }
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        int position = findFirstDelimiter(body, delimiter);
        if (position < 0) {
            return List.of();
        }
        position += delimiter.length;
        int lineBreakLength = detectLineBreakLength(body, position);
        if (lineBreakLength == 0) {
            return List.of();
        }
        byte[] nextDelimiter = concat(lineBreakLength == CRLF.length ? CRLF : LF, delimiter);
        List<Part> parts = new ArrayList<>();
        while (position < body.length) {
            if (startsWith(body, position, CLOSE_DELIMITER)) {
                break;
            }
            position = skipTransportPadding(body, position);
            if (lineBreakLength == CRLF.length && startsWith(body, position, CRLF)) {
                position += CRLF.length;
            } else if (lineBreakLength == LF.length && position < body.length && body[position] == '\n') {
                position++;
            } else {
                break;
            }
            int boundaryStart = findBoundary(body, position, nextDelimiter);
            if (boundaryStart < 0) {
                break;
            }
            Part part = parsePart(body, position, boundaryStart);
            if (part != null) {
                parts.add(part);
            }
            position = boundaryStart + nextDelimiter.length;
        }
        return parts;
    }

    /**
     * 解析单个 part。
     *
     * @param body  请求体
     * @param start part 起始位置
     * @param end   part 结束位置
     * @return part，头部不完整时返回 null
     */
    private static Part parsePart(byte[] body, int start, int end) {
        int headerEnd = indexOf(body, HEADER_END, start);
        int separatorLength = HEADER_END.length;
        if (headerEnd < 0 || headerEnd + separatorLength > end) {
            headerEnd = indexOf(body, LF_HEADER_END, start);
            separatorLength = LF_HEADER_END.length;
        }
        if (headerEnd < 0 || headerEnd + separatorLength > end) {
            return null;
        }
        Map<String, String> headers =
                parseHeaders(new String(body, start, headerEnd - start, StandardCharsets.UTF_8));
        String disposition = headers.get(HEADER_CONTENT_DISPOSITION);
        if (disposition == null) {
            return null;
        }
        Map<String, String> parameters = parseParameters(disposition);
        String name = parameters.get(PARAM_NAME);
        if (name == null || name.isEmpty()) {
            return null;
        }
        String fileName = parameters.get(PARAM_FILENAME_STAR);
        if (fileName != null) {
            fileName = decodeRfc5987(fileName);
        } else {
            fileName = parameters.get(PARAM_FILENAME);
        }
        if (fileName != null) {
            fileName = stripPath(fileName);
        }
        byte[] data = Arrays.copyOfRange(body, headerEnd + separatorLength, end);
        data = decodeTransferEncoding(data, headers.get(HEADER_CONTENT_TRANSFER_ENCODING));
        return new Part(name, fileName, headers.get(HEADER_CONTENT_TYPE), data);
    }

    /**
     * 解析 part 头部。
     *
     * @param headerBlock 头部文本
     * @return 头名到值的映射，头名小写
     */
    private static Map<String, String> parseHeaders(String headerBlock) {
        Map<String, String> headers = new LinkedHashMap<>();
        String name = null;
        StringBuilder value = new StringBuilder();
        for (String line : headerBlock.split("\\r?\\n", -1)) {
            if (!line.isEmpty() && (line.charAt(0) == ' ' || line.charAt(0) == '\t') && name != null) {
                value.append(' ').append(line.trim());
                continue;
            }
            if (name != null) {
                headers.putIfAbsent(name, value.toString());
                name = null;
                value.setLength(0);
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            value.append(line.substring(colon + 1).trim());
        }
        if (name != null) {
            headers.putIfAbsent(name, value.toString());
        }
        return headers;
    }

    /**
     * 解析头部参数。
     *
     * @param header 头部文本
     * @return 参数名到值的映射，参数名小写
     */
    private static Map<String, String> parseParameters(String header) {
        Map<String, String> parameters = new LinkedHashMap<>();
        if (header == null) {
            return parameters;
        }
        int index = header.indexOf(';');
        if (index < 0) {
            return parameters;
        }
        index++;
        int length = header.length();
        while (index < length) {
            while (index < length
                    && (header.charAt(index) == ';' || Character.isWhitespace(header.charAt(index)))) {
                index++;
            }
            int keyStart = index;
            while (index < length && header.charAt(index) != '=' && header.charAt(index) != ';') {
                index++;
            }
            String key = header.substring(keyStart, index).trim().toLowerCase(Locale.ROOT);
            if (index >= length || header.charAt(index) == ';') {
                continue;
            }
            index++;
            while (index < length && Character.isWhitespace(header.charAt(index))) {
                index++;
            }
            String parameterValue;
            if (index < length && header.charAt(index) == '"') {
                index++;
                StringBuilder builder = new StringBuilder();
                boolean closed = false;
                while (index < length) {
                    char ch = header.charAt(index++);
                    if (ch == '\\' && index < length) {
                        char next = header.charAt(index);
                        if (next == '"' || next == '\\') {
                            builder.append(next);
                            index++;
                        } else {
                            builder.append(ch);
                        }
                    } else if (ch == '"') {
                        closed = true;
                        break;
                    } else {
                        builder.append(ch);
                    }
                }
                if (!closed && builder.length() > 0 && builder.charAt(builder.length() - 1) == '"') {
                    builder.setLength(builder.length() - 1);
                }
                parameterValue = builder.toString();
            } else {
                int valueStart = index;
                while (index < length && header.charAt(index) != ';') {
                    index++;
                }
                parameterValue = header.substring(valueStart, index).trim();
            }
            if (!key.isEmpty()) {
                parameters.put(key, parameterValue);
            }
        }
        return parameters;
    }

    /**
     * 判断是否为 multipart/form-data。
     *
     * @param contentType 内容类型
     * @return 是否匹配
     */
    private static boolean isMultipart(String contentType) {
        if (contentType == null) {
            return false;
        }
        int separator = contentType.indexOf(';');
        String type = separator < 0 ? contentType : contentType.substring(0, separator);
        return MULTIPART_FORM_DATA.equalsIgnoreCase(type.trim());
    }

    /**
     * 提取 boundary 参数。
     *
     * @param contentType 内容类型
     * @return boundary，缺失时返回 null
     */
    private static String boundaryOf(String contentType) {
        String boundary = parseParameters(contentType).get(PARAM_BOUNDARY);
        if (boundary == null) {
            return null;
        }
        boundary = boundary.trim();
        return boundary.isEmpty() ? null : boundary;
    }

    /**
     * 解码 RFC 5987 参数值。
     *
     * @param value 形如 {@code UTF-8''%E6%96%87.txt} 的参数值
     * @return 解码后的值
     */
    private static String decodeRfc5987(String value) {
        int firstQuote = value.indexOf('\'');
        int secondQuote = firstQuote < 0 ? -1 : value.indexOf('\'', firstQuote + 1);
        if (firstQuote <= 0 || secondQuote < 0) {
            return value;
        }
        Charset charset;
        try {
            charset = Charset.forName(value.substring(0, firstQuote));
        } catch (RuntimeException e) {
            charset = StandardCharsets.UTF_8;
        }
        String encoded = value.substring(secondQuote + 1);
        ByteArrayOutputStream output = new ByteArrayOutputStream(encoded.length());
        for (int index = 0; index < encoded.length(); index++) {
            char ch = encoded.charAt(index);
            if (ch == '%' && index + 2 < encoded.length()) {
                int high = Character.digit(encoded.charAt(index + 1), 16);
                int low = Character.digit(encoded.charAt(index + 2), 16);
                if (high >= 0 && low >= 0) {
                    output.write((high << 4) + low);
                    index += 2;
                    continue;
                }
            }
            if (ch < 0x80) {
                output.write(ch);
            } else {
                byte[] bytes = String.valueOf(ch).getBytes(charset);
                output.write(bytes, 0, bytes.length);
            }
        }
        return new String(output.toByteArray(), charset);
    }

    /**
     * 按 Content-Transfer-Encoding 解码 part 数据。
     *
     * @param data             part 原始数据
     * @param transferEncoding 传输编码头值
     * @return 解码后的数据；编码缺失、未知或解码失败时返回原始数据
     */
    private static byte[] decodeTransferEncoding(byte[] data, String transferEncoding) {
        if (transferEncoding == null || data.length == 0) {
            return data;
        }
        String encoding = transferEncoding.trim().toLowerCase(Locale.ROOT);
        if (TRANSFER_ENCODING_BASE64.equals(encoding)) {
            try {
                return Base64.getMimeDecoder().decode(data);
            } catch (IllegalArgumentException e) {
                return data;
            }
        }
        if (TRANSFER_ENCODING_QUOTED_PRINTABLE.equals(encoding)) {
            return decodeQuotedPrintable(data);
        }
        return data;
    }

    /**
     * 解码 quoted-printable 数据。
     *
     * @param data 原始数据
     * @return 解码后的数据
     */
    private static byte[] decodeQuotedPrintable(byte[] data) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(data.length);
        int index = 0;
        while (index < data.length) {
            int current = data[index] & 0xFF;
            if (current != '=') {
                output.write(current);
                index++;
                continue;
            }
            if (index + 1 < data.length && data[index + 1] == '\r'
                    && index + 2 < data.length && data[index + 2] == '\n') {
                index += 3;
                continue;
            }
            if (index + 1 < data.length && data[index + 1] == '\n') {
                index += 2;
                continue;
            }
            if (index + 2 < data.length) {
                int high = Character.digit(data[index + 1], 16);
                int low = Character.digit(data[index + 2], 16);
                if (high >= 0 && low >= 0) {
                    output.write((high << 4) + low);
                    index += 3;
                    continue;
                }
            }
            output.write(current);
            index++;
        }
        return output.toByteArray();
    }

    /**
     * 去掉文件名中的路径。
     *
     * @param fileName 文件名
     * @return 纯文件名
     */
    private static String stripPath(String fileName) {
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        return slash < 0 ? fileName : fileName.substring(slash + 1);
    }

    /**
     * 探测首个 boundary 行使用的换行风格。
     *
     * <p>boundary 定界必须与首个分隔行的换行风格一致：CRLF 报文中裸 LF 后跟
     * {@code --boundary} 属于正文内容，不得当作 boundary，否则二进制上传会被截断。</p>
     *
     * @param body     请求体
     * @param position 首个分隔符之后的位置
     * @return CRLF 返回 2，LF 返回 1，无法识别返回 0
     */
    private static int detectLineBreakLength(byte[] body, int position) {
        int index = skipTransportPadding(body, position);
        if (startsWith(body, index, CRLF)) {
            return CRLF.length;
        }
        if (index < body.length && body[index] == '\n') {
            return LF.length;
        }
        return 0;
    }

    /**
     * 查找首个有效分隔行。
     *
     * <p>preamble 中可能出现以 {@code --boundary} 开头、但后面跟着其它字符的行
     * （例如被转发的正文、说明文字）。这类行不是分隔行，必须跳过继续向后找，
     * 否则整段报文会被判成「无 part」，上传数据静默丢失。</p>
     *
     * @param body      请求体
     * @param delimiter 分隔符
     * @return 分隔符起始位置，未找到返回 -1
     */
    private static int findFirstDelimiter(byte[] body, byte[] delimiter) {
        int index = indexOf(body, delimiter, 0);
        while (index >= 0) {
            if (isDelimiterTail(body, index + delimiter.length)) {
                return index;
            }
            index = indexOf(body, delimiter, index + 1);
        }
        return -1;
    }

    /**
     * 判断分隔符之后是否构成合法分隔行。
     *
     * <p>RFC 2046 允许 boundary 后跟传输填充空白，然后必须是行结束、结束分隔符
     * {@code --} 或报文结束；其它字符说明这只是正文里的一段相似内容。</p>
     *
     * @param body     请求体
     * @param position 分隔符之后的位置
     * @return 是否构成分隔行
     */
    private static boolean isDelimiterTail(byte[] body, int position) {
        int index = skipTransportPadding(body, position);
        if (index >= body.length) {
            return true;
        }
        if (body[index] == '\r' || body[index] == '\n') {
            return true;
        }
        if (!startsWith(body, index, CLOSE_DELIMITER)) {
            return false;
        }
        int afterClose = skipTransportPadding(body, index + CLOSE_DELIMITER.length);
        return afterClose >= body.length || body[afterClose] == '\r' || body[afterClose] == '\n';
    }

    /**
     * 查找下一个 boundary。
     *
     * @param body          请求体
     * @param from          起始位置
     * @param nextDelimiter 换行加分隔符
     * @return boundary 起始位置，未找到返回 -1
     */
    private static int findBoundary(byte[] body, int from, byte[] nextDelimiter) {
        int index = indexOf(body, nextDelimiter, from);
        while (index >= 0) {
            if (isDelimiterTail(body, index + nextDelimiter.length)) {
                return index;
            }
            index = indexOf(body, nextDelimiter, index + 1);
        }
        return -1;
    }

    /**
     * 跳过 boundary 后的传输填充空白。
     *
     * @param body     请求体
     * @param position 起始位置
     * @return 跳过后的位置
     */
    private static int skipTransportPadding(byte[] body, int position) {
        int index = position;
        while (index < body.length && (body[index] == ' ' || body[index] == '\t')) {
            index++;
        }
        return index;
    }

    /**
     * 查找字节序列。
     *
     * @param source  源字节
     * @param pattern 目标字节
     * @param from    起始位置
     * @return 位置，未找到返回 -1
     */
    private static int indexOf(byte[] source, byte[] pattern, int from) {
        if (pattern.length == 0) {
            return from;
        }
        int last = source.length - pattern.length;
        for (int index = Math.max(from, 0); index <= last; index++) {
            if (startsWith(source, index, pattern)) {
                return index;
            }
        }
        return -1;
    }

    /**
     * 判断指定位置是否以目标字节序列开头。
     *
     * @param source  源字节
     * @param offset  起始位置
     * @param pattern 目标字节
     * @return 是否匹配
     */
    private static boolean startsWith(byte[] source, int offset, byte[] pattern) {
        if (offset < 0 || offset + pattern.length > source.length) {
            return false;
        }
        for (int index = 0; index < pattern.length; index++) {
            if (source[offset + index] != pattern[index]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 拼接字节序列。
     *
     * @param left  左序列
     * @param right 右序列
     * @return 拼接结果
     */
    private static byte[] concat(byte[] left, byte[] right) {
        byte[] result = Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, result, left.length, right.length);
        return result;
    }

    /**
     * 单个 multipart part。
     *
     * @param name        字段名
     * @param fileName    文件名，普通表单字段为 null
     * @param contentType 内容类型
     * @param data        part 数据
     */
    private record Part(String name, String fileName, String contentType, byte[] data) {
    }
}
