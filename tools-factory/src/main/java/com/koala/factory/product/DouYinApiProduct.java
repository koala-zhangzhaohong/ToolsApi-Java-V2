package com.koala.factory.product;

import com.koala.base.enums.DouYinTypeEnums;
import com.koala.base.enums.DouyinMiddlewareServerEnums;
import com.koala.data.models.abogus.AbogusDataModel;
import com.koala.data.models.douyin.MultiLiveQualityDetailInfoModel;
import com.koala.data.models.douyin.MultiLiveQualityInfoModel;
import com.koala.data.models.douyin.MultiVideoQualityInfoModel;
import com.koala.data.models.douyin.v1.PublicTiktokDataRespModel;
import com.koala.data.models.douyin.v1.itemInfo.ImageItemDataModel;
import com.koala.data.models.douyin.v1.itemInfo.ItemInfoRespModel;
import com.koala.data.models.douyin.v1.itemInfo.PlayAddrInfoModel;
import com.koala.data.models.douyin.v1.musicInfo.MusicInfoRespModel;
import com.koala.data.models.douyin.v1.roomInfo.RoomInfoRespModel;
import com.koala.data.models.douyin.v1.roomInfoData.PullUrlModel;
import com.koala.data.models.douyin.v1.roomInfoData.RoomInfoDataRespModel;
import com.koala.data.models.shortUrl.ShortDouYinItemDataModel;
import com.koala.data.models.shortUrl.ShortImageDataModel;
import com.koala.data.models.xbogus.XbogusDataModel;
import com.koala.factory.exception.DouyinLiveNotOnAirException;
import com.koala.service.data.redis.service.RedisService;
import com.koala.service.signature.DouyinSignatureService;
import com.koala.service.utils.*;
import lombok.Setter;
import org.apache.hc.client5.http.cookie.Cookie;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.koala.service.utils.Base64Utils;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ThreadLocalRandom;

import static com.koala.base.enums.DouYinTypeEnums.LIVE_TYPE_1;
import static com.koala.base.enums.DouYinTypeEnums.LIVE_TYPE_2;
import static com.koala.base.enums.DouYinTypeEnums.NOTE_TYPE;
import static com.koala.base.enums.DouYinTypeEnums.VIDEO_TYPE;
import static com.koala.service.data.redis.RedisKeyPrefix.*;

/**
 * @author koala
 * @version 1.0
 * @date 2022/2/19 12:34
 * @description
 */
public class DouYinApiProduct {
    private static final Logger logger = LoggerFactory.getLogger(DouYinApiProduct.class);
    private final static Long EXPIRE_TIME = 12 * 60 * 60L;
    private final static Long DIRECT_EXPIRE_TIME = 3 * 24 * 60 * 60L;
    private final static String WEB_FROM = "web_code_link";
    private final static String AWEME_HOTSOON_APP = "aweme_hotsoon";
    private static final int LIVE_ROOM_ON_AIR_STATUS = 2;
    private static final String TICKET_REGISTER_BODY = "{\"region\":\"cn\",\"aid\":1768,\"needFid\":false,\"service\":\"www.ixigua.com\",\"migrate_info\":{\"ticket\":\"\",\"source\":\"node\"},\"cbUrlProtocol\":\"https\",\"union\":true}";
    private static final Integer MAX_RETRY_TIMES = 10;
    private Integer version = 4;
    @Setter
    private String url;
    @Setter
    private String host;
    private String directUrl;
    private String id;
    private Integer itemTypeId = -1;
    private String itemId;
    private Boolean isMobile = false;
    private ItemInfoRespModel itemInfo = null;
    private MusicInfoRespModel musicItemInfo = null;
    private RoomInfoDataRespModel roomInfoData = null;
    private RedisService redisService;
    private String cookieData;
    /**
     * Keep the browser identity stable for all detail attempts in one parse.
     * Generating a different webid for aid=6383 and aid=1128 makes the two
     * signed requests look like unrelated browser sessions.
     */
    private String detailWebId;
    private String detailMsToken;
    private String detailUifid;
    private String liveMsToken;
    @Setter
    private String cdnHost;

    public void getIdByUrl() {
        if (!Objects.isNull(this.url)) {
            this.id = PatternUtil.matchData("douyin.com/(.*?)/", this.url);
        }
    }

