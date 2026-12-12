package com.chua.common.support.mock;

import com.chua.common.support.spi.ServiceProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MockString} 门户测试：本地两实现（信用卡号 + 用户画像）真实生成语义。
 *
 * <p>门户入口 = {@code ServiceProvider.of(MockString.class).getExtension(name)}
 * （索引为全类名登记，{@code getExtensions()} 返回类名键）；
 * 生成环境走 {@link MockEnvironment}（{@code of(seed)} 固定随机源可复现）。
 * 断言落在独立验算上：卡号 Luhn 校验、卡组织前缀与位数、固定种子确定性、
 * 画像 JSON 字段完整、身份证校验位（GB 11643-1999 加权）、手机号 11 位。</p>
 */
class MockStringTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    private static boolean luhnOk(String digits) {
        int sum = 0;
        boolean alternate = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alternate) {
                n *= 2;
                if (n > 9) {
                    n -= 9;
                }
            }
            sum += n;
            alternate = !alternate;
        }
        return sum % 10 == 0;
    }

    private static boolean idNumberOk(String id) {
        if (id == null || id.length() != 18) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (id.charAt(i) - '0') * ID_WEIGHTS[i];
        }
        char[] expected = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};
        return id.charAt(17) == expected[sum % 11];
    }

    private static MockString byName(String name) {
        MockString mock = ServiceProvider.of(MockString.class).getExtension(name);
        assertNotNull(mock, name + " 实现必须已注册");
        return mock;
    }

    @Test
    void bothImplementationsAreRegistered() {
        Set<String> names = ServiceProvider.of(MockString.class).getExtensions();
        assertEquals(8, names.size(), "注册表必须含 2 实现共 8 个别名，实际 " + names);
        assertEquals(CreditCardMockString.class, byName("creditcard").getClass());
        assertEquals(CreditCardMockString.class, byName("credit-card-no").getClass());
        assertEquals(UserProfileMockString.class, byName("user-profile").getClass());
        assertEquals(UserProfileMockString.class, byName("profile").getClass());
    }

    @Test
    void creditCardsPassLuhnWithVendorPrefixes() {
        MockString card = byName("creditcard");
        assertCard(card, "visa", 16, "4");
        assertCard(card, "mastercard", 16, null);
        assertCard(card, "amex", 15, "3");
        assertCard(card, "unionpay", 16, "62");
    }

    private static void assertCard(MockString card, String keyword, int length, String prefix) {
        MockEnvironment env = MockEnvironment.of(42L);
        env.setKeyword(keyword);
        String number = card.getString(env);
        assertEquals(length, number.length(), keyword + " 卡号位数错误: " + number);
        assertTrue(luhnOk(number), keyword + " 卡号必须通过 Luhn 校验: " + number);
        if (prefix != null) {
            assertTrue(number.startsWith(prefix), keyword + " 卡号前缀错误: " + number);
        }
    }

    @Test
    void seededEnvironmentIsDeterministic() {
        MockString card = byName("creditcard");
        String first = card.getString(MockEnvironment.of(42L));
        String second = card.getString(MockEnvironment.of(42L));
        assertEquals(first, second, "同种子必须同卡号（可复现）");
        assertFalse(first.equals(card.getString(MockEnvironment.of(43L))),
                "不同种子应产出不同卡号（概率性：固定两个已知种子必然不同）");
    }

    @Test
    void userProfileJsonIsSelfConsistent() throws Exception {
        MockString profile = byName("user-profile");
        JsonNode node = MAPPER.readTree(profile.getString(MockEnvironment.of(7L)));
        for (String field : new String[]{"name", "gender", "birthday", "idNumber", "phone", "email", "address", "company"}) {
            assertTrue(node.hasNonNull(field), "画像必须含字段 " + field + ": " + node);
            assertFalse(node.get(field).asText().isBlank(), field + " 不得为空白");
        }
        String id = node.get("idNumber").asText();
        assertTrue(idNumberOk(id), "身份证号必须通过 GB 11643-1999 校验位验算: " + id);
        // 身份证内嵌生日必须与 birthday 字段同源
        assertEquals(node.get("birthday").asText().replace("-", ""), id.substring(6, 14),
                "身份证出生日期段必须与 birthday 一致");
        assertEquals(11, node.get("phone").asText().length(), "手机号必须 11 位");
        assertFalse(node.has("cardNumber"), "无关键词时画像不得带卡");
    }

    @Test
    void userProfileWithCardKeywordCarriesValidCard() throws Exception {
        MockString profile = byName("user-profile");
        MockEnvironment env = MockEnvironment.of(9L);
        env.setKeyword("creditcard");
        JsonNode node = MAPPER.readTree(profile.getString(env));
        assertTrue(node.hasNonNull("cardNumber"), "creditcard 关键词画像必须带卡号");
        assertTrue(luhnOk(node.get("cardNumber").asText()),
                "画像卡号必须通过 Luhn 校验: " + node.get("cardNumber"));
        assertTrue(node.hasNonNull("cardVendor") && node.hasNonNull("cardExpire") && node.hasNonNull("cardCvv"),
                "画像卡片四字段必须齐全: " + node);
    }
}
