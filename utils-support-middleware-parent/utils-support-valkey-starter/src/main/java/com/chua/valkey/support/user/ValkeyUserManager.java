package com.chua.valkey.support.user;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.client.RedisUri;
import com.chua.redis.support.user.RedisUserManager;

/**
 * Valkey 的 {@link com.chua.datasource.support.user.UserManager} 实现（SPI 别名 {@code valkey}）。
 *
 * <p>Valkey 与 Redis 的 ACL 命令同源（{@code ACL USERS/SETUSER/DELUSER}），整类复用
 * {@link RedisUserManager}，只换 SPI 名与 {@link #type()}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("valkey")
public class ValkeyUserManager extends RedisUserManager {

    /**
     * 构造（连接串）。
     *
     * @param uri 形如 {@code valkey://host:6379/0}
     */
    public ValkeyUserManager(String uri) {
        super(uri);
    }

    /**
     * 构造（已解析的连接参数）。
     *
     * @param target 连接参数
     */
    public ValkeyUserManager(RedisUri target) {
        super(target);
    }

    @Override
    public String type() {
        return "valkey";
    }
}
