package com.yu.remote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * APP 自动更新：update.json 版本清单的纯规则（不依赖 Android，便于 JVM 回归测试）：
 * 清单地址构造与主机白名单、清单解析与校验、版本比较、最低支持版本判断、大小格式化。
 *
 * 清单由 scripts/release.sh 生成并随 Release 提交到仓库根 update.json（schema=1）。
 */
final class UpdateRules {

    static final int SCHEMA = 1;
    static final String REPO = "CuiOJBK/YuRemote";
    static final String BRANCH = "main";

    /** 主源：raw.githubusercontent（带时间戳绕过 CDN 缓存）。 */
    static final String RAW_PRIMARY = "https://raw.githubusercontent.com/" + REPO + "/" + BRANCH + "/update.json";
    /** 镜像：jsDelivr 加速仓库文件。 */
    static final String JSDELIVR_MIRROR = "https://cdn.jsdelivr.net/gh/" + REPO + "@" + BRANCH + "/update.json";
    /** 国内镜像仓库：魔搭（真机实测国内网络 raw/jsDelivr/GitHub 均被连接重置，仅魔搭可达，故放首位）。 */
    static final String MS_REPO = "C995411602/YuRemote-update";
    static final String MODELSCOPE_MIRROR = "https://modelscope.cn/models/" + MS_REPO + "/resolve/master/update.json";

