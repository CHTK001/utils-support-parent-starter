package com.chua.microsoft.support.image;

import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.image.ImageClientSetting;
import com.chua.common.support.ai.image.ImageResponse;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * Azure 打开AI DALL-E 图片生成客户端
 *
 * <p>基于 Azure OpenAI Service Images generation API 的 {@link ImageClient} 实现，
 * 通过 HTTP 协议调用 DALL-E 3 / DALL-E 2 模型进行图片生成，兼容 打开AI 接口格式。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"microsoft", "azure"})
public class MicrosoftImageClient implements ImageClient {

    /**
     * Azure 打开AI 默认 API 地址
     */
    private static final String DEFAULT_URL = "https://api.openai.azure.com";

    /**
     * API 版本参数
     */
    private static final String API_VERSION = "2024-02-01";

    /**
     * 客户端配置
     */
    private final ImageClientSetting setting;

    /**
     * 当前使用的模型名称
     */
    private String model;

    /**
     * 当前图片宽度
     */
    private Integer width;

    /**
     * 当前图片高度
     */
    private Integer height;

    /**
     * 当前提示词
     */
    private String prompt;

    /**
     * 当前反向提示词
     */
    private String negativePrompt;

    /**
     * 当前质量等级
     */
    private String quality;

    /**
     * 当前风格
     */
    private String style;

    /**
     * 当前随机种子
     */
    private Long seed;

    /**
     * 当前推理步数
     */
    private Integer steps;

    /**
     * 构造 Azure 打开AI DALL-E 图片生成客户端
     *
     * @param setting 客户端配置
     */
    public MicrosoftImageClient(ImageClientSetting setting) {
        this.setting = setting;
        this.model = setting.getModel();
        this.width = setting.getWidth();
        this.height = setting.getHeight();
    }

    /**
     * 模型
    */
    @Override
    public ImageClient model(String model) {
        this.model = model;
        return this;
    }

    /**
     * 获取大小
    */
    @Override
    public ImageClient size(int width, int height) {
        this.width = width;
        this.height = height;
        return this;
    }

    /**
     * 提示符
    */
    @Override
    public ImageClient prompt(String prompt) {
        this.prompt = prompt;
        return this;
    }

    /**
     * negative提示符
    */
    @Override
    public ImageClient negativePrompt(String negativePrompt) {
        this.negativePrompt = negativePrompt;
        return this;
    }

    /**
     * Quality
    */
    @Override
    public ImageClient quality(String quality) {
        this.quality = quality;
        return this;
    }

    /**
     * Style
    */
    @Override
    public ImageClient style(String style) {
        this.style = style;
        return this;
    }

    /**
     * Seed
    */
    @Override
    public ImageClient seed(Long seed) {
        this.seed = seed;
        return this;
    }

    /**
     * Steps
    */
    @Override
    public ImageClient steps(Integer steps) {
        this.steps = steps;
        return this;
    }

    /**
     * 引用镜像
    */
    @Override
    public ImageClient referenceImage(byte[] image) {
        throw new UnsupportedOperationException("该服务商不支持参考图");
    }

    /**
     * 引用镜像
    */
    @Override
    public ImageClient referenceImage(BufferedImage image) {
        throw new UnsupportedOperationException("该服务商不支持参考图");
    }

    /**
     * 镜像strength
    */
    @Override
    public ImageClient imageStrength(double strength) {
        throw new UnsupportedOperationException("该服务商不支持参考图强度");
    }

