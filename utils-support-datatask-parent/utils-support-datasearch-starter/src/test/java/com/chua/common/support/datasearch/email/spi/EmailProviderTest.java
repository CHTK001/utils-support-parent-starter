package com.chua.common.support.datasearch.email.spi;

import com.chua.common.support.datasearch.email.spi.impl.FceEmailProvider;

import com.chua.common.support.datasearch.email.spi.EmailProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FceEmailProvider} 单元测试：名称、SPI 注册、无 Key 守卫、
 * OTP 提取与 API Key 解析口径。
 *
 * <p>离线口径：无 Key 时创建/收取直接返回空，不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class EmailProviderTest {

    /**
     * 系统属性名：FCE API Key。
     */
    private static final String PROP_API_KEY = "fce.api.key";

    /**
     * 环境变量名：FCE API Key。
     */
    private static final String ENV_API_KEY = "FCE_API_KEY";

    @AfterEach
    void clearApiKeyProperty() {
        System.clearProperty(PROP_API_KEY);
    }

    /**
     * 未配置 API Key 时创建邮箱返回空，不发起请求。
     */
    @Test
    void createEmailWithoutApiKeyReturnsNull() throws Exception {
        FceEmailProvider provider = new FceEmailProvider();
        setApiKey(provider, null);

        assertNull(provider.createEmail(), "无 Key 应直接返回空");
    }

    /**
     * SPI 注册：索引含本实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(EmailProvider.class).getExtensions().contains("FCE"),
                "getExtensions 应返回大写注册名集合");
        EmailProvider provider = ServiceProvider.of(EmailProvider.class).getExtension("fce");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(FceEmailProvider.class, provider);
    }

    /**
     * API Key：系统属性缺失时回落环境变量。
     */
    @Test
    void resolveApiKeyFallsBackToEnvVar() throws Exception {
        System.clearProperty(PROP_API_KEY);
        String expected = System.getenv(ENV_API_KEY);

        assertEquals(expected, invokeResolveApiKey(), "系统属性缺失时应回落环境变量");
    }

    /**
     * OTP 提取：3+3 格式、6 位数字与空输入口径。
     */
    @Test
    void extractOtpFormats() {
        assertEquals("ABC123", FceEmailProvider.extractOtp("Your code is ABC-123"),
                "3+3 格式应去掉连字符拼接");
        assertEquals("654321", FceEmailProvider.extractOtp("verification code 654321"),
                "6 位数字应原样提取");
        assertNull(FceEmailProvider.extractOtp(null), "null 应返回空");
        assertNull(FceEmailProvider.extractOtp("hello world"), "无验证码应返回空");
    }

    /**
     * 空邮箱或无 Key 时收取返回空列表，不发起请求。
     */
    @Test
    void fetchEmailsNullEmailReturnsEmpty() throws Exception {
        FceEmailProvider provider = new FceEmailProvider();
        setApiKey(provider, null);

        assertTrue(provider.fetchEmails(null).isEmpty(), "null 邮箱应返回空列表");
        assertTrue(provider.fetchEmails("a@b.com").isEmpty(), "无 Key 应返回空列表");
    }

    /**
     * API Key：系统属性优先。
     */
    @Test
    void resolveApiKeyPrefersSystemProperty() throws Exception {
        System.setProperty(PROP_API_KEY, "sys-key");

        assertEquals("sys-key", invokeResolveApiKey(), "系统属性应优先返回");
    }

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsFce() {
        assertEquals("fce", new FceEmailProvider().name());
    }

    /**
     * 反射把实例的 apiKey 置空，避免环境变量存在时触发网络。
     */
    private static void setApiKey(FceEmailProvider provider, String value) throws Exception {
        Field field = FceEmailProvider.class.getDeclaredField("apiKey");
        field.setAccessible(true);
        field.set(provider, value);
    }

    /**
     * 反射调用私有静态 resolveApiKey()。
     */
    private static String invokeResolveApiKey() throws Exception {
        Method method = FceEmailProvider.class.getDeclaredMethod("resolveApiKey");
        method.setAccessible(true);
        return (String) method.invoke(null);
    }
}
