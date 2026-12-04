package com.koala.service.utils;

import java.io.IOException;

/**
 * Generates the web signature required by protected www.douyin.com endpoints.
 *
 * <p>The URL returned by this class is the URL that must be sent to Douyin.
 * Re-encoding the query after signing changes the signed value.</p>
 */
public final class DouYinWebSignUtil {
    private DouYinWebSignUtil() {
    }

    public static String sign(String url, String uifid, String verifyFp) {
        try {
            return NodeDouYinSigner.signWeb(url, uifid, verifyFp);
        } catch (IOException exception) {
            throw new IllegalStateException("Douyin web signature failed", exception);
        }
    }
}
