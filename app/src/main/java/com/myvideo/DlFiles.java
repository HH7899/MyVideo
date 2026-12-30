package com.myvideo;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 下载文件管理：全部落在 App 私有目录（Android/data/.../files/movies），
 * 不写 MediaStore、不进相册；导出/分享时才对外暴露。
 */
public class DlFiles {

    public static final String DIR = "我的视频";

    /** 私有目录：其它 App 默认不可见，相册不索引 */
    public static File dir(Context c) {
        File base = baseDir(c);
        String sub = Store.getDlSubdir(c);
        if (sub != null && sub.length() > 0) {
            base = new File(base, Util.cleanName(sub));
        }
        if (!base.exists()) {
            base.mkdirs();
        }
        return base;
    }

    /** 私有下载根目录（movies 本身），用于枚举已有的子文件夹 */
    public static File baseDir(Context c) {
        File d = c.getExternalFilesDir("movies");
        if (d == null) {
            d = new File(c.getFilesDir(), "movies");
        }
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 列出私有根目录下已有的子文件夹（不含文件、不含 .part） */
    public static List<File> subDirs(Context c) {
        List<File> out = new ArrayList<File>();
        File[] arr = baseDir(c).listFiles();
        if (arr != null) {
            for (File f : arr) {
                if (f.isDirectory()) {
                    out.add(f);
                }
            }
        }
        java.util.Collections.sort(out, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    /** 半成品 .part 文件 */
    public static File partFile(Context c, String baseName) {
        return new File(dir(c), Util.cleanName(baseName) + ".part");
    }

    /** 在私有目录里取一个不重名的正式文件 */
    public static File uniqueFinal(Context c, String base, String ext) {
        String b = Util.cleanName(base);
        if (b.length() == 0) {
            b = "视频";
        }
        File f = new File(dir(c), b + ext);
        int i = 1;
        while (f.exists()) {
            f = new File(dir(c), b + "_" + i + ext);
            i++;
        }
        return f;
    }

    /** 遍历私有目录里的正式文件（排除 .part 半成品） */
    public static List<File> list(Context c) {
        List<File> out = new ArrayList<File>();
        File[] arr = dir(c).listFiles();
        if (arr == null) {
            return out;
        }
        for (File f : arr) {
            if (!f.isFile()) {
                continue;
            }
            String n = f.getName().toLowerCase();
            if (n.endsWith(".part")) {
                continue;
            }
            if (n.endsWith(".mp4") || n.endsWith(".ts") || n.endsWith(".mkv") || n.endsWith(".flv")
                    || n.endsWith(".webm") || n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".m4s")) {
                out.add(f);
            }
        }
        // 新的在前
        java.util.Collections.sort(out, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    /** 重命名（保留原后缀），返回新文件；失败返回 null */
    public static File rename(File old, String newBase) {
        String base = Util.cleanName(newBase);
        if (base.length() == 0) {
            return null;
        }
        String ext = "";
        int dot = old.getName().lastIndexOf('.');
        if (dot > 0) {
            ext = old.getName().substring(dot);
        }
        File target = new File(old.getParentFile(), base + ext);
        int i = 1;
        while (target.exists() && !target.equals(old)) {
            target = new File(old.getParentFile(), base + "_" + i + ext);
            i++;
        }
        if (old.equals(target)) {
            return old;
        }
        if (old.renameTo(target)) {
            return target;
        }
        return null;
    }

    /** 删除私有目录里的文件 */
    public static boolean delete(File f) {
        try {
            return f == null || f.delete();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 导出到系统「下载」目录（MediaStore / 公共 Download），供文件管理器与相册之外查看。
     * 返回可访问的 Uri；失败返回 null。
     */
    public static Uri exportToDownloads(Context c, File src) {
        if (src == null || !src.exists()) {
            return null;
        }
        String name = src.getName();
        String displayName = exportDisplayName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
            cv.put(MediaStore.Downloads.MIME_TYPE, Util.guessMime(name));
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIR);
            Uri uri = null;
            try {
                uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    return null;
                }
                OutputStream os = c.getContentResolver().openOutputStream(uri);
                if (os == null) {
                    return null;
                }
                copy(src, os);
                return uri;
            } catch (Exception e) {
                return null;
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File target = new File(dir, name);
        int i = 1;
        while (target.exists()) {
            target = new File(dir, name.replaceFirst("(\\.[^.]+)$", "_" + i + "$1"));
            i++;
        }
        try {
            copyFile(src, target);
            return Uri.fromFile(target);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 导出展示名：.ts/.m2ts 这类 MPEG-TS 容器，系统 MediaStore 会按 MIME 自动补 .m2ts，
     * 若名字本身已带扩展名会形成「xxx.ts.m2ts」双重后缀；这里去掉原扩展名让系统补单一后缀。
     * 其它容器（mp4/mkv/flv/webm/音频）保留原扩展名。
     */
    private static String exportDisplayName(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot <= 0) {
            return name;
        }
        String ext = name.substring(dot).toLowerCase();
        if (ext.equals(".ts") || ext.equals(".m2ts")) {
            return name.substring(0, dot);
        }
        return name;
    }

    /** 系统分享 Intent（走 FileShare provider 读私有文件） */
    public static Intent shareIntent(File f) {
        Uri u = FileShare.uriFor(f);
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(Util.guessMime(f.getName()));
        i.putExtra(Intent.EXTRA_STREAM, u);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private static void copy(File src, OutputStream os) throws Exception {
        FileInputStream in = new FileInputStream(src);
        try {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) {
                os.write(buf, 0, r);
            }
            os.flush();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            try {
                os.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        OutputStream os = new java.io.FileOutputStream(dst);
        copy(src, os);
    }
}
