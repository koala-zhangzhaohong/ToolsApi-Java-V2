package com.koala.service.utils;

import com.koala.data.models.abogus.AbogusDataModel;
import com.koala.data.models.xbogus.XbogusDataModel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Executes the bundled Douyin JavaScript signatures in-process from the
 * application's point of view. No signature HTTP service is used.
 */
public final class NodeDouYinSigner {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36";
    private static final Path SCRIPT_DIR = createScriptDir();

    private NodeDouYinSigner() {
    }

    public static XbogusDataModel signXbogus(String url) throws IOException {
        Map<String, String> result = execute("x", url);
        XbogusDataModel model = new XbogusDataModel();
        model.setXbogus(result.get("value"));
        model.setUrl(result.get("url"));
        model.setMstoken(result.get("mstoken"));
        model.setTtwid(result.get("ttwid"));
        return model;
    }

    public static AbogusDataModel signAbogus(String url) throws IOException {
        Map<String, String> result = execute("a", url);
        AbogusDataModel model = new AbogusDataModel();
        model.setAbogus(result.get("value"));
        model.setUrl(result.get("url"));
        model.setMstoken(result.get("mstoken"));
        model.setTtwid(result.get("ttwid"));
        return model;
    }

    public static String signWeb(String url, String uifid, String verifyFp) throws IOException {
        String request = GsonUtil.toString(Map.of(
                "type", "web",
                "url", url,
                "uifid", uifid == null ? "" : uifid));
        return executeRaw(request).get("url");
    }

    public static String signDetail(String url, String uifid) throws IOException {
        String request = GsonUtil.toString(Map.of(
                "type", "detail",
                "url", url,
                "uifid", uifid == null ? "" : uifid,
                "userAgent", USER_AGENT));
        return executeRaw(request).get("url");
    }

    private static Map<String, String> execute(String type, String url) throws IOException {
        String request = GsonUtil.toString(Map.of("type", type, "url", url, "userAgent", USER_AGENT));
        return executeRaw(request);
    }

    private static Map<String, String> executeRaw(String request) throws IOException {
        String node = System.getProperty("douyin.node.command", "node");
        Process process = new ProcessBuilder(node, SCRIPT_DIR.resolve("sign.js").toString())
                .directory(SCRIPT_DIR.toFile())
                .redirectErrorStream(false)
                .start();
        process.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        String stdout;
        String stderr;
        try (InputStream out = process.getInputStream(); InputStream err = process.getErrorStream()) {
            stdout = new String(out.readAllBytes(), StandardCharsets.UTF_8);
            stderr = new String(err.readAllBytes(), StandardCharsets.UTF_8);
        }
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Douyin JS signer timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Douyin JS signer interrupted", interrupted);
        }
        if (process.exitValue() != 0 || stdout.isBlank()) {
            throw new IOException("Douyin JS signer failed: " + stderr);
        }
        return GsonUtil.toBean(stdout, Map.class);
    }

    private static Path createScriptDir() {
        try {
            Path dir = Files.createTempDirectory("douyin-signature-");
            dir.toFile().deleteOnExit();
            copyResource("signature/sign.js", dir.resolve("sign.js"));
            copyResource("signature/xbogus.js", dir.resolve("xbogus.js"));
            copyResource("signature/abogus.js", dir.resolve("abogus.js"));
            return dir;
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static void copyResource(String resource, Path target) throws IOException {
        try (InputStream input = NodeDouYinSigner.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing signature resource: " + resource);
            }
            Files.copy(input, target);
            target.toFile().deleteOnExit();
        }
    }
}
