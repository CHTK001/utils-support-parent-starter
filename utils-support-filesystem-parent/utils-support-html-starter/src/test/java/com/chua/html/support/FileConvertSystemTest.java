package com.chua.html.support;

import com.chua.common.support.file.converter.ConvertSupport;
import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileConvertSystem} 门户测试，使用真实内存文档验证 HTML 转换结果。
 */
class FileConvertSystemTest {

    private static final String MIME_BOUNDARY = "MiXeD-Html-42";
    private static final String HEX_DIGITS = "0123456789ABCDEF";
    private static final String OPF_PATH = "OPS/package.opf";
    private static final String EPUB_CONTAINER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
              <rootfiles>
                <rootfile full-path="OPS/package.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """;

    @Test
    void spiDiscoveryExposesHtmlConverter() {
        ServiceProvider<FileConvertSystem> provider = ServiceProvider.of(FileConvertSystem.class);
        assertTrue(provider.getExtensions().contains("HTML"),
                "SPI 必须枚举 HTML，实际 " + provider.getExtensions());
        assertFalse(provider.getExtensions().contains("html"), "SPI 枚举名称统一为大写");
        assertNotNull(provider.getExtension("html"), "调用方必须能按 html 获取转换门户");
    }

    @Test
    void allEightSourceExtensionsAreCaseInsensitive() {
        FileConvertSystem converter = htmlConverter();
        for (String source : List.of("html", "htm", "xhtml", "svg", "epub", "mhtml", "mht", "md")) {
            assertTrue(converter.isSupported(source, "html"), source + " 应支持转换为 html");
            assertTrue(converter.isSupported(source.toUpperCase(Locale.ROOT), "HTML"),
                    source + " 的大写扩展名应支持转换");
            assertTrue(converter.isSupported(source, "hTmL"), "目标扩展名应忽略大小写");
        }
    }

    @Test
    void onlyHtmlTargetIsAccepted() {
        FileConvertSystem converter = htmlConverter();
        assertFalse(converter.isSupported("pdf", "html"), "pdf 源不在支持列表");
        assertFalse(converter.isSupported("PDF", "HTML"), "大写 PDF 同样必须拒绝");
        assertFalse(converter.isSupported(null, "html"), "null 源必须拒绝");
        assertFalse(converter.isSupported("", "html"), "空扩展名必须拒绝");
        for (String target : List.of("pdf", "htm", "svg", "md", "")) {
            assertFalse(converter.isSupported("html", target), "不得接受非 html 目标: " + target);
        }
        assertFalse(converter.isSupported("html", null), "null 目标必须拒绝");
    }

    @Test
    void markdownPreservesChineseHeadingsAndEmphasis() {
        String html = convertText("md", "# 中文标题\n\n**重点文字**与*强调文字*。\n");

        assertTrue(html.contains("<h1>中文标题</h1>"), "Markdown 标题必须转换为一级标题");
        assertTrue(html.contains("<strong>重点文字</strong>"), "粗体必须转换为 strong");
        assertTrue(html.contains("<em>强调文字</em>"), "强调必须转换为 em");
        assertFalse(html.contains("**重点文字**"), "不得把 Markdown 原样作为正文返回");
    }

    @Test
    void htmlFragmentsGainDocumentSkeletonAndUtf8Charset() {
        for (String source : List.of("html", "htm", "xhtml")) {
            String html = convertText(source,
                    "<article><h2>中文片段</h2><p>正文 &amp; 标记</p></article>");

            for (String tag : List.of("<html>", "<head>", "</head>", "<body>", "</body>", "</html>")) {
                assertTrue(html.contains(tag), source + " 输出缺少文档骨架: " + tag);
            }
            assertTrue(html.toLowerCase(Locale.ROOT).contains("<meta charset=\"utf-8\">"),
                    source + " 输出必须声明 UTF-8");
            assertTrue(html.contains("<h2>中文片段</h2>"), "中文内容必须完整保留");
            assertTrue(html.contains("正文 &amp; 标记"), "文本实体必须保留其显示语义");
        }
    }

