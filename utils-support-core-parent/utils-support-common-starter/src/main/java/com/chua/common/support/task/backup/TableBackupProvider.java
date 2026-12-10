/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.chua.common.support.spi.annotations.Spi
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.backup.BackupResult;
import com.chua.common.support.task.backup.DatabaseToolConfig;
import com.chua.common.support.task.backup.TableBackupConfig;

@Spi(value={"table-backup"})
public interface TableBackupProvider {
    public static final String SPI_NAME = "table-backup";

    public String name();

    public boolean supports(String var1);

    default public boolean available(DatabaseToolConfig toolConfig) {
        return true;
    }

    public BackupResult backup(TableBackupConfig var1);

    default public int order() {
        return 0;
    }
}

