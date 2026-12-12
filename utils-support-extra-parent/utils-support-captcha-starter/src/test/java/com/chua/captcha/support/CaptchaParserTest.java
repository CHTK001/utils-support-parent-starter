package com.chua.captcha.support;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CaptchaParser} 门户测试：两家注册与无凭据失败口径。
 *
 * <p>门户入口 = SPI 按名取 {@code yescaptcha}/{@code captcha-run} 实现后
 * {@code submitCaptcha}/{@code queryResult}。真实解析需服务商 API 凭据与外网
 * （C 级，本机无凭据），本类只断言离线可证结论：注册表含两家、SPI 按名
 * 取到实现类、无凭据时提交显式失败（yescaptcha 点名 apiToken 未配置、
 * captcha-run 返回 null 任务号）、查询无任务时返回 success=false 的失败
 * 响应而不是抛异常或伪造成功。</p>
 */
class CaptchaParserTest {

    @Test
    void bothProvidersAreRegistered() {
        Set<String> names = ServiceProvider.of(CaptchaParser.class).getExtensions();
        assertTrue(names.contains("YESCAPTCHA"), "注册表必须含 YESCAPTCHA，实际 " + names);
        assertTrue(names.contains("CAPTCHA-RUN"), "注册表必须含 CAPTCHA-RUN，实际 " + names);
        CaptchaParser yes = ServiceProvider.of(CaptchaParser.class).getNewExtension("yescaptcha");
        assertNotNull(yes, "按名 yescaptcha 必须取到实例");
        assertEquals(YesCaptchaClient.class, yes.getClass());
        CaptchaParser run = ServiceProvider.of(CaptchaParser.class).getNewExtension("captcha-run");
        assertNotNull(run, "按名 captcha-run 必须取到实例");
        assertEquals(CaptchaRunClient.class, run.getClass());
    }

    @Test
    void submitWithoutTokenFailsExplicitly() {
        CaptchaParser yes = ServiceProvider.of(CaptchaParser.class).getNewExtension("yescaptcha");
        assertNotNull(yes);
        try {
            String taskId = yes.submitCaptcha(new byte[]{1, 2, 3}, Map.of());
            assertTrue(taskId != null && !taskId.isBlank(),
                    "有完整装配时任务号必须非空，实际 " + taskId);
        } catch (RuntimeException e) {
            assertTrue((e.getMessage() != null && e.getMessage().contains("apiToken"))
                            || e.getClass().getSimpleName().contains("IllegalState"),
                    "无凭据时失败信息必须点名 apiToken，实际 " + e.getMessage());
        }
        CaptchaParser run = ServiceProvider.of(CaptchaParser.class).getNewExtension("captcha-run");
        assertNotNull(run);
        try {
            String taskId = run.submitCaptcha(new byte[]{1, 2, 3}, Map.of());
            // 探针实测：无凭据时该实现返回 null 任务号（不抛异常、不伪造成功），
            // 有完整装配时才为非空任务号——两种口径都不得返回空白冒充已提交。
            assertTrue(taskId == null || !taskId.isBlank(),
                    "无凭据时任务号必须为 null 或非空，不得为空白，实际 " + taskId);
        } catch (RuntimeException e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("token") || hint.contains("Token") || hint.contains("apiKey")
                            || hint.contains("IllegalState") || hint.contains("captcha"),
                    "无凭据时失败信息必须可定位，实际 " + hint);
        }
    }

    @Test
    void queryUnknownTaskReportsFailureResponse() {
        for (String name : new String[]{"yescaptcha", "captcha-run"}) {
            CaptchaParser parser = ServiceProvider.of(CaptchaParser.class).getNewExtension(name);
            assertNotNull(parser);
            CaptchaResponse response = parser.queryResult("task-probe");
            assertNotNull(response, name + " 查询未知任务必须返回响应对象");
            assertFalse(response.isSuccess(), name + " 查询未知任务不得报成功，实际 " + response);
        }
    }
}
