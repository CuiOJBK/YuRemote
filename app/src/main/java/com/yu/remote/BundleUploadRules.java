package com.yu.remote;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 资产包上传（方案 A）的纯业务规则：文件校验、仓库 ID 校验、停机判断、目标文件名与提交信息等。
 * 不依赖 Android，便于在 JVM 下做回归测试（verify/src/com/yu/remote/BundleUploadRulesTest.java）。
 */
final class BundleUploadRules {

    /** 资产包大小上限：与 AssetBackup 的资产包上限一致（1 GiB + 2 MiB + 128 KiB）。 */
    static final long MAX_ASSET_BYTES = 1024L * 1024 * 1024 + 2L * 1024 * 1024 + 128L * 1024;

    /** 魔搭 LFS 强制阈值（与官方 SDK 的 UPLOAD_LFS_FORCE_THRESHOLD_BYTES 一致）：超过则走 LFS。 */
    static final long LFS_FORCE_THRESHOLD_BYTES = 64L * 1024;

    private BundleUploadRules() {
    }

    /** 本地文件校验：仅校验后缀 .assets、非空、不超过上限（文档 Q7 / 8.8）；通过返回 null。 */
    static String validateLocalFile(String fileName, long sizeBytes) {
        if (fileName == null || fileName.trim().isEmpty()) {
            return "文件名为空，无法上传";
        }
        String lower = fileName.toLowerCase(Locale.US);
        if (!lower.endsWith(".assets")) {
            return "仅支持上传 .assets 资产包文件";
        }
        if (sizeBytes <= 0) {
            return "资产包文件为空（0 字节），无法上传";
        }
        if (sizeBytes > MAX_ASSET_BYTES) {
            return "资产包超过最大限制（1 GiB + 2 MiB + 128 KiB），无法上传";
        }
        return null;
    }

