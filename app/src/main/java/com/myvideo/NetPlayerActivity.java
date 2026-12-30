package com.myvideo;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.pm.PackageManager;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * 内置网络播放器：页面用本地 assets 里的 hls.js 播放，m3u8/ts/mp4 全部由这里代理请求，
 * 顺手补上 Referer / UA / Cookie，防盗链站点也能放。
 */
public class NetPlayerActivity extends Activity {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_REFERER = "referer";
    public static final String EXTRA_UA = "ua";
    public static final String EXTRA_HEADERS = "headers";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_LIST = "list";
    public static final String EXTRA_INDEX = "index";
    /** 本地下载文件的绝对路径；非空时走应用内代理流，复用本播放器完整控制 */
    public static final String EXTRA_LOCAL = "local_path";

    private static final String ORIGIN = "https://player.local";

    private WebView web;
    private String referer = "";
    private String ua = "";
    private String headersJson;
    private String title = "";
    private String startUrl = "";
    private String localPath = "";
    private ArrayList<String> list = new ArrayList<String>();
    private int index = 0;

    private TextView tip;
    private float bright = -1f;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        startUrl = getIntent().getStringExtra(EXTRA_URL);
        localPath = safe(getIntent().getStringExtra(EXTRA_LOCAL));
        referer = safe(getIntent().getStringExtra(EXTRA_REFERER));
        ua = safe(getIntent().getStringExtra(EXTRA_UA));
        headersJson = getIntent().getStringExtra(EXTRA_HEADERS);
        title = safe(getIntent().getStringExtra(EXTRA_TITLE));
        if (localPath.length() > 0) {
            // 本地文件：交给应用内代理流喂给播放器内核，地址仅 App 内可解析
            startUrl = ORIGIN + "/local?name=" + Uri.encode(new File(localPath).getName());
        }
        ArrayList<String> got = getIntent().getStringArrayListExtra(EXTRA_LIST);
        if (got != null) {
            list = got;
        }
        if (list.isEmpty() && startUrl != null) {
            list.add(startUrl);
        }
        index = getIntent().getIntExtra(EXTRA_INDEX, -1);
        if (index < 0 || index >= list.size()) {
            index = 0;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).equals(startUrl)) {
                    index = i;
                    break;
                }
            }
        }
        if (startUrl == null && !list.isEmpty()) {
            startUrl = list.get(0);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        root.addView(web);

        tip = new TextView(this);
        tip.setTextColor(0xCCFFFFFF);
        tip.setTextSize(12);
        tip.setPadding(Util.dp(this, 16), Util.dp(this, 12), Util.dp(this, 16), Util.dp(this, 12));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2);
        tp.leftMargin = Util.dp(this, 16);
        tp.topMargin = Util.dp(this, 24);
        root.addView(tip, tp);

        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(false);
        }
        s.setUserAgentString(ua.length() > 0 ? ua : s.getUserAgentString());

        web.addJavascriptInterface(new Bridge(), "PB");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ORIGIN + "/local")) {
                    return fromLocal(localPath);
                }
                if (url.startsWith(ORIGIN)) {
                    return fromAssets(url);
                }
                // 媒体直连，不走本地代理流（代理一次性流在原生 video 管线里缓冲/分段异常）
                return null;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                Log.i("LB", "pb-console " + cm.message());
                return true;
            }
        });

        web.loadUrl(ORIGIN + "/index.html");
    }

    private void hideBars(boolean hide) {
        try {
            View d = getWindow().getDecorView();
            if (hide) {
                d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            } else {
                d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        } catch (Exception ignored) {
        }
    }

    private float curBrightness() {
        try {
            int v = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0.02f, Math.min(1f, v / 255f));
        } catch (Exception e) {
            return 0.5f;
        }
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    /* ---------------- 本地文件 ---------------- */

    private WebResourceResponse fromLocal(String path) {
        try {
            File f = new File(path);
            if (path == null || path.length() == 0 || !f.exists() || f.length() <= 0) {
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                        new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
            }
            String mime = Util.guessMime(f.getName());
            Map<String, String> h = new HashMap<String, String>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "no-store");
        return new WebResourceResponse(mime, "UTF-8", 200, "OK", h, new FileInputStream(f));
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                    new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
        }
    }

    /* ---------------- assets ---------------- */

    private WebResourceResponse fromAssets(String url) {
        String path = url.substring(ORIGIN.length());
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        if (path.length() == 0) {
            path = "index.html";
        }
        String mime = path.endsWith(".js") ? "application/javascript"
                : path.endsWith(".css") ? "text/css"
                : path.endsWith(".png") ? "image/png"
                : "text/html";
        try {
            InputStream in = getAssets().open(path);
            Map<String, String> h = new HashMap<String, String>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", h, in);
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                    new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
        }
    }

    /* ---------------- 媒体代理 ---------------- */

    private WebResourceResponse proxy(String url, Map<String, String> reqHeaders) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua.length() > 0 ? ua : "Mozilla/5.0");
            if (referer.length() > 0) {
                conn.setRequestProperty("Referer", referer);
                try {
                    java.net.URI u = java.net.URI.create(referer);
                    if (u.getScheme() != null && u.getHost() != null) {
                        conn.setRequestProperty("Origin", u.getScheme() + "://" + u.getHost());
                    }
                } catch (Exception ignored) {
                }
            }
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "identity");
            applySavedHeaders(conn, url);
            try {
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null && cookie.length() > 0) {
                    conn.setRequestProperty("Cookie", cookie);
                }
            } catch (Exception ignored) {
            }
            String range = null;
            if (reqHeaders != null) {
                for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                    if (e.getKey() != null && "range".equalsIgnoreCase(e.getKey())) {
                        range = e.getValue();
                    }
                }
            }
            if (range == null) {
                String r = null;
                try {
                    r = conn.getRequestProperty("Range");
                } catch (Exception ignored) {
                }
                range = r;
            }
            if (range != null && range.length() > 0) {
                conn.setRequestProperty("Range", range);
            }

            int code = conn.getResponseCode();
            if (code >= 400) {
                Log.i("LB", "pb-proxy reject code=" + code + " " + url);
                return null;
            }
            InputStream in = code == 206 || code == 200 ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) {
                Log.i("LB", "pb-proxy null-stream code=" + code + " " + url);
                return null;
            }
            String type = conn.getContentType();
            if (type == null) {
                type = guessType(url);
            }
            Log.i("LB", "pb-proxy code=" + code + " type=" + type + " len=" + conn.getContentLengthLong() + " " + url);
            if (type.contains(";")) {
                type = type.substring(0, type.indexOf(';')).trim();
            }
            Map<String, String> out = new HashMap<String, String>();
            out.put("Access-Control-Allow-Origin", "*");
            out.put("Access-Control-Expose-Headers", "Content-Length,Content-Range,Accept-Ranges");
            copy(conn, out, "Content-Range");
            copy(conn, out, "Accept-Ranges");
            copy(conn, out, "Content-Length");
            String status = code == 206 ? "Partial Content" : "OK";
            return new WebResourceResponse(type, null, code, status, out, in);
        } catch (Throwable t) {
            Log.i("LB", "pb-proxy ex=" + t + " " + url);
            return null;
        }
    }

    private void copy(HttpURLConnection conn, Map<String, String> out, String key) {
        try {
            String v = conn.getHeaderField(key);
            if (v != null && v.length() > 0) {
                out.put(key, v);
            }
        } catch (Exception ignored) {
        }
    }

    private void applySavedHeaders(HttpURLConnection conn, String url) {
        if (headersJson == null || headersJson.length() < 3) {
            return;
        }
        try {
            String host = new URL(url).getHost();
            JSONObject all = new JSONObject(headersJson);
            JSONObject one = all.optJSONObject(host);
            if (one == null) {
                java.util.Iterator<String> keys = all.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (host != null && k != null && host.endsWith(k)) {
                        one = all.optJSONObject(k);
                        break;
                    }
                }
            }
            if (one == null) {
                return;
            }
            java.util.Iterator<String> keys = one.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null) {
                    continue;
                }
                String lower = k.toLowerCase();
                if (lower.equals("host") || lower.equals("range") || lower.equals("accept-encoding")
                        || lower.equals("connection") || lower.equals("content-length")) {
                    continue;
                }
                String v = one.optString(k, null);
                if (v != null && v.length() > 0) {
                    try {
                        conn.setRequestProperty(k, v);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String guessType(String url) {
        String u = url.toLowerCase();
        if (u.contains(".m3u8")) {
            return "application/vnd.apple.mpegurl";
        }
        if (u.contains(".ts")) {
            return "video/mp2t";
        }
        if (u.contains(".m4s") || u.contains(".mp4")) {
            return "video/mp4";
        }
        if (u.contains(".key")) {
            return "application/octet-stream";
        }
        return "video/mp4";
    }

    /* ---------------- 与页面交互 ---------------- */

    private class Bridge {
        @JavascriptInterface
        public String config() {
            try {
                String histKey = localPath.length() > 0 ? localPath : startUrl;
                JSONObject o = new JSONObject();
                o.put("url", startUrl == null ? "" : startUrl);
                o.put("key", histKey);
                o.put("index", index);
                o.put("title", title);
                o.put("referer", referer);
                JSONArray arr = new JSONArray();
                for (String s : list) {
                    arr.put(s);
                }
                o.put("list", arr);
                o.put("rate", Store.getRate(NetPlayerActivity.this));
                o.put("resume", Store.resumeAt(NetPlayerActivity.this, histKey));
                o.put("autoFull", Store.getAutoFull(NetPlayerActivity.this));
                o.put("hideProgress", Store.getHideProgress(NetPlayerActivity.this));
                o.put("binge", Store.getBinge(NetPlayerActivity.this));
                o.put("headSec", Store.getHeadSec(NetPlayerActivity.this));
                o.put("tailSec", Store.getTailSec(NetPlayerActivity.this));
                o.put("local", localPath.length() > 0);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void saveProgress(String pageUrl, String t, double pos, double dur) {
            String histKey = localPath.length() > 0 ? localPath : pageUrl;
            Store.putHistory(NetPlayerActivity.this, t, histKey, pos, dur);
        }

        @JavascriptInterface
        public void setHeadSec(int sec) {
            Store.setHeadSec(NetPlayerActivity.this, sec);
        }

        @JavascriptInterface
        public void setTailSec(int sec) {
            Store.setTailSec(NetPlayerActivity.this, sec);
        }

        @JavascriptInterface
        public void tip(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    tip.setText(msg);
                    tip.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            tip.setText("");
                        }
                    }, 2500);
                }
            });
        }

        @JavascriptInterface
        public void close() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            });
        }

        @JavascriptInterface
        public void setFullscreen(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        setRequestedOrientation(on
                                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    } catch (Exception ignored) {
                    }
                    hideBars(on);
                }
            });
        }

        @JavascriptInterface
        public float getBrightness() {
            return bright > 0f ? bright : 0.5f;
        }

        @JavascriptInterface
        public void setBrightness(final double dv) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    bright = (float) Math.max(0.02, Math.min(1.0, dv));
                    lp.screenBrightness = bright;
                    getWindow().setAttributes(lp);
                }
            });
        }

        @JavascriptInterface
        public int getVolume() {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                return max <= 0 ? 0 : cur * 100 / max;
            } catch (Exception e) {
                return 50;
            }
        }

        @JavascriptInterface
        public void setVolume(final double percent) {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int v = (int) Math.round(Math.max(0, Math.min(100, percent)) * max / 100.0);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void download(String url, String name) {
            DownloadService.start(NetPlayerActivity.this, url, name, referer, ua, headersJson);
        }

        @JavascriptInterface
        public boolean isPipSupported() {
            if (Build.VERSION.SDK_INT < 24) {
                return false;
            }
            try {
                return getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void enterPip() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (Build.VERSION.SDK_INT >= 26) {
                            enterPictureInPictureMode(new PictureInPictureParams.Builder().build());
                        } else if (Build.VERSION.SDK_INT >= 24) {
                            enterPictureInPictureMode();
                        }
                    } catch (Exception e) {
                        Log.i("LB", "pip ex=" + e);
                    }
                }
            });
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 后台 / 锁屏继续播放：不主动暂停 WebView，起前台服务持 WakeLock 保活解码
        if (web != null) {
            PlaybackService.start(this, title);
        }
    }

    @Override
    protected void onDestroy() {
        PlaybackService.stop(this);
        try {
            if (web != null) {
                web.loadUrl("about:blank");
                web.destroy();
                web = null;
            }
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }
}
