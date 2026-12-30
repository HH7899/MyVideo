package com.myvideo;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 本地数据：播放记录、常用站点、各类设置。全部落在 SharedPreferences。
 */
public class Store {

    private static final String SP = "webvideo";
    private static final int MAX_HISTORY = 300;
    private static final int MAX_SITES = 12;

    public static class Item {
        public String url = "";
        public String title = "";
        public double pos;
        public double dur;
        public long ts;
    }

    public static class Site {
        public String host = "";
        public String title = "";
        public long ts;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    /* ---------------- 设置 ---------------- */

    public static String getLastSite(Context c) {
        return sp(c).getString("last_site", "");
    }

    public static void setLastSite(Context c, String v) {
        sp(c).edit().putString("last_site", v).apply();
    }

    public static float getRate(Context c) {
        return sp(c).getFloat("rate", 1f);
    }

    public static void setRate(Context c, float v) {
        sp(c).edit().putFloat("rate", v).apply();
    }

    public static boolean isWifiOnly(Context c) {
        return sp(c).getBoolean("wifi_only", false);
    }

    public static void setWifiOnly(Context c, boolean v) {
        sp(c).edit().putBoolean("wifi_only", v).apply();
    }

    /** 0 = Download/我的视频, 1 = Movies/我的视频 */
    public static int getDlDir(Context c) {
        return sp(c).getInt("dl_dir", 0);
    }

    public static void setDlDir(Context c, int v) {
        sp(c).edit().putInt("dl_dir", v).apply();
    }

    /** SAF 目录（为空表示用系统公共目录） */
    public static String getDlTree(Context c) {
        return sp(c).getString("dl_tree", "");
    }

    public static void setDlTree(Context c, String v) {
        sp(c).edit().putString("dl_tree", v == null ? "" : v).apply();
    }

    public static String getDlTreeName(Context c) {
        return sp(c).getString("dl_tree_name", "");
    }

    public static void setDlTreeName(Context c, String v) {
        sp(c).edit().putString("dl_tree_name", v == null ? "" : v).apply();
    }

    /** 0 跟随系统 / 1 浅色 / 2 深色 */
    public static int getTheme(Context c) {
        return sp(c).getInt("theme", 0);
    }

    public static void setTheme(Context c, int v) {
        sp(c).edit().putInt("theme", v).apply();
    }

    /** UA 模式：0 手机（默认），1 桌面 */
    public static int getUaMode(Context c) {
        return sp(c).getInt("ua_mode", 0);
    }

    public static void setUaMode(Context c, int v) {
        sp(c).edit().putInt("ua_mode", v).apply();
    }

    public static boolean getSkipHead(Context c) {
        return sp(c).getBoolean("skip_head", false);
    }

    public static void setSkipHead(Context c, boolean v) {
        sp(c).edit().putBoolean("skip_head", v).apply();
    }

    public static boolean getSkipTail(Context c) {
        return sp(c).getBoolean("skip_tail", false);
    }

    public static void setSkipTail(Context c, boolean v) {
        sp(c).edit().putBoolean("skip_tail", v).apply();
    }

    public static boolean getBinge(Context c) {
        return sp(c).getBoolean("binge", false);
    }

    public static void setBinge(Context c, boolean v) {
        sp(c).edit().putBoolean("binge", v).apply();
    }

    /* ---------------- 站点 ---------------- */

    public static List<Site> sites(Context c) {
        List<Site> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString("sites", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Site s = new Site();
                s.host = o.optString("h");
                s.title = o.optString("t");
                s.ts = o.optLong("s", 0);
                if (s.host.length() > 0) {
                    out.add(s);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static synchronized void addSite(Context c, String host, String title) {
        if (host == null) {
            return;
        }
        String h = host.trim();
        if (h.length() == 0) {
            return;
        }
        List<Site> sites = sites(c);
        Site hit = null;
        for (Site s : sites) {
            if (s.host.equalsIgnoreCase(h)) {
                hit = s;
                break;
            }
        }
        if (hit == null) {
            hit = new Site();
            hit.host = h;
            sites.add(0, hit);
        } else {
            sites.remove(hit);
            sites.add(0, hit);
        }
        if (title != null && title.trim().length() > 0) {
            hit.title = title.trim();
        }
        hit.ts = System.currentTimeMillis();
        while (sites.size() > MAX_SITES) {
            sites.remove(sites.size() - 1);
        }
        saveSites(c, sites);
    }

    public static synchronized void removeSite(Context c, String host) {
        List<Site> sites = sites(c);
        for (int i = sites.size() - 1; i >= 0; i--) {
            if (sites.get(i).host.equalsIgnoreCase(host)) {
                sites.remove(i);
            }
        }
        saveSites(c, sites);
    }

    private static void saveSites(Context c, List<Site> list) {
        JSONArray arr = new JSONArray();
        for (Site s : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("h", s.host);
                o.put("t", s.title);
                o.put("s", s.ts);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString("sites", arr.toString()).apply();
    }

    /* ---------------- 播放记录 ---------------- */

    public static List<Item> history(Context c) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString("history", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Item it = new Item();
                it.url = o.optString("u");
                it.title = o.optString("t");
                it.pos = o.optDouble("p", 0);
                it.dur = o.optDouble("d", 0);
                it.ts = o.optLong("s", 0);
                if (it.url.length() > 0) {
                    out.add(it);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static synchronized void putHistory(Context c, String title, String url, double pos, double dur) {
        if (url == null || url.length() == 0) {
            return;
        }
        List<Item> list = history(c);
        Item hit = null;
        for (Item it : list) {
            if (it.url.equals(url)) {
                hit = it;
                break;
            }
        }
        if (hit == null) {
            hit = new Item();
            hit.url = url;
            list.add(0, hit);
        } else {
            list.remove(hit);
            list.add(0, hit);
        }
        if (title != null && title.trim().length() > 0) {
            hit.title = title.trim();
        }
        if (pos > 0) {
            hit.pos = pos;
        }
        if (dur > 0) {
            hit.dur = dur;
        }
        hit.ts = System.currentTimeMillis();
        try {
            String host = Uri.parse(url).getHost();
            if (host != null) {
                addSite(c, host, null);
            }
        } catch (Exception ignored) {
        }
        while (list.size() > MAX_HISTORY) {
            list.remove(list.size() - 1);
        }
        saveHistory(c, list);
    }

    public static synchronized void updateHistoryTitle(Context c, String url, String title) {
        if (url == null || url.length() == 0 || title == null || title.trim().length() == 0) {
            return;
        }
        List<Item> list = history(c);
        boolean changed = false;
        for (Iterator<Item> it = list.iterator(); it.hasNext(); ) {
            Item item = it.next();
            if (item.url.equals(url) && !title.trim().equals(item.title)) {
                item.title = title.trim();
                changed = true;
            }
        }
        if (changed) {
            saveHistory(c, list);
        }
    }

    public static synchronized void removeHistory(Context c, String url) {
        List<Item> list = history(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                list.remove(i);
            }
        }
        saveHistory(c, list);
    }

    public static void clearHistory(Context c) {
        sp(c).edit().remove("history").apply();
    }

    public static double resumeAt(Context c, String url) {
        for (Item it : history(c)) {
            if (it.url.equals(url)) {
                return it.pos;
            }
        }
        return 0;
    }

    private static void saveHistory(Context c, List<Item> list) {
        JSONArray arr = new JSONArray();
        for (Item it : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("u", it.url);
                o.put("t", it.title);
                o.put("p", it.pos);
                o.put("d", it.dur);
                o.put("s", it.ts);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString("history", arr.toString()).apply();
    }
}
