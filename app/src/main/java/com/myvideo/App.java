package com.myvideo;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;

/**
 * 主题（跟随系统 / 浅色 / 深色）与前台状态记录。
 */
public class App extends Application {

    private static int resumed = 0;

    public static boolean hasForeground() {
        return resumed > 0;
    }

    static void addResume() {
        resumed++;
    }

    static void addPause() {
        resumed--;
        if (resumed < 0) {
            resumed = 0;
        }
    }

    /**
     * 按本地主题设置刷新应用级资源配置。0 跟随系统，不改动当前 uiMode。
     * Activity 级配置由 ThemeUtil.apply 在其 onCreate 阶段处理。
     */
    public static void applyTheme(Context c) {
        if (c == null) {
            return;
        }
        try {
            Context app = c.getApplicationContext();
            int mask = ThemeUtil.nightMask(app);
            Configuration cfg = new Configuration(app.getResources().getConfiguration());
            cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mask;
            app.getResources().updateConfiguration(cfg, app.getResources().getDisplayMetrics());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ThemeUtil.cacheSystem(this);
        applyTheme(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
                addResume();
            }

            @Override
            public void onActivityPaused(Activity activity) {
                addPause();
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
            }
        });
    }
}
