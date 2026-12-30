package com.myvideo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 前台下载服务：直链流式下载 + HLS(m3u8) 分片下载合并。
 * m3u8 支持 AES-128 解密、EXT-X-BYTERANGE、EXT-X-MAP(fMP4) 初始化段、多码率自动选最高。
 */
public class DownloadService extends Service {

    private static final String TAG = "BrowserDL";
    private static final String CHANNEL = "download";
    private static final int NOTI_ID = 1001;

    public static final String DIR = "我的视频";

    public static final String EX_URL = "url";
    public static final String EX_NAME = "name";
    public static final String EX_REFERER = "referer";
    public static final String EX_UA = "ua";
    public static final String EX_HEADERS = "headers";

    /** 有效成品的最小字节数；小于该值视为残缺/错误页，不作为成品保存 */
    private static final long MIN_VALID_BYTES = 8192;

    private NotificationManager nm;
    private volatile String lastText = "";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private long lastPersist = 0;

    /** 把当前下载任务快照写入本地（供进程重启后恢复） */
    public static void persist(Context c) {
        if (c == null) {
            return;
        }
        Store.saveDlTasks(c, DlManager.list());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // 进程重启后先把上次未完成的任务恢复到内存
        try {
            DlManager.restore(Store.loadDlTasks(this));
        } catch (Exception ignored) {
        }
    }

