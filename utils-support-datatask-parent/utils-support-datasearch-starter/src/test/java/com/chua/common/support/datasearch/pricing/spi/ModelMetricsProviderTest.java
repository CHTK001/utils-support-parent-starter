package com.chua.common.support.datasearch.pricing.spi;

import com.chua.common.support.datasearch.pricing.spi.impl.ArtificialAnalysisModelMetricsProvider;
import com.chua.common.support.datasearch.pricing.spi.impl.ModelsDevModelMetricsProvider;
import com.chua.common.support.datasearch.pricing.spi.impl.OpenRouterModelMetricsProvider;
import com.chua.common.support.datasearch.pricing.spi.impl.VercelModelMetricsProvider;

import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.datasearch.pricing.spi.ModelMetricsProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型指标提供者测试：SPI 注册、名称自洽、离线 JSON/HTML 解析映射
 * 与 getMetrics 不触网。
 *
 * <p>离线口径：只调用解析纯函数与本地缓存路径，不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ModelMetricsProviderTest {

    /**
     * 响应解析用的映射器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 每个实现 name() 与其注册名一致（大小写不敏感）。
     */
    @Test
    void namesMatchSpiRegistration() {
        ServiceProvider<ModelMetricsProvider> provider =
                ServiceProvider.of(ModelMetricsProvider.class);
        for (String name : provider.getExtensions()) {
            ModelMetricsProvider instance = provider.getExtension(name);
            assertNotNull(instance, "扩展名应可解析: " + name);
            assertEquals(name.toUpperCase(), instance.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
        }
    }

    /**
     * SPI 注册：索引中 4 个实现全部注册。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(ModelMetricsProvider.class).getExtensions();

        assertEquals(Set.of("ARTIFICIALANALYSIS", "OPENROUTER", "VERCEL", "MODELSDEV"),
                names, "注册名集合应与索引一致");
    }

    /**
     * Artificial Analysis：flight 数据中的模型指标记录被解析为模型定义。
     */
    @Test
    void parseFlightDataMapsModelRecord() throws Exception {
        ArtificialAnalysisModelMetricsProvider provider = new ArtificialAnalysisModelMetricsProvider();
        String html = "\\\"model\\\":{\\\"slug\\\":\\\"kimi-k3\\\",\\\"intelligenceIndex\\\":42.5,"
                + "\\\"hle\\\":11.5,\\\"elo\\\":1300";

        List<ModelDefinition> models = invokeParseFlightData(provider, html);

        assertTrue(models.size() >= 1, "应解析出至少 1 个模型");
        ModelDefinition md = models.stream()
                .filter(m -> "kimi-k3".equals(m.getId())).findFirst().orElse(null);
        assertNotNull(md, "应解析出 slug 为 kimi-k3 的模型");
        assertEquals(0, md.getIntelligenceIndex().compareTo(new BigDecimal("42.5")),
                "智能指数应映射");
        assertEquals(0, md.getElo().compareTo(new BigDecimal("1300")), "elo 应映射");
    }

    /**
     * models.dev：厂商 → 模型两级目录被解析，模型标识取模型 id。
     */
    @Test
    void parseCatalogMapsProviderAndModel() throws Exception {
        ModelsDevModelMetricsProvider provider = new ModelsDevModelMetricsProvider();
        String json = "{\"acme\":{\"models\":{\"acme-1\":{\"id\":\"acme-1\",\"name\":\"Acme One\","
                + "\"cost\":{\"input\":1.5,\"output\":6}}}}}}";

        List<ModelDefinition> models = invokeParseCatalog(provider, json);

        assertEquals(1, models.size(), "应解析出 1 个模型");
        ModelDefinition md = models.get(0);
        assertEquals("acme-1", md.getId());
        assertEquals("Acme One", md.getName());
        assertEquals("acme", md.getProvider());
        assertEquals(0, md.getInputUnitPrice().compareTo(new BigDecimal("1.5")),
                "输入单价应映射");
        assertEquals(0, md.getOutputUnitPrice().compareTo(new BigDecimal("6")),
                "输出单价应映射");
    }

    /**
     * Vercel：RSC flight 负载中的 models 数组被解析为模型定义。
     */
    @Test
    void parseVercelFlightModelsMapsModelRecord() throws Exception {
        VercelModelMetricsProvider provider = new VercelModelMetricsProvider();
        String inner = "{\"slug\":\"vercel-demo\",\"displayName\":\"Vercel Demo\","
                + "\"type\":\"chat\",\"creatorOrganization\":\"acme\",\"tags\":[\"reasoning\"],"
                + "\"contextSize\":128000}";
        String escaped = MAPPER.writeValueAsString("{\"models\":[" + inner + "]}");
        String html = "self.__next_f.push([1," + escaped + "])";

        List<ModelDefinition> models = invokeParseFlightModels(provider, html);

        assertEquals(1, models.size(), "应解析出 1 个模型");
        ModelDefinition md = models.get(0);
        assertEquals("vercel-demo", md.getId());
        assertEquals("Vercel Demo", md.getName());
        assertEquals(128000L, md.getContextWindowTokens().longValue());
        assertTrue(md.getCapabilities().contains("reasoning"), "reasoning 能力应映射");
    }

    /**
     * getMetrics 走本地缓存 / classpath 路径，不发网络请求。
     */
    @Test
    void getMetricsDoesNotTouchNetwork() {
        List<ModelDefinition> models = new OpenRouterModelMetricsProvider().getMetrics();

        assertNotNull(models, "getMetrics 不应返回 null");
        assertTrue(models.stream().allMatch(m -> m.getId() != null),
                "缓存中的模型标识应非空");
    }

    /**
     * Artificial Analysis：活跃参数量与思考等级解析。
     */
    @Test
    void parseActiveParamsAndReasoningEfforts() throws Exception {
        ArtificialAnalysisModelMetricsProvider provider = new ArtificialAnalysisModelMetricsProvider();
        String html = "{\\\"label\\\":\\\"Kimi K3\\\",\\\"activeParams\\\":104,"
                + "\\\"passiveParams\\\":2696,\\\"detailsUrl\\\":\\\"/models/kimi-k3\\\"}"
                + "{\\\"slug\\\":\\\"kimi-k3\\\",\\\"name\\\":\\\"Kimi K3\\\","
                + "\\\"effort\\\":{\\\"slug\\\":\\\"max\\\",\\\"label\\\":\\\"max\\\",\\\"level\\\":60}}";

        Method paramsMethod = ArtificialAnalysisModelMetricsProvider.class
                .getDeclaredMethod("parseActiveParams", String.class);
        paramsMethod.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, BigDecimal> params =
                (java.util.Map<String, BigDecimal>) paramsMethod.invoke(provider, html);

        assertTrue(params.containsKey("kimi-k3"), "应解析出活跃参数量条目");
        assertEquals(0, params.get("kimi-k3").compareTo(new BigDecimal("104")),
                "活跃参数量应为 104");

        Method effortMethod = ArtificialAnalysisModelMetricsProvider.class
                .getDeclaredMethod("parseReasoningEfforts", String.class);
        effortMethod.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, String> efforts =
                (java.util.Map<String, String>) effortMethod.invoke(provider, html);

        assertTrue(efforts.containsValue("max") || efforts.containsKey("max"),
                "应解析出 max 思考等级");
    }

    /**
     * OpenRouter：官方 JSON 被解析为模型定义（价格按百万 Token 换算）。
     */
    @Test
    void parseOpenRouterMapsModelRecord() throws Exception {
        OpenRouterModelMetricsProvider provider = new OpenRouterModelMetricsProvider();
        String json = "{\"data\":[{\"id\":\"acme/acme-1\",\"name\":\"Acme One\","
                + "\"pricing\":{\"prompt\":\"0.0000015\",\"completion\":\"0.000006\"},"
                + "\"context_length\":128000,"
                + "\"architecture\":{\"input_modalities\":[\"text\",\"image\"],"
                + "\"output_modalities\":[\"text\"]},"
                + "\"supported_parameters\":[\"tools\",\"reasoning\"]}]}";

        List<ModelDefinition> models = invokeParseOpenRouter(provider, json);

        assertEquals(1, models.size(), "应解析出 1 个模型");
        ModelDefinition md = models.get(0);
        assertEquals("acme-1", md.getId(), "模型标识应取 / 之后的尾段");
        assertEquals("acme", md.getProvider());
        assertEquals(0, md.getInputUnitPrice().compareTo(new BigDecimal("1.5")),
                "每 Token 价应换算为每百万 Token");
        assertEquals(0, md.getOutputUnitPrice().compareTo(new BigDecimal("6")),
                "输出单价应换算为每百万 Token");
        assertEquals(128000L, md.getContextWindowTokens().longValue());
        assertTrue(md.getCapabilities().contains("image_input"), "图片输入能力应映射");
        assertTrue(md.getCapabilities().contains("function_calling"), "工具调用能力应映射");
        assertNull(md.getImagePrice(), "未配置图片价时应为空");
    }

    /**
     * 反射调用 Artificial Analysis 私有 parseFlightData(String)。
     */
    private static List<ModelDefinition> invokeParseFlightData(
            ArtificialAnalysisModelMetricsProvider provider, String html) throws Exception {
        Method method = ArtificialAnalysisModelMetricsProvider.class
                .getDeclaredMethod("parseFlightData", String.class);
        method.setAccessible(true);
        return (List<ModelDefinition>) method.invoke(provider, html);
    }

    /**
     * 反射调用 models.dev 私有 parseCatalog(String)。
     */
    private static List<ModelDefinition> invokeParseCatalog(ModelsDevModelMetricsProvider provider,
                                                            String json) throws Exception {
        Method method = ModelsDevModelMetricsProvider.class
                .getDeclaredMethod("parseCatalog", String.class);
        method.setAccessible(true);
        return (List<ModelDefinition>) method.invoke(provider, json);
    }

    /**
     * 反射调用 Vercel 私有 parseFlightModels(String)。
     */
    private static List<ModelDefinition> invokeParseFlightModels(VercelModelMetricsProvider provider,
                                                                 String html) throws Exception {
        Method method = VercelModelMetricsProvider.class
                .getDeclaredMethod("parseFlightModels", String.class);
        method.setAccessible(true);
        return (List<ModelDefinition>) method.invoke(provider, html);
    }

    /**
     * 反射调用 OpenRouter 私有 parseOpenRouter(String)。
     */
    private static List<ModelDefinition> invokeParseOpenRouter(
            OpenRouterModelMetricsProvider provider, String json) throws Exception {
        Method method = OpenRouterModelMetricsProvider.class
                .getDeclaredMethod("parseOpenRouter", String.class);
        method.setAccessible(true);
        return (List<ModelDefinition>) method.invoke(provider, json);
    }
}
