package com.yu.remote;

import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * 资产包下载（从魔搭仓库下载 .assets 到本地）的纯规则：
 * 资产包识别、下载直链构造、重定向解析、鉴权主机判断、建议文件名与保存位置描述。
 * 不依赖 Android，便于 JVM 回归测试（verify/src/com/yu/remote/BundleDownloadRulesTest.java）。
 */
final class BundleDownloadRules {

    static final String REVISION = "master";
    static final String ASSET_SUFFIX = ".assets";

    private BundleDownloadRules() {
    }

    /** 是否为可下载的资产包文件：.assets 后缀且不是目录（不以 / 结尾）。 */
    static boolean isAssetFile(String repoPath) {
        if (repoPath == null) {
            return false;
        }
        String p = repoPath.trim();
        if (p.isEmpty() || p.endsWith("/")) {
            return false;
        }
        return p.toLowerCase(Locale.US).endsWith(ASSET_SUFFIX);
    }

    /** 仓库路径 → 文件名（只取最后一段，不拼接父目录）。 */
    static String baseName(String repoPath) {
        if (repoPath == null) {
            return "";
        }
        int slash = repoPath.lastIndexOf('/');
        return slash >= 0 ? repoPath.substring(slash + 1) : repoPath;
    }

    /** 建议的本地保存文件名：取 basename，替换文件系统非法字符，空则兜底 bundle.assets。 */
    static String suggestLocalFileName(String repoPath) {
        String raw = baseName(repoPath).trim();
        if (raw.isEmpty()) {
            return "bundle.assets";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || "/\\:*?\"<>|".indexOf(c) >= 0) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String name = sb.toString().trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return "bundle.assets";
        }
        return name;
    }

    /** 仓库内路径 → 下载直链（每段 URL 编码，中文/空格/括号等安全）。 */
    static String downloadUrl(String repoId, String repoPath) {
        String repo = repoId == null ? "" : repoId.trim();
        return "https://modelscope.cn/models/" + encodePath(repo)
                + "/resolve/" + REVISION + "/" + encodePath(repoPath == null ? "" : repoPath);
    }

    /** 解析重定向 Location：绝对地址原样返回；协议相对、站内绝对路径、相对路径按当前 URL 解析。 */
    static String resolveRedirect(String baseUrl, String location) {
        if (location == null) {
            return baseUrl;
        }
        String loc = location.trim();
        if (loc.isEmpty()) {
            return baseUrl;
        }
        String lower = loc.toLowerCase(Locale.US);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return loc;
        }
        try {
            URL base = new URL(baseUrl);
            return new URL(base, loc).toString();
        } catch (Exception e) {
            return loc;
        }
    }

    /** 是否把魔搭令牌发给该主机：仅 modelscope.cn / modelscope.com 及其子域（CDN 等其它域名不携带）。 */
    static boolean shouldSendAuth(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.US);
        return h.equals("modelscope.cn") || h.endsWith(".modelscope.cn")
                || h.equals("modelscope.com") || h.endsWith(".modelscope.com");
    }

    /** 下载跳转目标是否仍为 HTTPS（拒绝降级到明文 HTTP）。 */
    static boolean isHttpsUrl(String url) {
        return url != null && url.toLowerCase(Locale.US).startsWith("https://");
    }

    /**
     * 保存位置（系统「另存为」返回的文档 URI）→ 可读路径描述。
     * 例：content://.../document/primary%3ADownload%2Fx.assets → /storage/emulated/0/Download/x.assets；
     * 无法识别时返回 fallback（通常是文件名）。
     */
    static String displayPathFromUri(String uriString, String fallbackName) {
        try {
            if (uriString != null && uriString.contains("/document/")) {
                String seg = uriString.substring(uriString.lastIndexOf('/') + 1);
                String decoded = URLDecoder.decode(seg, "UTF-8");
                if (decoded.startsWith("raw:")) {
                    String raw = decoded.substring(4);
                    if (!raw.isEmpty()) {
                        return raw;
                    }
                }
                int colon = decoded.indexOf(':');
                if (colon > 0) {
                    String volume = decoded.substring(0, colon);
                    String rel = decoded.substring(colon + 1);
                    if (rel.startsWith("/")) {
                        return rel;
                    }
                    if ("primary".equals(volume)) {
                        return "/storage/emulated/0/" + rel;
                    }
                    return "/storage/" + volume + "/" + rel;
                }
            }
        } catch (Exception ignored) {
            // 解析失败按 fallback 处理
        }
        return fallbackName == null ? "" : fallbackName;
    }

    private static String encodePath(String path) {
        String[] segments = path.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(encodeSegment(segments[i]));
        }
        return sb.toString();
    }

    private static String encodeSegment(String segment) {
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return segment;
        }
    }
}
