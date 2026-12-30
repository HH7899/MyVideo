package com.myvideo;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

/**
 * 主题（跟随系统 / 浅色 / 深色）资源配置应用。
 * 0 跟随系统：不覆盖系统当前 uiMode；1 强制浅色；2 强制深色。
 */
public final class ThemeUtil {

    private ThemeUtil() {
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
        int sys = c.getResources().getConfiguration().uiMode;
        return sys & Configuration.UI_MODE_NIGHT_MASK;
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
