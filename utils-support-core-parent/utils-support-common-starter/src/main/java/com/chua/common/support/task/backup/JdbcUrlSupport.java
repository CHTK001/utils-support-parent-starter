/*
 * Decompiled with CFR 0.152.
 */
package com.chua.common.support.task.backup;

final class JdbcUrlSupport {
    private JdbcUrlSupport() {
    }

    static String[] endpoint(String jdbcUrl, int defaultPort) {
        int semicolon;
        String url = jdbcUrl == null ? "" : jdbcUrl.trim();
        int scheme = url.indexOf("://");
        String rest = scheme >= 0 ? url.substring(scheme + 3) : url;
        int slash = rest.indexOf(47);
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        int query = authority.indexOf(63);
        if (query >= 0) {
            authority = authority.substring(0, query);
        }
        if ((semicolon = authority.indexOf(59)) >= 0) {
            authority = authority.substring(0, semicolon);
        }
        String host = authority;
        String port = String.valueOf(defaultPort);
        int colon = authority.lastIndexOf(58);
        if (colon > 0) {
            host = authority.substring(0, colon);
            String candidate = authority.substring(colon + 1);
            if (!candidate.isBlank()) {
                port = candidate;
            }
        }
        return new String[]{host, port};
    }
}