    /**
     * control类型
    */
    @Override
    public ImageClient controlType(String controlType) {
        throw new UnsupportedOperationException("该服务商不支持ControlNet");
    }

/**
 * Generate
*/
    @Override
public BufferedImage generate(String prompt) {
        String actualPrompt = prompt != null ? prompt : this.prompt;
        if (StringUtils.isBlank(actualPrompt)) {
            throw new IllegalArgumentException("提示词不能为空");
        }
        String appKey = setting.getAppKey();
        if (StringUtils.isBlank(appKey)) {
            throw new IllegalStateException("Azure OpenAI 需要 api-key 凭据");
        }
        // Azure OpenAI 由资源部署决定模型，请求体不含 model 字段；model(...) 仅作本地标识
        String sizeStr = buildSize();
        // 构建请求体
        var bodyBuilder = new StringBuilder();
        bodyBuilder.append("{\"prompt\":\"").append(escapeJson(actualPrompt))
                .append("\",\"n\":1")
                .append(",\"size\":\"").append(sizeStr).append("\"");
        if (StringUtils.isNotBlank(quality)) {
            bodyBuilder.append(",\"quality\":\"").append(quality).append("\"");
        }
        if (StringUtils.isNotBlank(style)) {
            bodyBuilder.append(",\"style\":\"").append(style).append("\"");
        }
        bodyBuilder.append(",\"response_format\":\"url\"}");
        String requestBody = bodyBuilder.toString();
        ClientResponse response = HttpClientFactory.of(normalizeBaseUrl())
                .path("/openai/images/generations?api-version=" + API_VERSION)
                .header("api-key", appKey)
                .json()
                .connectTimeout(30000)
                .readTimeout(120000)
                .body(requestBody)
                .post();
        if (response.getStatusCode() != 200) {
            throw new RuntimeException("Azure OpenAI 图片生成请求失败: " + response.getStatusCode()
                    + " - " + response.getBodyString());
        }
        try {
            return parseAndDownloadImage(response.getBodyString());
        } catch (IOException e) {
            throw new RuntimeException("Azure OpenAI 图片生成请求失败", e);
        }
    }

    /**
     * 解析响应并下载图片
     *
     * @param json Azure 打开AI 返回的 JSON 响应
     * @return BufferedImage 对象
     * @throws IOException 下载或解析失败
     */
    @SuppressWarnings("unchecked")
    private BufferedImage parseAndDownloadImage(String json) throws IOException {
        Map<String, Object> root = com.chua.common.support.lang.json.Json.fromJson(json, Map.class);
        List<Map<String, Object>> data = (List<Map<String, Object>>) root.get("data");
        if (CollectionUtils.isEmpty(data)) {
            throw new RuntimeException("Azure OpenAI 返回的图片数据为空");
        }
        String imageUrl = (String) data.getFirst().get("url");
        if (StringUtils.isBlank(imageUrl)) {
            throw new RuntimeException("Azure OpenAI 返回的图片 URL 为空");
        }
        ClientResponse imageResponse = HttpClientFactory.of(imageUrl)
                .connectTimeout(30000)
                .readTimeout(60000)
                .get();
        if (!imageResponse.isSuccess()) {
            throw new IOException("下载 Azure 图片失败: HTTP " + imageResponse.getStatusCode());
        }
        byte[] bytes = imageResponse.getBody();
        if (bytes == null || bytes.length == 0) {
            throw new IOException("下载 Azure 图片失败: 响应体为空");
        }
        BufferedImage image;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            image = ImageIO.read(in);
        }
        if (image == null) {
            throw new IOException("下载 Azure 图片失败: 内容无法解码为图片");
        }
        return image;
    }

    /**
     * 创建任务
    */
    @Override
    public String createTask(String prompt) {
        throw new UnsupportedOperationException("Azure OpenAI DALL-E 不支持异步任务模式，请使用 generate() 方法同步生成");
    }

    /**
     * 查询任务
    */
    @Override
    public ImageResponse queryTask(String taskId) {
        throw new UnsupportedOperationException("Azure OpenAI DALL-E 不支持异步任务模式");
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
    }

    /**
     * 模型
    */
    @Override
    public List<ModelDefinition> models() {
        throw new UnsupportedOperationException("Azure OpenAI 不支持模型列表查询");
    }

    /**
     * 构建图片尺寸字符串
     *
     * @return 如 "1024x1024"
     */
    private String buildSize() {
        int w = width != null ? width : 1024;
        int h = height != null ? height : 1024;
        return w + "x" + h;
    }

    /**
     * 规范化 API 基础地址
     *
     * @return 规范化后的 URL
     */
    private String normalizeBaseUrl() {
        String url = setting.getBaseUrl();
        if (StringUtils.isBlank(url)) {
            url = DEFAULT_URL;
        }
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * 转义 JSON 字符串中的特殊字符
     *
     * @param input 原始字符串
     * @return 转义后的字符串
     */
    private static String escapeJson(String input) {
        return input.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}