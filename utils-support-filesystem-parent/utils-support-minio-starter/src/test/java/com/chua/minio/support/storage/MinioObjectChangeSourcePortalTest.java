package com.chua.minio.support.storage;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.storage.change.ObjectChangeSource;
import com.chua.common.support.storage.setting.BucketSetting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** MinIO object change source portal registration test; no server connection is opened. */
class MinioObjectChangeSourcePortalTest {

    @Test
    void minioChangeSourceResolvesFromSpi() {
        BucketSetting setting = BucketSetting.builder()
                .bucket("portal-test")
                .endpoint("http://127.0.0.1:9000")
                .accessKeyId("unused")
                .accessKeySecret("unused")
                .build();
        ObjectChangeSource source = ServiceProvider.of(ObjectChangeSource.class)
                .getNewExtension("minio", setting, "probe/", 1000L);
        assertNotNull(source);
        assertEquals("minio", source.type());
        assertFalse(source.isRunning());
        source.close();
    }
}
