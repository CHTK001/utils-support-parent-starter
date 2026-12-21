package com.chua.s3.support.storage;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.storage.change.ObjectChangeSource;
import com.chua.common.support.storage.setting.BucketSetting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** S3 object change source portal registration test; no server connection is opened. */
class S3ObjectChangeSourcePortalTest {

    @Test
    void s3ChangeSourceResolvesFromSpi() {
        BucketSetting setting = BucketSetting.builder()
                .bucket("portal-test")
                .region("us-east-1")
                .endpoint("http://127.0.0.1:9000")
                .accessKeyId("unused")
                .accessKeySecret("unused")
                .build();
        ObjectChangeSource source = ServiceProvider.of(ObjectChangeSource.class)
                .getNewExtension("s3", setting, "probe/", 1000L);
        assertNotNull(source);
        assertEquals("s3", source.type());
        assertFalse(source.isRunning());
        source.close();
    }
}
