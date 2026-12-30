package com.myvideo;

import android.app.Activity;
import android.webkit.JavascriptInterface;

/**
 * 页面内脚本 ↔ Java 的桥（倍速、进度记忆、候选地址上报）。
 */
public class JsBridge {

    public interface Listener {
        void onMediaList(String json);

        void onToast(String msg);
    }

    private final Activity act;
    private final Listener listener;
    private final String pageUrl;
    private final float rate;

    public JsBridge(Activity act, Listener listener, String pageUrl, float rate) {
        this.act = act;
        this.listener = listener;
        this.pageUrl = pageUrl;
        this.rate = rate;
    }

    @JavascriptInterface
    public String getRate() {
        return String.valueOf(rate);
    }

    @JavascriptInterface
    public void saveProgress(final String title, final String url, final double pos, final double dur) {
        if (url == null || url.length() == 0) {
            return;
        }
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Store.putHistory(act, title, url, pos, dur);
            }
        });
    }

    @JavascriptInterface
    public double getResume(String url) {
        try {
            return Store.resumeAt(act, url);
        } catch (Exception e) {
            return 0;
        }
    }

    @JavascriptInterface
    public void onMediaList(final String json) {
        if (listener == null) {
            return;
        }
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                listener.onMediaList(json);
            }
        });
    }

    @JavascriptInterface
    public void toast(final String msg) {
        if (listener == null) {
            return;
        }
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                listener.onToast(msg);
            }
        });
    }

    @JavascriptInterface
    public String pageUrl() {
        return pageUrl == null ? "" : pageUrl;
    }
}
