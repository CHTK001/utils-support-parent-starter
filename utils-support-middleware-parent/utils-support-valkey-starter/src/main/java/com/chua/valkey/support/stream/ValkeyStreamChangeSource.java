package com.chua.valkey.support.stream;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.stream.RedisStreamChangeSource;

/** Valkey Streams uses the Redis Streams protocol and reuses the Redis source. */
@Spi("valkey-stream")
public final class ValkeyStreamChangeSource extends RedisStreamChangeSource {

    public ValkeyStreamChangeSource(String uri, String stream, String group, String consumer) {
        super(uri, stream, group, consumer);
    }

    public ValkeyStreamChangeSource(String uri, String stream, String group, String consumer,
                                    int batchSize, int blockMillis) {
        super(uri, stream, group, consumer, batchSize, blockMillis);
    }

    @Override
    public String type() {
        return "valkey-stream";
    }
}
