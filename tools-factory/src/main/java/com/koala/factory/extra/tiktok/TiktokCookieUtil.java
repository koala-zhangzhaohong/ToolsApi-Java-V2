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
            return refreshTiktokCookie(getLocalTiktokCookie());
        } else {
            if (Objects.equals(lock, getCurrentDate())) {
                if (StringUtils.hasLength(cookie)) {
                    return hasWebIdentityCookies(cookie) ? cookie : refreshTiktokCookie(cookie);
                } else {
                    return refreshTiktokCookie(null);
                }
            } else if (StringUtils.hasLength(cookie)) {
                return refreshTiktokCookie(cookie);
            } else {
                return refreshTiktokCookie(null);
            }
        }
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
            redisService.set(TIKTOK_COOKIE_LOCK, getCurrentDate(), TIKTOK_COOKIE_CACHE_TIME);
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
        redisService.set(TIKTOK_COOKIE_LOCK, getCurrentDate(), TIKTOK_COOKIE_CACHE_TIME);
        redisService.set(TIKTOK_COOKIE_DATA, cookieString, TIKTOK_COOKIE_CACHE_TIME);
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
        boolean hasUifid = false;
        boolean hasVerifyFp = false;
        for (String token : cookie.split(";")) {
            int equals = token.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String name = token.substring(0, equals).trim();
            if ("UIFID_TEMP".equals(name) || "UIFID".equals(name)) {
                hasUifid = hasUifid || StringUtils.hasText(token.substring(equals + 1));
            } else if ("s_v_web_id".equals(name)) {
                hasVerifyFp = hasVerifyFp || StringUtils.hasText(token.substring(equals + 1));
            }
        }
        return hasUifid && hasVerifyFp;
    }

}
