package com.chua.openai.support.image;

import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.image.ImageClientSetting;
import com.chua.common.support.ai.image.ImageResponse;
import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.lang.json.JsonObject;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientBuilder;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 打开AI 图片生成客户端。
 *
 * <p>基于 OpenAI DALL-E API 的 {@link ImageClient} 实现，支持 OpenAI 兼容接口的
 * 所有服务商（如 打开AI、silicon流、sense时间 等）。
 *
 * <p>通过 HTTP 协议直接调用 {@code /images/generations} 接口生成图片，
 * 返回的图片 URL 会被自动下载并解析为 {@link BufferedImage}。
 *
 * <p>通过 SPI 机制注册以下别名：
 * <ul>
 *   <li>openai — OpenAI 官方（DALL-E 系列）</li>
 *   <li>siliconflow — 硅基流动</li>
 *   <li>sensetime — 商汤科技</li>
 *   <li>github — GitHub Models</li>
 *   <li>gitee — Gitee AI</li>
 * </ul>
 *
 * <p>MiniMax（海螺）等 OpenAI 兼容生图渠道经 {@code GenerateSpiRouter} 归一到本实现：
 * 其 {@code /v1/images/generations} 与 OpenAI 同形（Bearer 鉴权、{@code data[].url}），
 * {@code response_format} 默认即 {@code url}，无需特判。</p>
 *
 * <p>调用示例：
 * <pre>{@code
 *   BufferedImage image = ImageClient.create("openai", "sk-xxx")
 *       .model("dall-e-3")
 *       .prompt("一只可爱的猫")
 *       .size(1024, 1024)
 *       .generate();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"openai", "siliconflow", "sensetime", "github", "gitee"})
public class OpenAiImageClient implements ImageClient {

    /**
     * 打开AI 默认 API 地址
     */
    private static final String DEFAULT_URL = "https://api.openai.com/v1";

    /**
     * 客户端配置
     */
    private final ImageClientSetting setting;

    /**
     * 当前使用的模型名称（如 dall-e-3、dall-e-2）
     */
    private String model;

    /**
     * 生成图片宽度（像素）
     */
    private Integer width;

    /**
     * 生成图片高度（像素）
     */
    private Integer height;

    /**
     * 提示词（未通过方法参数传入时使用此值）
     */
    private String prompt;

    /**
     * 图片质量（如 "标准"、"hd"），仅 DALL-E 3 支持
     */
    private String quality;

    /**
     * 图片风格（如 "vivid"、"natural"），仅 DALL-E 3 支持
     */
    private String style;

    /**
     * 参考图字节（图生图）。为空表示纯文生图。
     */
    private byte[] referenceImage;

    /**
     * 参考图 MIME 类型，缺省 PNG。
     */
    private String referenceImageMime = "image/png";

