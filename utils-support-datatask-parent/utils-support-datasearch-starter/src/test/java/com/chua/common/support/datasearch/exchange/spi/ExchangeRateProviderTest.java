package com.chua.common.support.datasearch.exchange.spi;

import com.chua.common.support.datasearch.exchange.spi.impl.OpenExchangeRateProvider;

import com.chua.common.support.datasearch.exchange.model.ExchangeRateResponse;
import com.chua.common.support.datasearch.exchange.spi.ExchangeRateProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OpenExchangeRateProvider} 单元测试：名称、SPI 注册、汇率换算口径
 * （USD 基准、大小写与空格不敏感、零源汇率/未知币种/空币种返回空、
 * 响应实体防御性拷贝）。
 *
 * <p>离线口径：通过反射注入内存缓存（{@code cachedRates} / {@code cachedAt}）
 * 构造换算输入，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ExchangeRateProviderTest {

    /**
     * name() 返回注册名。
     */
    @Test
    void nameReturnsOpenExchangeRate() {
        assertEquals("open-exchange-rate", new OpenExchangeRateProvider().name());
    }

    /**
     * SPI 注册：索引中唯一实现，扩展名集合含大写注册名，getExtension 大小写不敏感。
     */
    @Test
    void spiRegistration() {
        assertTrue(ServiceProvider.of(ExchangeRateProvider.class).getExtensions()
                        .contains("OPEN-EXCHANGE-RATE"),
                "getExtensions 应返回大写注册名集合");
        ExchangeRateProvider provider = ServiceProvider.of(ExchangeRateProvider.class)
                .getExtension("open-exchange-rate");
        assertNotNull(provider, "小写扩展名应能解析");
        assertInstanceOf(OpenExchangeRateProvider.class, provider);
        assertInstanceOf(OpenExchangeRateProvider.class,
                ServiceProvider.of(ExchangeRateProvider.class).getExtension("OPEN-EXCHANGE-RATE"));
    }

    /**
     * getRate 对源/目标币种的空格与大小写不敏感（内部 trim + 大写）。
     */
    @Test
    void getRateIsCaseAndSpaceInsensitive() {
        OpenExchangeRateProvider provider = new OpenExchangeRateProvider();
        injectRates(provider, Map.of("USD", 1.0d, "CNY", 7.2d));

        BigDecimal rate = provider.getRate(" usd ", "cny ");

        assertNotNull(rate, "大小写与空格混合的币种应正常换算");
        assertEquals(0, rate.compareTo(new BigDecimal("7.2")), "usd->cny 应换算为 7.2");
    }

    /**
     * ExchangeRateResponse 对汇率表做防御性拷贝（不可变）。
     */
    @Test
    void exchangeRateResponseDefensivelyCopiesRates() {
        ExchangeRateResponse response = new ExchangeRateResponse(
                "success", "open.er-api.com", "USD", 0L, Map.of("USD", 1.0d));

        assertNotNull(response.rates());
        assertThrows(UnsupportedOperationException.class,
                () -> response.rates().put("EUR", 0.9d), "rates 表应为不可变拷贝");
    }

    /**
     * 源币种汇率为 0 时不可换算，返回空。
     */
    @Test
    void getRateReturnsNullForZeroSourceRate() {
        OpenExchangeRateProvider provider = new OpenExchangeRateProvider();
        injectRates(provider, Map.of("USD", 0.0d, "CNY", 7.2d));

        assertNull(provider.getRate("USD", "CNY"), "零源汇率应返回空");
    }

    /**
     * 源或目标币种为空时直接返回空，不触发抓取。
     */
    @Test
    void getRateReturnsNullForNullCurrency() {
        OpenExchangeRateProvider provider = new OpenExchangeRateProvider();

        assertNull(provider.getRate(null, "CNY"), "源币种为空应返回空");
        assertNull(provider.getRate("USD", null), "目标币种为空应返回空");
    }

    /**
     * 任意币对按 USD 基准换算：from -> to = usdRate(to) / usdRate(from)。
     */
    @Test
    void getRateConvertsViaUsdBase() {
        OpenExchangeRateProvider provider = new OpenExchangeRateProvider();
        injectRates(provider, Map.of("USD", 1.0d, "EUR", 0.9d, "CNY", 7.2d));

        BigDecimal rate = provider.getRate("EUR", "CNY");

        assertNotNull(rate, "eur->cny 应可换算");
        assertEquals(0, rate.compareTo(new BigDecimal("8")),
                "eur->cny 应为 7.2 / 0.9 = 8");
    }

    /**
     * 缓存表中不存在的币种返回空。
     */
    @Test
    void getRateReturnsNullForUnknownCurrency() {
        OpenExchangeRateProvider provider = new OpenExchangeRateProvider();
        injectRates(provider, Map.of("USD", 1.0d));

        assertNull(provider.getRate("JPY", "CNY"), "未知币种应返回空");
    }

    /**
     * 通过反射注入内存缓存，避免 getRate 触发真实网络抓取。
     *
     * @param provider 目标实现
     * @param rates    缓存汇率表
     */
    private static void injectRates(OpenExchangeRateProvider provider, Map<String, Double> rates) {
        try {
            Field ratesField = OpenExchangeRateProvider.class.getDeclaredField("cachedRates");
            ratesField.setAccessible(true);
            ratesField.set(provider, rates);
            Field atField = OpenExchangeRateProvider.class.getDeclaredField("cachedAt");
            atField.setAccessible(true);
            atField.setLong(provider, System.currentTimeMillis());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("注入缓存失败", e);
        }
    }
}
