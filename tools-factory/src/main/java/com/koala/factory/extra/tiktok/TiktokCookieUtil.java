package com.koala.factory.extra.tiktok;

import com.koala.service.data.redis.service.RedisService;
import com.koala.service.utils.HeaderUtil;
import com.koala.service.utils.HttpClientUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;
import org.apache.hc.client5.http.cookie.Cookie;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

import static com.koala.service.data.redis.RedisKeyPrefix.TIKTOK_COOKIE_DATA;
import static com.koala.service.data.redis.RedisKeyPrefix.TIKTOK_COOKIE_LOCK;

@Slf4j
@Component
public class TiktokCookieUtil {

    @Resource
    private ResourceLoader resourceLoader;

    @Resource(name = "RedisService")
    private RedisService redisService;

    private static final Long TIKTOK_COOKIE_CACHE_TIME = 14 * 24 * 60 * 60L;

    private static final String BASE_URL_TIKTOK = "https://www.douyin.com";

    public void doRefreshTiktokCookieTask() {
        String lock = redisService.get(TIKTOK_COOKIE_LOCK);
        String cookie = redisService.get(TIKTOK_COOKIE_DATA);
        if (StringUtils.hasLength(lock) && Objects.equals(lock, getCurrentDate())
                && hasWebIdentityCookies(cookie)) {
            return;
        }
        log.info("[tiktok] on refreshing tiktok cookie");
        refreshTiktokCookie(cookie);
    }

    public String getTiktokCookie() {
        String lock = redisService.get(TIKTOK_COOKIE_LOCK);
        String cookie = redisService.get(TIKTOK_COOKIE_DATA);
        if (!StringUtils.hasLength(lock)) {
            return requireUsableCookie(refreshTiktokCookie(getLocalTiktokCookie()));
        } else {
            if (Objects.equals(lock, getCurrentDate())) {
                if (StringUtils.hasLength(cookie)) {
                    return hasWebIdentityCookies(cookie)
                            ? cookie
                            : requireUsableCookie(refreshTiktokCookie(cookie));
                } else {
                    return requireUsableCookie(refreshTiktokCookie(null));
                }
            } else if (StringUtils.hasLength(cookie)) {
                return requireUsableCookie(refreshTiktokCookie(cookie));
            } else {
                return requireUsableCookie(refreshTiktokCookie(null));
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

    private String getLocalTiktokCookie() {
        try {
            org.springframework.core.io.Resource resource = resourceLoader.getResource("classpath:cookie/custom.tiktok.cookie.txt");
            InputStream inputStream = resource.getInputStream();
            String custom = StreamUtils.copyToString(inputStream, StandardCharsets.UTF_8);
            if (StringUtils.hasLength(custom)) {
                return custom;
            }
        } catch (Exception ignore) {
        }
        return "odin_tt=324fb4ea4a89c0c05827e18a1ed9cf9bf8a17f7705fcc793fec935b637867e2a5a9b8168c885554d029919117a18ba69; passport_csrf_token=f61602fc63757ae0e4fd9d6bdcee4810;";
    }

    private String refreshTiktokCookie(String cookie) {
        String cookieContent = Optional.ofNullable(cookie).orElse(getLocalTiktokCookie());
        Map<String, String> cookies = new LinkedHashMap<>();
        Arrays.stream(cookieContent.split(";")).forEach(item -> {
            try {
                String[] cookieItem = item.trim().split("=", 2);
                if (cookieItem.length == 2 && StringUtils.hasText(cookieItem[0])
                        && StringUtils.hasText(cookieItem[1])) {
                    cookies.put(cookieItem[0].trim(), cookieItem[1].trim());
                }
            } catch (Exception e) {
                log.debug("[tiktok] ignore malformed cached cookie", e);
            }
        });
        HttpClientUtil.CookieResult responseEntity;
        try {
            // Use the cookie-aware client so cookies issued during redirects are retained.
            // UIFID is commonly returned by the web page flow rather than the final response.
            responseEntity = HttpClientUtil.getResponseWithCookies(
                    BASE_URL_TIKTOK,
                    HeaderUtil.getTiktokRefreshTokenHeader(getCookiesStr(cookies)),
                    null);
        } catch (Exception exception) {
            log.warn("[tiktok] refresh cookie request failed", exception);
            return cookieContent;
        }
        if (responseEntity.cookies().isEmpty()
                && responseEntity.response().headerValues("Set-Cookie").isEmpty()) {
            log.info("[tiktok] receive empty tiktok cookie, refresh failed");
            return cookieContent;
        }

        responseEntity.cookies().forEach(item -> {
            if (StringUtils.hasText(item.getName()) && StringUtils.hasText(item.getValue())) {
                cookies.put(item.getName(), item.getValue());
            }
        });

        // Keep a fallback for servers/proxies that expose Set-Cookie but are not accepted
        // by the Apache cookie parser.
        responseEntity.response().headerValues("Set-Cookie").forEach(item -> {
            String[] cookiePair = item.split(";", 2)[0].trim().split("=", 2);
            if (cookiePair.length == 2 && StringUtils.hasText(cookiePair[0])
                    && StringUtils.hasText(cookiePair[1])) {
                cookies.putIfAbsent(cookiePair[0].trim(), cookiePair[1].trim());
            }
        });

        String cookieString = getCookiesStr(cookies);
        if (hasWebIdentityCookies(cookieString)) {
            redisService.set(TIKTOK_COOKIE_LOCK, getCurrentDate(), TIKTOK_COOKIE_CACHE_TIME);
            redisService.set(TIKTOK_COOKIE_DATA, cookieString, TIKTOK_COOKIE_CACHE_TIME);
        } else {
            log.warn("[tiktok] refresh response has no browser identity cookie; "
                    + "keep the cookie out of Redis and require browser Cookie import");
        }
        log.info("[tiktok] receive cookie, refresh success, UIFID present: {}, s_v_web_id present: {}",
                cookies.containsKey("UIFID_TEMP") || cookies.containsKey("UIFID"),
                cookies.containsKey("s_v_web_id"));
        return cookieString;
    }

    private static String getCurrentDate() {
        Date currentTime = new Date();
        SimpleDateFormat formatter = new SimpleDateFormat("yyyyMMdd");
        return formatter.format(currentTime);
    }

    private String getCookiesStr(Map<String, String> cookies) {
        StringBuilder data = new StringBuilder();
        cookies.forEach((key, value) -> data.append(" ").append(key).append("=").append(value).append(";"));
        return data.toString().trim();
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

    private String requireUsableCookie(String cookie) {
        if (!hasWebIdentityCookies(cookie)) {
            throw new IllegalStateException(
                    "Douyin browser Cookie is missing UIFID/UIFID_TEMP; import a real douyin.com browser Cookie");
        }
        return cookie;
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
        return getCookiesStr(cookies);
    }

}