    /**
     * 解析并校验魔搭仓库 ID（owner/repo）。返回拆分后的 [owner, repo]，不合法返回 null。
     * 仓库名不做预填与默认值；仅做格式校验（字母/数字/._-）。
     */
    static String[] parseRepoId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        int slash = value.indexOf('/');
        if (slash <= 0 || slash != value.lastIndexOf('/') || slash == value.length() - 1) {
            return null;
        }
        String owner = value.substring(0, slash);
        String name = value.substring(slash + 1);
        if (!isValidSegment(owner) || !isValidSegment(name)) {
            return null;
        }
        return new String[]{owner, name};
    }

    private static boolean isValidSegment(String seg) {
        if (seg == null || seg.isEmpty() || seg.length() > 100) {
            return false;
        }
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** 仓库内目标文件名（重命名场景）：非空、.assets 后缀、不能含路径分隔符或 ..。 */
    static String validateTargetFileName(String name) {
        if (name == null) {
            return "文件名不能为空";
        }
        String value = name.trim();
        if (value.isEmpty()) {
            return "文件名不能为空";
        }
        if (value.contains("/") || value.contains("\\") || value.contains("..")) {
            return "文件名不能包含路径分隔符或 ..";
        }
        if (!value.toLowerCase(Locale.US).endsWith(".assets")) {
            return "文件名必须以 .assets 结尾";
        }
        return null;
    }

    /**
     * 上传配置文件名判定：固定名 yu_asset_upload_config.json，或 MediaProvider 因同名冲突自动改名产生的
     * 「yu_asset_upload_config (n).json」副本（n 为正整数）。其它相似前缀文件不算。
     */
    static boolean isConfigFileName(String displayName) {
        if (displayName == null) {
            return false;
        }
        String exact = "yu_asset_upload_config.json";
        if (exact.equals(displayName)) {
            return true;
        }
        String prefix = "yu_asset_upload_config (";
        String suffix = ").json";
        if (!displayName.startsWith(prefix) || !displayName.endsWith(suffix)) {
            return false;
        }
        String mid = displayName.substring(prefix.length(), displayName.length() - suffix.length());
        if (mid.isEmpty() || mid.length() > 6) {
            return false;
        }
        for (int i = 0; i < mid.length(); i++) {
            char c = mid.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 设备是否正在运行（上传前必须停止，文档 8.4）：
     * 沿用 AssetBackup.ensureStopped 的 core.status 判断，同时兼容 state.running / state.status。
     */
    static boolean isDeviceRunning(JSONObject statePayload) {
        if (statePayload == null) {
            return false;
        }
        JSONObject runtime = statePayload.optJSONObject("state");
        if (runtime == null) {
            runtime = statePayload;
        }
        if (runtime.optBoolean("running", false)) {
            return true;
        }
        String status = runtime.optString("status", "");
        if (isRunningStatus(status)) {
            return true;
        }
        JSONObject core = runtime.optJSONObject("core");
        return core != null && isRunningStatus(core.optString("status", ""));
    }

    private static boolean isRunningStatus(String status) {
        return "running".equalsIgnoreCase(status) || "starting".equalsIgnoreCase(status);
    }

    /** 是否走 LFS：> 64 KiB 强制 LFS（.assets 不在官方 LFS 后缀表里，按大小判定）。 */
    static boolean useLfs(long sizeBytes) {
        return sizeBytes > LFS_FORCE_THRESHOLD_BYTES;
    }

    /** 提交信息：add: <原文件名>（直接上传到仓库根目录，不再携带设备码）。 */
    static String commitMessage(String fileName) {
        return "add: " + fileName;
    }

    /** 仓库内目标路径：仓库根目录下的 <原文件名>.assets（不再创建设备码目录）。 */
    static String targetPath(String fileName) {
        return fileName == null ? "" : fileName;
    }


    /** 上传配置数据（Q2：存 Download/YUv2资产包/，明文不加密，带「记住」开关）。 */
    static final class ConfigData {
        final String repoId;
        final String token;
        final boolean remember;

        ConfigData(String repoId, String token, boolean remember) {
            this.repoId = repoId == null ? "" : repoId;
            this.token = token == null ? "" : token;
            this.remember = remember;
        }
    }

    /** 配置序列化：字段 repo_id / access_token / remember；「记住」关闭时 access_token 写空串（不落盘）。 */
    static String encodeConfig(String repoId, String token, boolean remember) {
        try {
            JSONObject o = new JSONObject();
            o.put("repo_id", repoId == null ? "" : repoId);
            o.put("access_token", remember ? (token == null ? "" : token) : "");
            o.put("remember", remember);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 配置解析：空/非法内容返回默认配置（remember=true, 空值）。 */
    static ConfigData parseConfig(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return new ConfigData("", "", true);
        }
        try {
            JSONObject o = new JSONObject(jsonText);
            String repoId = o.optString("repo_id", "");
            String token = o.optString("access_token", "");
            boolean remember = o.optBoolean("remember", true);
            return new ConfigData(repoId, remember ? token : "", remember);
        } catch (Exception e) {
            return new ConfigData("", "", true);
        }
    }

    /**
     * 从任意 JSON 文本中提取上传配置（首次打开上传设置时扫描目录内 .json 用）：
     * 仓库 ID 兼容字段 repo_id / repoId / repo / repository，访问令牌兼容 access_token / accessToken / token；
     * 两者均为非空字符串且仓库 ID 符合 owner/repo 格式才算有效，否则返回 null（字段不完整 / 非法 JSON 等）。
     */
    static ConfigData extractConfigFromJson(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(jsonText.trim());
            String repo = firstNonEmptyString(o, "repo_id", "repoId", "repo", "repository");
            String token = firstNonEmptyString(o, "access_token", "accessToken", "token");
            if (repo == null || token == null) {
                return null;
            }
            repo = repo.trim();
            token = token.trim();
            if (repo.isEmpty() || token.isEmpty() || parseRepoId(repo) == null) {
                return null;
            }
            return new ConfigData(repo, token, true);
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstNonEmptyString(JSONObject o, String... keys) {
        for (String k : keys) {
            if (!o.has(k)) {
                continue;
            }
            Object v = o.opt(k);
            if (v instanceof String) {
                String s = ((String) v).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }

    /** 目标路径合法性：仓库根目录下的单个文件名（不含 /、\、..，且以 .assets 结尾）。 */
    static boolean isValidTargetPath(String path) {
        if (path == null || path.isEmpty() || path.trim().isEmpty()) {
            return false;
        }
        if (path.contains("/") || path.contains("\\") || path.contains("..")) {
            return false;
        }
        return path.toLowerCase(Locale.US).endsWith(".assets");
    }
}