    /** 进度节流落盘，避免高频写 SP */
    private void persistThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastPersist >= 2000) {
            lastPersist = now;
            persist(this);
        }
    }

    public static void start(Context c, String url, String name, String referer, String ua, String headersJson) {
        if (url == null || url.length() == 0) {
            return;
        }
        if (Util.blockedByWifiOnly(c)) {
            Util.toast(c, "已开仅 WiFi 下载，等连上 WiFi 再下");
            return;
        }
        Intent i = new Intent(c, DownloadService.class);
        i.putExtra(EX_URL, url);
        i.putExtra(EX_NAME, name);
        i.putExtra(EX_REFERER, referer);
        i.putExtra(EX_UA, ua);
        i.putExtra(EX_HEADERS, headersJson);
        if (Build.VERSION.SDK_INT >= 26) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final String url = intent.getStringExtra(EX_URL);
        String name = intent.getStringExtra(EX_NAME);
        final String referer = intent.getStringExtra(EX_REFERER);
        final String ua = intent.getStringExtra(EX_UA);
        String headers = intent.getStringExtra(EX_HEADERS);

        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();

        if (url == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (DlManager.containsUrl(url)) {
            startForeground(NOTI_ID, buildNoti("该地址已在下载队列里", 0, true));
            return START_NOT_STICKY;
        }

        final DlManager.Task task = DlManager.add(name, url, referer, ua, headers);
        persist(this);
        startForeground(NOTI_ID, buildNoti("准备下载…", 0, true));

        new Thread(new Runnable() {
            @Override
            public void run() {
                runJob(url, task, referer, ua);
            }
        }).start();

        return START_NOT_STICKY;
    }

    private void runJob(String url, DlManager.Task task, String referer, String ua) {
        boolean ok = false;
        String msg;
        try {
            task.checkpoint();
            if (Sniff.isHls(url)) {
                new HlsTask(url, task.name, referer, ua, task).run();
            } else {
                direct(url, task.name, referer, ua, task);
            }
            ok = true;
            msg = "下载完成：" + task.name;
            task.state = DlManager.DONE;
            update("下载完成：" + task.name, 100);
        } catch (DlManager.Cancelled c) {
            DlManager.remove(task);
            msg = "已取消：" + task.name;
        } catch (Throwable t) {
            Log.w(TAG, "download fail", t);
            task.state = DlManager.FAILED;
            task.error = shortMsg(t);
            msg = "下载失败：" + task.error;
        }
        if (ok) {
            DlManager.remove(task);
        }
        notifyDone(msg, ok);
        persist(this);
        if (DlManager.list().isEmpty()) {
            stopForeground(false);
            stopSelf();
        }
    }

    private String shortMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null) {
            m = t.getClass().getSimpleName();
        }
        return m.length() > 80 ? m.substring(0, 80) : m;
    }

    /* ---------------- 直链 ---------------- */

    private void direct(String url, String name, String referer, String ua, DlManager.Task task) throws Exception {
        boolean resume = task.partPath != null && new File(task.partPath).exists() && task.done > 0 && task.total > 0;

        HttpURLConnection conn = open(url, referer, ua, task);
        if (resume) {
            conn.setRequestProperty("Range", "bytes=" + task.done + "-");
        }
        int code = conn.getResponseCode();
        if (code >= 400) {
            throw new Exception("HTTP " + code);
        }

        // 真实文件名：Content-Disposition
        String dispName = fileNameFromDisposition(conn.getHeaderField("Content-Disposition"));
        if (dispName != null && dispName.length() > 0) {
            task.realName = DlManager.Task.stripExt(dispName);
        }

        InputStream in = conn.getInputStream();

        // 先看开头是不是 m3u8（有些站把 m3u8 伪装成 .mp4）；续传时跳过
        byte[] head = new byte[8192];
        int headLen = 0;
        if (!resume) {
            while (headLen < 8192) {
                int r = in.read(head, headLen, 8192 - headLen);
                if (r <= 0) {
                    break;
                }
                headLen += r;
            }
            String headText = new String(head, 0, Math.min(headLen, 256), "UTF-8").trim();
            if (headText.startsWith("#EXTM3U")) {
                in.close();
                conn.disconnect();
                new HlsTask(url, task.displayName(), referer, ua, task).run();
                return;
            }
            // 返回的是网页 / 错误页而不是视频流，不保存成残缺文件
            if (headText.startsWith("<") || headText.startsWith("{")) {
                in.close();
                conn.disconnect();
                throw new Exception("返回的是网页不是视频（可能要登录或地址已失效）");
            }
        }

        String contentType = conn.getContentType();
        long total = task.total > 0 ? task.total : conn.getContentLength();
        if (total <= 0) {
            String range = conn.getHeaderField("Content-Range");
            if (range != null) {
                Matcher m = Pattern.compile("/(\\d+)").matcher(range);
                if (m.find()) {
                    try {
                        total = Long.parseLong(m.group(1));
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        task.total = total;
        String ext = extForDirect(url, contentType);

        boolean supportRange = resume && code == 206;
        if (resume && !supportRange) {
            // 服务端不支持续传，删掉半成品从头写
            new File(task.partPath).delete();
            task.done = 0;
            resume = false;
        }

        Sink sink = openPartSink(task, task.displayName(), ext, resume && supportRange);
        task.text = "下载中";
        long written = task.done;
        try {
            if (!resume && headLen > 0) {
                sink.out.write(head, 0, headLen);
                written = headLen;
                task.done = written;
            }
            byte[] buf = new byte[65536];
            long lastTick = 0;
            int r;
            while ((r = in.read(buf)) > 0) {
                task.checkpoint();
                sink.out.write(buf, 0, r);
                written += r;
                long now = System.currentTimeMillis();
                if (now - lastTick > 700) {
                    lastTick = now;
                    task.done = written;
                    update("下载中 " + DlManager.human(written) + (total > 0 ? " / " + DlManager.human(total) : ""), 0);
                }
            }
            task.done = written;
            if (total > 0 && written < total - 1024) {
                sink.finish(false);
                throw new Exception("下载不完整（已 " + DlManager.human(written) + " / " + DlManager.human(total) + "）");
            }
            if (written < MIN_VALID_BYTES) {
                sink.finish(false);
                throw new Exception("视频数据过小，可能是加密分片或错误页");
            }
            sink.finish(true);
            File f = remuxOrFinalize(task, ext);
            task.savedPath = f == null ? null : f.getAbsolutePath();
        } catch (Throwable t) {
            sink.finish(false);
            throw t;
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            conn.disconnect();
        }
    }

    /** 直链按地址/响应头判断后缀，默认 mp4 */
    private String extForDirect(String url, String mime) {
        String u = url == null ? "" : url.toLowerCase();
        if (u.contains(".flv")) return ".flv";
        if (u.contains(".mkv")) return ".mkv";
        if (u.contains(".webm")) return ".webm";
        if (u.contains(".mp3") || u.contains(".m4a")) return ".m4a";
        if (mime != null) {
            if (mime.contains("x-flv")) return ".flv";
            if (mime.contains("matroska")) return ".mkv";
            if (mime.contains("webm")) return ".webm";
            if (mime.contains("mpeg") || mime.contains("audio/mp3")) return ".mp3";
        }
        return ".mp4";
    }

    /** 解析 Content-Disposition 里的真实文件名 */
    private String fileNameFromDisposition(String cd) {
        if (cd == null || cd.length() == 0) {
            return null;
        }
        Matcher m = Pattern.compile("filename\\*\\s*=\\s*[^']*'([^;]+)").matcher(cd);
        if (m.find()) {
            try {
                String v = Uri.decode(m.group(1).trim());
                if (v.length() > 0) {
                    return v;
                }
            } catch (Exception ignored) {
            }
        }
        m = Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?").matcher(cd);
        if (m.find()) {
            return m.group(1).trim();
        }
        return null;
    }

    /* ---------------- HLS ---------------- */

    private class HlsTask {
        final String url;
        final String name;
        final String referer;
        final String ua;
        final DlManager.Task task;

        HlsTask(String url, String name, String referer, String ua, DlManager.Task task) {
            this.url = url;
            this.name = name;
            this.referer = referer;
            this.ua = ua;
            this.task = task;
        }

        void run() throws Exception {
            task.text = "读取播放列表";
            task.checkpoint();

            String base = url;
            String text = fetchText(base, referer, ua, task);
            requireM3u8(text);

            // 多码率：最多下钻 3 层选最高带宽
            for (int i = 0; i < 3 && text.contains("#EXT-X-STREAM-INF"); i++) {
                String variant = pickVariant(text, base);
                if (variant == null) {
                    break;
                }
                base = variant;
                text = fetchText(base, referer, ua, task);
                requireM3u8(text);
            }

            List<String> segments = new ArrayList<String>();
            List<long[]> ranges = new ArrayList<long[]>();
            String keyUri = null;
            String iv = null;
            String mapUri = null;
            long mediaSeq = 0;
            String pendingRange = null;

            String[] lines = text.split("\\r?\\n");
            for (String line : lines) {
                String s = line.trim();
                if (s.length() == 0) {
                    continue;
                }
                if (s.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    try {
                        mediaSeq = Long.parseLong(s.substring(s.indexOf(':') + 1).trim());
                    } catch (Exception ignored) {
                    }
                } else if (s.startsWith("#EXT-X-KEY:")) {
                    String method = attr(s, "METHOD");
                    if (method != null && method.equalsIgnoreCase("AES-128")) {
                        String uri = attr(s, "URI");
                        if (uri != null) {
                            keyUri = resolve(base, uri);
                        }
                        iv = attr(s, "IV");
                    } else if (method != null && method.equalsIgnoreCase("NONE")) {
                        keyUri = null;
                    }
                } else if (s.startsWith("#EXT-X-BYTERANGE:")) {
                    pendingRange = s.substring(s.indexOf(':') + 1).trim();
                } else if (s.startsWith("#EXT-X-MAP:")) {
                    String uri = attr(s, "URI");
                    if (uri != null) {
                        mapUri = resolve(base, uri);
                    }
                } else if (!s.startsWith("#")) {
                    segments.add(resolve(base, s));
                    ranges.add(parseRange(pendingRange));
                    pendingRange = null;
                }
            }

            for (int i = segments.size() - 1; i >= 0; i--) {
                String s = segments.get(i);
                if (s.startsWith("<") || s.contains(" ")) {
                    segments.remove(i);
                    ranges.remove(i);
                }
            }
            if (segments.isEmpty()) {
                throw new Exception("m3u8 里没有分片");
            }

            boolean fmp4 = mapUri != null;
            boolean resume = task.segDone > 0 && task.partPath != null
                    && new File(task.partPath).exists();
            String ext = fmp4 ? ".mp4" : ".ts";

            Sink sink = openPartSink(task, task.displayName(), ext, resume);
            int count = segments.size();
            int start = resume ? task.segDone : 0;
            task.total = count;
            task.pct = start * 100 / count;
            task.text = "合并分片 " + start + "/" + count;

            byte[] key = null;
            try {
                if (mapUri != null) {
                    if (!resume) {
                        sink.out.write(fetchBytes(mapUri, referer, ua, task));
                    }
                }
                if (keyUri != null) {
                    key = fetchBytes(keyUri, referer, ua, task);
                    if (key.length != 16) {
                        throw new Exception("密钥长度异常");
                    }
                }

                ExecutorService pool = Executors.newFixedThreadPool(4);
                final List<String> segList = segments;
                final List<long[]> rangeList = ranges;
                HashMap<Integer, Future<byte[]>> futures = new HashMap<Integer, Future<byte[]>>();
                int next = start;
                try {
                    for (int i = start; i < count; i++) {
                        while (next < count && next - i < 4) {
                            final int idx = next;
                            futures.put(idx, pool.submit(new Callable<byte[]>() {
                                @Override
                                public byte[] call() throws Exception {
                                    return segment(idx, segList.get(idx), rangeList.get(idx), HlsTask.this.referer, HlsTask.this.ua);
                                }
                            }));
                            next++;
                        }
                        task.checkpoint();
                        byte[] data = futures.remove(i).get();
                        if (key != null) {
                            data = decrypt(data, key, iv, mediaSeq + i);
                        }
                        sink.out.write(data);
                        task.segDone = i + 1;
                        task.done = i + 1;
                        task.pct = (i + 1) * 100 / count;
                        task.text = "合并分片 " + (i + 1) + "/" + count;
                        if (i % 3 == 0 || i == count - 1) {
                            update(task.progressText(), task.pct);
                        }
                    }
                    sink.finish(true);
                    File finalFile = fmp4 ? finalizePart(task, ".mp4") : remuxToMp4OrKeep(task);
                    task.savedPath = finalFile == null ? null : finalFile.getAbsolutePath();
                } catch (Throwable t) {
                    sink.finish(false);
                    throw t instanceof Exception ? (Exception) t : new Exception(t);
                } finally {
                    pool.shutdownNow();
                }
            } catch (Throwable t) {
                sink.finish(false);
                throw t instanceof Exception ? (Exception) t : new Exception(t);
            }
        }

        byte[] segment(int idx, String segUrl, long[] range, String ref, String ua) throws Exception {
            Exception last = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    if (range == null) {
                        return fetchBytes(segUrl, ref, ua, task);
                    }
                    return fetchRange(segUrl, range[0], range[1], ref, ua);
                } catch (DlManager.Cancelled c) {
                    throw c;
                } catch (Exception e) {
                    last = e;
                    task.text = "分片 " + (idx + 1) + " 重试 " + (attempt + 1) + "/3：" + e.getMessage();
                    try {
                        Thread.sleep((attempt + 1) * 300L);
                    } catch (InterruptedException ignored) {
                    }
                    task.checkpoint();
                }
            }
            throw new Exception("第 " + (idx + 1) + " 个分片失败：" + (last == null ? "未知" : last.getMessage()));
        }

        long[] parseRange(String s) {
            if (s == null) {
                return null;
            }
            try {
                String[] p = s.split("@");
                long len = Long.parseLong(p[0].trim());
                long start = p.length > 1 ? Long.parseLong(p[1].trim()) : 0;
                return new long[]{start, len};
            } catch (Exception e) {
                return null;
            }
        }

        void requireM3u8(String text) throws Exception {
            String t = text == null ? "" : text.trim();
            if (t.startsWith("#EXTM3U")) {
                return;
            }
            if (t.startsWith("<")) {
                throw new Exception("返回的是网页不是 m3u8（可能要 Referer / 登录 / 已失效）");
            }
            throw new Exception("返回内容不是 m3u8");
        }

        String pickVariant(String text, String base) {
            String[] lines = text.split("\\r?\\n");
            String best = null;
            long bestBw = -1;
            for (int i = 0; i < lines.length; i++) {
                String s = lines[i].trim();
                if (!s.startsWith("#EXT-X-STREAM-INF")) {
                    continue;
                }
                long bw = 0;
                Matcher m = Pattern.compile("BANDWIDTH=(\\d+)").matcher(s);
                if (m.find()) {
                    try {
                        bw = Long.parseLong(m.group(1));
                    } catch (Exception ignored) {
                    }
                }
                int j = i + 1;
                while (j < lines.length && (lines[j].trim().length() == 0 || lines[j].trim().startsWith("#"))) {
                    j++;
                }
                if (j < lines.length && bw >= bestBw) {
                    best = resolve(base, lines[j].trim());
                    bestBw = bw;
                }
            }
            return best;
        }

        String attr(String line, String key) {
            Matcher m = Pattern.compile(key + "=(\"([^\"]*)\"|[^,]*)").matcher(line);
            if (!m.find()) {
                return null;
            }
            String v = m.group(m.group(2) == null ? 1 : 2);
            return v == null ? null : v.trim();
        }

        String resolve(String base, String rel) {
            try {
                return new URL(new URL(base), rel).toString();
            } catch (Exception e) {
                return rel;
            }
        }

        byte[] decrypt(byte[] data, byte[] key, String ivHex, long seq) throws Exception {
            byte[] ivBytes = new byte[16];
            if (ivHex != null) {
                String h = ivHex;
                if (h.startsWith("0x") || h.startsWith("0X")) {
                    h = h.substring(2);
                }
                if (h.length() > 32) {
                    h = h.substring(h.length() - 32);
                }
                for (int i = 0; i < h.length() / 2 && i < 16; i++) {
                    ivBytes[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
                }
            } else {
                long v = seq;
                for (int i = 15; i >= 0; i--) {
                    ivBytes[i] = (byte) (v & 0xFF);
                    v >>= 8;
                }
            }
            try {
                Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(ivBytes));
                return c.doFinal(data);
            } catch (Exception e) {
                Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(ivBytes));
                return c.doFinal(data);
            }
        }
    }

    /* ---------------- 网络 ---------------- */

    private HttpURLConnection open(String url, String referer, String ua, DlManager.Task task) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (task != null) {
            task.conn = c;
        }
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", ua == null || ua.length() == 0 ? "Mozilla/5.0" : ua);
        if (referer != null && referer.length() > 0) {
            c.setRequestProperty("Referer", referer);
            try {
                URI u = URI.create(referer);
                if (u.getScheme() != null && u.getHost() != null) {
                    c.setRequestProperty("Origin", u.getScheme() + "://" + u.getHost());
                }
            } catch (Exception ignored) {
            }
        }
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Connection", "keep-alive");
        replayHeaders(c, url, task);
        try {
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && cookie.length() > 0) {
                c.setRequestProperty("Cookie", cookie);
            }
        } catch (Exception ignored) {
        }
        return c;
    }

    /** 把页面里真实发出的请求头按域名回放，绕开防盗链 */
    private void replayHeaders(HttpURLConnection conn, String url, DlManager.Task task) {
        if (task == null || task.headersJson == null || task.headersJson.length() < 3) {
            return;
        }
        try {
            String host = new URL(url).getHost();
            if (host == null) {
                return;
            }
            JSONObject all = new JSONObject(task.headersJson);
            JSONObject one = all.optJSONObject(host);
            if (one == null) {
                String[] parts = host.split("\\.");
                if (parts.length > 2) {
                    String root = parts[parts.length - 2] + "." + parts[parts.length - 1];
                    Iterator<String> keys = all.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        if (k != null && (k.endsWith(root) || root.endsWith(k))) {
                            one = all.optJSONObject(k);
                            if (one != null) {
                                break;
                            }
                        }
                    }
                }
            }
            if (one == null) {
                return;
            }
            Iterator<String> keys = one.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null) {
                    continue;
                }
                String lower = k.toLowerCase();
                if (lower.equals("host") || lower.equals("connection") || lower.equals("content-length")
                        || lower.equals("transfer-encoding") || lower.equals("range")
                        || lower.equals("accept-encoding") || lower.equals("if-none-match")
                        || lower.equals("if-modified-since") || lower.equals("cookie2")
                        || lower.startsWith("proxy-") || lower.startsWith("sec-")) {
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

    private String fetchText(String url, String referer, String ua, DlManager.Task task) throws Exception {
        Exception last = null;
        for (int i = 0; i < 3; i++) {
            try {
                HttpURLConnection conn = open(url, referer, ua, task);
                int code = conn.getResponseCode();
                if (code >= 400) {
                    throw new Exception("HTTP " + code);
                }
                InputStream in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                }
                in.close();
                conn.disconnect();
                return new String(bos.toByteArray(), "UTF-8");
            } catch (DlManager.Cancelled c) {
                throw c;
            } catch (Exception e) {
                last = e;
                try {
                    Thread.sleep((i + 1) * 400L);
                } catch (InterruptedException ignored) {
                }
                if (task != null) {
                    task.checkpoint();
                }
            }
        }
        throw last == null ? new Exception("读取失败") : last;
    }

    private byte[] fetchBytes(String url, String referer, String ua, DlManager.Task task) throws Exception {
        HttpURLConnection conn = open(url, referer, ua, task);
        int code = conn.getResponseCode();
        if (code >= 400) {
            throw new Exception("HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int r;
        while ((r = in.read(buf)) > 0) {
            bos.write(buf, 0, r);
        }
        in.close();
        conn.disconnect();
        return bos.toByteArray();
    }

    private byte[] fetchRange(String url, long start, long len, String referer, String ua) throws Exception {
        HttpURLConnection conn = open(url, referer, ua, null);
        conn.setRequestProperty("Range", "bytes=" + start + "-" + (start + len - 1));
        int code = conn.getResponseCode();
        if (code >= 400) {
            throw new Exception("HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        byte[] out = new byte[(int) len];
        if (code == 206) {
            int read = 0;
            while (read < len) {
                int r = in.read(out, read, (int) len - read);
                if (r <= 0) {
                    break;
                }
                read += r;
            }
        } else {
            long skip = start;
            while (skip > 0) {
                long s = in.skip(skip);
                if (s <= 0) {
                    break;
                }
                skip -= s;
            }
            int read = 0;
            while (read < len) {
                int r = in.read(out, read, (int) len - read);
                if (r <= 0) {
                    break;
                }
                read += r;
            }
        }
        in.close();
        conn.disconnect();
        return out;
    }

    /* ---------------- 落盘（私有目录，不进相册） ---------------- */

    class Sink {
        File file;
        OutputStream out;
        String name;

        String displayPath() {
            return name == null ? "" : name;
        }

        void finish(boolean ok) {
            try {
                out.flush();
                out.close();
            } catch (Exception ignored) {
            }
            if (!ok && file != null) {
                file.delete();
            }
        }
    }

    /** 打开半成品 .part 输出流；append=true 时断点续传追加 */
    private Sink openPartSink(DlManager.Task task, String baseName, String ext, boolean append) throws Exception {
        Sink sink = new Sink();
        String base = Util.cleanName(baseName);
        if (base.length() == 0) {
            base = "视频";
        }
        File part;
        if (task.partPath != null && new File(task.partPath).exists()) {
            // 续传：复用已记录的半成品路径
            part = new File(task.partPath);
        } else {
            part = new File(DlFiles.dir(this), base + ext + ".part");
            int i = 1;
            while (part.exists() && !append && i < 100) {
                part = new File(DlFiles.dir(this), base + "_" + i + ext + ".part");
                i++;
            }
        }
        task.partPath = part.getAbsolutePath();
        FileOutputStream fos = new FileOutputStream(part, append);
        sink.file = part;
        sink.out = new BufferedOutputStream(fos, 262144);
        sink.name = base + ext;
        return sink;
    }

    /** 任务收尾：半成品重命名为正式文件；返回正式文件，失败返回 null */
    private File finalizePart(DlManager.Task task, String ext) {
        if (task.partPath == null) {
            return null;
        }
        File part = new File(task.partPath);
        if (!part.exists()) {
            return null;
        }
        if (part.length() < MIN_VALID_BYTES) {
            part.delete();
            return null;
        }
        File finalF = DlFiles.uniqueFinal(this, task.displayName(), ext);
        if (part.renameTo(finalF)) {
            if (finalF.length() < MIN_VALID_BYTES) {
                finalF.delete();
                return null;
            }
            task.savedPath = finalF.getAbsolutePath();
            task.ext = ext;
            return finalF;
        }
        return null;
    }

    /** ts 拼合产物尝试重封装为 mp4；不支持的编码回退保留 .ts */
    private File remuxToMp4OrKeep(DlManager.Task task) {
        File part = new File(task.partPath);
        if (!part.exists()) {
            return null;
        }
        File mp4 = DlFiles.uniqueFinal(this, task.displayName(), ".mp4");
        try {
            if (Mp4Muxer.remux(part.getAbsolutePath(), mp4.getAbsolutePath()) && mp4.length() >= MIN_VALID_BYTES) {
                part.delete();
                task.savedPath = mp4.getAbsolutePath();
                task.ext = ".mp4";
                return mp4;
            }
            mp4.delete();
        } catch (Throwable t) {
            Log.w(TAG, "remux to mp4 failed, keep ts", t);
        }
        return finalizePart(task, ".ts");
    }

    /** 直链产物：已是 mp4/音频直接收尾；其余容器先尝试重封装为 mp4，失败回退原后缀 */
    private File remuxOrFinalize(DlManager.Task task, String ext) {
        if (ext.equals(".mp4") || ext.equals(".m4a") || ext.equals(".mp3")) {
            return finalizePart(task, ext);
        }
        File part = new File(task.partPath);
        if (part.exists()) {
            File mp4 = DlFiles.uniqueFinal(this, task.displayName(), ".mp4");
            try {
                if (Mp4Muxer.remux(part.getAbsolutePath(), mp4.getAbsolutePath()) && mp4.length() >= MIN_VALID_BYTES) {
                    part.delete();
                    task.savedPath = mp4.getAbsolutePath();
                    task.ext = ".mp4";
                    return mp4;
                }
                mp4.delete();
            } catch (Throwable t) {
                Log.w(TAG, "remux to mp4 failed, keep " + ext, t);
            }
        }
        return finalizePart(task, ext);
    }
    /* ---------------- 通知 ---------------- */

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "下载", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent mainIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(this, 0, i, flag);
    }

    private Notification buildNoti(String text, int pct, boolean indeterminate) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("下载").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(mainIntent())
                .setOngoing(true).setOnlyAlertOnce(true);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else if (pct > 0) {
            b.setProgress(100, pct, false);
        }
        return b.build();
    }

    private void update(String text, int pct) {
        if (text == null || text.equals(lastText)) {
            return;
        }
        lastText = text;
        persistThrottled();
        try {
            nm.notify(NOTI_ID, buildNoti(text, pct, pct <= 0));
        } catch (Exception ignored) {
        }
    }

    private void notifyDone(String text, boolean ok) {
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this);
            b.setContentTitle(ok ? "下载完成" : "下载结束").setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentIntent(mainIntent()).setAutoCancel(true);
            nm.notify(NOTI_ID, b.build());
        } catch (Exception ignored) {
        }
    }
}
