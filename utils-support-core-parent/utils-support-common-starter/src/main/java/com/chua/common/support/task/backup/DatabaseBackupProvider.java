/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.chua.common.support.spi.annotations.Spi
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import com.chua.common.support.task.backup.DatabaseRestoreConfig;
import com.chua.common.support.task.backup.DatabaseRestoreResult;
import com.chua.common.support.task.backup.DatabaseToolConfig;

@Spi(value={"database-backup"})
public interface DatabaseBackupProvider {
    public static final String SPI_NAME = "database-backup";

    public String name();

    public boolean supports(String var1);

    default public boolean available(DatabaseToolConfig toolConfig) {
        return true;
    }

    public BackupResult backup(DatabaseBackupConfig var1);

    default public DatabaseRestoreResult restore(DatabaseRestoreConfig config) {
        return DatabaseRestoreResult.failure("该数据库备份功能未实现原生恢复: " + this.name());
    }

    default public int order() {
        return 0;
    }
}

