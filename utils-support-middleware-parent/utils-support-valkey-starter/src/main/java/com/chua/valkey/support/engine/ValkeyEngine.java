package com.chua.valkey.support.engine;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.engine.RediSearchEngine;

/**
 * Valkey 引擎：与 Redis 协议完全兼容（RESP/命令集同源），整类复用
 * {@link RediSearchEngine} 的 store/query/count 与扫描回退，本类只换 SPI 名。
 *
 * <pre>{@code
 * Engine valkey = Engine.create("valkey");
 * }</pre>
 */
@Spi("valkey")
public class ValkeyEngine extends RediSearchEngine {
}
