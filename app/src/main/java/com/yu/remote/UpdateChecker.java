package com.yu.remote;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * APP 自动更新（第一步：拉清单）：
 * 依次尝试 UpdateRules.manifestUrls()（raw.githubusercontent 主源 → jsDelivr 镜像），
 * 校验主机白名单与字段合法性，解析出 UpdateRules.Manifest 后回调到主线程。
 * 只做版本清单拉取与判断，下载/安装不在本类职责内。
 */
final class UpdateChecker {

    interface Callback {
        void onResult(UpdateRules.Manifest manifest, String sourceUrl);

        void onError(String message);
    }

    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 12000;
    /** 清单上限 256 KiB，超过即判异常，防止被投喂超大响应。 */
    private static final int MAX_MANIFEST_BYTES = 256 * 1024;

    private UpdateChecker() {
    }

    static int currentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) {
                return (int) pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static String currentVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 后台线程拉清单；回调统一 post 到主线程。 */
    static void fetch(final Context context, final Callback callback) {
        final Context appCtx = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                final String ua = "YuRemote/" + currentVersionName(appCtx) + " (Android " + Build.VERSION.RELEASE + "; ModelStore)";
                List<String> urls = UpdateRules.manifestUrls(System.currentTimeMillis());
                StringBuilder errors = new StringBuilder();
                for (final String url : urls) {
                    if (!UpdateRules.isAllowedManifestUrl(url)) {
                        appendErr(errors, url, "主机不在白名单");
                        continue;
                    }
                    HttpURLConnection conn = null;
                    try {
                        conn = (HttpURLConnection) new URL(url).openConnection();
                        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                        conn.setReadTimeout(READ_TIMEOUT_MS);
                        conn.setInstanceFollowRedirects(true);
                        conn.setRequestMethod("GET");
                        conn.setRequestProperty("Accept", "application/json");
                        conn.setRequestProperty("Cache-Control", "no-cache");
                        conn.setRequestProperty("User-Agent", ua);
                        int code = conn.getResponseCode();
                        if (code != 200) {
                            appendErr(errors, url, "HTTP " + code);
                            continue;
                        }
                        String body = readLimited(conn.getInputStream());
                        final UpdateRules.Manifest m = UpdateRules.parse(body);
                        m.sourceHost = UpdateRules.hostOf(url);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                callback.onResult(m, url);
                            }
                        });
                        return;
                    } catch (IllegalArgumentException e) {
                        // 清单内容/字段不合法：换下一个源再试
                        appendErr(errors, url, e.getMessage());
                    } catch (IOException e) {
                        appendErr(errors, url, e.getClass().getSimpleName() + ": " + e.getMessage());
                    } catch (Throwable t2) {
                        appendErr(errors, url, t2.getClass().getSimpleName() + ": " + t2.getMessage());
                    } finally {
                        if (conn != null) {
                            conn.disconnect();
                        }
                    }
                }
                final String msg = errors.length() == 0 ? "没有可用的版本清单地址" : errors.toString();
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onError(msg);
                    }
                });
            }
        }, "yu-update-check");
        t.setDaemon(true);
        t.start();
    }

    private static void appendErr(StringBuilder sb, String url, String reason) {
        if (sb.length() > 0) {
            sb.append("\n");
        }
        String host = UpdateRules.hostOf(url);
        sb.append(host.isEmpty() ? url : host).append("：").append(reason == null ? "未知错误" : reason);
    }

    private static String readLimited(InputStream in) throws IOException {
        if (in == null) {
            throw new IOException("响应为空");
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + n > MAX_MANIFEST_BYTES) {
                    throw new IOException("清单超过 " + MAX_MANIFEST_BYTES + " 字节上限");
                }
                bos.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return new String(bos.toByteArray(), "UTF-8");
    }
}
