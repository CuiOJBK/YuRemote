package com.yu.remote;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 安装/更新匿名回执（最小统计）：
 * - 每个版本每台设备只上报一次（versionCode 变化时上报一次），用于统计“多少台设备安装/更新到了哪个版本”；
 * - 载荷仅含：随机安装 ID（首次启动生成并保存在本地 SharedPreferences，非硬件标识、非账号）+ versionCode / versionName；
 * - 静默进行：失败不提示、不循环重试（下次启动再试），独立守护线程 + 6 秒超时，不阻塞启动流程；
 * - 服务端为仓库 telemetry-worker/（Cloudflare Worker + KV 去重），未配置地址时不上报。
 */
final class UpdateTelemetry {

    private static final String PREFS = "yu_remote";
    private static final String KEY_ID = "telemetry_id";
    private static final String KEY_REPORTED_VC = "telemetry_reported_vc";
    private static final int TIMEOUT_MS = 6000;

    private UpdateTelemetry() {
    }

    /** 是否已配置回执地址（https）。 */
    static boolean enabled() {
        String u = UpdateRules.TELEMETRY_URL;
        return u != null && u.startsWith("https://") && !u.contains("REPLACE");
    }

    /** 在后台线程做一次“每版本一次”的匿名回执；任意异常静默忽略。 */
    static void reportOnce(final Context context) {
        if (!enabled() || context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                    int vc = UpdateChecker.currentVersionCode(app);
                    if (vc <= 0) {
                        return;
                    }
                    if (prefs.getInt(KEY_REPORTED_VC, 0) == vc) {
                        return; // 本版本已上报过
                    }
                    String id = prefs.getString(KEY_ID, "");
                    if (!UpdateRules.isTelemetryId(id)) {
                        id = UpdateRules.newTelemetryId();
                        prefs.edit().putString(KEY_ID, id).apply();
                    }
                    String vn = UpdateChecker.currentVersionName(app);
                    String payload = UpdateRules.buildTelemetryPayload(id, vc, vn);
                    if (postJson(UpdateRules.TELEMETRY_URL, payload)) {
                        prefs.edit().putInt(KEY_REPORTED_VC, vc).apply();
                    }
                } catch (Throwable ignored) {
                    // 统计失败绝不影响正常使用
                }
            }
        }, "update-telemetry");
        t.setDaemon(true);
        t.start();
    }

    private static boolean postJson(String url, String payload) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "YuRemote-updater");
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
                out.flush();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                try (InputStream s = in) {
                    byte[] buf = new byte[256];
                    while (s.read(buf) > 0) {
                        // 丢弃响应体
                    }
                }
            }
            return code / 100 == 2;
        } catch (Throwable e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
