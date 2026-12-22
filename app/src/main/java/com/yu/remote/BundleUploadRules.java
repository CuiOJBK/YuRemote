package com.yu.remote;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 资产包上传（方案 A）的纯业务规则：文件校验、仓库 ID / 设备码校验、停机判断、提交信息等。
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
     * 设备码校验（文档 5.1 / 8.3）：为空、含 /、\、.. 或首尾空白 → 判为异常。
     * 通过返回 null。
     */
    static String validateDeviceCode(String code) {
        if (code == null || code.isEmpty() || code.trim().isEmpty()) {
            return "设备码为空，无法上传";
        }
        if (!code.equals(code.trim())) {
            return "设备码包含首尾空白字符，无法上传";
        }
        if (code.contains("/") || code.contains("\\") || code.contains("..")) {
            return "设备码包含非法字符，无法上传";
        }
        return null;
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

    /** 提交信息（文档 Q6 拟定）：add: <原文件名> [<设备码>]。 */
    static String commitMessage(String fileName, String deviceCode) {
        return "add: " + fileName + " [" + deviceCode + "]";
    }

    /** 仓库内目标路径：<设备码>/<原文件名>.assets（目录名 = 实时设备码）。 */
    static String targetPath(String deviceCode, String fileName) {
        return deviceCode + "/" + fileName;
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

    /** 路径合法性：只允许 <设备码>/<文件名> 两段，不允许空段或 ..。 */
    static boolean isValidTargetPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        int slash = path.indexOf('/');
        if (slash <= 0 || slash != path.lastIndexOf('/') || slash == path.length() - 1) {
            return false;
        }
        return !path.contains("..") && !path.contains("\\");
    }
}
