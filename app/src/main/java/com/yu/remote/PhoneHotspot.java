package com.yu.remote;

import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.provider.Settings;

import java.lang.reflect.Method;

/** 本机热点状态检测与系统设置引导。Android 8+ 不允许普通 App 直接开热点。 */
final class PhoneHotspot {

    static final String TARGET_SSID = "YUAI";
    static final String TARGET_PASSWORD = "12345678";

    private PhoneHotspot() {
    }

    /** 返回 "enabled" / "disabled" / "unknown"，避免把检测失败当成未开启。 */
    static String state(Context context) {
        try {
            WifiManager manager = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (manager == null) {
                return "unknown";
            }
            Method method = manager.getClass().getDeclaredMethod("getWifiApState");
            method.setAccessible(true);
            int value = (Integer) method.invoke(manager);
            if (value == 13 || value == 12) {
                return "enabled";
            }
            if (value == 10 || value == 11 || value == 14) {
                return "disabled";
            }
            return "unknown";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    /** 读取热点 SSID；读不到返回 null。 */
    static String ssid(Context context) {
        try {
            WifiManager manager = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (manager == null) {
                return null;
            }
            Method method = manager.getClass().getDeclaredMethod("getWifiApConfiguration");
            method.setAccessible(true);
            WifiConfiguration config = (WifiConfiguration) method.invoke(manager);
            return config == null ? null : config.SSID;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Intent settingsIntent(Context context) {
        Intent intent = new Intent("android.settings.TETHER_SETTINGS");
        if (intent.resolveActivity(context.getPackageManager()) == null) {
            intent = new Intent(Settings.ACTION_WIRELESS_SETTINGS);
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
