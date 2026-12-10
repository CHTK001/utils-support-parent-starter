/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  lombok.Generated
 */
package com.chua.common.support.task.backup;

import com.chua.common.support.task.backup.DatabaseBackupConfig;
import java.util.Set;
import lombok.Generated;

public class TableBackupConfig {
    private DatabaseBackupConfig database;
    private Set<String> tables;

    @Generated
    private static Set<String> $default$tables() {
        return Set.of();
    }

    @Generated
    TableBackupConfig(DatabaseBackupConfig database, Set<String> tables) {
        this.database = database;
        this.tables = tables;
    }

    @Generated
    public static TableBackupConfigBuilder builder() {
        return new TableBackupConfigBuilder();
    }

    @Generated
    public DatabaseBackupConfig getDatabase() {
        return this.database;
    }

    @Generated
    public Set<String> getTables() {
        return this.tables;
    }

    @Generated
    public void setDatabase(DatabaseBackupConfig database) {
        this.database = database;
    }

    @Generated
    public void setTables(Set<String> tables) {
        this.tables = tables;
    }

    @Generated
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof TableBackupConfig)) {
            return false;
        }
        TableBackupConfig other = (TableBackupConfig)o;
        if (!other.canEqual(this)) {
            return false;
        }
        DatabaseBackupConfig this$database = this.getDatabase();
        DatabaseBackupConfig other$database = other.getDatabase();
        if (this$database == null ? other$database != null : !((Object)this$database).equals(other$database)) {
            return false;
        }
        Set<String> this$tables = this.getTables();
        Set<String> other$tables = other.getTables();
        return !(this$tables == null ? other$tables != null : !((Object)this$tables).equals(other$tables));
    }

    @Generated
    protected boolean canEqual(Object other) {
        return other instanceof TableBackupConfig;
    }

    @Generated
    public int hashCode() {
        int PRIME = 59;
        int result = 1;
        DatabaseBackupConfig $database = this.getDatabase();
        result = result * 59 + ($database == null ? 43 : ((Object)$database).hashCode());
        Set<String> $tables = this.getTables();
        result = result * 59 + ($tables == null ? 43 : ((Object)$tables).hashCode());
        return result;
    }

    @Generated
    public String toString() {
        return "TableBackupConfig(database=" + String.valueOf(this.getDatabase()) + ", tables=" + String.valueOf(this.getTables()) + ")";
    }

    @Generated
    public static class TableBackupConfigBuilder {
        @Generated
        private DatabaseBackupConfig database;
        @Generated
        private boolean tables$set;
        @Generated
        private Set<String> tables$value;

        @Generated
        TableBackupConfigBuilder() {
        }

        @Generated
        public TableBackupConfigBuilder database(DatabaseBackupConfig database) {
            this.database = database;
            return this;
        }

        @Generated
        public TableBackupConfigBuilder tables(Set<String> tables) {
            this.tables$value = tables;
            this.tables$set = true;
            return this;
        }

        @Generated
        public TableBackupConfig build() {
            Set<String> tables$value = this.tables$value;
            if (!this.tables$set) {
                tables$value = TableBackupConfig.$default$tables();
            }
            return new TableBackupConfig(this.database, tables$value);
        }

        @Generated
        public String toString() {
            return "TableBackupConfig.TableBackupConfigBuilder(database=" + String.valueOf(this.database) + ", tables$value=" + String.valueOf(this.tables$value) + ")";
        }
    }
}