    @Test
    void svgKeepsItsVectorElementsAndChineseText() {
        String html = convertText("SVG", """
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 30 20">
                  <g id="shape">
                    <rect x="1" y="2" width="10" height="8"></rect>
                    <text x="2" y="15">中文标注</text>
                  </g>
                </svg>
                """);

        assertTrue(html.contains("<svg"), "SVG 根元素必须保留");
        assertTrue(html.contains("<g id=\"shape\">"), "SVG 分组必须保留");
        assertTrue(html.contains("<rect"), "SVG 矩形必须保留");
        assertTrue(html.contains("width=\"10\""), "SVG 几何属性必须保留");
        assertTrue(html.contains("<text"), "SVG 文本元素必须保留");
        assertTrue(html.contains("中文标注"), "SVG 中文文本必须保留");
    }

    @Test
    void mhtmlDecodesBase64WithFoldedMixedCaseHeaders() {
        String body = xhtml("<h1>归档中文标题</h1><p>Base64正文</p>");
        String encoded = Base64.getMimeEncoder(24, new byte[]{'\r', '\n'})
                .encodeToString(body.getBytes(StandardCharsets.UTF_8));

        String html = convertBytes("mhtml", mhtmlArchive("BaSe64", encoded, "\r\n"));

        assertTrue(html.contains("<h1>归档中文标题</h1>"), "必须解码真正的 HTML 分段");
        assertTrue(html.contains("Base64正文"), "Base64 UTF-8 正文必须完整保留");
        assertFalse(html.contains("PLAIN_PART_ONLY"), "不得把含 text/html 字样的纯文本段当正文");
        assertFalse(html.contains(MIME_BOUNDARY), "不得把 MIME 容器边界输出到正文");
    }

    @Test
    void mhtDecodesQuotedPrintableSoftLineBreaks() {
        String body = xhtml("<h1>折行中文标题</h1><p>保留等号 = 与加号 +</p>");
        for (String newline : List.of("\r\n", "\n")) {
            byte[] archive = mhtmlArchive("qUoTeD-PrInTaBlE", quotedPrintable(body, newline), newline);
            String html = convertBytes("MHT", archive);

            assertTrue(html.contains("<h1>折行中文标题</h1>"), "QP 软折行不能破坏 UTF-8 字符");
            assertTrue(html.contains("保留等号 = 与加号 +"), "QP 必须恢复原始正文符号");
            assertFalse(html.contains("=E6"), "不得留下未解码的 QP 中文字节");
            assertFalse(html.contains("PLAIN_PART_ONLY"), "不得输出其它 MIME 分段");
        }
    }

    @Test
    void epubFollowsSpineRatherThanZipOrManifestOrder() throws IOException {
        String opf = packageDocument("""
                <item id="second" href="Text/a-second.xhtml" media-type="application/xhtml+xml"/>
                <item id="first" href="Text/z-first.xhtml" media-type="application/xhtml+xml"/>
                """, "<itemref idref=\"first\"/><itemref idref=\"second\"/>");
        byte[] archive = epubWithPackage(opf, List.of(
                new TextEntry("OPS/Text/a-second.xhtml", xhtml("<h1>章二正文</h1>")),
                new TextEntry("OPS/Text/z-first.xhtml", xhtml("<h1>章一正文</h1>"))));

        String html = convertBytes("epub", archive);

        assertInOrder(html, "<h1>章一正文</h1>", "<h1>章二正文</h1>");
    }

