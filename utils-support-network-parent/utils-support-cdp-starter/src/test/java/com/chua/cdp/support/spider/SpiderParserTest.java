package com.chua.cdp.support.spider;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.crawler.support.SpiderParser;
import com.chua.crawler.support.model.SpiderResponse;
import com.chua.crawler.support.model.SpiderResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpiderParser} 门户测试：cdp 实现的 HTML 解析与三实现注册目录。
 *
 * <p>门户入口 = SPI 按名取实现（cdp/playwright/jvppeteer 三浏览器实现共用同一解析契约，
 * 各 starter 只装配自己那一个）后 {@code parse(response)}。
 * 断言落在业务结论上：注册表含本 starter 的 cdp、支持内容类型、真实 HTML 的标题与正文被提取、
 * 未知实现回 null。真实浏览器抓取（fetch + DOM 渲染）由各浏览器引擎门户覆盖，
 * 本类只测解析器对已取到响应的解析结论。</p>
 */
class SpiderParserTest {

    @Test
    void cdpParserIsRegistered() {
        Set<String> names = ServiceProvider.of(SpiderParser.class).getExtensions();
        assertTrue(names.stream().anyMatch(n -> n.equalsIgnoreCase("cdp")),
                "注册表必须含 cdp，实际 " + names);
        SpiderParser parser = ServiceProvider.of(SpiderParser.class).getExtension("cdp");
        assertNotNull(parser);
        assertEquals(CdpParser.class, parser.getClass());
        List<String> types = List.of(parser.supportedContentTypes());
        assertTrue(types.contains("text/html"), "必须声明支持 text/html，实际 " + types);
        assertNull(ServiceProvider.of(SpiderParser.class).getExtension("no-such-parser"),
                "未知实现必须返回 null");
    }

    @Test
    void parsesTitleAndTextFromHtmlResponse() {
        SpiderParser parser = ServiceProvider.of(SpiderParser.class).getExtension("cdp");
        Assumptions.assumeTrue(parser != null, "cdp-starter 未装配时本类跳过并标未实测");
        String html = "<html><head><title>Hi There</title></head><body>Hello Spider</body></html>";
        SpiderResponse response = SpiderResponse.builder()
                .statusCode(200)
                .contentType("text/html")
                .content(html)
                .rawContent(html.getBytes(StandardCharsets.UTF_8))
                .build();
        SpiderResult result = parser.parse(response);
        assertNotNull(result, "text/html 响应必须解析出结果（契约：无法解析才返回空）");
        assertEquals("Hi There", result.getTitle(), "标题必须从 <title> 提取");
        assertTrue(result.getText() != null && result.getText().contains("Hello Spider"),
                "正文必须含 body 文本，实际 " + result.getText());
        assertEquals("text/html", result.getContentType());
        assertEquals(html, result.getHtml());
    }
}
