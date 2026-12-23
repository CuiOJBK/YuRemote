package com.yu.remote;

import java.util.Locale;

/**
 * 模型仓库「模型文件」判定纯规则（不依赖 Android，可 JVM 回归测试）：
 * 排除标签 txt / 说明 md / 元数据 json·yaml / 图片 / 文档 / 脚本，以及安装包与资产包类文件
 * （.apk / .assets / .yuai-assets / .zip —— 不能把仓库根里的 update.json、更新 APK、资产包当成模型
 * 列出并误走 /api/models/import）。其余文件（含未知格式）全部纳入列表，仅在「全部」中兜底展示。
 */
final class StoreFileRules {

    private static final String[] NON_MODEL = {
            ".txt", ".md", ".json", ".yaml", ".yml", ".csv", ".log",
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg", ".ico",
            ".pdf", ".py", ".sh", ".bat", ".html", ".htm", ".css", ".js",
            ".apk", ".assets", ".yuai-assets", ".zip"};

    private StoreFileRules() {
    }

    /** path 为仓库内路径（可带父目录），只按最后一段文件名与后缀判定。 */
    static boolean isModelFile(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String name = path;
        int slash = path.lastIndexOf('/');
        if (slash >= 0) {
            name = path.substring(slash + 1);
        }
        String lower = name.toLowerCase(Locale.US);
        if (lower.isEmpty() || lower.startsWith(".")) {
            return false; // 隐藏文件 / .gitattributes
        }
        for (String ext : NON_MODEL) {
            if (lower.endsWith(ext)) {
                return false;
            }
        }
        return true;
    }
}
