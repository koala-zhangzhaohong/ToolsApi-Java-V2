package com.koala.service.utils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Fetches Douyin detail data through the bundled headless browser.
 *
 * <p>The web page generates the current UIFID/verifyFp/msToken and request
 * signatures itself. This is intentionally a separate fallback from the
 * lightweight HTTP signer, because those values cannot be reliably replayed
 * from a Cookie-only preheat.</p>
 */
public final class NodeDouYinBrowserClient {
    private static final String DEFAULT_SCRIPT = "signature_web_project/detail.js";
    private static final long TIMEOUT_SECONDS = 45;

    private NodeDouYinBrowserClient() {
    }

    public static String fetchDetail(String awemeId, boolean note, String cookie) throws IOException {
        String script = System.getProperty("douyin.detail.script", DEFAULT_SCRIPT);
        Path scriptPath = resolveScript(script);
        if (!Files.isRegularFile(scriptPath)) {
            throw new IOException("Douyin detail browser script not found: " + scriptPath.toAbsolutePath());
        }

        String request = GsonUtil.toString(Map.of(
                "awemeId", awemeId,
                "note", note,
                "cookie", cookie == null ? "" : cookie));
        String node = System.getProperty("douyin.node.command", "node");
        Process process = new ProcessBuilder(node, scriptPath.toString())
                .directory(scriptPath.toAbsolutePath().getParent().toFile())
                .redirectErrorStream(false)
                .start();
        process.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();

        String stdout;
        String stderr;
        try (InputStream output = process.getInputStream();
             InputStream error = process.getErrorStream()) {
            stdout = new String(output.readAllBytes(), StandardCharsets.UTF_8).trim();
            stderr = new String(error.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Douyin detail browser request timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Douyin detail browser request interrupted", interrupted);
        }
        if (process.exitValue() != 0 || stdout.isBlank()) {
            throw new IOException("Douyin detail browser request failed: " + stderr);
        }
        return stdout;
    }

    private static Path resolveScript(String configuredScript) throws IOException {
        Path configured = Path.of(configuredScript);
        if (configured.isAbsolute() && Files.isRegularFile(configured)) {
            return configured.normalize();
        }
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 6 && current != null; i++) {
            Path candidate = current.resolve(configured).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IOException("Douyin detail browser script not found: " + configured.toAbsolutePath());
    }
}