    public void getItemIdByDirectUrl() throws IOException, URISyntaxException {
        if (!Objects.isNull(this.directUrl)) {
            DouYinTypeEnums douYinTypeEnum = DouYinTypeEnums.getEnumsByCode(this.itemTypeId);
            switch (Objects.requireNonNull(douYinTypeEnum)) {
                case MUSIC_TYPE ->
                        this.itemId = PatternUtil.matchData(douYinTypeEnum.getPrefix() + "(.*?)\\?", this.directUrl);
                case NOTE_TYPE, VIDEO_TYPE -> {
                    if (this.directUrl.startsWith("https://www.iesdouyin.com")) {
                        this.itemId = PatternUtil.matchData(douYinTypeEnum.getPrefix() + "(.*?)/", this.directUrl);
                    } else if (this.directUrl.startsWith("https://www.douyin.com")) {
                        this.itemId = PatternUtil.matchData(douYinTypeEnum.getPrefix() + "(.*?)\\?", this.directUrl);
                    } else {
                        logger.info("[DouYinApiProduct]({}, {}) getItemIdError, directUrl: {}", id, itemId, this.directUrl);
                    }
                }
                case LIVE_TYPE_1 ->
                        this.itemId = this.directUrl.replaceFirst("https://" + douYinTypeEnum.getPrefix() + "/", "");
                case LIVE_TYPE_2 -> {
                    String roomId = PatternUtil.matchData(douYinTypeEnum.getPrefix() + "(.*?)\\?", this.directUrl);
                    String liveInfoPath = "https://webcast.amemv.com/webcast/room/reflow/info/?live_id=1&room_id=" + roomId + "&app_id=1128";
                    String roomInfoResponse = doGetXbogusRequest(liveInfoPath);
                    logger.info("[DouYinApiProduct]({}, {}) roomInfoResponse: {}", id, itemId, roomInfoResponse);
                    try {
                        RoomInfoRespModel roomInfo = GsonUtil.toBean(roomInfoResponse, RoomInfoRespModel.class);
                        this.itemId = roomInfo.getData().getRoom().getOwner().getWebRid();
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
                case IMAGE_TYPE ->
                        logger.info("[DouYinApiProduct]({}, {}) Unsupported item type id: {}, current url: {}", id, itemId, itemTypeId, this.directUrl);
            }
        }
    }

    public void getItemTypeByDirectUrl() {
        if (!Objects.isNull(this.directUrl)) {
            Arrays.stream(DouYinTypeEnums.values()).forEach(typeEnum -> {
                if (!Objects.isNull(typeEnum.getPrefix()) && this.directUrl.contains(typeEnum.getPrefix())) {
                    this.itemTypeId = typeEnum.getCode();
                }
            });
        }
    }

    public void getRedirectUrl() throws IOException, URISyntaxException {
        if (!Objects.isNull(this.url)) {
            String key = TIKTOK_DIRECT_KEY_PREFIX + ShortKeyGenerator.getKey(this.url);
            // 抖音跳转地址和后续媒体地址都带有时效签名。立即解析必须重新获取，
            // 不能复用 Redis 中可能已经过期的 directUrl；Redis 仅保留作下次非关键场景的缓存记录。
            if (this.url.contains(LIVE_TYPE_1.getPrefix())) {
                this.directUrl = this.url;
            } else {
                if (this.url.contains("www.iesdouyin.com")) {
                    this.directUrl = this.url;
                } else {
                    this.directUrl = HttpClientUtil.doGetRedirectLocation(this.url, null, HeaderUtil.getDouYinDownloadHeader());
                }
                if (Objects.equals(WEB_FROM, HttpClientUtil.getParam(this.directUrl, "from")) || Objects.equals(AWEME_HOTSOON_APP, HttpClientUtil.getParam(this.directUrl, "app"))) {
                    String ticket = getTicket();
                    String webDirectUrl = HttpClientUtil.doGetRedirectLocation(this.directUrl, HeaderUtil.getDouYinWebRequestSpecialHeader(ticket), HeaderUtil.getDouYinDownloadHeader());
                    if (StringUtils.hasLength(webDirectUrl)) {
                        this.directUrl = webDirectUrl;
                    }
                }
            }
            if (StringUtils.hasLength(this.directUrl)) {
                redisService.set(key, this.directUrl, DIRECT_EXPIRE_TIME);
            }
            logger.info("[DouYinApiProduct]({}, {}) get direct url success, directUrl: {}", id, itemId, this.directUrl);
        }
    }

    public void getItemInfoData() throws IOException, URISyntaxException {
        if (!Objects.isNull(this.itemId)) {
            switch (Objects.requireNonNull(DouYinTypeEnums.getEnumsByCode(this.itemTypeId))) {
                case MUSIC_TYPE -> {
                    int count = 1;
                    int cursor = 0;
                    String musicInfoPath = "https://aweme.snssdk.com/aweme/v1/web/music/aweme/?music_id=" + this.itemId + "&cursor=" + cursor + "&count=" + count + "&device_platform=webapp&aid=6383";
                    logger.info("[DouYinApiProduct]({}, {}) musicInfoPath: {}", id, itemId, musicInfoPath);
                    String musicInfoDataResponse = doGetXbogusRequest(musicInfoPath);
                    logger.info("[DouYinApiProduct]({}, {}) itemInfoResponse: {}", id, itemId, musicInfoDataResponse);
                    try {
                        this.musicItemInfo = GsonUtil.toBean(musicInfoDataResponse, MusicInfoRespModel.class);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
                case VIDEO_TYPE, NOTE_TYPE -> {
                    String workUrl = "https://www.douyin.com/"
                            + (Objects.equals(this.itemTypeId, NOTE_TYPE.getCode()) ? "note/" : "video/")
                            + this.itemId;
                    // The bundled JVM/JS signer is much faster than starting a
                    // Chromium process for every request. Use the signed HTTP
                    // path first and keep the browser as a compatibility
                    // fallback for responses rejected by Douyin.
                    this.itemInfo = null;
                    String itemInfoPath = buildDetailPath("6383");
                    logger.info("[DouYinApiProduct]({}, {}) itemInfoPath: {}", id, itemId, itemInfoPath);
                    String itemInfoResponse = doGetAbogusRequest(itemInfoPath, workUrl);
                    logger.info("[DouYinApiProduct]({}, {}) itemInfoResponse: {}", id, itemId, itemInfoResponse);
                    this.itemInfo = parseItemInfoIfPresent(itemInfoResponse);
                    if (!hasAwemeDetail(this.itemInfo)) {
                        String appDetailPath = buildDetailPath("1128");
                        logger.warn("[DouYinApiProduct]({}, {}) detail response has no aweme_detail, retry with aid=1128",
                                id, itemId);
                        String appDetailResponse = doGetAbogusRequest(appDetailPath, workUrl);
                        logger.info("[DouYinApiProduct]({}, {}) aid=1128 itemInfoResponse: {}",
                                id, itemId, appDetailResponse);
                        this.itemInfo = parseItemInfoIfPresent(appDetailResponse);
                    }
                    if (!hasAwemeDetail(this.itemInfo)) {
                        logger.warn("[DouYinApiProduct]({}, {}) signed detail unavailable, fallback to browser",
                                id, itemId);
                        String browserResponse = fetchDetailFromBrowser();
                        this.itemInfo = parseItemInfoIfPresent(browserResponse);
                    }
                    if (!hasAwemeDetail(this.itemInfo)) {
                        throw new IOException("Douyin detail response has no aweme_detail, status_code="
                                + (this.itemInfo == null ? null : this.itemInfo.getStatusCode()));
                    }
                }
                case LIVE_TYPE_1, LIVE_TYPE_2 -> {
                    String liveInfoDataPath = buildLiveRoomPath();
                    logger.info("[DouYinApiProduct]({}, {}) liveInfoDataPath: {}", id, this.itemId, liveInfoDataPath);
                    String liveInfoDataResponse = doGetXbogusRequest(liveInfoDataPath,
                            "https://live.douyin.com/" + this.itemId);
                    logger.info("[DouYinApiProduct]({}, {}) liveInfoDataResponse: {}", id, this.itemId, liveInfoDataResponse);
                    if (!StringUtils.hasText(liveInfoDataResponse)) {
                        throw new IOException("Douyin live room response is empty");
                    }
                    try {
                        this.roomInfoData = GsonUtil.toBean(liveInfoDataResponse, RoomInfoDataRespModel.class);
                    } catch (Exception exception) {
                        throw new IOException("Unable to parse Douyin live room response", exception);
                    }
                    // Keep the live status decision at the response boundary.
                    // A stopped/scheduled room can still contain old stream
                    // metadata, so it must be rejected before any caller can
                    // build preview URLs or fall back to cached data.
                    requireLiveRoomStatus();
                }
                case IMAGE_TYPE ->
                        logger.info("[DouYinApiProduct]({}, {}) Unsupported item type id: {}", id, itemId, itemTypeId);
            }
        }
    }

    /**
     * 下面是打印log区域
     */
    public void printParams() {
        logger.info("[DouYinApiProduct]({}, {}) params: {url={}, directPath={}, itemTypeId={}}", id, itemId, url, directUrl, itemTypeId);
    }

    public PublicTiktokDataRespModel generateData() {
        PublicTiktokDataRespModel publicData = null;
        try {
            switch (Objects.requireNonNull(DouYinTypeEnums.getEnumsByCode(this.itemTypeId))) {
                case MUSIC_TYPE -> {
                    if (!Objects.isNull(this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic())) {
                        if (this.version.equals(4)) {
                            String key = ShortKeyGenerator.getKey(null);
                            String title = this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().getTitle();
                            String link = this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().getPlayUrl().getUri();
                            redisService.set(TIKTOK_DATA_KEY_PREFIX + key, GsonUtil.toString(new ShortDouYinItemDataModel(title, link, null, null, null, null)), EXPIRE_TIME);
                            if (isMobile) {
                                this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setRealPath(link);
                            } else {
                                this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setRealPath(ShortKeyGenerator.generateShortUrl(link, EXPIRE_TIME, host, redisService).getUrl());
                            }
                            this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setMockPreviewMusicPath(host + "tools/DouYin/pro/player/music/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)));
                            this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setMockDownloadMusicPath(ShortKeyGenerator.generateShortUrl(host + "tools/DouYin/download/music?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)), EXPIRE_TIME, host, redisService).getUrl());
                        } else if (this.version.equals(3)) {
                            String title = this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().getTitle();
                            String link = this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().getPlayUrl().getUri();
                            this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setRealPath(ShortKeyGenerator.generateShortUrl(link, EXPIRE_TIME, host, redisService).getUrl());
                            this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setMockPreviewMusicPath(host + "tools/DouYin/pro/player/music?" + (StringUtils.hasLength(title) ? "title=" + Base64Utils.encodeToUrlSafeString(title.getBytes(StandardCharsets.UTF_8)) + "&" : "") + "path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)));
                            this.musicItemInfo.getAwemeMusicDetail().get(0).getMusic().setMockDownloadMusicPath(host + "tools/DouYin/download/music?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)));
                        }
                    }
                }
                case NOTE_TYPE -> {
                    requireAwemeDetail();
                    if (!Objects.isNull(this.itemInfo.getAwemeDetailModel().getImages())) {
                        if (this.version.equals(4)) {
                            String key = ShortKeyGenerator.getKey(null);
                            String title = this.itemInfo.getAwemeDetailModel().getDesc();
                            ArrayList<String> urlList = new ArrayList<>();
                            for (Object image : GsonUtil.toBean(GsonUtil.toString(this.itemInfo.getAwemeDetailModel().getImages()), ArrayList.class)) {
                                ImageItemDataModel imageItem = GsonUtil.toBean(GsonUtil.toString(image), ImageItemDataModel.class);
                                if (!Objects.isNull(imageItem.getUrlList())) {
                                    urlList.add(imageItem.getUrlList().get(0));
                                }
                            }
                            redisService.set(TIKTOK_DATA_KEY_PREFIX + key, GsonUtil.toString(new ShortImageDataModel(title, urlList)), EXPIRE_TIME);
                            this.itemInfo.getAwemeDetailModel().setMockPreviewPicturePath(host + "tools/DouYin/pro/player/picture/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)));
                        }
                    }
                }
                case LIVE_TYPE_1, LIVE_TYPE_2 -> {
                    requireLiveRoom();
                    if (!Objects.isNull(this.roomInfoData.getData().getData().get(0))) {
                        String roomId = this.roomInfoData.getData().getEnterRoomId();
                        this.roomInfoData.getData().getData().get(0).setRankListData(host + "tools/DouYin/api/ranklist/audience?roomId=" + roomId + "&version=3&extra=0");
                        this.roomInfoData.getData().getData().get(0).setRankListDataBackup(host + "tools/DouYin/api/ranklist/audience?roomId=" + roomId + "&version=3&extra=1");
                        ArrayList<String> rankListDataSpecialLiat = new ArrayList<>();
                        rankListDataSpecialLiat.add(host + "tools/DouYin/api/ranklist/audience?roomId=" + roomId + "&version=3&extra=1&nickname=神秘人&config=2&count=-1");
                        rankListDataSpecialLiat.add(host + "tools/DouYin/api/ranklist/audience?roomId=" + roomId + "&version=3&extra=1&nickname=dou&config=2&count=-1");
                        rankListDataSpecialLiat.add(host + "tools/DouYin/api/ranklist/audience?roomId=" + roomId + "&version=3&extra=1&nickname=神秘嘉宾&config=2&count=-1");
                        this.roomInfoData.getData().getData().get(0).setRankListDataSpecialLiat(rankListDataSpecialLiat);
                    }
                    if (!Objects.isNull(this.roomInfoData.getData().getData().get(0).getStreamUrl())) {
                        if (this.version.equals(4)) {
                            String key = ShortKeyGenerator.getKey(null);
                            String title = this.roomInfoData.getData().getData().get(0).getOwner().getNickname() + "的直播间";
                            String link = this.roomInfoData.getData().getData().get(0).getStreamUrl().getFlvPullUrl().getFullHd1();
                            PullUrlModel flvPullUrl = null;
                            PullUrlModel hlsPullUrl = null;
                            try {
                                flvPullUrl = this.roomInfoData.getData().getData().get(0).getStreamUrl().getFlvPullUrl();
                            } catch (Exception ignored) {
                            }
                            try {
                                hlsPullUrl = this.roomInfoData.getData().getData().get(0).getStreamUrl().getHlsPullUrlMap();
                            } catch (Exception ignored) {
                            }
                            MultiLiveQualityInfoModel multiQualityInfo = new MultiLiveQualityInfoModel(
                                    new MultiLiveQualityDetailInfoModel(
                                            getPullUrl(Objects.isNull(flvPullUrl) ? null : flvPullUrl.getFullHd1()),
                                            getPullUrl(Objects.isNull(flvPullUrl) ? null : flvPullUrl.getHd1()),
                                            getPullUrl(Objects.isNull(flvPullUrl) ? null : flvPullUrl.getSd1()),
                                            getPullUrl(Objects.isNull(flvPullUrl) ? null : flvPullUrl.getSd2())
                                    ),
                                    new MultiLiveQualityDetailInfoModel(
                                            getPullUrl(Objects.isNull(hlsPullUrl) ? null : hlsPullUrl.getFullHd1()),
                                            getPullUrl(Objects.isNull(hlsPullUrl) ? null : hlsPullUrl.getHd1()),
                                            getPullUrl(Objects.isNull(hlsPullUrl) ? null : hlsPullUrl.getSd1()),
                                            getPullUrl(Objects.isNull(hlsPullUrl) ? null : hlsPullUrl.getSd2())
                                    )
                            );
                            redisService.set(TIKTOK_DATA_KEY_PREFIX + key, GsonUtil.toString(new ShortDouYinItemDataModel(title, link, null, null, null, multiQualityInfo)), EXPIRE_TIME);
                            this.roomInfoData.getData().getData().get(0).getStreamUrl().setMockPreviewLivePath(host + "tools/DouYin/pro/player/live/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)) + "&type=hls");
                            this.roomInfoData.getData().getData().get(0).getStreamUrl().setMockPreviewLivePathBackup(host + "tools/DouYin/pro/player/live/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)) + "&type=flv");
                        } else if (this.version.equals(3)) {
                            String title = this.roomInfoData.getData().getData().get(0).getOwner().getNickname() + "的直播间";
                            String link = this.roomInfoData.getData().getData().get(0).getStreamUrl().getFlvPullUrl().getFullHd1();
                            this.roomInfoData.getData().getData().get(0).getStreamUrl().setMockPreviewLivePath(host + "tools/DouYin/pro/player/live?" + (StringUtils.hasLength(title) && !"的直播间".equals(title) ? "title=" + Base64Utils.encodeToUrlSafeString(title.getBytes(StandardCharsets.UTF_8)) + "&" : "") + "path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)));
                        } else if (this.version.equals(2)) {
                            String link = this.roomInfoData.getData().getData().get(0).getStreamUrl().getFlvPullUrl().getFullHd1();
                            this.roomInfoData.getData().getData().get(0).getStreamUrl().setMockPreviewLivePath(host + "tools/DouYin/preview/liveStream?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)));
                        }
                    }
                }
                case VIDEO_TYPE -> {
                    requireAwemeDetail();
                    if (this.itemInfo.getAwemeDetailModel().getVideo() == null
                            || this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr() == null
                            || ObjectUtils.isEmpty(this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList())) {
                        throw new IllegalStateException("Douyin video detail has no playable play_addr");
                    }
                    String vid = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUri();
                    String ratio = this.itemInfo.getAwemeDetailModel().getVideo().getRatio();
                    if (ObjectUtils.isEmpty(ratio) || Objects.equals(ratio, "default")) {
                        ratio = "540p";
                    }
                    if (!ObjectUtils.isEmpty(vid)) {
                        if (this.version.equals(4)) {
                            String key = ShortKeyGenerator.getKey(null);
                            String title = this.itemInfo.getAwemeDetailModel().getDesc();
                            String link = ShortKeyGenerator.generateShortUrl(this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList().get(0), EXPIRE_TIME, host, redisService).getUrl();
                            String proxyLink = reformatPath(this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList().get(0), false);
                            PlayAddrInfoModel playAddr = null;
                            PlayAddrInfoModel playAddrH264 = null;
                            PlayAddrInfoModel playAddr265 = null;
                            try {
                                playAddr = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr();
                            } catch (Exception ignored) {
                            }
                            try {
                                playAddrH264 = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddrH264();
                            } catch (Exception ignored) {
                            }
                            try {
                                playAddr265 = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr265();
                            } catch (Exception ignored) {
                            }
                            ArrayList<MultiVideoQualityInfoModel> proxyMultiVideoQualityInfoList = new ArrayList<>();
                            ArrayList<MultiVideoQualityInfoModel> mockProxyMultiVideoDownloadInfoList = new ArrayList<>();
                            // 取出三个里最多的那一个
                            Integer maxIndex = getVidMaxIndex(playAddr, playAddr265, playAddrH264);
                            for (int i = 0; i < DouyinMiddlewareServerEnums.values().length; i++) {
                                try {
                                    if (i >= maxIndex) {
                                        break;
                                    }
                                    String hd = Objects.isNull(playAddrH264) ? playAddr.getUrlList().get(i) : playAddrH264.getUrlList().get(i);
                                    String sd = Objects.isNull(playAddr265) ? null : playAddr265.getUrlList().get(i);
                                    if (ObjectUtils.isEmpty(hd) && ObjectUtils.isEmpty(sd)) {
                                        continue;
                                    }
                                    proxyMultiVideoQualityInfoList.add(new MultiVideoQualityInfoModel(reformatPath(hd, false), reformatPath(sd, false)));
                                    mockProxyMultiVideoDownloadInfoList.add(new MultiVideoQualityInfoModel(reformatPath(hd, true), reformatPath(sd, true)));
                                } catch (Exception e) {
                                    e.printStackTrace();
                                }
                            }
                            MultiVideoQualityInfoModel multiQualityInfo = new MultiVideoQualityInfoModel(
                                    getVideoUrl(Objects.isNull(playAddrH264) ? Objects.isNull(playAddr) ? null : playAddr.getUrlList().get(0) : playAddrH264.getUrlList().get(0)),
                                    getVideoUrl(Objects.isNull(playAddr265) ? null : playAddr265.getUrlList().get(0))
                            );
                            redisService.set(TIKTOK_DATA_KEY_PREFIX + key, GsonUtil.toString(new ShortDouYinItemDataModel(title, link, proxyLink, multiQualityInfo, proxyMultiVideoQualityInfoList, null)), EXPIRE_TIME);
                            if (isMobile) {
                                this.itemInfo.getAwemeDetailModel().getVideo().setRealPath(this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList().get(0));
                            } else {
                                this.itemInfo.getAwemeDetailModel().getVideo().setRealPath(ShortKeyGenerator.generateShortUrl(link, EXPIRE_TIME, host, redisService).getUrl());
                            }
                            ArrayList<String> mockPreviewProxyVidPathList = new ArrayList<>();
                            for (int i = 0; i < proxyMultiVideoQualityInfoList.size(); i++) {
                                mockPreviewProxyVidPathList.add(host + "tools/DouYin/pro/player/video/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)) + "&proxy=true&proxyExtra=" + (i + 1));
                            }
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockPreviewVidPath(host + "tools/DouYin/pro/player/video/short?key=" + Base64Utils.encodeToUrlSafeString(key.getBytes(StandardCharsets.UTF_8)));
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockDownloadVidPath(ShortKeyGenerator.generateShortUrl(host + "tools/DouYin/preview/video?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)) + "&isDownload=true", EXPIRE_TIME, host, redisService).getUrl());
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockPreviewProxyVidPathList(mockPreviewProxyVidPathList);
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockDownloadProxyVidPathList(mockProxyMultiVideoDownloadInfoList);
                        } else if (this.version.equals(3)) {
                            String title = this.itemInfo.getAwemeDetailModel().getDesc();
                            String link = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList().get(0);
                            String previewPath = host + "tools/DouYin/preview/video?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8));
                            this.itemInfo.getAwemeDetailModel().getVideo().setRealPath(link);
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockPreviewVidPath(host + "tools/DouYin/pro/player/video?" + (StringUtils.hasLength(title) ? "title=" + Base64Utils.encodeToUrlSafeString(title.getBytes(StandardCharsets.UTF_8)) + "&" : "") + "path=" + Base64Utils.encodeToUrlSafeString(previewPath.getBytes(StandardCharsets.UTF_8)));
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockDownloadVidPath(host + "tools/DouYin/preview/video?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)) + "&isDownload=true");
                        } else if (this.version.equals(2)) {
                            String link = this.itemInfo.getAwemeDetailModel().getVideo().getPlayAddr().getUrlList().get(0);
                            this.itemInfo.getAwemeDetailModel().getVideo().setRealPath(link);
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockPreviewVidPath(host + "tools/DouYin/preview/video?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)));
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockDownloadVidPath(host + "tools/DouYin/preview/video?path=" + Base64Utils.encodeToUrlSafeString(link.getBytes(StandardCharsets.UTF_8)) + "&isDownload=true");
                        } else if (this.version.equals(1)) {
                            String link = "https://aweme.snssdk.com/aweme/v1/play/?video_id=" + vid + "&line=0&ratio=" + ratio + "&media_type=4&vr_type=0&improve_bitrate=0&is_play_url=1&is_support_h265=0&source=PackSourceEnum_PUBLISH";
                            this.itemInfo.getAwemeDetailModel().getVideo().setRealPath(link);
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockPreviewVidPath(host + "tools/DouYin/player/video?vid=" + vid + "&ratio=" + ratio + "&isDownload=0");
                            this.itemInfo.getAwemeDetailModel().getVideo().setMockDownloadVidPath(host + "tools/DouYin/player/video?vid=" + vid + "&ratio=" + ratio + "&isDownload=1");
                        }
                        // logger.info("[DouYinApiProduct]({}, {}) realFile: {}", id, itemId,HttpClientUtil.doGetRedirectLocation(link, HeaderUtil.getDouYinDownloadHeader(), null));
                    }
                }
                case IMAGE_TYPE ->
                        logger.info("[DouYinApiProduct]({}, {}) Unsupported item type id: {}", id, itemId, itemTypeId);
            }
        } catch (DouyinLiveNotOnAirException e) {
            // Keep the business exception intact. The controller must return
            // LIVE_NOT_ON_AIR instead of treating a stopped room as a generic
            // parse failure and serving an old cached result.
            throw e;
        } catch (Exception e) {
            logger.error("[DouYinApiProduct]({}, {}) generate data failed", id, itemId, e);
            throw new IllegalStateException("Douyin response data is incomplete", e);
        }
        publicData = new PublicTiktokDataRespModel(this.itemTypeId, this.itemInfo, this.musicItemInfo, this.roomInfoData);
        logger.info("[DouYinApiProduct]({}, {}) publicData: {}", id, itemId, publicData);
        return publicData;
    }

    private ItemInfoRespModel parseItemInfoResponse(String response) throws IOException {
        if (!StringUtils.hasText(response)) {
            throw new IOException("Douyin detail response is empty");
        }
        try {
            return GsonUtil.toBean(response, ItemInfoRespModel.class);
        } catch (Exception exception) {
            throw new IOException("Unable to parse Douyin detail response", exception);
        }
    }

    /**
     * Keep the live room request compatible with the browser request used by
     * live-watcher. The endpoint still returns the JSON shape consumed by the
     * existing ToolsApi response; this is not the protobuf IM endpoint used
     * only by the listener.
     */
    private String buildLiveRoomPath() {
        StringBuilder path = new StringBuilder("https://live.douyin.com/webcast/room/web/enter/?")
                .append("aid=6383")
                .append("&device_platform=web")
                .append("&channel=channel_pc_web")
                .append("&source=channel_pc_web")
                .append("&update_version_code=170400")
                .append("&pc_client_type=1")
                .append("&version_code=190500")
                .append("&version_name=19.5.0")
                .append("&cookie_enabled=true")
                .append("&screen_width=1280")
                .append("&screen_height=720")
                .append("&browser_language=zh-CN")
                .append("&browser_platform=Win32")
                .append("&browser_name=Chrome")
                .append("&browser_version=139.0.0.0")
                .append("&browser_online=true")
                .append("&engine_name=Blink")
                .append("&engine_version=139.0.0.0")
                .append("&os_name=Windows")
                .append("&os_version=10")
                .append("&cpu_core_num=16")
                .append("&device_memory=8")
                .append("&platform=PC")
                .append("&downlink=10")
                .append("&effective_type=4g")
                .append("&round_trip_time=250")
                .append("&web_rid=").append(encodeQueryValue(this.itemId));
        String msToken = getLiveMsToken();
        if (StringUtils.hasLength(msToken)) {
            path.append("&msToken=").append(encodeQueryValue(msToken));
        }
        return path.toString();
    }

    private String getLiveMsToken() {
        String configured = getCookieValue("msToken");
        if (StringUtils.hasLength(configured)) {
            return configured;
        }
        if (!StringUtils.hasLength(liveMsToken)) {
            liveMsToken = DouyinSignatureService.getInstance().generateMsToken();
        }
        return liveMsToken;
    }

    private void requireLiveRoom() {
        if (this.roomInfoData == null
                || this.roomInfoData.getData() == null
                || this.roomInfoData.getData().getData() == null
                || this.roomInfoData.getData().getData().isEmpty()
                || this.roomInfoData.getData().getData().get(0) == null) {
            throw new IllegalStateException("Douyin live room response has no room data");
        }
        var room = this.roomInfoData.getData().getData().get(0);
        requireLiveRoomStatus();
        if (room.getStreamUrl() == null
                || room.getStreamUrl().getFlvPullUrl() == null
                || !StringUtils.hasLength(room.getStreamUrl().getFlvPullUrl().getFullHd1())) {
            throw new IllegalStateException("Douyin live room response has no playable FLV stream");
        }
    }

    private void requireLiveRoomStatus() {
        if (this.roomInfoData == null
                || this.roomInfoData.getData() == null
                || this.roomInfoData.getData().getData() == null
                || this.roomInfoData.getData().getData().isEmpty()
                || this.roomInfoData.getData().getData().get(0) == null) {
            throw new IllegalStateException("Douyin live room response has no room data");
        }
        var room = this.roomInfoData.getData().getData().get(0);
        Integer roomStatus = this.roomInfoData.getData().getRoomStatus();
        Integer itemStatus = room.getStatus();
        // Scheduled/ended rooms can still contain stale stream metadata.
        // Only an explicit on-air status is allowed to produce live data.
        // live-watcher reads roomInfo.room.status, which maps to data[0].status
        // here. The outer room_status is an aggregate field and must not be
        // used to turn a missing room status into an on-air result.
        boolean onAir = Objects.equals(itemStatus, LIVE_ROOM_ON_AIR_STATUS);
        if (!onAir) {
            throw new DouyinLiveNotOnAirException(roomStatus, itemStatus, room.getStatusStr());
        }
    }

    private String buildDetailPath(String aid) {
        String uifid = getCookieValue("UIFID_TEMP");
        if (!StringUtils.hasLength(uifid)) {
            uifid = getCookieValue("UIFID");
        }
        // UIFID is issued by Douyin's browser session. Never invent one for
        // the HTTP path: a random UIFID makes the query/header/cookie identity
        // inconsistent and Douyin answers with HTTP 200 and an empty body.
        String msToken = getCookieValue("msToken");
        String verifyFp = getCookieValue("s_v_web_id");
        String webId = getCookieValue("webid");
        if (!StringUtils.hasLength(webId)) {
            webId = getCookieValue("tt_webid");
        }
        if (!StringUtils.hasLength(webId)) {
            // The current web implementation uses 0 when no persisted webid
            // exists. Do not create a new identity for every detail request.
            webId = "0";
        }

        StringBuilder path = new StringBuilder("https://www.douyin.com/aweme/v1/web/aweme/detail/?")
                .append("device_platform=webapp")
                .append("&aid=").append(aid)
                .append("&channel=channel_pc_web")
                .append("&aweme_id=").append(encodeQueryValue(itemId))
                .append("&request_source=600")
                .append("&origin_type=video_page")
                .append("&update_version_code=170400")
                .append("&pc_client_type=1")
                .append("&pc_libra_divert=Windows")
                .append("&support_h265=0")
                .append("&support_dash=0")
                .append("&version_code=190500")
                .append("&version_name=19.5.0")
                .append("&cookie_enabled=true")
                .append("&screen_width=1280")
                .append("&screen_height=720")
                .append("&browser_language=zh-CN")
                .append("&browser_platform=Win32")
                .append("&browser_name=Chrome")
                .append("&browser_version=139.0.0.0")
                .append("&browser_online=true")
                .append("&engine_name=Blink")
                .append("&engine_version=139.0.0.0")
                .append("&os_name=Windows")
                .append("&os_version=10")
                .append("&cpu_core_num=16")
                .append("&device_memory=8")
                .append("&platform=PC")
                .append("&downlink=10")
                .append("&effective_type=4g")
                .append("&round_trip_time=250")
                .append("&webid=").append(encodeQueryValue(webId));
        if (StringUtils.hasLength(msToken)) {
            path.append("&msToken=").append(encodeQueryValue(msToken));
        }
        if (StringUtils.hasLength(uifid)) {
            path.append("&uifid=").append(encodeQueryValue(uifid));
        }
        if (StringUtils.hasLength(verifyFp)) {
            // The web page sends both aliases for the browser fingerprint.
            // Omitting them can produce HTTP 200 with an empty detail body.
            path.append("&verifyFp=").append(encodeQueryValue(verifyFp));
            path.append("&fp=").append(encodeQueryValue(verifyFp));
        }
        return path.toString();
    }

    private String randomUifid() {
        String alphabet = "0123456789ABCDEF";
        StringBuilder value = new StringBuilder(44);
        for (int i = 0; i < 44; i++) {
            value.append(alphabet.charAt(ThreadLocalRandom.current().nextInt(alphabet.length())));
        }
        return value.toString();
    }

    private String encodeQueryValue(String value) {
        if (!StringUtils.hasLength(value)) {
            return "";
        }
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private ItemInfoRespModel parseItemInfoIfPresent(String response) {
        if (!StringUtils.hasText(response)) {
            return null;
        }
        try {
            return GsonUtil.toBean(response, ItemInfoRespModel.class);
        } catch (Exception exception) {
            logger.warn("[DouYinApiProduct]({}, {}) unable to parse detail response, fallback will be attempted: {}",
                    id, itemId, exception.getMessage());
            return null;
        }
    }

    private String fetchDetailFromBrowser() {
        try {
            String response = NodeDouYinBrowserClient.fetchDetail(
                    this.itemId,
                    Objects.equals(this.itemTypeId, NOTE_TYPE.getCode()),
                    this.cookieData);
            logger.info("[DouYinApiProduct]({}, {}) browser detail response bodyLength={}",
                    id, itemId, response == null ? 0 : response.length());
            return response;
        } catch (Exception exception) {
            logger.warn("[DouYinApiProduct]({}, {}) browser detail request failed, fallback to signed HTTP: {}",
                    id, itemId, exception.getMessage());
            return null;
        }
    }

    private boolean hasAwemeDetail(ItemInfoRespModel response) {
        return response != null && response.getAwemeDetailModel() != null;
    }

    private void requireAwemeDetail() {
        if (!hasAwemeDetail(this.itemInfo)) {
            throw new IllegalStateException("Douyin detail data is unavailable");
        }
    }

    private Integer getVidMaxIndex(PlayAddrInfoModel playAddr, PlayAddrInfoModel playAddr265, PlayAddrInfoModel playAddrH264) {
        int tmp = 0;
        if (!ObjectUtils.isEmpty(playAddr) && playAddr.getUrlList().size() > tmp) {
            tmp = playAddr.getUrlList().size();
        }
        if (!ObjectUtils.isEmpty(playAddr265) && playAddr265.getUrlList().size() > tmp) {
            tmp = playAddr265.getUrlList().size();
        }
        if (!ObjectUtils.isEmpty(playAddrH264) && playAddrH264.getUrlList().size() > tmp) {
            tmp = playAddrH264.getUrlList().size();
        }
        return tmp;
    }

    private String reformatPath(String path, Boolean isDownload) {
        try {
//            DouyinMiddlewareServerEnums middlewareServerEnum = DouyinMiddlewareServerEnums.getDouyinMiddlewareServerEnumsByUrl(path);
//            if (middlewareServerEnum != null) {
//                if (middlewareServerEnum.getIsGateWay() == true) {
//                    path = formatHost(cdnHostPrefix.toString(), middlewareServerEnum.getPort(), middlewareServerEnum.getIsHttps()) + "/" + (ObjectUtils.isEmpty(middlewareServerEnum.getServiceName()) ? "null" : middlewareServerEnum.getServiceName()) + "/" + path.replaceFirst(middlewareServerEnum.getPrefix(), "");
//                } else if (ObjectUtils.isEmpty(middlewareServerEnum.getOrigin()) || middlewareServerEnum.getNeedOrigin() == false) {
//                    path = formatHost(cdnHostPrefix.toString(), middlewareServerEnum.getPort(), middlewareServerEnum.getIsHttps()) + "/" + path.replaceFirst(middlewareServerEnum.getPrefix(), "");
//                } else {
//                    path = formatHost(cdnHostPrefix.toString(), middlewareServerEnum.getPort(), middlewareServerEnum.getIsHttps()) + "/" + formatHost(cdnHostPrefix.toString(), middlewareServerEnum.getOrigin(), middlewareServerEnum.getIsHttps()) + "/" + path.replaceFirst(middlewareServerEnum.getPrefix(), "");
//                }
//                return path;
//            }
            return CdnServiceGenerator.getCdnService(
                    path,
                    host,
                    cdnHost,
                    true,
                    null,
                    null,
                    null,
                    isDownload,
                    null,
                    true,
                    true,
                    redisService
            );
        } catch (Exception e) {
            return null;
        }
    }

    private String formatHost(String host, Integer port, Boolean isHttps) {
        if (!ObjectUtils.isEmpty(port)) {
            host = host + ":" + port;
        }
        if (isHttps) {
            host = host.replaceFirst("http://", "https://");
        }
        return host;
    }

    private String doGetXbogusRequest(String inputUrl) throws IOException, URISyntaxException {
        return doGetXbogusRequest(inputUrl, null);
    }

    private String doGetXbogusRequest(String inputUrl, String referer) throws IOException, URISyntaxException {
        XbogusDataModel xbogusDataModel = XbogusUtil.encrypt(inputUrl);
        if (Objects.isNull(xbogusDataModel) || ObjectUtils.isEmpty(xbogusDataModel.getUrl())) {
            logger.error("[DouYinApiProduct]({}, {}) encrypt error, encryptResult: {}", id, itemId, xbogusDataModel);
            throw new NullPointerException("encrypt error");
        }
        logger.info("[DouYinApiProduct]({}, {}) encryptResult: {}", id, itemId, xbogusDataModel);
        String response;
        boolean isLive = Objects.equals(this.itemTypeId, LIVE_TYPE_1.getCode()) || Objects.equals(this.itemTypeId, LIVE_TYPE_2.getCode());
        String ticket = StringUtils.hasLength(xbogusDataModel.getTtwid())
                ? xbogusDataModel.getTtwid() : getCookieValue("ttwid");
        if (!StringUtils.hasLength(ticket)) {
            ticket = isLive
                    ? DouyinSignatureService.getInstance().getTtwid()
                    : getTicket();
        }
        String token = isLive ? getLiveMsToken() : xbogusDataModel.getMstoken();
        int retryTime = 0;
        while (retryTime < MAX_RETRY_TIMES) {
            Map<String, String> headers = HeaderUtil.getDouYinSpecialHeader(
                    token, ticket, cookieData, isLive);
            if (isLive && StringUtils.hasLength(referer)) {
                headers.put("Referer", referer);
                headers.put("referer", referer);
            }
            response = HttpClientUtil.doGet(xbogusDataModel.getUrl(), headers, null);
            if (StringUtils.hasLength(response)) {
                return response;
            }
            retryTime++;
            logger.info("[DouYinApiProduct]({}, {}) Get data error, retry time: {}", id, itemId, retryTime);
        }
        return null;
    }

    private String doGetAbogusRequest(String inputUrl) throws IOException, URISyntaxException {
        return doGetAbogusRequest(inputUrl, "https://www.douyin.com/");
    }

    private String doGetAbogusRequest(String inputUrl, String referer) throws IOException, URISyntaxException {
        String uifid = getCookieValue("UIFID_TEMP");
        if (!StringUtils.hasLength(uifid)) {
            uifid = getCookieValue("UIFID");
        }
        if (!StringUtils.hasLength(uifid)) {
            uifid = detailUifid;
        }
        String requestUrl = NodeDouYinSigner.signDetail(inputUrl, uifid);
        String response;
        // Keep the same persisted identity in the query and Cookie. Do not
        // introduce the random helper token produced by older signing flows.
        String ticket = getCookieValue("ttwid");
        if (!StringUtils.hasLength(ticket)) {
            ticket = getTicket();
        }
        String msToken = getCookieValue("msToken");
        /*
         * Keep the detail request's Cookie and query identity aligned with the
         * browser. In particular, do not invent an msToken when the browser
         * session did not issue one; a random token in only the signed HTTP
         * request makes Douyin silently return HTTP 200 with an empty body.
         */
        Map<String, String> headers = HeaderUtil.getDouYinWorkHeader(
                msToken, ticket, cookieData, referer, uifid);
        HttpClientUtil.HttpResult result = HttpClientUtil.getResponseQuickExact(requestUrl, headers);
        response = result.body();
        logger.info("[DouYinApiProduct]({}, {}) detail response status={}, bodyLength={}",
                id, itemId, result.statusCode(), response == null ? 0 : response.length());
        if (StringUtils.hasLength(response)) {
            String normalized = response.trim();
            if (normalized.startsWith("{") || normalized.startsWith("[")) {
                return response;
            }
            logger.warn("[DouYinApiProduct]({}, {}) non-json response: {}", id, itemId,
                    normalized.substring(0, Math.min(normalized.length(), 160)));
        }
        logger.info("[DouYinApiProduct]({}, {}) signed detail rejected, skipping duplicate retry",
                id, itemId);
        return null;
    }

    private String getCookieValue(String name) {
        if (!StringUtils.hasLength(cookieData)) {
            return null;
        }
        for (String token : cookieData.split(";")) {
            String item = token.trim();
            int equals = item.indexOf('=');
            if (equals > 0 && name.equals(item.substring(0, equals).trim())) {
                return item.substring(equals + 1).trim();
            }
        }
        return null;
    }

    public void setVersion(Integer version) {
        this.version = version;
        logger.info("[DouYinApiProduct]({}, {}) setting version success: {}", id, itemId, version);
    }

    public void setRedis(RedisService redisService) {
        this.redisService = redisService;
    }

    private String getTicket() throws IOException {
        AtomicReference<String> ticket = new AtomicReference<>(null);
        List<Cookie> cookieData = HttpClientUtil.doPostJsonAndReturnCookie("https://ttwid.bytedance.com/ttwid/union/register/", HeaderUtil.getDouYinTicketGeneratorHeader(), TICKET_REGISTER_BODY);
        Optional<Cookie> ticketData = cookieData.stream().filter(item -> "ttwid".equals(item.getName())).findFirst();
        ticketData.ifPresent(cookie -> ticket.set(cookie.getValue()));
        return ticket.get();
    }

    private String getVideoUrl(String input) {
        if (StringUtils.hasLength(input)) {
            return ShortKeyGenerator.generateShortUrl(input, EXPIRE_TIME, host, redisService).getUrl();
        }
        return null;
    }

    private String getPullUrl(String input) {
        return StringUtils.hasLength(input) ? input : null;
    }

    private String getBase64(String input) {
        if (ObjectUtils.isEmpty(input)) {
            return null;
        }
        return Base64Utils.encodeToUrlSafeString(input.getBytes(StandardCharsets.UTF_8));
    }

    public void isMobile(Boolean isMobile) {
        this.isMobile = isMobile;
    }

    public void setCookie(String cookie) {
        this.cookieData = cookie;
    }

}
