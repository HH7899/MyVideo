package com.myvideo;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

/**
 * 主题（跟随系统 / 浅色 / 深色）资源配置应用。
 * 0 跟随系统：不覆盖系统当前 uiMode；1 强制浅色；2 强制深色。
 */
public final class ThemeUtil {

    private ThemeUtil() {
    }

    /** Application 启动最早固化的系统初始夜间模式（此时 Resources 尚未被本应用改写） */
    private static Integer sysMask;

    /**
     * 必须在 Application.onCreate 最开头、任何主题覆盖之前调用，
     * 固化系统真实的深浅色，供“跟随系统”使用。
     */
    public static void cacheSystem(Context c) {
        if (sysMask == null && c != null) {
            sysMask = c.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
        }
    }

    /** 当前应使用的夜间模式掩码；跟随系统时返回系统实际值 */
    public static int nightMask(Context c) {
        int t = Store.getTheme(c);
        if (t == 1) {
            return Configuration.UI_MODE_NIGHT_NO;
        }
        if (t == 2) {
            return Configuration.UI_MODE_NIGHT_YES;
        }
        // 跟随系统：不能读本应用自己的 Resources——它此前可能被强制浅色/深色覆盖过，
        // 缓存值会沿用上次选择。优先用启动时固化的系统初始模式。
        if (sysMask != null) {
            return sysMask;
        }
        int sys = Resources.getSystem().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        if (sys == Configuration.UI_MODE_NIGHT_UNDEFINED) {
            sys = c.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
        }
        return sys;
    }

    /**
     * 在 Activity 的 setContentView 之前调用：把目标深浅色同时写入
     * 应用级与当前 Activity 的资源配置，确保布局 @color 引用与代码 getColor
     * 都按目标配色解析。
     */
    public static void apply(Activity a) {
        if (a == null) {
            return;
        }
        int mask = nightMask(a);
        applyTo(a.getApplicationContext(), mask);
        applyTo(a, mask);
    }

    private static void applyTo(Context c, int mask) {
        try {
            Configuration cfg = new Configuration(c.getResources().getConfiguration());
            cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mask;
            c.getResources().updateConfiguration(cfg, c.getResources().getDisplayMetrics());
        } catch (Exception ignored) {
        }
    }
}
