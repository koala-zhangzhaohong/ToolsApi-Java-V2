package com.koala.factory.extra.tiktok;

import com.koala.service.data.redis.service.RedisService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

import static com.koala.service.data.redis.RedisKeyPrefix.TIKTOK_COOKIE_DATA;
import static com.koala.service.data.redis.RedisKeyPrefix.TIKTOK_COOKIE_LOCK;

@Slf4j
@Component
public class TiktokCookieUtil {

    @Resource(name = "RedisService")
    private RedisService redisService;

    private static final Long TIKTOK_COOKIE_CACHE_TIME = 14 * 24 * 60 * 60L;

    private static final String DEFAULT_PREHEAT_SCRIPT = "signature_web_project/preheat.js";

    @EventListener(ApplicationReadyEvent.class)
    public void preheatOnApplicationReady() {
        String cookie = redisService.get(TIKTOK_COOKIE_DATA);
        if (!hasWebIdentityCookies(cookie)) {
            preheatTiktokCookie();
        }
    }

    public void doRefreshTiktokCookieTask() {
        String lock = redisService.get(TIKTOK_COOKIE_LOCK);
        String cookie = redisService.get(TIKTOK_COOKIE_DATA);
        if (StringUtils.hasLength(lock) && Objects.equals(lock, getCurrentDate())
                && hasWebIdentityCookies(cookie)) {
            return;
        }
        log.info("[tiktok] on refreshing tiktok cookie");
        preheatTiktokCookie();
    }

    public String getTiktokCookie() {
        String lock = redisService.get(TIKTOK_COOKIE_LOCK);
        String cookie = redisService.get(TIKTOK_COOKIE_DATA);
        if (!StringUtils.hasLength(lock)) {
            return preheatTiktokCookie();
        } else {
            if (Objects.equals(lock, getCurrentDate())) {
                if (StringUtils.hasLength(cookie)) {
                    return hasWebIdentityCookies(cookie)
                            ? cookie
                            : preheatTiktokCookie();
                } else {
                    return preheatTiktokCookie();
                }
            } else if (StringUtils.hasLength(cookie)) {
                return preheatTiktokCookie();
            } else {
                return preheatTiktokCookie();
            }
        }
    }

    /**
     * 保存从真实抖音浏览器导出的 Cookie。
     *
     * UIFID/UIFID_TEMP 是页面脚本生成的 Argus 身份 Cookie，普通 HTTP 请求无法凭空刷新。
     * 因此不再把不完整 Cookie 写入 Redis，避免详情接口使用无效身份持续重试。
     */
    public void setTiktokCookie(String cookie) {
        if (!hasWebIdentityCookies(cookie)) {
            throw new IllegalArgumentException(
                    "Douyin cookie must contain UIFID or UIFID_TEMP and s_v_web_id");
        }
        String normalized = normalizeCookie(cookie);
        redisService.set(TIKTOK_COOKIE_DATA, normalized, TIKTOK_COOKIE_CACHE_TIME);
        redisService.set(TIKTOK_COOKIE_LOCK, getCurrentDate(), TIKTOK_COOKIE_CACHE_TIME);
        log.info("[tiktok] browser cookie imported, UIFID present: {}, s_v_web_id present: {}",
                hasUifid(normalized), hasCookie(normalized, "s_v_web_id"));
    }

    private String preheatTiktokCookie() {
        String node = System.getProperty("douyin.node.command", "node");
        String script = System.getProperty("douyin.preheat.script", DEFAULT_PREHEAT_SCRIPT);
        String browser = System.getProperty("douyin.browser.path",
                Optional.ofNullable(System.getenv("DOUYIN_BROWSER_PATH")).orElse(""));
        ProcessBuilder builder = new ProcessBuilder(node, script);
        if (StringUtils.hasText(browser)) {
            builder.environment().put("DOUYIN_BROWSER_PATH", browser);
        }
        try {
            Process process = builder.start();
            String output;
            String error;
            try (var stdout = process.getInputStream(); var stderr = process.getErrorStream()) {
                output = new String(stdout.readAllBytes(), StandardCharsets.UTF_8).trim();
                error = new String(stderr.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            if (!process.waitFor(45, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Douyin browser preheat timed out");
            }
            if (process.exitValue() != 0 || !hasWebIdentityCookies(output)) {
                throw new IllegalStateException("Douyin browser preheat failed: " + error);
            }
            String normalized = normalizeCookie(output);
            redisService.set(TIKTOK_COOKIE_DATA, normalized, TIKTOK_COOKIE_CACHE_TIME);
            redisService.set(TIKTOK_COOKIE_LOCK, getCurrentDate(), TIKTOK_COOKIE_CACHE_TIME);
            log.info("[tiktok] browser preheat succeeded, UIFID present: {}, s_v_web_id present: {}",
                    hasUifid(normalized), hasCookie(normalized, "s_v_web_id"));
            return normalized;
        } catch (Exception exception) {
            log.warn("[tiktok] browser preheat failed; no resource Cookie fallback will be used", exception);
            return "";
        }
    }

    private static String getCurrentDate() {
        Date currentTime = new Date();
        SimpleDateFormat formatter = new SimpleDateFormat("yyyyMMdd");
        return formatter.format(currentTime);
    }

    private boolean hasWebIdentityCookies(String cookie) {
        if (!StringUtils.hasText(cookie)) {
            return false;
        }
        return hasUifid(cookie) && hasCookie(cookie, "s_v_web_id");
    }

    private boolean hasUifid(String cookie) {
        return hasCookie(cookie, "UIFID_TEMP") || hasCookie(cookie, "UIFID");
    }

    private boolean hasCookie(String cookie, String expectedName) {
        if (!StringUtils.hasText(cookie) || !StringUtils.hasText(expectedName)) {
            return false;
        }
        for (String token : cookie.split(";")) {
            int equals = token.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String name = token.substring(0, equals).trim();
            if (expectedName.equals(name) && StringUtils.hasText(token.substring(equals + 1))) {
                return true;
            }
        }
        return false;
    }

    private String normalizeCookie(String cookie) {
        Map<String, String> cookies = new LinkedHashMap<>();
        Arrays.stream(cookie.split(";")).forEach(item -> {
            String[] cookieItem = item.trim().split("=", 2);
            if (cookieItem.length == 2
                    && StringUtils.hasText(cookieItem[0])
                    && StringUtils.hasText(cookieItem[1])) {
                cookies.put(cookieItem[0].trim(), cookieItem[1].trim());
            }
        });
        StringBuilder data = new StringBuilder();
        cookies.forEach((key, value) -> data.append(" ").append(key).append("=").append(value).append(";"));
        return data.toString().trim();
    }

}
