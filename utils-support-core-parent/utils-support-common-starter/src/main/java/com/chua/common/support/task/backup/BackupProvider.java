/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.BackupConfig;
import com.chua.common.support.task.backup.BackupResult;
import java.nio.file.Path;
import java.util.List;

public interface BackupProvider {
    public String type();

    public BackupResult execute(BackupConfig var1);

    default public BackupResult executeIncremental(BackupConfig config, long lastBackupTime) {
        return this.execute(config);
    }

    default public int cleanExpired(BackupConfig config) {
        return 0;
    }

    default public List<Path> listBackups(BackupConfig config) {
        return List.of();
    }
}

