package com.chua.common.support.lang.document;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OpenApiDocumentProvider} 门户测试：html 导出器对真实接口数据的渲染。
 *
 * <p>门户入口 = {@link OpenApiDocumentProvider#create(String)}（SPI 按名 html）后
 * {@code export(data, file)}。断言落在业务结论上：注册表、type 与扩展名、
 * 导出文件真实落盘且含标题与路径模板、摘要中的脚本标签已转义不原样进 HTML、
 * 空数据显式拒绝、未知类型回 null。</p>
 */
class OpenApiDocumentProviderTest {

    private static OpenApiDocumentData sample() {
        OpenApiDocumentData data = new OpenApiDocumentData();
        data.setTitle("Users API");
        data.setVersion("2.0.0");
        OpenApiTag tag = new OpenApiTag();
        tag.setName("users");
        tag.setDescription("user ops");
        data.setTags(List.of(tag));
        OpenApiEndpoint endpoint = new OpenApiEndpoint();
        endpoint.setTag("users");
        endpoint.setMethod("GET");
        endpoint.setPath("/api/users/{id}");
        endpoint.setSummary("get user <script>alert(1)</script>");
        data.setEndpoints(List.of(endpoint));
        return data;
    }

    @Test
    void htmlProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(OpenApiDocumentProvider.class).getExtensions();
        assertTrue(names.contains("HTML"), "注册表必须含 HTML，实际 " + names);
        OpenApiDocumentProvider provider = OpenApiDocumentProvider.create("html");
        assertNotNull(provider);
        assertEquals(OpenApiHtmlProvider.class, provider.getClass());
        assertEquals("html", provider.getType());
        assertEquals(List.of(".html", ".htm"), List.of(provider.getExtensions()));
        assertNull(OpenApiDocumentProvider.create("no-such-format"), "未知类型必须返回 null");
    }

    @Test
    void exportsRealHtmlFileWithEscapedSummary(@TempDir Path dir) throws Exception {
        OpenApiDocumentProvider provider = OpenApiDocumentProvider.create("html");
        assertNotNull(provider);
        File output = dir.resolve("nested/api.html").toFile();
        provider.export(sample(), output);
        assertTrue(Files.exists(output.toPath()), "导出文件必须真实落盘（含自动建父目录）");
        String html = Files.readString(output.toPath(), StandardCharsets.UTF_8);
        assertTrue(html.contains("Users API"), "HTML 必须含文档标题");
        assertTrue(html.contains("/api/users/{id}"), "HTML 必须含路径模板");
        assertTrue(html.contains("users"), "HTML 必须含 tag 分组");
        assertFalse(html.contains("<script>alert(1)</script>"),
                "摘要里的脚本标签不得原样进 HTML（已转义）");
        assertTrue(html.contains("&lt;script&gt;"), "摘要脚本标签必须被转义为实体");
        assertTrue(html.length() > 1000, "导出的单页 HTML 必须有实质内容，实际长度 " + html.length());
    }

    @Test
    void nullDataIsRejected() {
        OpenApiDocumentProvider provider = OpenApiDocumentProvider.create("html");
        assertNotNull(provider);
        assertThrows(IllegalArgumentException.class,
                () -> provider.export(null, new File("x.html")),
                "空数据必须显式拒绝，不得写出空文件冒充成功");
    }
}