    @Test
    void epubResolvesParentPathsSpacesPlusAndFragments() throws IOException {
        String opf = packageDocument("""
                <item id="first" href="../Text/chapter%201+intro.xhtml#opening"
                      media-type="application/xhtml+xml"/>
                <item id="second" href="../Text/chapter%202%2Bmore.xhtml#ending"
                      media-type="application/xhtml+xml"/>
                """, "<itemref idref=\"first\"/><itemref idref=\"second\"/>");
        byte[] archive = epubWithPackage(opf, List.of(
                new TextEntry("Text/chapter 2+more.xhtml", xhtml("<p>编码加号章节</p>")),
                new TextEntry("Text/chapter 1+intro.xhtml", xhtml("<p>原样加号章节</p>"))));

        String html = convertBytes("EPUB", archive);

        assertInOrder(html, "<p>原样加号章节</p>", "<p>编码加号章节</p>");
    }

    @Test
    void epubWithoutOpfFallsBackToFilenameOrder() throws IOException {
        byte[] archive = epubArchive(List.of(
                new TextEntry("META-INF/container.xml", EPUB_CONTAINER),
                new TextEntry("z-last.xhtml", xhtml("<p>末章正文</p>")),
                new TextEntry("m-middle.HTML", xhtml("<p>中章正文</p>")),
                new TextEntry("a-first.htm", xhtml("<p>首章正文</p>")),
                new TextEntry("notes.txt", "NOT_A_CHAPTER")));

        String html = convertBytes("epub", archive);

        assertInOrder(html, "<p>首章正文</p>", "<p>中章正文</p>");
        assertInOrder(html, "<p>中章正文</p>", "<p>末章正文</p>");
        assertFalse(html.contains("NOT_A_CHAPTER"), "回退只应合并 HTML 正文条目");
    }

    @Test
    void epubMissingSpineChapterFailsWithoutPartialOutput() throws IOException {
        String opf = packageDocument("""
                <item id="first" href="Text/first.xhtml" media-type="application/xhtml+xml"/>
                <item id="missing" href="Text/missing.xhtml" media-type="application/xhtml+xml"/>
                """, "<itemref idref=\"first\"/><itemref idref=\"missing\"/>");
        byte[] archive = epubWithPackage(opf, List.of(
                new TextEntry("OPS/Text/first.xhtml", xhtml("<p>不得提前输出首章</p>"))));

        assertEpubFailureWithoutOutput(archive);
    }

    @Test
    void epubWithoutHtmlChaptersFailsWithoutOutput() throws IOException {
        byte[] archive = epubWithPackage(packageDocument("", ""), List.of());

        assertEpubFailureWithoutOutput(archive);
    }

    @Test
    void epubTextEntryOverEightMiBIsRejectedWithoutTruncatedOutput() throws IOException {
        String oversizedChapter = xhtml("<p>" + "x".repeat(8 * 1024 * 1024 + 1) + "</p>");
        byte[] archive = epubArchive(List.of(new TextEntry("large.xhtml", oversizedChapter)));

        assertEpubFailureWithoutOutput(archive);
    }

    @Test
    void fileConversionPreservesSourceAndCreatesTargetParent() throws IOException {
        Path directory = newWorkingDirectory();
        try {
            Path source = directory.resolve("中文输入.MD");
            Path target = directory.resolve("output/nested/中文结果.HTML");
            byte[] markdown = "# 文件中文标题\n\n**文件重点**\n".getBytes(StandardCharsets.UTF_8);
            Files.write(source, markdown);
            assertFalse(Files.exists(target.getParent()), "目标父目录必须由转换操作创建");

            ConvertSupport.convert("MD", "HTML").from(source.toString()).to(target.toString()).convert();

            assertArrayEquals(markdown, Files.readAllBytes(source), "源文件必须保留且字节不变");
            assertTrue(Files.isDirectory(target.getParent()), "转换必须创建缺失的目标父目录");
            String html = Files.readString(target, StandardCharsets.UTF_8);
            assertTrue(html.contains("<h1>文件中文标题</h1>"), "目标文件必须包含转换后的标题");
            assertTrue(html.contains("<strong>文件重点</strong>"), "目标文件必须包含转换后的强调");
        } finally {
            deleteTree(directory);
        }
    }

