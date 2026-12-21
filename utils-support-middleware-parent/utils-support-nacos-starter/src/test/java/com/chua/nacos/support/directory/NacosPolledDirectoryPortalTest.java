package com.chua.nacos.support.directory;

import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Nacos directory adapter registration and required dataId portal tests. */
class NacosPolledDirectoryPortalTest {

    @Test
    void nacosDirectoryAdapterIsRegisteredAndRequiresDataId() throws Exception {
        PolledDirectory directory = ServiceProvider.of(PolledDirectory.class)
                .getNewExtension("nacos", "application.yaml");
        assertNotNull(directory, "nacos alias must be indexed for PolledDirectory");
        assertEquals(false, directory.isRunning());
        directory.close();
        assertThrows(IllegalArgumentException.class, () -> new NacosPolledDirectory(" "));
    }
}