    /** 允许拉取清单的主机（只认 HTTPS + 白名单，拒绝任意源）。 */
    static final Set<String> MANIFEST_HOSTS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "modelscope.cn", "raw.githubusercontent.com", "cdn.jsdelivr.net")));

    /** 允许出现在清单里的 APK 下载主机（当前 GitHub，预留 jsDelivr / 魔搭镜像）。 */
    static final Set<String> APK_HOSTS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com",
            "cdn.jsdelivr.net", "modelscope.cn", "www.modelscope.cn", "cdn-lfs-cn-1.modelscope.cn")));

    private UpdateRules() {
    }

    /** 解析后的 update.json（字段含义与 scripts/release.sh 生成的一致）。 */
    static final class Manifest {
        int versionCode;
        String versionName;
        String tag;
        int minSupportedVersionCode;
        boolean mandatory;
        String publishedAt;
        List<String> changelog = new ArrayList<String>();
        String apkName;
        long apkSize;
        String apkSha256;
        List<String> apkUrls = new ArrayList<String>();
        String sourceHost = "";
    }

    /** 按优先级排列的清单地址：魔搭国内镜像 → GitHub raw（带 cacheBuster）→ jsDelivr。 */
    static List<String> manifestUrls(long cacheBuster) {
        List<String> urls = new ArrayList<String>(3);
        urls.add(MODELSCOPE_MIRROR);
        urls.add(RAW_PRIMARY + "?ts=" + cacheBuster);
        urls.add(JSDELIVR_MIRROR);
        return urls;
    }

    /** 魔搭镜像仓库里的 APK 地址（release.sh 写进 update.json 的 apk.urls[0]）。 */
    static String modelscopeApkUrl(String apkFileName) {
        return "https://modelscope.cn/models/" + MS_REPO + "/resolve/master/apk/" + apkFileName;
    }

    static boolean isAllowedManifestUrl(String url) {
        return isAllowedHttpsUrl(url, MANIFEST_HOSTS);
    }

    static boolean isAllowedApkUrl(String url) {
        return isAllowedHttpsUrl(url, APK_HOSTS);
    }

    private static boolean isAllowedHttpsUrl(String url, Set<String> hosts) {
        if (url == null) {
            return false;
        }
        String u = url.trim();
        if (u.isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(u);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            return host != null && hosts.contains(host.toLowerCase(Locale.US));
        } catch (Exception e) {
            return false;
        }
    }

    /** 清单 JSON → Manifest；任何字段不合法都抛 IllegalArgumentException（文案可直接展示给用户）。 */
    static Manifest parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("清单内容为空");
        }
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            throw new IllegalArgumentException("清单不是合法 JSON");
        }
        Manifest m = new Manifest();
        int schema = root.optInt("schema", -1);
        if (schema != SCHEMA) {
            throw new IllegalArgumentException("清单 schema 不支持：" + schema);
        }
        m.versionCode = root.optInt("versionCode", 0);
        if (m.versionCode <= 0) {
            throw new IllegalArgumentException("清单缺少有效 versionCode");
        }
        m.versionName = root.optString("versionName", "").trim();
        if (m.versionName.isEmpty()) {
            throw new IllegalArgumentException("清单缺少 versionName");
        }
        m.tag = root.optString("tag", "v" + m.versionName).trim();
        m.minSupportedVersionCode = root.optInt("minSupportedVersionCode", 0);
        if (m.minSupportedVersionCode < 0) {
            m.minSupportedVersionCode = 0;
        }
        m.mandatory = root.optBoolean("mandatory", false);
        m.publishedAt = root.optString("publishedAt", "").trim();

        JSONArray changes = root.optJSONArray("changelog");
        if (changes != null) {
            for (int i = 0; i < changes.length(); i++) {
                String c = changes.optString(i, "").trim();
                if (!c.isEmpty()) {
                    m.changelog.add(c);
                }
            }
        }

        JSONObject apk = root.optJSONObject("apk");
        if (apk == null) {
            throw new IllegalArgumentException("清单缺少 apk 字段");
        }
        m.apkName = apk.optString("name", "").trim();
        if (m.apkName.isEmpty()) {
            m.apkName = "YUv2Hub-v" + m.versionName + ".apk";
        }
        m.apkSize = apk.optLong("size", 0L);
        if (m.apkSize <= 0) {
            throw new IllegalArgumentException("清单 apk.size 无效");
        }
        m.apkSha256 = apk.optString("sha256", "").trim().toLowerCase(Locale.US);
        if (!isValidSha256(m.apkSha256)) {
            throw new IllegalArgumentException("清单 apk.sha256 无效");
        }
        JSONArray urls = apk.optJSONArray("urls");
        if (urls != null) {
            for (int i = 0; i < urls.length(); i++) {
                String u = urls.optString(i, "").trim();
                if (u.isEmpty()) {
                    continue;
                }
                if (!isAllowedApkUrl(u)) {
                    throw new IllegalArgumentException("清单包含不允许的下载地址：" + u);
                }
                m.apkUrls.add(u);
            }
        }
        if (m.apkUrls.isEmpty()) {
            throw new IllegalArgumentException("清单没有可用的 APK 下载地址");
        }
        return m;
    }

    /** 64 位小写十六进制 SHA-256。 */
    static boolean isValidSha256(String s) {
        if (s == null || s.length() != 64) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** 清单声明的 versionCode 比当前安装的大 → 有新版本。 */
    static boolean isUpdateAvailable(Manifest m, int currentVersionCode) {
        return m != null && m.versionCode > currentVersionCode;
    }

    /** 当前版本低于清单的最低支持版本 → 应强制更新。 */
    static boolean isBelowMinSupported(Manifest m, int currentVersionCode) {
        return m != null && m.minSupportedVersionCode > 0 && currentVersionCode < m.minSupportedVersionCode;
    }

    /** 从 URL 取主机名（用于界面展示数据源），失败返回空串。 */
    static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        try {
            String host = new URI(url.trim()).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** 153600000 → "146.5 MB"；不足 1 MB 用 KB。 */
    static String formatSize(long bytes) {
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ---- 下载/续传/校验的纯规则（UpdateDownloader 使用，JVM 可测）----

    /** Range 请求头：从 offset 字节起续传。 */
    static String rangeHeader(long offset) {
        return "bytes=" + offset + "-";
    }

    /** 解析 206 响应的 Content-Range 起始字节（如 "bytes 100-999/1000" → 100）；不合法返回 -1。 */
    static long contentRangeStart(String contentRange) {
        if (contentRange == null) {
            return -1L;
        }
        String s = contentRange.trim().toLowerCase(Locale.US);
        if (!s.startsWith("bytes ")) {
            return -1L;
        }
        String rest = s.substring(6).trim();
        int dash = rest.indexOf('-');
        if (dash <= 0) {
            return -1L;
        }
        try {
            return Long.parseLong(rest.substring(0, dash).trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /** 把 Location（相对或绝对）基于当前 URL 解析为绝对 URL。 */
    static String resolveUrl(String base, String location) {
        String loc = location == null ? "" : location.trim();
        if (loc.isEmpty()) {
            return "";
        }
        try {
            return new URL(new URL(base), loc).toString();
        } catch (Exception e) {
            return loc;
        }
    }

    /** 期望 SHA-256 与实际值比较（忽略大小写；任一为空视为不等）。 */
    static boolean digestEquals(String expected, String actual) {
        return expected != null && actual != null && expected.trim().equalsIgnoreCase(actual.trim());
    }

    // ------------------------------------------------------------ 每日首次启动自动检查（本地日期）

    /** 设备本地日期键（yyyy-MM-dd，按给定时区；tz 为 null 用系统默认时区）。 */
    static String localDateKey(long epochMillis, java.util.TimeZone tz) {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(tz == null ? java.util.TimeZone.getDefault() : tz);
        return fmt.format(new java.util.Date(epochMillis));
    }

    /**
     * 「每天首次打开自动检查更新」的日期闸门：上次已处理日期（当天已检查无更新，或当天已展示过更新提示）
     * 与今天相同 → 跳过（返回 false）；从未处理 / 跨天 / 非法值 → 应执行（返回 true）。todayKey 为空 → false。
     */
    static boolean shouldRunDailyCheck(String lastHandledDateKey, String todayKey) {
        if (todayKey == null || todayKey.trim().isEmpty()) {
            return false;
        }
        return lastHandledDateKey == null || !todayKey.trim().equals(lastHandledDateKey.trim());
    }

    // ------------------------------------------------------------ 安装/更新匿名回执（最小统计，见 telemetry-worker/）

    /**
     * 匿名回执地址（Cloudflare Worker，自定义域 telemetry.cjy007.de5.net；workers.dev 域名在部分网络被阻断，故用自有域名）。
     * 协议实现见仓库 telemetry-worker/；空串 = 不上报。
     */
    static final String TELEMETRY_URL = "https://telemetry.cjy007.de5.net/hit";

    /** 安装 ID 合法性：32 位小写十六进制（随机 UUID 去掉横线，非硬件标识、非账号）。 */
    static boolean isTelemetryId(String id) {
        if (id == null || id.length() != 32) {
            return false;
        }
        for (int i = 0; i < 32; i++) {
            char c = id.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** 生成新的随机安装 ID（32 位小写十六进制）。 */
    static String newTelemetryId() {
        return java.util.UUID.randomUUID().toString().replace("-", "").toLowerCase(Locale.US);
    }

    /** 回执载荷：{"id":"<32hex>","vc":316,"vn":"3.0.16"}；版本名只保留安全字符、最长 24。 */
    static String buildTelemetryPayload(String id, int versionCode, String versionName) {
        String vn = versionName == null ? "" : versionName;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < vn.length() && sb.length() < 24; i++) {
            char c = vn.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-' || c == '+';
            if (ok) {
                sb.append(c);
            }
        }
        try {
            JSONObject o = new JSONObject();
            o.put("id", id == null ? "" : id);
            o.put("vc", versionCode);
            o.put("vn", sb.toString());
            return o.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** 下载文件名消毒：只保留字母数字与 . _ -，去路径穿越/开头点，兜底 YuRemote-update.apk。 */
    static String safeApkFileName(String name) {
        String raw = name == null ? "" : name.trim();
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        String s = sb.toString();
        int start = 0;
        while (start < s.length() && s.charAt(start) == '.') {
            start++;
        }
        s = s.substring(start);
        if (s.isEmpty()) {
            return "YuRemote-update.apk";
        }
        if (!s.toLowerCase(Locale.US).endsWith(".apk")) {
            s = s + ".apk";
        }
        return s;
    }
}