    @Test
    void unsupportedConversionsNeverWriteToOutputStreams() {
        for (ConversionTypes types : List.of(
                new ConversionTypes("pdf", "html"),
                new ConversionTypes(null, "html"),
                new ConversionTypes("html", "pdf"),
                new ConversionTypes("html", "htm"),
                new ConversionTypes("html", null))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ByteArrayInputStream input = new ByteArrayInputStream("<p>不能写入</p>"
                    .getBytes(StandardCharsets.UTF_8));

            assertThrows(UnsupportedOperationException.class, () ->
                    ConvertSupport.convert(types.source(), types.target())
                            .from(input, types.source()).to(output, types.target()).convert());

            assertEquals(0, output.size(), "不支持的转换不得输出任何字节: " + types);
        }
    }

    @Test
    void unsupportedFileConversionNeitherCreatesNorOverwritesOutput() throws IOException {
        Path directory = newWorkingDirectory();
        try {
            Path source = directory.resolve("unsupported.pdf");
            Path missingTarget = directory.resolve("absent/nested/result.html");
            Path existingTarget = directory.resolve("existing.html");
            byte[] sourceBytes = "%PDF-1.0\nunsupported".getBytes(StandardCharsets.US_ASCII);
            byte[] existingBytes = "原有输出必须保留".getBytes(StandardCharsets.UTF_8);
            Files.write(source, sourceBytes);
            Files.write(existingTarget, existingBytes);

            for (Path target : List.of(missingTarget, existingTarget)) {
                assertThrows(UnsupportedOperationException.class, () ->
                        ConvertSupport.convert("pdf", "html")
                                .from(source.toString()).to(target.toString()).convert());
            }

            assertFalse(Files.exists(missingTarget), "不支持的转换不得创建目标文件");
            assertFalse(Files.exists(missingTarget.getParent()), "不支持的转换不得创建目标父目录");
            assertArrayEquals(existingBytes, Files.readAllBytes(existingTarget), "不得覆盖已有输出");
            assertArrayEquals(sourceBytes, Files.readAllBytes(source), "不得修改或删除源文件");
        } finally {
            deleteTree(directory);
        }
    }

    private static FileConvertSystem htmlConverter() {
        FileConvertSystem converter = ServiceProvider.of(FileConvertSystem.class).getExtension("html");
        assertNotNull(converter, "HTML 转换门户必须可获取");
        return converter;
    }

    private static String convertText(String sourceType, String source) {
        return convertBytes(sourceType, source.getBytes(StandardCharsets.UTF_8));
    }

