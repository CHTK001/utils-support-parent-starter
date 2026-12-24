package com.chua.common.support.datasearch.sms.spi;

import com.chua.common.support.datasearch.sms.model.SmsPhoneInfo;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SmsCodeProvider} 门户测试。
 *
 * <p>本机没有可控的 FreePhoneNum 外部端点，因此只验证公开门户的错误边界与
 * 无副作用语义；私有 HTML/验证码解析函数不通过反射测试。</p>
 */
class SmsCodeProviderTest {

    @Test
    void missingPhoneDataReturnsEmptyMessagesWithoutFakeResult() {
        SmsCodeProvider provider = ServiceProvider.of(SmsCodeProvider.class)
                .getExtension("freephonenum");
        assertTrue(provider != null, "freephonenum 接码门户必须已注册");

        assertEquals(List.of(), provider.fetchMessages(null),
                "缺少号码对象时必须返回空列表，不得伪造短信");
        assertEquals(List.of(), provider.fetchMessages(
                        SmsPhoneInfo.builder().phone("460210041").build()),
                "缺少短信地址且无法推导时必须返回空列表");
    }
}
