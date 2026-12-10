/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

import java.util.Locale;

public final class DatabaseProducts {
    private DatabaseProducts() {
    }

    public static String detect(String jdbcUrl) {
        String url;
        String string = url = jdbcUrl == null ? "" : jdbcUrl.trim().toLowerCase(Locale.ROOT);
        if (url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:")) {
            return "mysql";
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return "postgresql";
        }
        if (url.startsWith("jdbc:sqlserver:")) {
            return "sqlserver";
        }
        if (url.startsWith("jdbc:oracle:")) {
            return "oracle";
        }
        if (url.startsWith("jdbc:sqlite:")) {
            return "sqlite";
        }
        if (url.startsWith("jdbc:h2:")) {
            return "h2";
        }
        return "unknown";
    }

    public static boolean isFileDatabase(String jdbcUrl) {
        String product = DatabaseProducts.detect(jdbcUrl);
        return "sqlite".equals(product) || "h2".equals(product);
    }
}

