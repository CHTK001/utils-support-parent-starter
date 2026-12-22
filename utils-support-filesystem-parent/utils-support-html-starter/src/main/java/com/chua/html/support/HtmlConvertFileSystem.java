package com.chua.html.support;

import com.chua.common.support.file.converter.ConvertSetting;
import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.file.converter.FileSource;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Entities;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 文件转 HTML 转换器。
 *
 * <p>纯 JDK + jsoup + commonmark 实现，不依赖任何商业转换库：</p>
 * <ul>
 *   <li>html / htm / xhtml / svg / mhtml / mht：jsoup 解析并归一化为标准 HTML 文档</li>
 *   <li>md：commonmark 渲染为 HTML，再用 jsoup 补齐骨架</li>
 *   <li>epub：按 OPF 顺序读取正文 XHTML 章节，拼成单文件 HTML</li>
 * </ul>
 *
 * <p>输出前仍经过 {@link HtmlWatermarkRemover} 做一次残留水印清理，保证与历史行为一致。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("html")
public class HtmlConvertFileSystem implements FileConvertSystem {

    /**
     * 支持的源文件格式列表
     */
    private static final List<String> SOURCES = List.of("html", "htm", "xhtml", "svg", "epub", "mhtml", "mht", "md");

    /**
     * 目标文件格式（固定为 HTML）
     */
    private static final String TARGET = "html";

    /**
     * 源格式集合（用于快速判断是否支持某格式）
     */
    private static final Set<String> SOURCE_SET = Set.copyOf(SOURCES);

    /**
     * Markdown 解析器与渲染器（线程安全，可复用）
     */
    private static final Parser MARKDOWN_PARSER = Parser.builder().build();

    /**
     * Markdown 渲染器
     */
    private static final HtmlRenderer MARKDOWN_RENDERER = HtmlRenderer.builder().build();

    /**
     * EPUB 单章字节上限，防止超大章节整块读入内存
     */
    private static final int EPUB_ENTRY_LIMIT = 8 * 1024 * 1024;

    /** MIME 折行与参数规则，与文件内容无关，可跨转换复用。 */
    private static final Pattern MIME_FOLD = Pattern.compile("\\r?\\n[ \\t]+");

    /** MIME 头部行分隔符。 */
    private static final Pattern MIME_LINES = Pattern.compile("\\r?\\n");

    /** MIME boundary 参数，名称忽略大小写，值保持原样。 */
    private static final Pattern MIME_BOUNDARY = Pattern.compile(
            "(?i)(?:^|;)\\s*boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))");

    /**
     * 是否支持
     */
    @Override
    public boolean isSupported(String sourceType, String targetType) {
        if (!TARGET.equalsIgnoreCase(targetType)) {
            return false;
        }
        if (sourceType == null) {
            return false;
        }
        return SOURCE_SET.contains(sourceType.toLowerCase(Locale.ROOT));
    }

