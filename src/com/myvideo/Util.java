package com.myvideo;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * 通用工具。
 */
public class Util {

    public static String normalizeUrl(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.length() == 0) {
            return "";
        }
        if (t.startsWith("http://") || t.startsWith("https://")) {
            return t;
        }
        if (t.startsWith("//")) {
            return "https:" + t;
        }
        return "https://" + t;
    }

    public static String host(String url) {
        try {
            String h = Uri.parse(url).getHost();
            return h == null ? url : h;
        } catch (Exception e) {
            return url;
        }
    }

    public static String fmtTime(double sec) {
        if (sec <= 0 || Double.isNaN(sec) || Double.isInfinite(sec)) {
            return "00:00";
        }
        int s = (int) Math.floor(sec);
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int ss = s % 60;
        if (h > 0) {
            return String.format("%d:%02d:%02d", h, m, ss);
        }
        return String.format("%02d:%02d", m, ss);
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable roundStroke(int fill, int stroke, float radiusPx, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        d.setStroke(strokePx, stroke);
        return d;
    }

    public static String guessMime(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".ts")) {
            return "video/mp2t";
        }
        if (n.endsWith(".flv")) {
            return "video/x-flv";
        }
        if (n.endsWith(".mkv")) {
            return "video/x-matroska";
        }
        if (n.endsWith(".webm")) {
            return "video/webm";
        }
        if (n.endsWith(".mp3") || n.endsWith(".m4a")) {
            return "audio/mpeg";
        }
        return "video/mp4";
    }

    /** 文件名里不能出现的字符统一替换掉 */
    public static String cleanName(String s) {
        if (s == null) {
            return "";
        }
        return s.trim().replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").replaceAll("\\s+", " ").trim();
    }

    public static boolean isOnWifi(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected() && info.getType() == ConnectivityManager.TYPE_WIFI;
        } catch (Exception e) {
            return false;
        }
    }

    /** 开了「仅 WiFi」且当前不是 WiFi */
    public static boolean blockedByWifiOnly(Context c) {
        return Store.isWifiOnly(c) && !isOnWifi(c);
    }

    public static void toast(Context c, final String msg) {
        try {
            final Context app = c.getApplicationContext();
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    if (App.hasForeground()) {
                        try {
                            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                r.run();
            } else {
                new Handler(Looper.getMainLooper()).post(r);
            }
        } catch (Throwable ignored) {
        }
    }
}