    private static String convertBytes(String sourceType, byte[] source) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ConvertSupport.convert(sourceType, "html")
                .from(new ByteArrayInputStream(source), sourceType).to(output, "html").convert();
        return output.toString(StandardCharsets.UTF_8);
    }

    private static String xhtml(String body) {
        return "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\">"
                + "<head><meta charset=\"UTF-8\"/></head><body>" + body + "</body></html>";
    }

    private static byte[] mhtmlArchive(String encoding, String body, String newline) {
        return String.join(newline,
                "MIME-Version: 1.0",
                "cOnTeNt-TyPe: Multipart/Related;",
                "\tBoUnDaRy = \"" + MIME_BOUNDARY + "\"",
                "", "MIME preamble",
                "--" + MIME_BOUNDARY,
                "Content-Type: text/plain", "",
                "PLAIN_PART_ONLY text/html is not a media type here",
                "--" + MIME_BOUNDARY,
                "cOnTeNt-TyPe: TeXt/HtMl;", "\tChArSeT=\"UTF-8\"",
                "cOnTeNt-TrAnSfEr-EnCoDiNg: " + encoding,
                "Content-Location: archived.html", "", body,
                "--" + MIME_BOUNDARY + "--", "")
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static String quotedPrintable(String text, String newline) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder encoded = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0 && i % 16 == 0) {
                encoded.append('=').append(newline);
            }
            int value = bytes[i] & 0xFF;
            encoded.append('=').append(HEX_DIGITS.charAt(value >>> 4))
                    .append(HEX_DIGITS.charAt(value & 0x0F));
        }
        return encoded.toString();
    }

    private static String packageDocument(String manifest, String spine) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="book-id">urn:test:html-conversion</dc:identifier>
                    <dc:title>中文测试书</dc:title><dc:language>zh-CN</dc:language>
                  </metadata>
                  <manifest>%s</manifest>
                  <spine>%s</spine>
                </package>
                """.formatted(manifest, spine);
    }

    private static byte[] epubWithPackage(String opf, List<TextEntry> chapters) throws IOException {
        List<TextEntry> entries = new ArrayList<>();
        entries.add(new TextEntry("META-INF/container.xml", EPUB_CONTAINER));
        entries.add(new TextEntry(OPF_PATH, opf));
        entries.addAll(chapters);
        return epubArchive(entries);
    }

    private static byte[] epubArchive(List<TextEntry> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream archive = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            writeZipEntry(archive, new TextEntry("mimetype", "application/epub+zip"));
            for (TextEntry entry : entries) {
                writeZipEntry(archive, entry);
            }
        }
        return bytes.toByteArray();
    }

    private static void writeZipEntry(ZipOutputStream archive, TextEntry text) throws IOException {
        byte[] bytes = text.content().getBytes(StandardCharsets.UTF_8);
        ZipEntry entry = new ZipEntry(text.name());
        entry.setTime(0L);
        if ("mimetype".equals(text.name())) {
            CRC32 checksum = new CRC32();
            checksum.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCompressedSize(bytes.length);
            entry.setCrc(checksum.getValue());
        }
        archive.putNextEntry(entry);
        archive.write(bytes);
        archive.closeEntry();
    }

    private static void assertInOrder(String html, String first, String second) {
        int firstIndex = html.indexOf(first);
        int secondIndex = html.indexOf(second);
        assertTrue(firstIndex >= 0, "输出缺少前一章节: " + first);
        assertTrue(secondIndex >= 0, "输出缺少后一章节: " + second);
        assertTrue(firstIndex < secondIndex, "输出章节顺序错误: " + first + " 应在 " + second + " 之前");
    }

    private static void assertEpubFailureWithoutOutput(byte[] archive) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        RuntimeException error = assertThrows(RuntimeException.class, () ->
                ConvertSupport.convert("epub", "html")
                        .from(new ByteArrayInputStream(archive), "epub").to(output, "html").convert());

        assertTrue(error.getCause() instanceof IOException, "无效 EPUB 必须报告读取失败");
        assertEquals(0, output.size(), "EPUB 转换失败时不得输出截断或不完整的 HTML");
    }

    private static Path newWorkingDirectory() throws IOException {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        Path moduleMarker = Path.of("utils-support-filesystem-parent", "utils-support-html-starter", "pom.xml");
        while (cursor != null) {
            Path repository = Files.isRegularFile(cursor.resolve(moduleMarker))
                    ? cursor : cursor.resolve("utils-support-parent-starter");
            if (Files.isRegularFile(repository.resolve(moduleMarker)) && repository.getParent() != null) {
                Path workspaceTemp = Files.createDirectories(repository.getParent().resolve("temp"));
                return Files.createTempDirectory(workspaceTemp, "html-convert-system-");
            }
            cursor = cursor.getParent();
        }
        throw new IOException("无法定位工作区 temp 目录，拒绝使用系统临时目录");
    }

    private static void deleteTree(Path directory) throws IOException {
        List<Path> paths;
        try (var walk = Files.walk(directory)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }

    private record TextEntry(String name, String content) {
    }

    private record ConversionTypes(String source, String target) {
    }
}
