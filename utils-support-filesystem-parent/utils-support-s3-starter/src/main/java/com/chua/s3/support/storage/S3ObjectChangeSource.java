package com.chua.s3.support.storage;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.change.FileStorageObjectChangeSource;
import com.chua.common.support.storage.setting.BucketSetting;

/** Amazon S3/S3-compatible FileStorage-backed object polling change source. */
@Spi("s3")
public final class S3ObjectChangeSource extends FileStorageObjectChangeSource {

    @Override
    public String type() {
        return "s3";
    }

    /**
     * @param setting bucket connection settings
     * @param prefix object prefix; blank watches the entire configured bucket
     * @param intervalMillis snapshot polling interval
     */
    public S3ObjectChangeSource(BucketSetting setting, String prefix, long intervalMillis) {
        super(new S3FileStorage(setting), setting.getBucket(), prefix, intervalMillis, true);
    }
}
