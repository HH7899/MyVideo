package com.myvideo;

import android.net.Uri;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 视频地址识别与命名规则（嗅探的核心判断都在这里）。
 */
public class Sniff {

    private static final Pattern BAD_ASSET = Pattern.compile(
            ".*\\.(css|js|png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf|map|html?|json)(\\?|#|$).*");

    /** 是否是媒体地址：先排掉静态资源，再认后缀 / 关键字 / 带签名的直链 */
    public static boolean isMedia(String raw) {
        if (raw == null) {
            return false;
        }
        String u = raw.toLowerCase();
        if (BAD_ASSET.matcher(u).matches()) {
            return false;
        }
        if (isSigned(u)) {
            return true;
        }
        return u.contains(".m3u8") || u.contains("m3u8") || u.contains(".mp4") || u.contains(".flv")
                || u.contains(".m4s") || u.contains(".mkv") || u.contains(".webm")
                || u.contains("playlist") || u.contains("master.");
    }

    /** 字节 TOS 之类的无扩展名签名直链：签名/CDN 特征命中即视为媒体（静态图已由 BAD_ASSET 前置排除） */
    private static boolean isSigned(String u) {
        return u.contains("x-signature") || u.contains("x-expires") || u.contains("tos-cn")
                || u.contains("bytetos") || u.contains("byteimg") || u.contains("mime_type=video");
    }

    /** 候选列表里真正值得展示的条目 */
    public static boolean looksLikeVideo(String raw) {
        if (raw == null) {
            return false;
        }
        String u = raw.toLowerCase();
        if (BAD_ASSET.matcher(u).matches() || u.contains("/assets/") || u.contains("poster") || u.contains("cover")) {
            return false;
        }
        if (isSigned(u)) {
            return true;
        }
        return u.contains(".m3u8") || u.contains(".mp4") || u.contains(".flv")
                || u.contains(".mkv") || u.contains(".m4s") || u.contains(".webm");
    }

    public static boolean isHls(String url) {
        return url != null && url.toLowerCase().contains("m3u8");
    }

    /** 清晰度打分，用来给候选排序 */
    public static int quality(String url) {
        String u = url.toLowerCase();
        int score = u.contains("m3u8") ? 50 : 0;
        String[] tags = {"2160", "4k", "1440", "1080", "720", "540", "480", "360", "uhd", "fhd", "hd", "sd"};
        int[] weight = {90, 88, 80, 70, 50, 40, 30, 20, 85, 65, 45, 10};
        for (int i = 0; i < tags.length; i++) {
            if (u.contains(tags[i])) {
                score += weight[i];
            }
        }
        return score;
    }

    /** 列表里显示的短名：类型 + 域名 + 末三级路径 */
    public static String shortName(String url) {
        try {
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            if (host == null) {
                host = "unknown";
            }
            if (host.startsWith("www.")) {
                host = host.substring(4);
            }
            String path = uri.getPath() == null ? "" : uri.getPath();
            String[] parts = path.split("/");
            StringBuilder sb = new StringBuilder();
            int taken = 0;
            for (int i = parts.length - 1; i >= 0 && taken < 3; i--) {
                if (parts[i].length() != 0) {
                    sb.insert(0, "/" + parts[i]);
                    taken++;
                }
            }
            String q = uri.getQuery();
            if (q != null && q.length() > 0) {
                if (q.length() > 14) {
                    q = q.substring(0, 14) + "…";
                }
                sb.append("?").append(q);
            }
            return (isHls(url) ? "【HLS】" : "【直链】") + host + sb;
        } catch (Exception e) {
            return url.length() > 60 ? url.substring(0, 60) + "…" : url;
        }
    }

    public static String extOf(String url) {
        String u = url == null ? "" : url.toLowerCase();
        if (u.contains(".m3u8")) {
            return ".ts";
        }
        if (u.contains(".flv")) {
            return ".flv";
        }
        if (u.contains(".mkv")) {
            return ".mkv";
        }
        if (u.contains(".webm")) {
            return ".webm";
        }
        return ".mp4";
    }

    /** 从标题里找「第N集」这类集数标记 */
    public static String episodeTagOf(String s) {
        try {
            Matcher m = Pattern.compile("(第\\s*\\d+\\s*[集话期回]|EP?\\s*\\d{1,4}|\\d{1,4}\\s*集)").matcher(s);
            if (m.find()) {
                return m.group(1).replaceAll("\\s+", "");
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public static String normalizeTag(String s) {
        String t = Util.cleanName(s);
        if (t.length() == 0) {
            return "";
        }
        if (!t.matches("\\d{1,4}")) {
            return t;
        }
        return "第" + t + "集";
    }

    /** 剧名 + _集数 + 扩展名 */
    public static String buildName(String url, String title, String tag) {
        String name = Util.cleanName(title);
        if (name.length() == 0) {
            name = "视频";
        }
        if (name.length() > 55) {
            name = name.substring(0, 55);
        }
        String t = Util.cleanName(tag);
        if (t.length() == 0) {
            t = episodeTagOf(name);
        }
        if (t.length() > 0 && !name.contains(t)) {
            name = name + "_" + t;
        }
        return name + extOf(url);
    }
}
