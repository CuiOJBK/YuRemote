package com.yu.remote;

import java.util.Locale;

/**
 * 模型仓库搜索纯规则（不依赖 Android，可 JVM 回归测试）：
 * 查询串规范化（去首尾空白 + 转小写）与「文件名称 / 文件夹名称包含查询串」的忽略大小写子串匹配。
 * 空查询不匹配任何条目（搜索框为空时页面保持目录浏览，不展示搜索结果）。
 */
final class StoreSearchRules {

    private StoreSearchRules() {
    }

    /** 规范化查询串：null → ""，去首尾空白并转小写。 */
    static String normalizeQuery(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.US);
    }

    /** 名称（文件 / 文件夹名）是否包含查询串（忽略大小写）；空查询或空名称返回 false。 */
    static boolean matchesName(String name, String rawQuery) {
        String q = normalizeQuery(rawQuery);
        if (q.isEmpty() || name == null) {
            return false;
        }
        return name.toLowerCase(Locale.US).contains(q);
    }

    /** 查询有效（规范化后非空）→ 进入搜索结果视图。 */
    static boolean isActiveQuery(String rawQuery) {
        return !normalizeQuery(rawQuery).isEmpty();
    }
}
