package com.chua.captcha.verify;

import com.chua.common.support.lang.algorithm.crypto.Base32;
import com.chua.common.support.lang.algorithm.otp.DefaultTotpGenerator;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 登录验证门户测试：图形验证码、动态口令与第三方路由。
 *
 * <p>全部走真实实现：图形验证码用真实的内存答案存储，动态口令用真实的 TOTP 生成器，
 * 断言落在业务结论上（通过/失败、一次性、过期、容差窗口）。</p>
 *
 * @author CH
 * @since 4.0.0
 */
class VerificationsTest {

    private static final String SECRET = Base32.encode("chua-captcha-verify-secret".getBytes());

    @Test
    void typesCoverLocalAndThirdParty() {
        var types = Verifications.types();
        assertTrue(types.contains("GRAPHICAL"), "缺少图形验证码: " + types);
        assertTrue(types.contains("TOTP"), "缺少动态口令: " + types);
        assertTrue(types.contains("TURNSTILE"), "缺少第三方实现: " + types);
        assertTrue(Verifications.supports("image"));
        assertTrue(Verifications.supports("authenticator"));
        assertFalse(Verifications.supports("does-not-exist"));
    }

    @Test
    void graphicalPassesAndIsOneShot() {
        MemoryCaptchaCodeStore store = new MemoryCaptchaCodeStore();
        store.save("k1", "AbC4", 60_000);
        VerificationConfig config = VerificationConfig.of(store);

        CaptchaVerifyResult first = Verifications.verify("graphical",
                VerificationRequest.graphical("k1", "abc4"), config);
        assertTrue(first.success(), first.message());
        assertNull(store.get("k1"), "通过后答案必须被删除，避免同一张验证码被重复使用");

        CaptchaVerifyResult second = Verifications.verify("graphical",
                VerificationRequest.graphical("k1", "abc4"), config);
        assertFalse(second.success());
        assertEquals("EXPIRED", second.code());
    }

    @Test
    void graphicalKeepsAnswerAfterMismatchSoUserCanRetry() {
        MemoryCaptchaCodeStore store = new MemoryCaptchaCodeStore();
        store.save("k2", "AbC4", 60_000);
        VerificationConfig config = VerificationConfig.of(store);

        CaptchaVerifyResult wrong = Verifications.verify("graphical",
                VerificationRequest.graphical("k2", "zzzz"), config);
        assertFalse(wrong.success());
        assertEquals("MISMATCH", wrong.code());
        assertNotNull(store.get("k2"), "输错不应删除答案，否则用户必须刷新图片");

        assertTrue(Verifications.verify("graphical",
                VerificationRequest.graphical("k2", "ABC4"), config).success());
    }

    @Test
    void graphicalExpiresAfterTtl() throws InterruptedException {
        MemoryCaptchaCodeStore store = new MemoryCaptchaCodeStore();
        store.save("k3", "1234", 20);
        Thread.sleep(40);
        CaptchaVerifyResult result = Verifications.verify("graphical",
                VerificationRequest.graphical("k3", "1234"), VerificationConfig.of(store));
        assertFalse(result.success());
        assertEquals("EXPIRED", result.code());
    }

    @Test
    void graphicalWithoutStoreFailsWithReadableCode() {
        CaptchaVerifyResult result = Verifications.verify("graphical",
                VerificationRequest.graphical("k4", "1234"), new VerificationConfig(null, null));
        assertFalse(result.success());
        assertEquals("STORE_MISSING", result.code());
    }

    @Test
    void graphicalWithoutCodeFailsBeforeTouchingStore() {
        MemoryCaptchaCodeStore store = new MemoryCaptchaCodeStore();
        store.save("k5", "1234", 60_000);
        CaptchaVerifyResult result = Verifications.verify("graphical",
                VerificationRequest.graphical("k5", "  "), VerificationConfig.of(store));
        assertFalse(result.success());
        assertEquals("EMPTY_CODE", result.code());
        assertNotNull(store.get("k5"));
    }

    @Test
    void totpAcceptsCurrentAndAdjacentWindows() {
        VerificationConfig config = VerificationConfig.of(Map.of(), null);
        DefaultTotpGenerator generator = new DefaultTotpGenerator(Base32.decode(SECRET));

        CaptchaVerifyResult current = Verifications.verify("totp",
                VerificationRequest.totp(SECRET, generator.generateTOTP(Base32.decode(SECRET), 6)), config);
        assertTrue(current.success(), current.message());

        String previous = generator.at(System.currentTimeMillis() - 30_000);
        CaptchaVerifyResult adjacent = Verifications.verify("totp",
                VerificationRequest.totp(SECRET, previous), config);
        assertTrue(adjacent.success(), "前后一个时间窗内应容忍手机时钟偏差");

        String farAway = generator.at(System.currentTimeMillis() - 30_000L * 10);
        CaptchaVerifyResult stale = Verifications.verify("totp",
                VerificationRequest.totp(SECRET, farAway), config);
        assertFalse(stale.success());
        assertEquals("MISMATCH", stale.code());
    }

    @Test
    void totpRejectsMissingSecretAndBadCode() {
        CaptchaVerifyResult noSecret = Verifications.verify("totp",
                VerificationRequest.totp("", "123456"), VerificationConfig.of(Map.of(), null));
        assertFalse(noSecret.success());
        assertEquals("SECRET_MISSING", noSecret.code());

        CaptchaVerifyResult empty = Verifications.verify("totp",
                VerificationRequest.totp(SECRET, ""), VerificationConfig.of(Map.of(), null));
        assertFalse(empty.success());
        assertEquals("EMPTY_CODE", empty.code());
    }

    @Test
    void thirdPartyTypesAreRoutedToProviderPortal() {
        CaptchaVerifyResult emptyToken = Verifications.verify("turnstile",
                VerificationRequest.thirdParty("", null), VerificationConfig.of(Map.of(), null));
        assertFalse(emptyToken.success());
        assertEquals("EMPTY_TOKEN", emptyToken.code());
    }

    @Test
    void unknownTypeFailsWithUnsupported() {
        CaptchaVerifyResult result = Verifications.verify("sms-puzzle",
                VerificationRequest.graphical("k", "1"), VerificationConfig.of(Map.of(), null));
        assertFalse(result.success());
        assertEquals("UNSUPPORTED", result.code());
    }

    @Test
    void memoryStoreEvictsAndPurges() {
        MemoryCaptchaCodeStore store = new MemoryCaptchaCodeStore(2);
        store.save("a", "1", 60_000);
        store.save("b", "2", 60_000);
        store.save("c", "3", 60_000);
        assertEquals(2, store.size(), "超容量应按最早过期项淘汰");
        assertTrue(store.get("a") == null || store.get("b") == null);

        store.save("d", "4", 1);
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertNull(store.get("d"), "过期项读取时应被清理");
    }
}
