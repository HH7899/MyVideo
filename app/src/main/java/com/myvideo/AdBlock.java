package com.myvideo;

import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.util.Locale;

/**
 * 保守的第三方广告 / 统计域名拦截。只拦公认的联盟与埋点域名，不误伤站点正文与视频流。
 */
public final class AdBlock {

    private static final String[] BLOCK = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "googletagmanager.com", "adservice.google", "adnxs.com", "adsrvr.org", "scorecardresearch.com",
            "quantserve.com", "criteo.com", "taboola.com", "outbrain.com", "zedo.com", "adroll.com",
            "cnzz.com", "umeng.com", "umengcloud.com", "talkingdata.net", "51.la", "adsterra.com",
            "propellerads.com", "popads.net", "popcash.net", "hilltopads.net", "adcash.com",
            "adpushup.com", "revolvcontent.com", "revcontent.com", "mgid.com", "plista.com",
            "mc.yandex.ru", "mc.yandex.com", "hotjar.com", "segment.com", "amplitude.com",
            "adjust.com", "appsflyer.com", "branch.io", "kochava.com", "appsflyer.cn"
    };

    private AdBlock() {
    }

    public static boolean isAdUrl(String raw) {
        if (raw == null || raw.length() == 0) {
            return false;
        }
        String host;
        try {
            host = new URL(raw).getHost();
        } catch (Exception e) {
            return false;
        }
        if (host == null) {
            return false;
        }
        host = host.toLowerCase(Locale.ROOT);
        for (String kw : BLOCK) {
            if (host.equals(kw) || host.endsWith("." + kw)) {
                return true;
            }
        }
        return false;
    }

    /** 返回一个空的 200 响应，让该资源静默失败。 */
    public static WebResourceResponse empty() {
        return new WebResourceResponse("text/plain", "utf-8",
                new ByteArrayInputStream(new byte[0]));
    }
}
