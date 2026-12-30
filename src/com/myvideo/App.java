package com.myvideo;

import android.app.Activity;
import android.app.Application;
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

    private void applyTheme() {
        try {
            int theme = Store.getTheme(this);
            if (theme == 0) {
                return;
            }
            Configuration cfg = new Configuration(getResources().getConfiguration());
            int mode = theme == 1 ? Configuration.UI_MODE_NIGHT_NO : Configuration.UI_MODE_NIGHT_YES;
            cfg.uiMode = mode | (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK);
            getResources().updateConfiguration(cfg, getResources().getDisplayMetrics());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        applyTheme();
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
