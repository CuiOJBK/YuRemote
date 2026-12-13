package com.yu.remote;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.os.Build;
import android.view.View;
import android.view.Window;

/**
 * 明暗主题：偏好持久化 + 主题属性取色 + 系统栏明暗适配。
 *
 * 布局与 drawable 一律引用 ?attr/yu_*，实际色值由 Theme.Yu.Dark / Theme.Yu.Light 注入，
 * 所以切换主题只需要改偏好再重建界面，不需要重新编译资源。
 */
final class ThemeKit {

    /** 与 MainActivity 共用同一个偏好文件，避免出现两份主题状态。 */
    static final String PREFS = "yu_remote";
    private static final String KEY_THEME = "ui_theme";
    private static final String MODE_DARK = "dark";
    private static final String MODE_LIGHT = "light";

    private ThemeKit() {
    }

    /** 默认深色，与网页版控制台保持一致。 */
    static boolean isLight(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return MODE_LIGHT.equals(prefs.getString(KEY_THEME, MODE_DARK));
    }

    /** 必须在 super.onCreate() 之前调用，否则窗口背景与控件样式已经按旧主题解析完了。 */
    static void apply(Activity activity) {
        activity.setTheme(isLight(activity) ? R.style.Theme_Yu_Light : R.style.Theme_Yu_Dark);
    }

    static void toggle(Context context) {
        boolean light = isLight(context);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_THEME, light ? MODE_DARK : MODE_LIGHT)
                .apply();
    }

    /** 取当前主题下的属性色值；代码里不要再写死 0xFFxxxxxx。 */
    static int color(Context context, int attr) {
        TypedArray array = context.obtainStyledAttributes(new int[]{attr});
        try {
            return array.getColor(0, 0xFF000000);
        } finally {
            array.recycle();
        }
    }

    /** 状态栏 / 导航栏跟随主题；浅色主题下把图标改成深色，否则白图标会糊在浅底上。 */
    static void applyWindow(Activity activity) {
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        boolean light = isLight(activity);
        int bg = color(activity, R.attr.yu_bg);
        int darkBar = color(activity, R.attr.yu_text_primary);

        if (Build.VERSION.SDK_INT >= 21) {
            // API 21/22 没有 LIGHT_STATUS_BAR，浅色主题改用深色条兜底，保证图标可见。
            window.setStatusBarColor(light && Build.VERSION.SDK_INT < 23 ? darkBar : bg);
            window.setNavigationBarColor(light && Build.VERSION.SDK_INT < 26 ? darkBar : bg);
        }

        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (light) {
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }
}
