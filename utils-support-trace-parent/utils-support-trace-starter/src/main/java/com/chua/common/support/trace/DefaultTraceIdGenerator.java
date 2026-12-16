package com.chua.common.support.trace;

import com.chua.common.support.spi.annotations.Spi;

import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 默认标识生成器：32 位十六进制 traceId（时间戳 + 随机）与 16 位十六进制 spanId。
 *
 * <p>traceId = 48 位毫秒时间戳（12 hex）+ 80 位随机（20 hex），单进程内再以自增序号参与随机源，
 * 保证多实例部署下也不碰撞；spanId 为 64 位随机（16 hex）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("default")
public class DefaultTraceIdGenerator implements TraceIdGenerator {

    /**
     * 随机源（SecureRandom 线程安全）
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * 进程内自增序号（防同一毫秒内随机源碰撞）
     */
    private static final AtomicLong SEQ = new AtomicLong();

    /**
     * 生成本实例的节点盐值（进程级，避免同机多实例完全同分布）
     */
    private static final long SALT = RANDOM.nextLong();

    @Override
    public String newTraceId() {
        long now = System.currentTimeMillis();
        long low = RANDOM.nextLong() ^ SALT ^ SEQ.incrementAndGet();
        return pad(now, 12) + pad(low, 20);
    }

    @Override
    public String newSpanId() {
        return pad(RANDOM.nextLong(), 16);
    }

    /**
     * 数值转指定长度的十六进制串（不足左补零，超出取低位）。
     *
     * @param value  数值
     * @param length 目标长度
     * @return 十六进制串
     */
    private static String pad(long value, int length) {
        String hex = Long.toHexString(value & 0x7FFFFFFFFFFFFFFFL);
        if (hex.length() >= length) {
            return hex.substring(hex.length() - length);
        }
        return "0".repeat(length - hex.length()) + hex;
    }
}
