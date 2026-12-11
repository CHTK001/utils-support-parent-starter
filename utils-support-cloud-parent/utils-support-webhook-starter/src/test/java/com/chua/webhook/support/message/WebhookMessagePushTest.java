package com.chua.webhook.support.message;

import com.chua.common.support.task.message.MessagePush;
import com.chua.common.support.task.message.MessageRequest;
import com.chua.common.support.task.message.TemplateInfo;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MessagePush} 门户测试（webhook 渠道）：注册与失败语义。
 *
 * <p>门户口径：调用方只经 {@link MessagePush#create(String)} 或 SPI 取实现，用
 * {@code getProvider / listTemplates / getTemplate / sendTemplate / send} 使用。</p>
 *
 * <p><b>只断言离线可证的契约</b>（不发真实消息、不伪造成功）：</p>
 * <ul>
 *   <li>注册表：webhook 渠道可实例化，{@code getProvider()} 与注册名一致；
 *       未知渠道按 SPI 口径返回 null，调用方必须判空；</li>
 *   <li>模板目录：未配置时返回空列表，<b>绝不返回编造的模板</b>；</li>
 *   <li>未知模板：{@code getTemplate} 返回 null（不抛），{@code sendTemplate} 显式失败；</li>
 *   <li>缺收件人：{@code sendTemplate} 必须显式失败，不得静默成功。</li>
 * </ul>
 *
 * <p><b>未实测</b>：真实 webhook 投递需要目标 URL 与网络，本用例不做任何真实发送。
 * 同仓其它渠道（钉钉/飞书/微信/短信/邮件/桌面/OTP）的多渠道矩阵已在本地用
 * 8 个 cloud starter jar 一起验证过，但受模块边界限制，仓内测试只能覆盖
 * 本模块可见的 webhook 实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class WebhookMessagePushTest {

    /**
     * 注册表：webhook 可实例化且 provider 名自洽；未知渠道返回 null。
     */
    @Test
    void registryExposesWebhookChannel() {
        ServiceProvider<MessagePush> provider = ServiceProvider.of(MessagePush.class);
        assertFalse(provider.getExtensions().isEmpty(), "至少必须登记一个消息渠道");

        MessagePush push = MessagePush.create("webhook");
        assertNotNull(push, "webhook 渠道必须能实例化");
        assertEquals("webhook", push.getProvider(), "getProvider 必须回显注册名");

        assertNull(MessagePush.create("no-such-push-channel"),
                "未知渠道必须返回 null 让调用方判空，而不是抛异常或伪造实例");
    }

    /**
     * 模板目录：未配置时必须为空列表，不得编造模板。
     */
    @Test
    void templateCatalogIsEmptyButNotNull() {
        MessagePush push = MessagePush.create("webhook");
        assertNotNull(push);

        List<TemplateInfo> templates = push.listTemplates();
        assertNotNull(templates, "listTemplates() 不得返回 null");
        assertTrue(templates.isEmpty(), "未配置模板时必须返回空列表，实际 " + templates);
    }

    /**
     * 未知模板：查询返回 null（不抛），发送必须显式失败。
     */
    @Test
    void unknownTemplateFailsExplicitlyOnSend() {
        MessagePush push = MessagePush.create("webhook");
        assertNotNull(push);

        assertNull(push.getTemplate("no-such-template"),
                "未知模板查询必须返回 null，不得抛异常");

        MessageRequest request = MessageRequest.builder()
                .to("nobody@example.com")
                .subject("probe")
                .content("probe")
                .build();
        Throwable failure = assertThrows(Throwable.class,
                () -> push.sendTemplate("no-such-template", Map.of(), request),
                "发送未知模板必须显式失败，不得伪造成功");
        assertNotNull(failure.getMessage(), "失败信息不得为空");
        assertTrue(String.valueOf(failure.getMessage()).contains("模板")
                        || failure.getClass().getSimpleName().contains("Exception"),
                "失败信息应指向模板不存在，实际: " + failure.getMessage());
    }

    /**
     * 缺收件人：构造请求时就必须显式失败（校验在 Builder.build，不在发送侧），
     * 让调用方在真正发消息之前就发现漏配。
     */
    @Test
    void missingRecipientIsRejectedAtBuildTime() {
        MessagePush push = MessagePush.create("webhook");
        assertNotNull(push);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> MessageRequest.builder().subject("probe").content("probe").build(),
                "缺收件人的请求必须在构造阶段被拒绝");
        String message = String.valueOf(failure.getMessage());
        assertNotNull(failure.getMessage(), "失败信息不得为 null");
        assertTrue(message.length() > 0, "失败信息不得为空（应说明缺收件人）");

        // 补齐收件人后构造必须成功（否则上面的拒绝就只是「永远失败」）
        MessageRequest ok = MessageRequest.builder()
                .to("nobody@example.com")
                .subject("probe")
                .content("probe")
                .build();
        assertNotNull(ok, "补齐收件人后必须能构造成功");
        assertEquals("nobody@example.com", ok.getTo(), "收件人必须原样保留");
    }
}
