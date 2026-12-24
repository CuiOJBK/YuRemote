package com.yu.remote;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 回归测试：APP 自动更新版本清单（update.json）纯规则——
 * 清单地址与主机白名单、字段解析校验、版本比较、最低支持版本、大小格式化，外加一次真实清单联网回读。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/UpdateRules.java \
 *       verify/src/com/yu/remote/UpdateRulesTest.java
 *   java -cp "build/verify-out;verify/json.jar" com.yu.remote.UpdateRulesTest
 */
public class UpdateRulesTest {

    private static int passed;
    private static int failed;

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }

    private static final String VALID = "{"
            + "\"schema\":1,\"versionCode\":307,\"versionName\":\"3.0.7\",\"tag\":\"v3.0.7\","
            + "\"minSupportedVersionCode\":0,\"mandatory\":false,"
            + "\"publishedAt\":\"2026-12-23T09:39:52Z\","
            + "\"changelog\":[\"正式证书签名\",\"开启 immutable releases\"],"
            + "\"apk\":{\"name\":\"YuRemote-v3.0.7.apk\",\"size\":95705645,"
            + "\"sha256\":\"f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13\","
            + "\"urls\":[\"https://github.com/CuiOJBK/YuRemote/releases/download/v3.0.7/YuRemote-v3.0.7.apk\"]}}";

    private static boolean parseFails(String json) {
        try {
            UpdateRules.parse(json);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    public static void main(String[] args) {
        // ---- 清单地址
        java.util.List<String> urls = UpdateRules.manifestUrls(123456789L);
        check("三个清单源", urls.size() == 3);
        check("首选魔搭国内镜像", urls.get(0).equals(UpdateRules.MODELSCOPE_MIRROR));
        check("次选 raw 带时间戳", urls.get(1).equals(UpdateRules.RAW_PRIMARY + "?ts=123456789"));
        check("回退 jsDelivr", urls.get(2).equals(UpdateRules.JSDELIVR_MIRROR));
        check("魔搭镜像在白名单内", UpdateRules.isAllowedManifestUrl(urls.get(0)));
        check("raw 在白名单内", UpdateRules.isAllowedManifestUrl(urls.get(1)));
        check("jsDelivr 在白名单内", UpdateRules.isAllowedManifestUrl(urls.get(2)));
        check("modelscope.cn 清单源允许", UpdateRules.isAllowedManifestUrl(
                "https://modelscope.cn/models/C995411602/YuRemote-update/resolve/master/update.json"));
        check("魔搭 APK 地址构造", UpdateRules.modelscopeApkUrl("YuRemote-v3.0.8.apk").equals(
                "https://modelscope.cn/models/C995411602/YuRemote-update/resolve/master/apk/YuRemote-v3.0.8.apk"));

        // ---- 清单主机白名单
        check("非 https 拒绝", !UpdateRules.isAllowedManifestUrl("http://raw.githubusercontent.com/a/update.json"));
        check("仿冒后缀拒绝", !UpdateRules.isAllowedManifestUrl("https://raw.githubusercontent.com.evil.com/a/update.json"));
        check("github.com 不作清单源", !UpdateRules.isAllowedManifestUrl("https://github.com/a/update.json"));
        check("空/null 拒绝", !UpdateRules.isAllowedManifestUrl("") && !UpdateRules.isAllowedManifestUrl(null));

        // ---- APK 下载主机白名单
        check("github release 允许", UpdateRules.isAllowedApkUrl(
                "https://github.com/CuiOJBK/YuRemote/releases/download/v3.0.7/YuRemote-v3.0.7.apk"));
        check("github objects 允许", UpdateRules.isAllowedApkUrl("https://objects.githubusercontent.com/x.apk"));
        check("魔搭直链允许", UpdateRules.isAllowedApkUrl(
                "https://modelscope.cn/models/C995411602/YuRemote-releases/resolve/master/apk/x.apk"));
        check("APK http 拒绝", !UpdateRules.isAllowedApkUrl("http://github.com/x.apk"));
        check("APK 未知主机拒绝", !UpdateRules.isAllowedApkUrl("https://evil.com/x.apk"));

        // ---- 合法清单解析
        UpdateRules.Manifest m = UpdateRules.parse(VALID);
        check("versionCode", m.versionCode == 307);
        check("versionName", "3.0.7".equals(m.versionName));
        check("tag", "v3.0.7".equals(m.tag));
        check("minSupported", m.minSupportedVersionCode == 0);
        check("mandatory", !m.mandatory);
        check("publishedAt", "2026-12-23T09:39:52Z".equals(m.publishedAt));
        check("changelog 条数", m.changelog.size() == 2);
        check("apkName", "YuRemote-v3.0.7.apk".equals(m.apkName));
        check("apkSize", m.apkSize == 95705645L);
        check("apkSha256", "f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13".equals(m.apkSha256));
        check("apkUrls 条数", m.apkUrls.size() == 1);

        // ---- 缺省字段
        UpdateRules.Manifest d = UpdateRules.parse("{\"schema\":1,\"versionCode\":9,\"versionName\":\"0.0.9\","
                + "\"apk\":{\"size\":10,\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
                + "\"urls\":[\"https://github.com/x.apk\"]}}");
        check("缺 tag 推导 v 前缀", "v0.0.9".equals(d.tag));
        check("缺 apk.name 推导（新命名 YUv2Hub-vX.Y.Z.apk）", "YUv2Hub-v0.0.9.apk".equals(d.apkName));
        check("大写 sha 归一化", UpdateRules.parse("{\"schema\":1,\"versionCode\":9,\"versionName\":\"0.0.9\","
                + "\"apk\":{\"size\":10,\"sha256\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\","
                + "\"urls\":[\"https://github.com/x.apk\"]}}").apkSha256.startsWith("aaaa"));

        // ---- 非法清单
        check("空串拒绝", parseFails(""));
        check("null 拒绝", parseFails(null));
        check("非 JSON 拒绝", parseFails("not json"));
        check("schema 不是 1 拒绝", parseFails(VALID.replace("\"schema\":1", "\"schema\":2")));
        check("缺 schema 拒绝", parseFails(VALID.replace("\"schema\":1,", "")));
        check("versionCode 0 拒绝", parseFails(VALID.replace("\"versionCode\":307", "\"versionCode\":0")));
        check("缺 versionName 拒绝", parseFails(VALID.replace("\"versionName\":\"3.0.7\",", "")));
        check("缺 apk 拒绝", parseFails("{\"schema\":1,\"versionCode\":307,\"versionName\":\"3.0.7\"}"));
        check("size 0 拒绝", parseFails(VALID.replace("\"size\":95705645", "\"size\":0")));
        check("sha 长度 63 拒绝", parseFails(VALID.replace(
                "f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13",
                "f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a1")));
        check("sha 非十六进制拒绝", parseFails(VALID.replace(
                "f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13",
                "g51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13")));
        check("apk url 为 http 拒绝", parseFails(VALID.replace(
                "https://github.com/CuiOJBK/YuRemote", "http://github.com/CuiOJBK/YuRemote")));
        check("apk url 非白名单主机拒绝", parseFails(VALID.replace(
                "https://github.com/CuiOJBK/YuRemote", "https://evil.example.com/CuiOJBK/YuRemote")));
        check("apk.urls 为空拒绝", parseFails(VALID.replace(
                "[\"https://github.com/CuiOJBK/YuRemote/releases/download/v3.0.7/YuRemote-v3.0.7.apk\"]", "[]")));

        // ---- 版本比较
        check("307 > 306 有更新", UpdateRules.isUpdateAvailable(m, 306));
        check("307 == 307 无更新", !UpdateRules.isUpdateAvailable(m, 307));
        check("307 < 308 无更新（不回退）", !UpdateRules.isUpdateAvailable(m, 308));
        check("min=0 不强制", !UpdateRules.isBelowMinSupported(m, 306));
        UpdateRules.Manifest forced = UpdateRules.parse(VALID.replace("\"minSupportedVersionCode\":0", "\"minSupportedVersionCode\":400"));
        check("当前 306 低于最低 400 强制", UpdateRules.isBelowMinSupported(forced, 306));
        check("当前 400 不低于最低 400", !UpdateRules.isBelowMinSupported(forced, 400));

        // ---- 工具
        check("大小格式化 95,705,645 → 91.3 MB", "91.3 MB".equals(UpdateRules.formatSize(95705645L)));
        check("大小格式化 1536 → 1.5 KB", "1.5 KB".equals(UpdateRules.formatSize(1536L)));
        check("hostOf 取主机", "modelscope.cn".equals(UpdateRules.hostOf(urls.get(0))));
        check("hostOf 非法返回空", "".equals(UpdateRules.hostOf("not a url")));

        // ---- 真实联网回读（主源失败时试镜像）
        String body = null;
        String used = null;
        StringBuilder errs = new StringBuilder();
        for (String u : UpdateRules.manifestUrls(System.currentTimeMillis())) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("Cache-Control", "no-cache");
                conn.setRequestProperty("User-Agent", "UpdateRulesTest");
                if (conn.getResponseCode() == 200) {
                    InputStream in = conn.getInputStream();
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    body = new String(bos.toByteArray(), "UTF-8");
                    used = u;
                    break;
                }
                errs.append("HTTP ").append(conn.getResponseCode()).append(" ");
            } catch (Exception e) {
                errs.append(e.getClass().getSimpleName()).append(" ");
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        if (body == null) {
            check("联网回读 update.json（" + errs.toString().trim() + "）", false);
        } else {
            System.out.println("      数据源: " + used);
            UpdateRules.Manifest live = UpdateRules.parse(body);
            check("联网清单 versionCode >= 307", live.versionCode >= 307);
            check("联网清单 versionName 非空", live.versionName != null && !live.versionName.isEmpty());
            check("联网清单 sha256 合法", UpdateRules.isValidSha256(live.apkSha256));
            check("联网清单下载地址为白名单主机", live.apkUrls.size() >= 1
                    && UpdateRules.isAllowedApkUrl(live.apkUrls.get(0)));
        }

        // ---- 下载/续传/文件名校验纯规则
        check("rangeHeader", "bytes=123-".equals(UpdateRules.rangeHeader(123L)));
        check("contentRangeStart 正常", UpdateRules.contentRangeStart("bytes 100-999/1000") == 100L);
        check("contentRangeStart 0 起", UpdateRules.contentRangeStart("bytes 0-9/10") == 0L);
        check("contentRangeStart 非法", UpdateRules.contentRangeStart("bytes */1000") == -1L
                && UpdateRules.contentRangeStart(null) == -1L);
        check("resolveUrl 绝对地址", "https://cdn.example.com/a.apk".equals(
                UpdateRules.resolveUrl("https://github.com/x", "https://cdn.example.com/a.apk")));
        check("resolveUrl 根相对", "https://a.com/full".equals(
                UpdateRules.resolveUrl("https://a.com/x/y.apk", "/full")));
        check("digestEquals 忽略大小写", UpdateRules.digestEquals("ABCDEF", "abcdef"));
        check("digestEquals null 不等", !UpdateRules.digestEquals(null, "a") && !UpdateRules.digestEquals("a", null));
        check("safeApkFileName 正常保留", "YuRemote-v3.0.7.apk".equals(
                UpdateRules.safeApkFileName("YuRemote-v3.0.7.apk")));
        String safe = UpdateRules.safeApkFileName("../../Yu Remote.apk");
        check("safeApkFileName 去路径穿越", !safe.contains("/") && !safe.startsWith(".") && safe.endsWith(".apk"));
        check("safeApkFileName 空兜底", "YuRemote-update.apk".equals(UpdateRules.safeApkFileName("")));
        check("safeApkFileName 补 .apk", "abc.apk".equals(UpdateRules.safeApkFileName("abc")));

        // ---- 安装/更新匿名回执（payload / id）
        check("telemetry id 合法", UpdateRules.isTelemetryId("0123456789abcdef0123456789abcdef"));
        check("telemetry id 长度不符拒绝", !UpdateRules.isTelemetryId("abc"));
        check("telemetry id 非 hex 拒绝", !UpdateRules.isTelemetryId("0123456789abcdef0123456789abcdeg"));
        check("telemetry id 大写拒绝", !UpdateRules.isTelemetryId("0123456789ABCDEF0123456789ABCDEF"));
        String tid = UpdateRules.newTelemetryId();
        check("newTelemetryId 为 32 位小写 hex", UpdateRules.isTelemetryId(tid));
        check("newTelemetryId 两次不同", !tid.equals(UpdateRules.newTelemetryId()));
        JSONObject tp = new JSONObject(UpdateRules.buildTelemetryPayload("0123456789abcdef0123456789abcdef", 316, "3.0.16"));
        check("回执载荷 id", "0123456789abcdef0123456789abcdef".equals(tp.optString("id")));
        check("回执载荷 vc", tp.optInt("vc") == 316);
        check("回执载荷 vn", "3.0.16".equals(tp.optString("vn")));
        check("回执载荷只含 id/vc/vn 三个字段", tp.length() == 3);
        JSONObject tp2 = new JSONObject(UpdateRules.buildTelemetryPayload("0123456789abcdef0123456789abcdef", 1, "3.0.<x>16 "));
        check("回执载荷 vn 清洗非法字符", "3.0.x16".equals(tp2.optString("vn")));
        // ---- 每日首次启动自动检查：本地日期键与时区敏感 + 日期闸门
        java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        cal.clear();
        cal.set(2026, java.util.Calendar.DECEMBER, 24, 20, 0, 0); // 2026-12-24T20:00:00Z = 北京时间 2026-12-25 04:00
        long ts = cal.getTimeInMillis();
        check("localDateKey UTC = 2026-12-24", "2026-12-24".equals(UpdateRules.localDateKey(ts, java.util.TimeZone.getTimeZone("UTC"))));
        check("localDateKey Asia/Shanghai = 2026-12-25", "2026-12-25".equals(UpdateRules.localDateKey(ts, java.util.TimeZone.getTimeZone("Asia/Shanghai"))));
        check("localDateKey 纽约 = 2026-12-24", "2026-12-24".equals(UpdateRules.localDateKey(ts, java.util.TimeZone.getTimeZone("America/New_York"))));
        check("localDateKey null 时区回退默认且非空", !UpdateRules.localDateKey(ts, null).isEmpty());
        check("从未处理 → 需检查", UpdateRules.shouldRunDailyCheck("", "2026-12-25"));
        check("null 记录 → 需检查", UpdateRules.shouldRunDailyCheck(null, "2026-12-25"));
        check("昨天处理过 → 需检查", UpdateRules.shouldRunDailyCheck("2026-12-24", "2026-12-25"));
        check("今天已处理 → 跳过", !UpdateRules.shouldRunDailyCheck("2026-12-25", "2026-12-25"));
        check("今天已处理（带空白）→ 跳过", !UpdateRules.shouldRunDailyCheck(" 2026-12-25 ", "2026-12-25"));
        check("todayKey 空 / null → 不检查", !UpdateRules.shouldRunDailyCheck("2026-12-24", "") && !UpdateRules.shouldRunDailyCheck("2026-12-24", null));
        check("非法记录值 → 需检查", UpdateRules.shouldRunDailyCheck("garbage", "2026-12-25"));
        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
