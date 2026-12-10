/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  lombok.Generated
 */
package com.chua.common.support.task.backup;

import lombok.Generated;

public class DatabaseToolConfig {
    private String binDir;
    private String downloadUrl;
    private String toolMode;
    private String version;

    @Generated
    public static DatabaseToolConfigBuilder builder() {
        return new DatabaseToolConfigBuilder();
    }

    @Generated
    public String getBinDir() {
        return this.binDir;
    }

    @Generated
    public String getDownloadUrl() {
        return this.downloadUrl;
    }

    @Generated
    public String getToolMode() {
        return this.toolMode;
    }

    @Generated
    public String getVersion() {
        return this.version;
    }

    @Generated
    public void setBinDir(String binDir) {
        this.binDir = binDir;
    }

    @Generated
    public void setDownloadUrl(String downloadUrl) {
        this.downloadUrl = downloadUrl;
    }

    @Generated
    public void setToolMode(String toolMode) {
        this.toolMode = toolMode;
    }

    @Generated
    public void setVersion(String version) {
        this.version = version;
    }

    @Generated
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof DatabaseToolConfig)) {
            return false;
        }
        DatabaseToolConfig other = (DatabaseToolConfig)o;
        if (!other.canEqual(this)) {
            return false;
        }
        String this$binDir = this.getBinDir();
        String other$binDir = other.getBinDir();
        if (this$binDir == null ? other$binDir != null : !this$binDir.equals(other$binDir)) {
            return false;
        }
        String this$downloadUrl = this.getDownloadUrl();
        String other$downloadUrl = other.getDownloadUrl();
        if (this$downloadUrl == null ? other$downloadUrl != null : !this$downloadUrl.equals(other$downloadUrl)) {
            return false;
        }
        String this$toolMode = this.getToolMode();
        String other$toolMode = other.getToolMode();
        if (this$toolMode == null ? other$toolMode != null : !this$toolMode.equals(other$toolMode)) {
            return false;
        }
        String this$version = this.getVersion();
        String other$version = other.getVersion();
        return !(this$version == null ? other$version != null : !this$version.equals(other$version));
    }

    @Generated
    protected boolean canEqual(Object other) {
        return other instanceof DatabaseToolConfig;
    }

    @Generated
    public int hashCode() {
        int PRIME = 59;
        int result = 1;
        String $binDir = this.getBinDir();
        result = result * 59 + ($binDir == null ? 43 : $binDir.hashCode());
        String $downloadUrl = this.getDownloadUrl();
        result = result * 59 + ($downloadUrl == null ? 43 : $downloadUrl.hashCode());
        String $toolMode = this.getToolMode();
        result = result * 59 + ($toolMode == null ? 43 : $toolMode.hashCode());
        String $version = this.getVersion();
        result = result * 59 + ($version == null ? 43 : $version.hashCode());
        return result;
    }

    @Generated
    public String toString() {
        return "DatabaseToolConfig(binDir=" + this.getBinDir() + ", downloadUrl=" + this.getDownloadUrl() + ", toolMode=" + this.getToolMode() + ", version=" + this.getVersion() + ")";
    }

    @Generated
    public DatabaseToolConfig() {
    }

    @Generated
    public DatabaseToolConfig(String binDir, String downloadUrl, String toolMode, String version) {
        this.binDir = binDir;
        this.downloadUrl = downloadUrl;
        this.toolMode = toolMode;
        this.version = version;
    }

    @Generated
    public static class DatabaseToolConfigBuilder {
        @Generated
        private String binDir;
        @Generated
        private String downloadUrl;
        @Generated
        private String toolMode;
        @Generated
        private String version;

        @Generated
        DatabaseToolConfigBuilder() {
        }

        @Generated
        public DatabaseToolConfigBuilder binDir(String binDir) {
            this.binDir = binDir;
            return this;
        }

        @Generated
        public DatabaseToolConfigBuilder downloadUrl(String downloadUrl) {
            this.downloadUrl = downloadUrl;
            return this;
        }

        @Generated
        public DatabaseToolConfigBuilder toolMode(String toolMode) {
            this.toolMode = toolMode;
            return this;
        }

        @Generated
        public DatabaseToolConfigBuilder version(String version) {
            this.version = version;
            return this;
        }

        @Generated
        public DatabaseToolConfig build() {
            return new DatabaseToolConfig(this.binDir, this.downloadUrl, this.toolMode, this.version);
        }

        @Generated
        public String toString() {
            return "DatabaseToolConfig.DatabaseToolConfigBuilder(binDir=" + this.binDir + ", downloadUrl=" + this.downloadUrl + ", toolMode=" + this.toolMode + ", version=" + this.version + ")";
        }
    }
}

