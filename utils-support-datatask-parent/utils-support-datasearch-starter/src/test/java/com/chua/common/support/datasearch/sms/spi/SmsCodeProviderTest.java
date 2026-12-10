package com.chua.common.support.datasearch.sms.spi;

import com.chua.common.support.datasearch.sms.spi.impl.FreePhoneNumSmsCodeProvider;

import com.chua.common.support.datasearch.sms.model.SmsMessageInfo;
import com.chua.common.support.datasearch.sms.model.SmsPhoneInfo;
import com.chua.common.support.datasearch.sms.spi.SmsCodeProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FreePhoneNumSmsCodeProvider} 单元测试：名称、SPI 注册、
 * 号码列表页 HTML 解析、短信页 HTML 解析、验证码提取、空参守卫
 * 与内部状态容器。
 *
 * <p>离线口径：解析为私有纯函数，经反射断言；不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SmsCodeProviderTest {

    /**
     * parsePhoneList：从列表页 HTML 解析号码（国家码、属地、短信地址）。
     */
    @Test
    void parsePhoneListHtml() throws Exception {
        FreePhoneNumSmsCodeProvider provider = new FreePhoneNumSmsCodeProvider();
        String html = "<html><body>"
                + "<a href=\"https://freephonenum.com/receive-sms/be/460210041\">460210041</a>"
                + "<a href=\"https://freephonenum.com/receive-sms/us/160210042\">160210042</a>"
                + "</body></html>";

        List<SmsPhoneInfo> phones = invokeParsePhoneList(provider, html);

        assertEquals(2, phones.size(), "应解析出 2 个号码");
        SmsPhoneInfo be = phones.stream()
                .filter(p -> "BE".equals(p.getCountryCode())).findFirst().orElseThrow();
        assertEquals("460210041", be.getId());
        assertEquals("460210041", be.getPhone());
        assertEquals("比利时", be.getCountryName());
        assertEquals("https://freephonenum.com/receive-sms/be/460210041", be.getSmsUrl());
        assertEquals("US", phones.stream()
                .filter(p -> "US".equals(p.getCountryCode())).findFirst().orElseThrow()
                .getCountryCode(), "美国号码应解析出 US 国家码");
    }

    /**
     * fetchMessages：空号码或缺少短信地址时返回空列表，不发起请求。
     */
    @Test
    void fetchMessagesBlankInputsReturnEmpty() {
        FreePhoneNumSmsCodeProvider provider = new FreePhoneNumSmsCodeProvider();

        assertTrue(provider.fetchMessages(null).isEmpty(), "null 号码应返回空列表");

        SmsPhoneInfo noUrl = SmsPhoneInfo.builder().phone("460210041").build();
        assertTrue(provider.fetchMessages(noUrl).isEmpty(),
                "缺少短信地址且无法拼装时应返回空列表");
    }

    /**
     * 内部状态容器存在。
     */
    @Test
    void internalStateContainers() throws Exception {
        FreePhoneNumSmsCodeProvider provider = new FreePhoneNumSmsCodeProvider();

        assertNotNull(getField(provider, "snapshot"), "快照容器应存在");
        assertNotNull(getField(provider, "lastMessageCount"), "短信条数容器应存在");
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(SmsCodeProvider.class).getExtensions()
                        .contains("FREEPHONENUM"),
                "getExtensions 应返回大写注册名集合");
        SmsCodeProvider provider = ServiceProvider.of(SmsCodeProvider.class)
                .getExtension("freephonenum");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(FreePhoneNumSmsCodeProvider.class, provider);
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsFreephonenum() {
        assertEquals("freephonenum", new FreePhoneNumSmsCodeProvider().name());
    }

    /**
     * extractVerifyCode：中英文与纯数字验证码的提取口径。
     */
    @Test
    void extractVerifyCodePatterns() throws Exception {
        assertEquals("123456", invokeExtractVerifyCode("您的验证码：123456"),
                "中文验证码应提取数字");
        assertEquals("876543", invokeExtractVerifyCode("code: 876543"),
                "英文 code 应提取数字");
        assertEquals("4567", invokeExtractVerifyCode("Your verification code is 4567"),
                "verification code 应提取数字");
        assertEquals("1234", invokeExtractVerifyCode("plain text no code 1234"),
                "无标识时应提取独立数字段");
        assertEquals("", invokeExtractVerifyCode("no number here"), "无数字应返回空");
    }

    /**
     * parseMessages：短信页 HTML 解析（发送方、内容、验证码、归属号码）。
     */
    @Test
    void parseMessagesHtml() throws Exception {
        FreePhoneNumSmsCodeProvider provider = new FreePhoneNumSmsCodeProvider();
        String html = "<div class=\"msg\"><span class=\"font-bold\">Service</span>"
                + "<div class=\"js-msgtext\">Your code is 987654</div></div>";
        SmsPhoneInfo phone = SmsPhoneInfo.builder()
                .phone("460210041")
                .smsUrl("https://freephonenum.com/be/receive-sms/460210041")
                .build();

        List<SmsMessageInfo> messages = invokeParseMessages(provider, html, phone);

        assertEquals(1, messages.size(), "应解析出 1 条短信");
        SmsMessageInfo message = messages.get(0);
        assertEquals("460210041", message.getPhone());
        assertEquals("Service", message.getFrom());
        assertEquals("Your code is 987654", message.getContent());
        assertEquals("987654", message.getVerifyCode());
    }

    /**
     * 反射调用私有 parsePhoneList(String)。
     */
    private static List<SmsPhoneInfo> invokeParsePhoneList(FreePhoneNumSmsCodeProvider provider,
                                                          String html) throws Exception {
        Method method = FreePhoneNumSmsCodeProvider.class.getDeclaredMethod("parsePhoneList",
                String.class);
        method.setAccessible(true);
        return (List<SmsPhoneInfo>) method.invoke(provider, html);
    }

    /**
     * 反射调用私有 parseMessages(String, SmsPhoneInfo)。
     */
    private static List<SmsMessageInfo> invokeParseMessages(FreePhoneNumSmsCodeProvider provider,
                                                            String html, SmsPhoneInfo phone)
            throws Exception {
        Method method = FreePhoneNumSmsCodeProvider.class.getDeclaredMethod("parseMessages",
                String.class, SmsPhoneInfo.class);
        method.setAccessible(true);
        return (List<SmsMessageInfo>) method.invoke(provider, html, phone);
    }

    /**
     * 反射调用私有静态 extractVerifyCode(String)。
     */
    private static String invokeExtractVerifyCode(String content) throws Exception {
        Method method = FreePhoneNumSmsCodeProvider.class.getDeclaredMethod("extractVerifyCode",
                String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, content);
    }

    /**
     * 反射读取实例字段。
     */
    private static Object getField(FreePhoneNumSmsCodeProvider provider, String name)
            throws Exception {
        Field field = FreePhoneNumSmsCodeProvider.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(provider);
    }
}
