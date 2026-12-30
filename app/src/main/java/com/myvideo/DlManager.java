package com.myvideo;

import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;

/**
 * 下载任务表（内存态）。任务对象同时被下载服务、下载页读写。
 */
public class DlManager {

    public static final int RUNNING = 1;
    public static final int PAUSED = 2;
    public static final int FAILED = 3;
    public static final int DONE = 4;

    private static final List<Task> TASKS = new ArrayList<Task>();
    private static long seq = System.currentTimeMillis();

    /** 用户取消时抛这个，下载引擎见到就收尾删文件 */
    public static class Cancelled extends RuntimeException {
        Cancelled() {
            super("已取消");
        }
    }

    public static class Task {
        public final long id;
        public final String name;
        public final String url;
        public final String referer;
        public final String ua;
        public final String headersJson;

        public volatile int state = RUNNING;
        public volatile String text = "准备中…";
        public volatile int pct = 0;
        public volatile long done = 0;
        public volatile long total = 0;
        public volatile String error;
        public volatile String savedPath;
        public volatile HttpURLConnection conn;

        /** 半成品 .part 绝对路径（续传用） */
        public volatile String partPath;
        /** HLS 已完成分片数（断点续传用） */
        public volatile int segDone = 0;
        /** 用户可见的显示名（不含后缀，重命名后更新） */
        public volatile String realName;
        /** 最终后缀：.mp4 / .ts */
        public volatile String ext = ".mp4";

        private volatile boolean cancel = false;
        private long prevDone = 0;
        private long prevTime = 0;
        private long lastSpeed = 0;

        Task(long id, String name, String url, String referer, String ua, String headersJson) {
            this.id = id;
            this.name = name == null ? "视频" : name;
            this.realName = stripExt(this.name);
            this.url = url;
            this.referer = referer;
            this.ua = ua;
            this.headersJson = headersJson;
        }

        /** 去掉文件名后缀 */
        public static String stripExt(String n) {
            if (n == null) {
                return "";
            }
            int dot = n.lastIndexOf('.');
            if (dot > 0) {
                return n.substring(0, dot);
            }
            return n;
        }

        /** 页面展示用名 */
        public String displayName() {
            String rn = realName == null || realName.length() == 0 ? stripExt(name) : realName;
            return rn;
        }

        public boolean isPaused() {
            return state == PAUSED;
        }

        public boolean isCancelled() {
            return cancel;
        }

        public void pause() {
            if (state == RUNNING) {
                state = PAUSED;
            }
        }

        public void resume() {
            if (state == PAUSED) {
                state = RUNNING;
            }
        }

        public void cancel() {
            cancel = true;
            state = RUNNING;
            HttpURLConnection c = conn;
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }
            conn = null;
        }

        /** 暂停时阻塞在这里，取消则抛异常 */
        public void checkpoint() {
            while (state == PAUSED && !cancel) {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                }
            }
            if (cancel) {
                throw new Cancelled();
            }
        }

        public String progressText() {
            if (state == FAILED) {
                return "失败：" + (error == null ? "未知错误" : error);
            }
            if (state == DONE) {
                return "已完成" + (savedPath == null ? "" : " · " + savedPath);
            }
            if (state == PAUSED) {
                return "已暂停 · " + text;
            }
            // 运行中：按最近一次采样估算瞬时速度
            long now = System.currentTimeMillis();
            if (prevTime > 0 && now - prevTime >= 600) {
                lastSpeed = (done - prevDone) * 1000 / (now - prevTime);
            }
            prevDone = done;
            prevTime = now;
            String speed = lastSpeed > 0 ? "  ·  " + human(lastSpeed) + "/s" : "";
            if (total > 0) {
                return text + "  " + (int) (done * 100 / total) + "%  " + human(done) + " / " + human(total) + speed;
            }
            return text + speed;
        }

        /** 状态/大小文案（不含百分比，百分比由条目右侧独立显示） */
        public String statusText() {
            if (state == FAILED) {
                return "失败：" + (error == null ? "未知错误" : error);
            }
            if (state == DONE) {
                return "已完成";
            }
            if (state == PAUSED) {
                return "已暂停 · " + text;
            }
            long now = System.currentTimeMillis();
            if (prevTime > 0 && now - prevTime >= 600) {
                lastSpeed = (done - prevDone) * 1000 / (now - prevTime);
            }
            prevDone = done;
            prevTime = now;
            String speed = lastSpeed > 0 ? "  ·  " + human(lastSpeed) + "/s" : "";
            if (total > 0) {
                return text + "  " + human(done) + " / " + human(total) + speed;
            }
            return text + speed;
        }

        public int progressValue() {
            return total > 0 ? (int) (done * 100 / total) : pct;
        }
    }

    public static synchronized Task add(String name, String url, String referer, String ua, String headersJson) {
        long id = ++seq;
        Task t = new Task(id, name, url, referer, ua, headersJson);
        TASKS.add(t);
        return t;
    }

    public static synchronized void remove(Task t) {
        TASKS.remove(t);
    }

    public static synchronized List<Task> list() {
        return new ArrayList<Task>(TASKS);
    }

    /** 进程重启后从本地恢复任务列表（conn 等运行态字段不恢复） */
    public static synchronized void restore(List<Task> tasks) {
        TASKS.clear();
        if (tasks != null) {
            for (Task t : tasks) {
                if (t != null && t.url != null && t.url.length() > 0) {
                    TASKS.add(t);
                }
            }
        }
    }

    public static synchronized Task find(long id) {
        for (Task t : TASKS) {
            if (t.id == id) {
                return t;
            }
        }
        return null;
    }

    /** 同一地址是否已在队列里 */
    public static synchronized boolean containsUrl(String url) {
        for (Task t : TASKS) {
            if (t.url != null && t.url.equals(url) && t.state != FAILED) {
                return true;
            }
        }
        return false;
    }

    public static synchronized int runningCount() {
        int n = 0;
        for (Task t : TASKS) {
            if (t.state == RUNNING || t.state == PAUSED) {
                n++;
            }
        }
        return n;
    }

    static String human(long bytes) {
        if (bytes <= 0) {
            return "0KB";
        }
        if (bytes > 1024L * 1024 * 1024) {
            return String.format("%.2fGB", bytes / 1024.0 / 1024 / 1024);
        }
        if (bytes > 1024L * 1024) {
            return String.format("%.1fMB", bytes / 1024.0 / 1024);
        }
        return (bytes / 1024) + "KB";
    }
}
