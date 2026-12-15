package com.chua.valkey.support.engine;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.engine.RedisCdcEngine;

/**
 * Valkey 键空间 CDC 引擎：协议同源，整类复用 {@link RedisCdcEngine}，
 * 只换 SPI 名 {@code valkey} 与 kind 口径说明。
 */
@Spi("valkey")
public class ValkeyCdcEngine extends RedisCdcEngine {

    @Override
    public String kind() {
        return "valkey-keyspace";
    }
}
