package com.chua.minio.support.storage;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.change.FileStorageObjectChangeSource;
import com.chua.common.support.storage.setting.BucketSetting;

/** MinIO/S3-compatible FileStorage-backed object polling change source. */
@Spi("minio")
public final class MinioObjectChangeSource extends FileStorageObjectChangeSource {

    @Override
    public String type() {
        return "minio";
    }

    /**
     * @param setting bucket connection settings
     * @param prefix object prefix; blank watches the entire configured bucket
     * @param intervalMillis snapshot polling interval
     */
    public MinioObjectChangeSource(BucketSetting setting, String prefix, long intervalMillis) {
        super(new MinioFileStorage(setting), setting.getBucket(), prefix, intervalMillis, true);
    }
}
