package com.chua.datalake.support.cdc.capture;

import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Locale;

/**
 * PostgreSQL 的被动采集器占位实现：<b>诚实声明捕获未接入</b>。
 *
 * <p>为什么要存在一个「打开就抛异常」的实现，而不是干脆不注册：</p>
 * <ul>
 *   <li>能力探测（{@code PostgresqlCdcCapabilityProbe}）能判断源库是否具备逻辑复制条件；
 *       但仓库里没有 pgoutput / wal2json 解码器，真去捕获只会得到一句「不支持」。</li>
 *   <li>注册这个实现后，上层拿到的错误是<b>明确的「捕获实现待接入」</b>，
 *       而不是「没有适配该数据库的采集器」——后者会让人误以为连扩展点都没写。</li>
 * </ul>
 *
 * <p>接入真实实现时：替换本类的 {@link #open} 即可（读 WAL → 归一化成行事件 → 回传 LSN），
 * 上层代码不用动。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi(value = CdcCapture.SPI_NAME, order = 200)
public class PostgresqlCdcCapture implements CdcCapture {

    /**
     * 接管的产品名关键字。
     */
    private static final List<String> PRODUCT_KEYS = List.of("postgres", "pgsql", "pg");

    @Override
    public String name() {
        return "postgresql";
    }

    @Override
    public boolean supports(String databaseProduct) {
        if (databaseProduct == null || databaseProduct.isBlank()) {
            return false;
        }
        String normalized = databaseProduct.trim().toLowerCase(Locale.ROOT);
        for (String key : PRODUCT_KEYS) {
            if (normalized.contains(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public CdcCaptureSession open(CdcCaptureSpec spec) {
        // 不返回「假会话」：返回一个什么都不做的会话，会让上层以为捕获成功却永远收不到事件
        throw new UnsupportedOperationException(
                "PostgreSQL 变更捕获实现待接入（缺少 pgoutput / wal2json 解码器）；"
                        + "当前请改用全量或增量模式");
    }
}
