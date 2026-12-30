package com.myvideo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 浏览器页：WebView + 右侧工具条 + 视频嗅探。
 * 嗅到视频后点击地址即用内置播放器播放，也可以直接下载。
 */
public class WebActivity extends Activity implements JsBridge.Listener {

    public static final String EXTRA_URL = "url";

    private static final float[] RATES = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f};

    private WebView web;
    private FrameLayout contentRoot;
    private FrameLayout fullContainer;
    private View railWrap;
    private View btnFloat;
    private ProgressBar pbPage;
    private TextView tvGrabbing;
    private TextView tvRate;
    private TextView tvAddr;
    private View bottomBar;

    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private boolean railHidden = false;

    private String homeUrl = "";
    private String injectJs = "";
    private float rate = 1f;
    private volatile String pageTitle = "";

    private final List<String> sniffed = Collections.synchronizedList(new ArrayList<String>());
    /** 主线程缓存的 UA，供后台探活线程读取，避免在子线程调用 WebView 方法 */
    private volatile String webUa = "";
    private final Map<String, Map<String, String>> hdrByHost = new ConcurrentHashMap<String, Map<String, String>>();
    private volatile String lastSegHost = "";

    private boolean collecting = false;
    private boolean autoPick = true;
    private int collectTick = 0;
    private int reqDbg = 0;

    /* 自动接管：页面里一有视频在跑，就用内置播放器接管 */
    private Runnable autoWatch;
    private int autoTick = 0;
    private long autoCoolUntil = 0;
    private volatile boolean autoChecking = false;
    private String autoOpenedUrl = "";
    private static final Pattern PLAY_PAGE = Pattern.compile(
            "(play|watch|video|vod|movie|episode|drama|/v/|/p/|/ep\\d|/mv|live|tv)", Pattern.CASE_INSENSITIVE);
    private final List<String> reqLog = Collections.synchronizedList(new ArrayList<String>());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeUtil.apply(this);
        setContentView(R.layout.activity_web);

        contentRoot = findViewById(R.id.contentRoot);
        fullContainer = findViewById(R.id.fullscreenContainer);
        railWrap = findViewById(R.id.railWrap);
        btnFloat = findViewById(R.id.btnFloat);
        pbPage = findViewById(R.id.pbPage);
        tvGrabbing = findViewById(R.id.tvGrabbing);
        tvRate = findViewById(R.id.tvRate);

        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url == null || url.length() == 0) {
            url = Store.getLastSite(this);
        }
        homeUrl = Util.normalizeUrl(url);
        rate = Store.getRate(this);
        injectJs = readRaw(R.raw.inject);

        buildWebView();
        buildAddressBar();

        tvRate.setText(fmtRate(rate));
        tvRate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRateDialog();
            }
        });
        findViewById(R.id.btnRefresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (web != null) {
                    web.reload();
                }
            }
        });
        findViewById(R.id.btnHome).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btnHide).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRail(true);
            }
        });
        toggleRail(true);
        btnFloat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRail(false);
            }
        });
        // 批量下载入口暂不启用（选集抓取在后续版本）
        findViewById(R.id.btnBatch).setVisibility(View.GONE);

        // 下载按钮：没有候选就先去嗅探，有候选直接列出来
        findViewById(R.id.btnDownload).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openVideoList();
            }
        });
        findViewById(R.id.btnDownload).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showManualDownload();
                return true;
            }
        });

        tvGrabbing.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (chromiumSniffCount() > 0) {
                    openVideoList();
                } else {
                    stopCollecting();
                }
            }
        });

        if (homeUrl.length() > 5) {
            web.loadUrl(homeUrl);
        }
    }

    /* ---------------- 界面搭建 ---------------- */

    private void buildWebView() {
        web = new WebView(this);
        web.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        web.setPadding(0, 0, 0, Util.dp(this, 56));
        web.setClipToPadding(false);
        contentRoot.addView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Store.getUaMode(this) == 1) {
            s.setUserAgentString(desktopUa());
        } else {
            s.setUserAgentString(s.getUserAgentString() + " MyVideo/1.0");
        }
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(false);
        }
        webUa = s.getUserAgentString();
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new JsBridge(this, this, homeUrl, rate), "DB");

        // 很多站点用 Service Worker 发请求，普通 shouldInterceptRequest 抓不到
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(
                        new android.webkit.ServiceWorkerClient() {
                            @Override
                            public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                                try {
                                    Log.i("LB", "sw " + request.getUrl().toString());
                                    noteRequest(request.getUrl().toString(), request.getRequestHeaders());
                                } catch (Exception ignored) {
                                }
                                if (AdBlock.isAdUrl(request.getUrl().toString())) {
                                    return AdBlock.empty();
                                }
                                return null;
                            }
                        });
            } catch (Throwable ignored) {
            }
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                pbPage.setVisibility(View.VISIBLE);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                try {
                    noteRequest(request.getUrl().toString(), request.getRequestHeaders());
                } catch (Exception ignored) {
                }
                try {
                    if (AdBlock.isAdUrl(request.getUrl().toString())) {
                        return AdBlock.empty();
                    }
                    return injectHtml(request);
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                stopCollecting();
                inject();
                updateAddr(url);
                startAutoWatch(url);
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, android.net.http.SslError error) {
                handler.proceed();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pbPage.setVisibility(View.GONE);
                inject();
                startAutoWatch(url);
                grabTitle(url);
                updateAddr(url);
                try {
                    if (!url.startsWith("about:")) {
                        Store.setLastSite(WebActivity.this, Util.host(url));
                    }
                } catch (Exception ignored) {
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                // 非用户手势弹出的新窗口基本都是广告/推广页，直接拦截
                if (!isUserGesture) {
                    return false;
                }
                final WebView child = new WebView(WebActivity.this);
                child.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String url) {
                        if (url != null && (url.startsWith("http") || url.startsWith("about:"))) {
                            web.loadUrl(url);
                        }
                        v.destroy();
                        return true;
                    }
                });
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(child);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int progress) {
                pbPage.setProgress(progress);
                if (progress >= 100) {
                    pbPage.setVisibility(View.GONE);
                }
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(WebActivity.this).setMessage(message)
                        .setPositiveButton("好", null).show();
                result.confirm();
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customCb = callback;
                fullContainer.addView(view);
                fullContainer.setVisibility(View.VISIBLE);
                railWrap.setVisibility(View.GONE);
                btnFloat.setVisibility(View.GONE);
                if (bottomBar != null) {
                    bottomBar.setVisibility(View.GONE);
                }
                setRequestedOrientation(6);
            }

            @Override
            public void onHideCustomView() {
                exitFullscreen();
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(final String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                if (url == null || url.length() == 0) {
                    return;
                }
                final String ua = userAgent == null || userAgent.length() == 0
                        ? web.getSettings().getUserAgentString() : userAgent;
                new AlertDialog.Builder(WebActivity.this)
                        .setTitle("下载文件")
                        .setMessage(Sniff.shortName(url))
                        .setNegativeButton("取消", null)
                        .setPositiveButton("下载", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                DownloadService.start(WebActivity.this, url,
                                        Sniff.buildName(url, pageTitle, ""), web.getUrl(), ua, headersJson());
                                Util.toast(WebActivity.this, "已加入下载");
                            }
                        }).show();
            }
        });
    }

    /** 底部工具条：夸克式（首页 / 刷新 / 地址胶囊 / 宫格 / 更多） */
    private void buildAddressBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(getResources().getColor(R.color.card));
        bar.setPadding(Util.dp(this, 4), Util.dp(this, 6), Util.dp(this, 4), Util.dp(this, 6));
        bar.setElevation(Util.dp(this, 8));
        bottomBar = bar;

        ImageView home = navIcon(R.drawable.ic_q_home);
        bar.addView(home, new LinearLayout.LayoutParams(Util.dp(this, 44), Util.dp(this, 44)));
        home.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        ImageView tabs = navIcon(R.drawable.ic_q_tabs);
        bar.addView(tabs, new LinearLayout.LayoutParams(Util.dp(this, 44), Util.dp(this, 44)));
        tabs.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHistory();
            }
        });

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable pg = new android.graphics.drawable.GradientDrawable();
        pg.setColor(getResources().getColor(R.color.card2));
        pg.setCornerRadius(Util.dp(this, 18));
        pill.setBackground(pg);
        pill.setPadding(Util.dp(this, 14), 0, Util.dp(this, 14), 0);

        ImageView lockIcon = new ImageView(this);
        lockIcon.setImageResource(R.drawable.ic_lock);
        lockIcon.setColorFilter(getResources().getColor(R.color.text3));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Util.dp(this, 12), Util.dp(this, 12));
        ip.rightMargin = Util.dp(this, 6);
        pill.addView(lockIcon, ip);

        tvAddr = new TextView(this);
        tvAddr.setTextSize(13f);
        tvAddr.setTextColor(getResources().getColor(R.color.text2));
        tvAddr.setSingleLine(true);
        tvAddr.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvAddr.setText("");
        pill.addView(tvAddr, new LinearLayout.LayoutParams(0, -2, 1f));
        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showUrlEditor();
            }
        });

        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, Util.dp(this, 36), 1f);
        plp.leftMargin = Util.dp(this, 2);
        plp.rightMargin = Util.dp(this, 2);
        bar.addView(pill, plp);

        ImageView grid = navIcon(R.drawable.ic_q_grid);
        bar.addView(grid, new LinearLayout.LayoutParams(Util.dp(this, 44), Util.dp(this, 44)));
        grid.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSites();
            }
        });

        ImageView more = navIcon(R.drawable.ic_q_me);
        bar.addView(more, new LinearLayout.LayoutParams(Util.dp(this, 44), Util.dp(this, 44)));
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMore();
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, Util.dp(this, 56));
        lp.gravity = Gravity.BOTTOM;
        contentRoot.addView(bar, lp);
    }

    private ImageView navIcon(int res) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setPadding(Util.dp(this, 10), Util.dp(this, 10), Util.dp(this, 10), Util.dp(this, 10));
        return iv;
    }

    private void showSites() {
        final List<Store.Site> sites = Store.sites(this);
        final List<String> names = new ArrayList<String>();
        for (Store.Site st : sites) {
            names.add(st.title == null || st.title.length() == 0 ? st.host : st.title);
        }
        names.add("手动输入网址…");
        new AlertDialog.Builder(this)
                .setTitle("常用站点")
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == names.size() - 1) {
                            showUrlEditor();
                            return;
                        }
                        String host = sites.get(which).host;
                        if (!host.startsWith("http")) {
                            host = "https://" + host;
                        }
                        if (web != null) {
                            web.loadUrl(host);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showHistory() {
        final List<Store.Item> items = Store.history(this);
        if (items.isEmpty()) {
            Util.toast(this, "还没有浏览记录");
            return;
        }
        List<String> names = new ArrayList<String>();
        for (Store.Item it : items) {
            String t = it.title == null || it.title.length() == 0 ? Util.host(it.url) : it.title;
            names.add(t);
        }
        new AlertDialog.Builder(this)
                .setTitle("历史记录")
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (web != null) {
                            web.loadUrl(items.get(which).url);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showMore() {
        final String[] items = {"刷新", "找本页视频", "倍速 " + rate + "x", "复制当前网址", "关闭本页"};
        new AlertDialog.Builder(this)
                .setTitle("更多")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            if (web != null) {
                                web.reload();
                            }
                        } else if (which == 1) {
                            openVideoList();
                        } else if (which == 2) {
                            showRate();
                        } else if (which == 3) {
                            try {
                                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(ClipData.newPlainText("url", web == null ? "" : web.getUrl()));
                                Util.toast(WebActivity.this, "网址已复制");
                            } catch (Exception ignored) {
                            }
                        } else {
                            finish();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showRate() {
        final float[] rates = RATES;
        String[] names = new String[rates.length];
        int cur = 0;
        for (int i = 0; i < rates.length; i++) {
            names[i] = rates[i] + "x";
            if (Math.abs(rates[i] - rate) < 0.01f) {
                names[i] = names[i] + "（当前）";
                cur = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("播放倍速")
                .setSingleChoiceItems(names, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        rate = rates[which];
                        if (tvRate != null) {
                            tvRate.setText(rate + "x");
                        }
                        if (web != null) {
                            web.evaluateJavascript("window.__dbSetRate && window.__dbSetRate(" + rate + ")", null);
                        }
                        d.dismiss();
                    }
                })
                .show();
    }

    private void updateAddr(String url) {
        if (tvAddr == null || url == null) {
            return;
        }
        if (url.startsWith("about:")) {
            return;
        }
        String h = Util.host(url);
        if (h == null || h.length() == 0) {
            h = url;
        }
        if (h.startsWith("www.")) {
            h = h.substring(4);
        }
        if (h.length() > 30) {
            h = h.substring(0, 29) + "…";
        }
        tvAddr.setText(h);
    }

    private void showUrlEditor() {
        final EditText et = new EditText(this);
        et.setText(web == null ? homeUrl : web.getUrl());
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et.setTextSize(13);
        int pad = Util.dp(this, 16);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("地址")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("打开", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String u = Util.normalizeUrl(et.getText().toString());
                        if (u.length() > 5 && web != null) {
                            web.loadUrl(u);
                        }
                    }
                }).show();
    }

    /* ---------------- 嗅探 ---------------- */

    /** 统一记录一条网络请求：只记一次、按 host 记头、识别媒体 */
    private void noteRequest(String url, Map<String, String> headers) {
        if (url == null || url.length() == 0) {
            return;
        }
        logReq(url);
        String lower = url.toLowerCase();
        boolean mediaKey = lower.contains("m3u8") || lower.contains(".mp4") || lower.contains(".m4s")
                || lower.contains(".ts") || lower.contains("hls") || lower.contains("bytetos")
                || lower.contains("x-signature") || lower.contains("mime_type=video")
                || lower.contains("playlist") || lower.contains("video/");
        if (reqDbg < 800) {
            Log.i("LB", "req " + url);
            reqDbg++;
        }
        if (mediaKey) {
            Log.i("LB", "media-url " + url);
        }
        try {
            rememberHeaders(url, headers);
        } catch (Exception ignored) {
        }
        if (lower.startsWith("blob:") || lower.startsWith("data:")) {
            return;
        }
        if (Sniff.isMedia(lower)) {
            addSniff(url);
            Log.i("LB", "media " + url);
            updateGrabHud();
        }
        if ((lower.contains(".ts") || lower.contains(".m4s") || lower.contains("seg=") || lower.contains("/seg"))
                && Uri.parse(url).getHost() != null) {
            lastSegHost = Uri.parse(url).getHost();
        }
    }

    private void addSniff(String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        synchronized (sniffed) {
            if (!sniffed.contains(url)) {
                sniffed.add(url);
                while (sniffed.size() > 40) {
                    sniffed.remove(0);
                }
            }
        }
    }

    private int chromiumSniffCount() {
        synchronized (sniffed) {
            return sniffed.size();
        }
    }

    private void logReq(String url) {
        synchronized (reqLog) {
            if (reqLog.contains(url)) {
                return;
            }
            reqLog.add(url);
            while (reqLog.size() > 300) {
                reqLog.remove(0);
            }
        }
    }

    private void rememberHeaders(String url, Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return;
        }
        try {
            String host = Uri.parse(url).getHost();
            if (host == null) {
                return;
            }
            if (hdrByHost.size() > 60 && !hdrByHost.containsKey(host)) {
                return;
            }
            Map<String, String> store = hdrByHost.get(host);
            if (store == null) {
                store = new LinkedHashMap<String, String>();
                hdrByHost.put(host, store);
            }
            synchronized (store) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k == null || v == null || v.length() == 0) {
                        continue;
                    }
                    String lower = k.toLowerCase();
                    if (lower.equals("host") || lower.equals("connection") || lower.equals("content-length")
                            || lower.equals("transfer-encoding") || lower.equals("range")
                            || lower.equals("accept-encoding") || lower.equals("if-none-match")
                            || lower.equals("if-modified-since") || lower.startsWith("proxy-")) {
                        continue;
                    }
                    store.put(k, v);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String headersJson() {
        try {
            JSONObject out = new JSONObject();
            for (Map.Entry<String, Map<String, String>> e : hdrByHost.entrySet()) {
                JSONObject one = new JSONObject();
                synchronized (e.getValue()) {
                    for (Map.Entry<String, String> h : e.getValue().entrySet()) {
                        try {
                            one.put(h.getKey(), h.getValue());
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (one.length() > 0) {
                    out.put(e.getKey(), one);
                }
            }
            return out.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 把页面 HTML 代理回来并内联注入脚本，绕掉 CSP 限制 */
    private WebResourceResponse injectHtml(WebResourceRequest request) {
        if (injectJs.length() < 100 || !"GET".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            String url = request.getUrl().toString();
            if (url == null || !url.startsWith("http")) {
                return null;
            }
            String path = request.getUrl().getPath();
            if (path != null && path.toLowerCase().matches(
                    ".*\\.(js|css|png|jpe?g|webp|gif|svg|ico|woff2?|ttf|otf|eot|mp4|m3u8|ts|m4s|json|xml|txt|pdf|apk)$")) {
                return null;
            }
            Map<String, String> headers = null;
            try {
                headers = request.getRequestHeaders();
            } catch (Exception ignored) {
            }
            if (headers != null) {
                String accept = null;
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && "Accept".equalsIgnoreCase(e.getKey())) {
                        accept = e.getValue();
                    }
                }
                if (accept == null || !accept.toLowerCase().contains("text/html")) {
                    return null;
                }
            }
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k == null || v == null) {
                        continue;
                    }
                    String lower = k.toLowerCase();
                    if (lower.equals("host") || lower.equals("accept-encoding") || lower.equals("connection")
                            || lower.equals("content-length") || lower.equals("range") || lower.startsWith("proxy-")) {
                        continue;
                    }
                    try {
                        conn.setRequestProperty(k, v);
                    } catch (Exception ignored) {
                    }
                }
            }
            if (conn.getResponseCode() != 200) {
                return null;
            }
            String contentType = conn.getContentType();
            if (contentType == null) {
                return null;
            }
            String lowerType = contentType.toLowerCase();
            if (!lowerType.contains("text/html") && !lowerType.contains("application/xhtml")) {
                return null;
            }
            try {
                CookieManager cm = CookieManager.getInstance();
                for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
                    if (e.getKey() != null && "set-cookie".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                        for (String cookie : e.getValue()) {
                            try {
                                cm.setCookie(url, cookie);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) {
                bos.write(buf, 0, r);
                if (bos.size() > 6291456) {
                    break;
                }
            }
            in.close();

            String charset = "UTF-8";
            Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
            if (m.find()) {
                try {
                    String cs = m.group(1);
                    "x".getBytes(cs);
                    charset = cs;
                } catch (Exception ignored) {
                }
            }
            String html = new String(bos.toByteArray(), charset)
                    .replaceAll("(?i)<meta[^>]+content-security-policy[^>]*>", "");
            if (html.toLowerCase().contains("__dbinjected")) {
                return null;
            }
            String script = "<script>try{" + injectJs + "}catch(e){}</script>";
            int head = html.toLowerCase().indexOf("<head");
            String out;
            if (head >= 0) {
                int end = html.indexOf('>', head);
                out = end > 0 ? html.substring(0, end + 1) + script + html.substring(end + 1) : script + html;
            } else {
                out = script + html;
            }
            return new WebResourceResponse("text/html", charset, new ByteArrayInputStream(out.getBytes(charset)));
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void inject() {
        if (injectJs.length() == 0 || web == null) {
            return;
        }
        try {
            web.evaluateJavascript("try{" + injectJs + ";}catch(e){}", null);
        } catch (Exception ignored) {
        }
    }

    private void grabTitle(final String url) {
        final String js = "(function(){"
                + "function meta(n){var m=document.querySelector('meta[property=\"'+n+'\"]')||document.querySelector('meta[name=\"'+n+'\"]');return m?(m.content||''):'';}"
                + "try{if(window.__dbTitle){var d=window.__dbTitle();if(d&&String(d).trim().length>=2)return String(d).trim();}}catch(e){}"
                + "var t=document.title||'';"
                + "if(!t||t.trim().length<2){t=meta('og:title')||meta('twitter:title')||'';}"
                + "if(!t||t.trim().length<2){var h=document.querySelector('h1');if(h)t=h.textContent||'';}"
                + "return (t||'').trim();"
                + "})()";
        web.evaluateJavascript(js, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                String t = unquote(value);
                if (t.length() < 2) {
                    return;
                }
                pageTitle = t;
                Store.updateHistoryTitle(WebActivity.this, url, t);
            }
        });
        // SPA 站点标题常在 JS 渲染后才出现，延迟再抓一次
        web.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (web == null) {
                    return;
                }
                web.evaluateJavascript(js, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        String t = unquote(value);
                        if (t.length() < 2) {
                            return;
                        }
                        pageTitle = t;
                        Store.updateHistoryTitle(WebActivity.this, url, t);
                    }
                });
            }
        }, 1200);
    }

    /* ---------------- 视频列表 ---------------- */

    private void openVideoList() {
        List<String> found = currentCandidates();
        if (!found.isEmpty()) {
            showVideoDialog(found);
            return;
        }
        startCollect();
    }

    private List<String> currentCandidates() {
        LinkedHashSet<String> all = new LinkedHashSet<String>();
        synchronized (sniffed) {
            for (int i = sniffed.size() - 1; i >= 0; i--) {
                all.add(sniffed.get(i));
            }
        }
        List<String> out = new ArrayList<String>();
        HashSet<String> seen = new HashSet<String>();
        for (String u : all) {
            if (!Sniff.looksLikeVideo(u)) {
                continue;
            }
            String key;
            try {
                Uri p = Uri.parse(u);
                key = p.getHost() + p.getPath();
            } catch (Exception e) {
                key = u;
            }
            if (seen.add(key)) {
                out.add(u);
            }
        }
        final String playing = lastSegHost;
        Collections.sort(out, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                boolean ha = playing.length() > 0 && playing.equals(Uri.parse(a).getHost());
                boolean hb = playing.length() > 0 && playing.equals(Uri.parse(b).getHost());
                if (ha != hb) {
                    return ha ? -1 : 1;
                }
                return Sniff.quality(b) - Sniff.quality(a);
            }
        });
        if (out.size() > 12) {
            out = new ArrayList<String>(out.subList(0, 12));
        }
        return out;
    }

    private void showVideoDialog(final List<String> list) {
        if (isFinishing()) {
            return;
        }
        String[] labels = new String[list.size() + 1];
        for (int i = 0; i < list.size(); i++) {
            labels[i] = (i + 1) + ". " + Sniff.shortName(list.get(i));
        }
        labels[list.size()] = "手动输入地址";
        new AlertDialog.Builder(this)
                .setTitle("发现视频（" + list.size() + "）")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which >= list.size()) {
                            showManualDownload();
                        } else {
                            chooseAction(list.get(which), list);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void chooseAction(final String url, final List<String> list) {
        String[] actions = {"在线播放", "下载保存", "复制链接", "抓包日志"};
        new AlertDialog.Builder(this)
                .setTitle(Sniff.shortName(url))
                .setItems(actions, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            play(url, list);
                        } else if (which == 1) {
                            download(url);
                        } else if (which == 2) {
                            copy(url);
                        } else {
                            showReqLog();
                        }
                    }
                }).show();
    }

    /* ---------------- 自动接管播放 ---------------- */

    private void startAutoWatch(final String pageUrl) {
        stopAutoWatch();
        if (web == null || pageUrl == null || !pageUrl.startsWith("http")) {
            Log.i("LB", "autoWatch skip: bad url " + pageUrl);
            return;
        }
        if (pageUrl.equals(autoOpenedUrl)) {
            Log.i("LB", "autoWatch skip: already opened " + pageUrl);
            return;
        }
        Log.i("LB", "autoWatch start " + pageUrl);
        autoTick = 0;
        autoWatch = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || web == null) {
                    autoWatch = null;
                    return;
                }
                String now = web.getUrl();
                if (now == null || !now.equals(pageUrl)) {
                    autoWatch = null;
                    return;
                }
                autoTick++;
                if (autoTick % 6 == 0) {
                    Log.i("LB", "auto tick=" + autoTick + " cands=" + currentCandidates().size()
                            + " checking=" + autoChecking + " cool=" + (System.currentTimeMillis() < autoCoolUntil));
                }
                if (autoTick % 3 == 0) {
                    web.evaluateJavascript("window.__dbCollect && window.__dbCollect()", null);
                }
                if (collecting || autoChecking) {
                    web.postDelayed(this, 900);
                    return;
                }
                if (System.currentTimeMillis() < autoCoolUntil) {
                    if (autoTick < 30) {
                        web.postDelayed(this, 900);
                    }
                    return;
                }
                String best = pickForTakeover(pageUrl);
                if (best != null) {
                    checkAndTake(best, pageUrl);
                }
                if (autoTick < 40) {
                    web.postDelayed(this, 900);
                }
            }
        };
        web.postDelayed(autoWatch, 1200);
    }

    private void stopAutoWatch() {
        if (web != null && autoWatch != null) {
            web.removeCallbacks(autoWatch);
        }
        autoWatch = null;
    }

    /** 挑一条最可能是"正在播"的流 */
    private String pickForTakeover(String pageUrl) {
        boolean playPage = PLAY_PAGE.matcher(pageUrl).find();
        List<String> cands = currentCandidates();
        Log.i("LB", "pick playPage=" + playPage + " n=" + cands.size());
        String firstAny = null, firstHls = null;
        for (String u : cands) {
            if (!Sniff.looksLikeVideo(u)) {
                continue;
            }
            boolean hls = Sniff.isHls(u);
            String host = Uri.parse(u).getHost();
            boolean active = lastSegHost.length() > 0 && lastSegHost.equals(host);
            if (active && hls) {
                return u;
            }
            if (firstHls == null && hls) {
                firstHls = u;
            }
            if (firstAny == null && (hls || playPage || autoTick >= 10)) {
                firstAny = u;
            }
            if (active && firstAny == null) {
                firstAny = u;
            }
        }
        if (firstHls != null && (playPage || cands.size() >= 2 || autoTick >= 6)) {
            Log.i("LB", "pick best(hls)=" + firstHls);
            return firstHls;
        }
        Log.i("LB", "pick best=" + firstAny);
        return firstAny;
    }

    /** 后台探活，确认是能播的流再接管，避免接管一堆死链 */
    private void checkAndTake(final String url, final String pageUrl) {
        autoChecking = true;
        Log.i("LB", "checkAndTake " + url);
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok;
                try {
                    ok = probe(url, pageUrl);
                } catch (Exception e) {
                    ok = false;
                }
                autoChecking = false;
                if (!ok) {
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || web == null) {
                            return;
                        }
                        String now = web.getUrl();
                        if (now == null || !now.equals(pageUrl)) {
                            return;
                        }
                        if (System.currentTimeMillis() < autoCoolUntil) {
                            return;
                        }
                        autoOpenedUrl = pageUrl;
                        autoCoolUntil = System.currentTimeMillis() + 8000;
                        Util.toast(WebActivity.this, "已接管播放");
                        play(url, currentCandidates());
                    }
                });
            }
        }).start();
    }

    private boolean probe(String url, String pageUrl) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", webUa.length() > 0 ? webUa : "Mozilla/5.0");
            if (pageUrl != null && pageUrl.length() > 0) {
                conn.setRequestProperty("Referer", pageUrl);
            }
            Map<String, String> saved = hdrByHost.get(Uri.parse(url).getHost());
            if (saved != null) {
                for (Map.Entry<String, String> e : saved.entrySet()) {
                    String k = e.getKey();
                    if (k == null || e.getValue() == null) {
                        continue;
                    }
                    if ("referer".equalsIgnoreCase(k) || "origin".equalsIgnoreCase(k)
                            || "cookie".equalsIgnoreCase(k) || "user-agent".equalsIgnoreCase(k)) {
                        conn.setRequestProperty(k, e.getValue());
                    }
                }
            }
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (Sniff.isHls(url)) {
                conn.setRequestProperty("Range", "bytes=0-2048");
                int code = conn.getResponseCode();
                if (code != 200 && code != 206) {
                    return false;
                }
                InputStream in = conn.getInputStream();
                byte[] buf = new byte[2048];
                int n = in.read(buf);
                in.close();
                if (n <= 0) {
                    return false;
                }
                String head = new String(buf, 0, n, "UTF-8");
                return head.contains("#EXTM3U");
            }
            conn.setRequestMethod("HEAD");
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                Log.i("LB", "probe reject code=" + code + " " + url);
                return false;
            }
            String type = conn.getContentType();
            long len = conn.getContentLengthLong();
            boolean ok = (type != null && type.toLowerCase().startsWith("video")) || len > 65536;
            Log.i("LB", "probe ok=" + ok + " code=" + code + " type=" + type + " len=" + len + " " + url);
            return ok;
        } catch (Exception e) {
            Log.i("LB", "probe ex=" + e + " " + url);
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void play(String url, List<String> list) {
        final Intent i = new Intent(this, NetPlayerActivity.class);
        i.putExtra(NetPlayerActivity.EXTRA_URL, url);
        i.putExtra(NetPlayerActivity.EXTRA_REFERER, web == null ? "" : web.getUrl());
        i.putExtra(NetPlayerActivity.EXTRA_UA, web == null ? "" : web.getSettings().getUserAgentString());
        i.putExtra(NetPlayerActivity.EXTRA_HEADERS, headersJson());
        i.putExtra(NetPlayerActivity.EXTRA_TITLE, pageTitle);
        i.putStringArrayListExtra(NetPlayerActivity.EXTRA_LIST, new ArrayList<String>(list));
        i.putExtra(NetPlayerActivity.EXTRA_INDEX, list.indexOf(url));
        autoCoolUntil = System.currentTimeMillis() + 15000;
        stopAutoWatch();
        if (needNetTip()) {
            new AlertDialog.Builder(this)
                    .setTitle("网络提示")
                    .setMessage("当前使用移动网络，播放可能消耗流量，是否继续？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            startActivity(i);
                        }
                    }).show();
        } else {
            startActivity(i);
        }
        stopCollecting();
    }

    private boolean needNetTip() {
        return Store.getNetTip(this) && !Util.isOnWifi(this);
    }

    private void download(String url) {
        if (Util.blockedByWifiOnly(this)) {
            Util.toast(this, "已开仅 WiFi 下载，等连上 WiFi 再下");
            return;
        }
        if (needNetTip()) {
            new AlertDialog.Builder(this)
                    .setTitle("网络提示")
                    .setMessage("当前使用移动网络，下载可能消耗流量，是否继续？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            doDownload(url);
                        }
                    }).show();
        } else {
            doDownload(url);
        }
    }

    private void doDownload(String url) {
        DownloadService.start(this, url, Sniff.buildName(url, pageTitle, ""),
                web == null ? "" : web.getUrl(), web == null ? "" : web.getSettings().getUserAgentString(),
                headersJson());
        Util.toast(this, "已加入下载");
        stopCollecting();
    }

    private void copy(String text) {
        try {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("url", text));
            Util.toast(this, "已复制");
        } catch (Exception e) {
            Util.toast(this, "复制失败");
        }
    }

    private void showManualDownload() {
        final EditText et = new EditText(this);
        et.setHint("mp4 / m3u8 地址");
        et.setSingleLine(false);
        et.setTextSize(13);
        int pad = Util.dp(this, 16);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("手动输入地址")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String u = Util.normalizeUrl(et.getText().toString());
                        if (u.length() > 5) {
                            download(u);
                        }
                    }
                }).show();
    }

    /* ---------------- 嗅探轮询 ---------------- */

    private void startCollect() {
        if (isFinishing()) {
            return;
        }
        collecting = true;
        collectTick = 0;
        tvGrabbing.setVisibility(View.VISIBLE);
        tvGrabbing.setText("正在监听视频地址…");
        // 站内播放器如果已经挂了源，先催一下
        web.evaluateJavascript("window.__dbCollect && window.__dbCollect()", null);
        web.postDelayed(poll, 500);
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!collecting) {
                return;
            }
            if (isFinishing()) {
                stopCollecting();
                return;
            }
            if (collectTick % 6 == 0) {
                web.evaluateJavascript("window.__dbCollect && window.__dbCollect()", null);
            }
            collectTick++;
            int n = chromiumSniffCount();
            updateGrabHud();
            if (n > 0) {
                if (autoPick) {
                    String playing = pickPlaying();
                    if (playing != null) {
                        stopCollecting();
                        play(playing, currentCandidates());
                        return;
                    }
                }
                List<String> found = currentCandidates();
                if (!found.isEmpty()) {
                    stopCollecting();
                    showVideoDialog(found);
                    return;
                }
            }
            if (collectTick > 60) {
                stopCollecting();
                showRetryDialog();
                return;
            }
            web.postDelayed(this, 500);
        }
    };

    private void stopCollecting() {
        collecting = false;
        if (web != null) {
            web.removeCallbacks(poll);
        }
        if (tvGrabbing != null) {
            tvGrabbing.setVisibility(View.GONE);
        }
    }

    private void updateGrabHud() {
        int n = chromiumSniffCount();
        if (n > 0 && !collecting) {
            tvGrabbing.setVisibility(View.VISIBLE);
            tvGrabbing.setText("发现 " + n + " 个视频 · 点这里播放");
        }
    }

    private String pickPlaying() {
        List<String> arr = new ArrayList<String>();
        synchronized (sniffed) {
            arr.addAll(sniffed);
        }
        String fallback = null;
        for (int i = arr.size() - 1; i >= 0; i--) {
            String u = arr.get(i);
            if (!Sniff.looksLikeVideo(u)) {
                continue;
            }
            String host = Uri.parse(u).getHost();
            if (lastSegHost.length() > 0 && lastSegHost.equals(host)) {
                return u;
            }
            if (fallback == null) {
                fallback = u;
            }
        }
        return lastSegHost.length() > 0 ? fallback : null;
    }

    private void showRetryDialog() {
        int n = chromiumSniffCount();
        if (n > 0) {
            showVideoDialog(currentCandidates());
            return;
        }
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("没抓到地址")
                .setMessage("先让页面里的视频开始播放（有的站要手动点一下播放键），再来抓一次。")
                .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        startCollect();
                    }
                })
                .setNeutralButton("日志", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        showReqLog();
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private void showReqLog() {
        final StringBuilder sb = new StringBuilder();
        sb.append("当前页：").append(web == null ? "-" : web.getUrl()).append("\n\n");
        synchronized (sniffed) {
            sb.append("已识别为流（").append(sniffed.size()).append("）：\n");
            for (String s : sniffed) {
                sb.append("  ").append(s).append("\n");
            }
        }
        sb.append("\n全部请求（最近 120 条，倒序）：\n");
        synchronized (reqLog) {
            int from = Math.max(0, reqLog.size() - 120);
            for (int i = reqLog.size() - 1; i >= from; i--) {
                sb.append(reqLog.get(i)).append("\n");
            }
        }
        int pad = Util.dp(this, 14);
        TextView tv = new TextView(this);
        tv.setTextSize(10);
        tv.setTextIsSelectable(true);
        tv.setTextColor(getResources().getColor(R.color.text));
        tv.setPadding(pad, pad, pad, pad);
        tv.setText(sb.toString());
        ScrollView sc = new ScrollView(this);
        sc.addView(tv);
        sc.setBackgroundColor(getResources().getColor(R.color.card));
        new AlertDialog.Builder(this)
                .setTitle("抓包日志")
                .setView(sc)
                .setPositiveButton("复制全部", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        copy(sb.toString());
                    }
                })
                .setNegativeButton("关闭", null).show();
    }

    /* ---------------- 其它 ---------------- */

    private String readRaw(int resId) {
        try {
            InputStream in = getResources().openRawResource(resId);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                bos.write(buf, 0, r);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private String desktopUa() {
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    }

    private String fmtRate(float f) {
        if (Math.abs(f - Math.round(f)) < 0.01f) {
            return ((int) f) + ".0x";
        }
        return f + "x";
    }

    private void showRateDialog() {
        if (isFinishing()) {
            return;
        }
        String[] labels = new String[RATES.length];
        int checked = 2;
        for (int i = 0; i < RATES.length; i++) {
            labels[i] = RATES[i] == 1f ? "1.0x（正常）" : fmtRate(RATES[i]);
            if (Math.abs(RATES[i] - rate) < 0.01f) {
                checked = i;
            }
        }
        final String[] finalLabels = labels;
        new AlertDialog.Builder(this)
                .setTitle("播放倍速")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        rate = RATES[which];
                        Store.setRate(WebActivity.this, rate);
                        tvRate.setText(fmtRate(rate));
                        web.evaluateJavascript("window.__dbSetRate && window.__dbSetRate(" + rate + ")", null);
                        d.dismiss();
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private boolean handleUrl(String url) {
        if (url == null) {
            return true;
        }
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("about:")) {
            return false;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {
        }
        return true;
    }

    private void toggleRail(boolean hide) {
        // 改成夸克式底栏后，右侧工具条与悬浮球都常驻隐藏
        railHidden = true;
        if (railWrap != null) {
            railWrap.setVisibility(View.GONE);
        }
        if (btnFloat != null) {
            btnFloat.setVisibility(View.GONE);
        }
    }

    private void exitFullscreen() {
        if (customView != null) {
            fullContainer.removeView(customView);
            customView = null;
        }
        fullContainer.setVisibility(View.GONE);
        if (customCb != null) {
            try {
                customCb.onCustomViewHidden();
            } catch (Exception ignored) {
            }
            customCb = null;
        }
        if (bottomBar != null) {
            bottomBar.setVisibility(View.VISIBLE);
        }
        setRequestedOrientation(-1);
    }

    private static String unquote(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.length() == 0 || t.equals("null")) {
            return "";
        }
        try {
            Object v = new JSONTokener(t).nextValue();
            if (v instanceof String) {
                return ((String) v).trim();
            }
        } catch (Exception ignored) {
        }
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length() - 1);
        }
        return t.replace("\\n", " ").replace("\\\"", "\"").replace("\\\\", "\\").trim();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (customView != null) {
                exitFullscreen();
                return true;
            }
            if (web != null && web.canGoBack()) {
                web.goBack();
                return true;
            }
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) {
            web.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) {
            web.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        stopCollecting();
        stopAutoWatch();
        try {
            if (web != null) {
                web.stopLoading();
                contentRoot.removeView(web);
                web.removeJavascriptInterface("DB");
                web.destroy();
                web = null;
            }
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    /* ---------------- 桥回调 ---------------- */

    @Override
    public void onMediaList(String json) {
        try {
            Log.i("LB", "js " + json);
            JSONArray arr = new JSONArray(json);
            List<String> extra = new ArrayList<String>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String u = o.optString("u");
                if (u.length() > 0 && Sniff.isMedia(u)) {
                    addSniff(u);
                    extra.add(u);
                }
            }
            updateGrabHud();
            if (collecting && autoPick && !extra.isEmpty()) {
                stopCollecting();
                play(extra.get(0), extra);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onToast(String msg) {
        Util.toast(this, msg);
    }
}