    /**
     * 转换
     */
    @Override
    public void convert(FileSource source, FileSource target, ConvertSetting setting) {
        try {
            String sourceFormat = getSourceFormat(source);
            if (sourceFormat == null || !SOURCE_SET.contains(sourceFormat.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("不支持的文件格式: " + sourceFormat);
            }

            String format = sourceFormat.toLowerCase(Locale.ROOT);
            byte[] input;
            if (source.isPath()) {
                input = Files.readAllBytes(new File(source.getPath()).toPath());
            } else if (source.isInputStream()) {
                try (InputStream in = source.getInputStream()) {
                    input = in.readAllBytes();
                }
            } else {
                throw new IllegalArgumentException("不支持的文件来源: 需要路径或输入流");
            }

            byte[] htmlBytes = toHtml(format, input);
            htmlBytes = HtmlWatermarkRemover.removeWatermark(htmlBytes);

            if (target.isOutputStream()) {
                try (OutputStream out = target.getOutputStream()) {
                    out.write(htmlBytes);
                    out.flush();
                }
            } else {
                Path outPath = new File(target.getPath()).toPath();
                Path parent = outPath.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(outPath, htmlBytes);
            }
        } catch (Exception e) {
            throw new RuntimeException("文件转HTML转换失败", e);
        }
    }

    /**
     * 按源格式生成 HTML 字节
     *
     * @param format 小写源格式
     * @param input  源文件字节
     * @return HTML 字节（UTF-8）
     */
    private byte[] toHtml(String format, byte[] input) throws IOException {
        switch (format) {
            case "md":
                return markdownToHtml(input);
            case "epub":
                return epubToHtml(input);
            case "mhtml":
            case "mht":
                return normalizeHtml(extractMhtmlPart(input));
            default:
                return normalizeHtml(input);
        }
    }

    /**
     * Markdown 渲染为 HTML
     */
    private byte[] markdownToHtml(byte[] input) {
        String markdown = new String(input, StandardCharsets.UTF_8);
        Node document = MARKDOWN_PARSER.parse(markdown);
        String body = MARKDOWN_RENDERER.render(document);
        Document html = Jsoup.parseBodyFragment(body);
        html.charset(StandardCharsets.UTF_8);
        html.outputSettings().escapeMode(Entities.EscapeMode.base);
        return html.outerHtml().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 用 jsoup 解析并归一化为完整 HTML 文档
     */
    private byte[] normalizeHtml(byte[] input) throws IOException {
        Document document = Jsoup.parse(new ByteArrayInputStream(input), null, "");
        document.charset(StandardCharsets.UTF_8);
        document.outputSettings().escapeMode(Entities.EscapeMode.base);
        document.outputSettings().prettyPrint(true);
        return document.outerHtml().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 从 MHTML/MHT 中取出 HTML 正文部分
     *
     * <p>MHTML 是 multipart MIME 容器：先读头部 Content-Type 取 boundary，
     * 再按 boundary 切分各段，取第一个 Content-Type 为 text/html 的段落正文。
     * 取不到时回落把整个文件按文本处理，交给 jsoup 尽力解析。</p>
     */
    private byte[] extractMhtmlPart(byte[] input) throws IOException {
        String text = new String(input, StandardCharsets.ISO_8859_1);
        int headerEnd = indexOf(text, "\r\n\r\n");
        int sepLength = 4;
        if (headerEnd < 0) {
            headerEnd = indexOf(text, "\n\n");
            sepLength = 2;
        }
        if (headerEnd < 0) {
            return input;
        }

        String headers = text.substring(0, headerEnd);
        String boundary = findBoundary(headers);
        if (boundary == null) {
            return input;
        }

        String body = text.substring(headerEnd + sepLength);
        List<String> parts = splitByBoundary(body, boundary);
        for (String part : parts) {
            int partHeaderEnd = indexOf(part, "\r\n\r\n");
            int partSep = 4;
            if (partHeaderEnd < 0) {
                partHeaderEnd = indexOf(part, "\n\n");
                partSep = 2;
            }
            if (partHeaderEnd < 0) {
                continue;
            }
            String partHeaders = part.substring(0, partHeaderEnd);
            String contentType = mimeHeader(partHeaders, "Content-Type");
            int parameter = contentType.indexOf(';');
            String mediaType = parameter < 0 ? contentType : contentType.substring(0, parameter).trim();
            if (!"text/html".equalsIgnoreCase(mediaType)) {
                continue;
            }
            String partBody = part.substring(partHeaderEnd + partSep);
            return decodePart(partHeaders, partBody);
        }
        return input;
    }

    /**
     * 按 Content-Transfer-Encoding 解码分段正文
     */
    private byte[] decodePart(String headers, String partBody) throws IOException {
        String encoding = mimeHeader(headers, "Content-Transfer-Encoding");
        if ("quoted-printable".equalsIgnoreCase(encoding)) {
            return decodeQuotedPrintable(partBody);
        }
        if ("base64".equalsIgnoreCase(encoding)) {
            try {
                return java.util.Base64.getMimeDecoder().decode(partBody);
            } catch (IllegalArgumentException e) {
                log.warn("MHTML base64 分段解码失败，按原文处理", e);
            }
        }
        return partBody.getBytes(StandardCharsets.ISO_8859_1);
    }

    /**
     * 解码 quoted-printable
     */
    private byte[] decodeQuotedPrintable(String text) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(text.length());
        byte[] raw = text.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i < raw.length; i++) {
            int b = raw[i] & 0xFF;
            if (b != '=') {
                out.write(b);
                continue;
            }
            if (i + 1 < raw.length && raw[i + 1] == '\n') {
                i++;
                continue;
            }
            if (i + 2 < raw.length && raw[i + 1] == '\r' && raw[i + 2] == '\n') {
                i += 2;
                continue;
            }
            if (i + 2 < raw.length) {
                int high = Character.digit(raw[i + 1], 16);
                int low = Character.digit(raw[i + 2], 16);
                if (high >= 0 && low >= 0) {
                    out.write((high << 4) | low);
                    i += 2;
                    continue;
                }
            }
            out.write(b);
        }
        return out.toByteArray();
    }

    /**
     * 解析 MIME 头部中的 boundary
     */
    private String findBoundary(String headers) {
        var matcher = MIME_BOUNDARY.matcher(mimeHeader(headers, "Content-Type"));
        return matcher.find() ? (matcher.group(1) != null ? matcher.group(1) : matcher.group(2)) : null;
    }

    /**
     * 读取 MIME 头字段，先展开续行，字段名称忽略大小写。
     *
     * @param headers 原始头部
     * @param name 字段名称
     * @return 字段值，缺失时为空串
     */
    private String mimeHeader(String headers, String name) {
        String unfolded = MIME_FOLD.matcher(headers).replaceAll(" ");
        for (String line : MIME_LINES.split(unfolded)) {
            int colon = line.indexOf(':');
            if (colon > 0 && name.equalsIgnoreCase(line.substring(0, colon).trim())) {
                return line.substring(colon + 1).trim();
            }
        }
        return "";
    }

    /**
     * 按 boundary 切分 MIME 分段
     */
    private List<String> splitByBoundary(String body, String boundary) {
        List<String> parts = new ArrayList<>();
        String delimiter = "--" + boundary;
        int cursor = 0;
        while (true) {
            int start = indexOf(body, delimiter, cursor);
            if (start < 0) {
                break;
            }
            int partStart = start + delimiter.length();
            if (partStart < body.length() && body.charAt(partStart) == '-' && partStart + 1 < body.length()
                    && body.charAt(partStart + 1) == '-') {
                break;
            }
            while (partStart < body.length() && (body.charAt(partStart) == '\r' || body.charAt(partStart) == '\n')) {
                partStart++;
            }
            int next = indexOf(body, delimiter, partStart);
            if (next < 0) {
                parts.add(body.substring(partStart));
                break;
            }
            int partEnd = next;
            while (partEnd > partStart && (body.charAt(partEnd - 1) == '\r' || body.charAt(partEnd - 1) == '\n')) {
                partEnd--;
            }
            parts.add(body.substring(partStart, partEnd));
            cursor = next;
        }
        return parts;
    }

    /**
     * EPUB 转单文件 HTML
     *
     * <p>按 container.xml → OPF 的 manifest/spine 顺序读取正文 XHTML 章节，
     * 每章用 jsoup 取 body 内容后拼进一个 HTML 文档。OPF 缺失时按文件名顺序读取 .xhtml/.html 条目。</p>
     */
    private byte[] epubToHtml(byte[] input) throws IOException {
        List<String> entries = new ArrayList<>();
        Map<String, String> byName = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(input))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String lower = entry.getName().toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".xml") && !lower.endsWith(".opf")
                        && !lower.endsWith(".xhtml") && !lower.endsWith(".html") && !lower.endsWith(".htm")) {
                    continue;
                }
                byte[] data = zis.readNBytes(EPUB_ENTRY_LIMIT + 1);
                if (data.length > EPUB_ENTRY_LIMIT) {
                    throw new IOException("EPUB 文本条目超过 8 MiB: " + entry.getName());
                }
                entries.add(entry.getName());
                byName.put(entry.getName(), new String(data, StandardCharsets.UTF_8));
            }
        }

        List<String> chapters = resolveSpine(byName, entries);
        if (chapters.isEmpty()) {
            throw new IOException("EPUB 未找到 HTML 正文章节");
        }
        Document result = Jsoup.parse("<html><head><meta charset=\"UTF-8\"></head><body></body></html>");
        for (String name : chapters) {
            String content = byName.get(name);
            if (content == null) {
                throw new IOException("EPUB 缺少 spine 引用的章节: " + name);
            }
            Document chapter = Jsoup.parse(content);
            result.body().appendElement("section").attr("data-epub-entry", name).appendChildren(chapter.body().childNodes());
        }
        result.charset(StandardCharsets.UTF_8);
        result.outputSettings().escapeMode(Entities.EscapeMode.base);
        return result.outerHtml().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 按 OPF spine 解析章节顺序
     */
    private List<String> resolveSpine(Map<String, String> byName, List<String> entries) {
        List<String> chapters = new ArrayList<>();
        String containerXml = byName.get("META-INF/container.xml");
        if (containerXml != null) {
            Document container = Jsoup.parse(containerXml, "", org.jsoup.parser.Parser.xmlParser());
            org.jsoup.nodes.Element rootFile = container.selectFirst("rootfile[full-path]");
            if (rootFile != null) {
                String opfPath = rootFile.attr("full-path");
                String opf = byName.get(opfPath);
                if (opf != null) {
                    String baseDir = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
                    Document opfDoc = Jsoup.parse(opf, "", org.jsoup.parser.Parser.xmlParser());
                    Map<String, String> manifest = new HashMap<>();
                    for (org.jsoup.nodes.Element item : opfDoc.select("manifest > item")) {
                        manifest.put(item.attr("id"), item.attr("href"));
                    }
                    for (org.jsoup.nodes.Element itemref : opfDoc.select("spine > itemref")) {
                        String href = manifest.get(itemref.attr("idref"));
                        if (href == null || href.isEmpty()) {
                            continue;
                        }
                        chapters.add(resolveRelative(baseDir, href));
                    }
                }
            }
        }
        if (!chapters.isEmpty()) {
            return chapters;
        }
        for (String name : entries) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")) {
                chapters.add(name);
            }
        }
        chapters.sort(String::compareTo);
        return chapters;
    }

    /**
     * 解析相对路径（处理 ../ 与 URL 编码）
     */
    private String resolveRelative(String baseDir, String href) {
        URI base = URI.create("epub:/" + baseDir.replace(" ", "%20"));
        return base.resolve(href.replace(" ", "%20")).normalize().getPath().substring(1);
    }

    /**
     * 字符串查找
     */
    private int indexOf(String text, String needle) {
        return indexOf(text, needle, 0);
    }

    /**
     * 字符串查找（带起点）
     */
    private int indexOf(String text, String needle, int from) {
        return text.indexOf(needle, from);
    }

    /**
     * 获取源文件的格式后缀
     *
     * @param source 文件源
     * @return 格式后缀（如 "html"、"epub"），无法识别时返回 null
     */
    private String getSourceFormat(FileSource source) {
        if (source.isPath()) {
            String name = source.getPath();
            int dot = name.lastIndexOf('.');
            if (dot < 0) {
                return null;
            }
            return name.substring(dot + 1);
        }
        if (source.isUrl()) {
            String path = source.getUrl().getPath();
            int dot = path.lastIndexOf('.');
            if (dot < 0) {
                return null;
            }
            return path.substring(dot + 1);
        }
        return source.getType();
    }
}