    /**
     * 构造 打开AI 图片生成客户端。
     *
     * @param setting 客户端配置
     */
    public OpenAiImageClient(ImageClientSetting setting) {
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
     * 引用镜像：以 {@code image} 数组携带（图生图）。
     *
     * <p>OpenAI 兼容渠道（如 Agnes）的图生图在 {@code /images/generations} 的请求体里
     * 直接带 {@code image: [DataURI]}，不是 multipart，也不需要另起 edit 接口。</p>
     */
    @Override
    public ImageClient referenceImage(byte[] image) {
        this.referenceImage = image == null ? null : image.clone();
        this.referenceImageMime = "image/png";
        return this;
    }
    /**
     * 引用镜像：编码为 PNG 后同上。
     */
    @Override
    public ImageClient referenceImage(BufferedImage image) {
        if (image == null) {
            this.referenceImage = null;
            return this;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            this.referenceImage = out.toByteArray();
            this.referenceImageMime = "image/png";
        } catch (IOException e) {
            throw new IllegalStateException("参考图编码失败: " + e.getMessage(), e);
        }
        return this;
    }
    /**
     * 支持参考图：参考图以 {@code image} 数组随请求下发（图生图）。
     *
     * @return {@code true}
     */
    @Override
    public boolean supportsReferenceImage() {
        return true;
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
     * 参考图请求载荷：Data URI 数组。
     *
     * <p>OpenAI 兼容的图生图以 {@code image} 数组携带输入图，元素可为公网 URL 或
     * Data URI（Agnes 两种都收）。这里统一编码为 Data URI，避免依赖外链可访问性；
     * 多图合成时按传入顺序排列。</p>
     *
     * @return 载荷列表；无参考图时返回空列表
     */
    private List<String> referenceImagePayload() {
        if (referenceImage == null || referenceImage.length == 0) {
            return List.of();
        }
        List<String> payload = List.of("data:" + referenceImageMime + ";base64,"
                + Base64.getEncoder().encodeToString(referenceImage));
        // 一次性消费：解析器缓存客户端实例（5 分钟）复用，参考图残留在字段里会把
        // 上一个任务的参考图串进下一个任务（串图），载荷构建后必须立即清空。
        this.referenceImage = null;
        this.referenceImageMime = "image/png";
        return payload;
    }

    /**
     * Generate
    */
    @Override
    public BufferedImage generate(String prompt) {
        // 优先使用方法参数，其次使用链式设置的值
        String actualPrompt = prompt != null ? prompt : this.prompt;
        if (StringUtils.isBlank(actualPrompt)) {
            throw new IllegalArgumentException("提示词不能为空");
        }

 // 构建 打开AI 图片生成请求体
        List<String> imagePayload = referenceImagePayload();
        String requestBody = JsonObject.create()
                .fluentPut("model", model != null ? model : "dall-e-3")
                .fluentPut("prompt", actualPrompt)
                .fluentPut("n", 1)
                .fluentPut("size", buildSize())
                .fluentPut(StringUtils.isNotBlank(quality), "quality", quality)
                // 刻意不发 style：多数 OpenAI 兼容渠道（如 Agnes）不认该参数，
                // 会把整个请求判 400「style is not supported」。
                // 风格语义应由调用方拼进 prompt 描述，而不是当作独立入参。
                .fluentPut(!imagePayload.isEmpty(), "image", imagePayload)
                .toJSONString();
        ClientResponse resp;
        HttpClientBuilder builder = HttpClientFactory.of(normalizeBaseUrl())
                .path("/images/generations")
                .json()
                .body(requestBody)
                .connectTimeout(120000)
                // 生图是同步长请求（MiniMax 官方示例建议超时 600s）；readTimeout 若沿用
                // HttpClientBuilder 默认 30s，正常出图（常见 10~60s+，4K 更久）会被误杀成超时。
                .readTimeout(600000);
        // 认证头统一由 AuthHeaders 决策：上游客制头（如 Dots 的 api-key）与免鉴权方案
        // 都不能靠硬编码 Bearer 表达。
        Map.Entry<String, String> auth = AuthHeaders.resolve(
                setting.getAuthScheme(), setting.getAuthHeader(), setting.getAuthPrefix(), setting.getAppKey());
        if (auth != null) {
            builder.header(auth.getKey(), auth.getValue());
        }
        resp = builder.post();
        if (!resp.isSuccess()) {
            throw new RuntimeException("图片生成请求失败: " + resp.getStatusCode() + " - " + resp.getBodyString());
        }
        return parseAndDownloadImage(resp.getBodyString());
    }

    /**
     * 解析 打开AI 图片生成响应并下载图片。
     *
     * <p>从 JSON 响应中提取图片 URL，然后通过 HTTP GET 下载图片数据，
     * 最后解析为 {@link BufferedImage} 对象。
     *
     * @param json 打开AI 返回的 JSON 响应字符串
     * @return 生成的图片
     * @throws RuntimeException 图片数据为空、URL 为空、下载失败或解析失败时抛出
     */
    @SuppressWarnings("unchecked")
    private BufferedImage parseAndDownloadImage(String json) {
        // 解析 JSON 响应，提取图片 URL
        Map<String, Object> root = com.chua.common.support.lang.json.Json.fromJson(json, Map.class);
        List<Map<String, Object>> data = (List<Map<String, Object>>) root.get("data");
        if (CollectionUtils.isEmpty(data)) {
            throw new RuntimeException("返回的图片数据为空");
        }
        Map<String, Object> first = data.getFirst();
        String imageUrl = (String) first.get("url");
        if (StringUtils.isBlank(imageUrl)) {
            // 兼容 response_format=b64_json 的渠道（如 OpenAI gpt-image-1）：
            // 该形态不回 url，直接解码 Base64 数据，不再发起下载。
            String b64 = (String) first.get("b64_json");
            if (StringUtils.isNotBlank(b64)) {
                BufferedImage decoded;
                try {
                    decoded = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(b64)));
                } catch (Exception e) {
                    throw new RuntimeException("解析 b64_json 图片数据失败", e);
                }
                if (decoded == null) {
                    throw new RuntimeException("解析 b64_json 图片数据失败");
                }
                return decoded;
            }
            throw new RuntimeException("返回的图片 URL 为空");
        }

        // 下载图片（生图渠道的 CDN 地址，4K 大图可能数 MB，读超时同样放宽）
        ClientResponse imgResp = HttpClientFactory.of(imageUrl)
                .connectTimeout(60000)
                .readTimeout(120000)
                .get();
        if (!imgResp.isSuccess()) {
            throw new RuntimeException("下载图片失败: " + imgResp.getStatusCode());
        }

 // 解析为 缓冲镜像
        BufferedImage decoded = null;
        if (imgResp.getBody() != null && imgResp.getBody().length > 0) {
            try {
                decoded = ImageIO.read(new ByteArrayInputStream(imgResp.getBody()));
            } catch (Exception e) {
                throw new RuntimeException("解析图片失败", e);
            }
        }
        if (decoded == null) {
            throw new RuntimeException("解析图片失败");
        }
        return decoded;
    }

    /**
     * 创建任务
    */
    @Override
    public String createTask(String prompt) {
        throw new UnsupportedOperationException("请使用 generate() 方法同步生成图片");
    }

    /**
     * 查询任务
    */
    @Override
    public ImageResponse queryTask(String taskId) {
        throw new UnsupportedOperationException("不支持异步任务查询，请使用 generate() 方法同步生成");
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
 // 使用 http客户端工厂 创建的 HTTP 客户端由框架自动管理，无需手动关闭
    }

    /**
     * 构建图片尺寸参数。
     *
     * <p>将 width 和 height 拼接为 {@code "宽x高"} 格式的字符串，
     * 如 {@code "1024x1024"}。未设置时默认返回 {@code "1024x1024"}。
     *
     * @return 尺寸字符串
     */
    private String buildSize() {
        int w = width != null ? width : 1024;
        int h = height != null ? height : 1024;
        return w + "x" + h;
    }

    /**
     * 规范化 API 基础地址。
     *
     * <p>移除末尾多余的斜杠，若未配置则使用默认地址。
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
}