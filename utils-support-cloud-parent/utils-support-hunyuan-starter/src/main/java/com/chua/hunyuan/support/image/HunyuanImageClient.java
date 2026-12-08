package com.chua.hunyuan.support.image;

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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 腾讯混元生图图片生成客户端
 *
 * <p>基于腾讯混元大模型生图 API 的 {@link ImageClient} 实现，通过 HTTP 协议
 * 调用混元生图接口。该接口返回的图片数据可能为 基础64 编码或 URL，
 * 实现中自动识别并处理两种格式。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"tencent-hunyuan", "tencent"})
public class HunyuanImageClient implements ImageClient {

    /**
     * 腾讯混元默认 API 地址
     */
    private static final String DEFAULT_URL = "https://api.hunyuan.cloud.tencent.com/v1";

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
     * 当前风格
     */
    private String style;

    /**
     * 当前推理步数
     */
    private Integer steps;

    /**
     * 构造腾讯混元生图客户端
     *
     * @param setting 客户端配置
     */
    public HunyuanImageClient(ImageClientSetting setting) {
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
     * Style
    */
    @Override
    public ImageClient style(String style) {
        this.style = style;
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
        if (StringUtils.isBlank(setting.getAppKey())) {
            throw new IllegalStateException("混元生图需要 appKey 凭据");
        }
        String actualModel = model != null ? model : "hunyuan-pro";
        String requestBody = "{\"model\":\"" + actualModel
                + "\",\"messages\":[{\"role\":\"user\",\"content\":\""
                + escapeJson(actualPrompt) + "\"}]"
                + ",\"stream\":false,\"max_tokens\":2048}";
        ClientResponse response = HttpClientFactory.of(normalizeBaseUrl())
                .path("/chat/completions")
                .header("Authorization", "Bearer " + setting.getAppKey())
                .json()
                .connectTimeout(30000)
                .readTimeout(120000)
                .body(requestBody)
                .post();
        if (response.getStatusCode() != 200) {
            throw new RuntimeException("混元生图请求失败: " + response.getStatusCode()
                    + " - " + response.getBodyString());
        }
        try {
            return parseAndDownloadImage(response.getBodyString());
        } catch (IOException e) {
            throw new RuntimeException("混元生图请求失败", e);
        }
    }

    /**
     * 解析响应并下载图片
     *
     * <p>混元生图接口返回的 content 可能是图片 URL 或 base64 编码数据，自动识别并处理。
     *
     * @param json 混元返回的 JSON 响应
     * @return BufferedImage 对象
     * @throws IOException 下载或解析失败
     */
    @SuppressWarnings("unchecked")
    private BufferedImage parseAndDownloadImage(String json) throws IOException {
        Map<String, Object> root = com.chua.common.support.lang.json.Json.fromJson(json, Map.class);
        List<Map<String, Object>> choices = (List<Map<String, Object>>) root.get("choices");
        if (CollectionUtils.isEmpty(choices)) {
            throw new RuntimeException("混元生图返回的结果为空");
        }
        Map<String, Object> message = (Map<String, Object>) choices.getFirst().get("message");
        if (message == null) {
            throw new RuntimeException("混元生图返回的 message 为空");
        }
        String content = (String) message.get("content");
        if (StringUtils.isBlank(content)) {
            throw new RuntimeException("混元生图返回的 content 为空");
        }
 // 判断 内容 是 基础64 还是 URL
        if (content.startsWith("data:image") || content.startsWith("/9j/") || content.startsWith("iVBOR")) {
 // 基础64 格式
            String base64Data = content;
            if (base64Data.contains(",")) {
                base64Data = base64Data.substring(base64Data.indexOf(",") + 1);
            }
            byte[] imageBytes = Base64.getDecoder().decode(base64Data);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (image == null) {
                throw new IOException("解析混元图片失败: Base64 内容不是可识别的图片格式");
            }
            return image;
        }
        // URL 格式
        ClientResponse imageResponse = HttpClientFactory.of(content)
                .connectTimeout(30000)
                .readTimeout(60000)
                .get();
        if (!imageResponse.isSuccess()) {
            throw new IOException("下载混元图片失败: HTTP " + imageResponse.getStatusCode());
        }
        byte[] bytes = imageResponse.getBody();
        if (bytes == null || bytes.length == 0) {
            throw new IOException("下载混元图片失败: 响应体为空");
        }
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            BufferedImage image = ImageIO.read(in);
            if (image == null) {
                throw new IOException("解析混元图片失败: 响应内容不是可识别的图片格式");
            }
            return image;
        }
    }

    /**
     * 创建任务
    */
    @Override
    public String createTask(String prompt) {
        throw new UnsupportedOperationException("腾讯混元生图不支持异步任务模式，请使用 generate() 方法同步生成");
    }

    /**
     * 查询任务
    */
    @Override
    public ImageResponse queryTask(String taskId) {
        throw new UnsupportedOperationException("腾讯混元生图不支持异步任务模式");
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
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