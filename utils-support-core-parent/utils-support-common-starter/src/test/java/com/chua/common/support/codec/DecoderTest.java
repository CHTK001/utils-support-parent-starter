package com.chua.common.support.codec;

import com.chua.common.support.exception.CodecException;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Decoder} 门户测试（keylog 实现）：NSS keylog 文本真实解析。
 *
 * <p>门户入口 = {@code ServiceProvider.of(Decoder.class).getExtension("keylog")}；
 * 断言落在「label/随机数/密钥三段抽取、注释与空行忽略、坏行（字段不足/非 hex/奇数长）
 * 跳过而不中断整份、supports 口径、null 输入显式 CodecException」上。</p>
 */
class DecoderTest {

    private static Decoder<String, List<?>> decoder() {
        @SuppressWarnings("unchecked")
        Decoder<String, List<?>> decoder = (Decoder<String, List<?>>)
                ServiceProvider.of(Decoder.class).getExtension("keylog");
        assertNotNull(decoder, "keylog 实现必须已注册");
        return decoder;
    }

    @Test
    void keylogIsRegisteredAndSupportsFormats() {
        Set<String> names = ServiceProvider.of(Decoder.class).getExtensions();
        assertTrue(names.contains("KEYLOG"), "注册表必须含 KEYLOG，实际 " + names);
        Decoder<String, List<?>> decoder = decoder();
        assertTrue(decoder.supports("keylog"));
        assertTrue(decoder.supports("KEYLOG"), "格式名大小写不敏感");
        assertTrue(decoder.supports(" nss "), "支持 nss 别名（trim 后）");
        assertTrue(decoder.supports("sslkeylog"));
        assertFalse(decoder.supports("pem"), "不支持的格式必须返回 false");
        assertFalse(decoder.supports(null), "null 格式必须返回 false");
    }

    @Test
    void decodesRealKeylogLinesAndSkipsBadOnes() {
        String text = "# This is a comment line\n"
                + "\n"
                + "CLIENT_RANDOM aabbccdd11223344 00112233445566778899aabbccddeeff\n"
                + "CLIENT_HANDSHAKE_TRAFFIC_SECRET 55667788   ff00ff00ff00ff00\n"
                + "BADLINE onlytwo\n"
                + "CLIENT_RANDOM zz11223344 aabbccdd\n"
                + "CLIENT_RANDOM abc aabb\n"
                + "SERVER_TRAFFIC_SECRET_0 99aabbccddeeff00112233 0123456789abcdef0123456789abcdef\n";
        List<?> entries = decoder().decode(text);
        assertEquals(3, entries.size(), "只有三条合法行应入册（坏行跳过），实际 " + entries);

        Object first = entries.get(0);
        assertEquals("CLIENT_RANDOM", invoke(first, "label"));
        assertEquals("aabbccdd11223344", invoke(first, "clientRandom"));
        assertEquals("00112233445566778899aabbccddeeff", invoke(first, "secret"));
        assertEquals(Boolean.TRUE, invoke(first, "isTls12MasterSecret"));
        assertEquals(Boolean.FALSE, invoke(entries.get(1), "isTls12MasterSecret"));
        assertEquals("SERVER_TRAFFIC_SECRET_0", invoke(entries.get(2), "label"));
    }

    private static Object invoke(Object target, String method) {
        try {
            return target.getClass().getMethod(method).invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void emptyAndCommentOnlyInputsYieldEmptyList() {
        assertEquals(0, decoder().decode("").size());
        assertEquals(0, decoder().decode("# only a comment\n\n  \n").size());
    }

    @Test
    void nullInputIsRejectedExplicitly() {
        assertThrows(CodecException.class, () -> decoder().decode(null),
                "null 输入必须抛 CodecException，不得返回空列表冒充成功");
    }
}
