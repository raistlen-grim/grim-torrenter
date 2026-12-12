package com.grimtorrenter.app;

/** Which requests belong to the qBittorrent-compatible API (design_docs/0107). It has its own
 * authentication and cross-site filters, and the native ones skip it. */
final class QbtPaths {

    static final String PREFIX = "api/v2";

    private QbtPaths() {
    }

    /** path as JAX-RS gives it to a pre-matching filter, with or without a leading slash. */
    static boolean isCompat(String path) {
        String relative = relative(path);
        return relative.equals(PREFIX) || relative.startsWith(PREFIX + "/");
    }

    static String relative(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
