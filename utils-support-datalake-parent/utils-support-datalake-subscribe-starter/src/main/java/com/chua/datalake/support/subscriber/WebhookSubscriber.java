package com.chua.datalake.support.subscriber;

import com.chua.common.support.concurrent.offset.OffsetFlow;
import com.chua.common.support.lang.json.Json;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * HTTP 推送订阅器（出站 Hook）。
 *
 * <p>把管线处理完成的数据以 JSON POST 到外部地址，按「消费成功才推进位点」的
 * 至少一次语义执行：非 2xx、连接失败、超时都抛异常，位点保持原位等待重投。</p>
 *
 * <p>可选 {@code secret}：配置后每个请求带 {@code X-Datalake-Signature: sha256=<hex>}，
 * 值为请求体的 HMAC-SHA256，接收方用同一密钥验签即可确认来源、防重放篡改。</p>
 *
 * <p>请求体固定为：
 * <pre>{@code
 * {"subscriberId":"...","offset":123,"data":{...}}
 * }</pre>
 * 订阅方不需要理解 {@code DataEnvelope} 的内部结构。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class WebhookSubscriber extends AbstractDatalakeSubscriber {

    /**
     * 签名请求头名
     */
    public static final String SIGNATURE_HEADER = "X-Datalake-Signature";

    /**
     * 目标地址
     */
    private final String url;

    /**
     * 验签密钥，可为空（空表示不签名）
     */
    private final String secret;

    /**
     * 单次请求超时（毫秒）
     */
    private final long timeoutMillis;

    /**
     * HTTP 客户端（连接复用，线程安全）
     */
    private final HttpClient client;

    /**
     * 构造推送订阅器。
     *
     * @param subscriberId  订阅器标识
     * @param offsetFlow    位点管理器
     * @param url           推送地址（http/https）
     * @param topics        订阅主题，空集表示全量
     * @param secret        验签密钥，可为空
     * @param timeoutMillis 单次请求超时（毫秒）
     */
    public WebhookSubscriber(String subscriberId,
                             OffsetFlow offsetFlow,
                             String url,
                             Set<String> topics,
                             String secret,
                             long timeoutMillis) {
        super(subscriberId, offsetFlow, topics);
        this.url = url;
        this.secret = secret;
        this.timeoutMillis = timeoutMillis <= 0 ? 5000 : timeoutMillis;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMillis))
                .build();
    }

    @Override
    public void subscribe() {
        // 由 SubscriberManager.register 负责登记；这里只记录一次装配结果，便于排障
        log.info("[datalake-subscribe] webhook 订阅器已订阅: id={}, url={}, topics={}",
                subscriberId, url, topics);
    }

    @Override
    public void onPush(PushPayload payload) {
        if (payload == null || payload.getEnvelope() == null) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subscriberId", subscriberId);
        body.put("offset", payload.getOffset());
        body.put("data", payload.getData());
        String json = Json.toJson(body);

        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(timeoutMillis))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            String signature = sign(json);
            if (signature != null) {
                builder.header(SIGNATURE_HEADER, signature);
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("webhook 返回 HTTP " + status + "，位点不推进");
            }
            // 已留痕载荷的 offset 是全局 seq，必须按值置位而不是按条数 +1；
            // 未留痕旧载荷没有 seq 时保持原计数语义，避免历史无 seq 数据位点不动。
            if (payload.getEnvelope() != null && payload.getEnvelope().getSeq() > 0) {
                advanceTo(payload.getOffset());
            } else {
                advance();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("webhook 推送被中断", e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("webhook 推送失败: " + e.getMessage(), e);
        }
    }

    /**
     * 计算请求体签名。
     *
     * @param body 请求体 JSON
     * @return {@code sha256=<hex>}；未配置密钥返回 null
     */
    private String sign(String body) {
        if (secret == null || secret.isBlank()) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2 + 7);
            hex.append("sha256=");
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            log.warn("[datalake-subscribe] 签名失败，本次不带签名头: {}", e.getMessage());
            return null;
        }
    }
}
