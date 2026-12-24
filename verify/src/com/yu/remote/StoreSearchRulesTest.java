package com.yu.remote;

/**
 * 回归测试：模型仓库搜索纯规则（StoreSearchRules）。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out \
 *       app/src/main/java/com/yu/remote/StoreSearchRules.java \
 *       verify/src/com/yu/remote/StoreSearchRulesTest.java
 *   java -cp build/verify-out com.yu.remote.StoreSearchRulesTest
 */
public class StoreSearchRulesTest {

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

    public static void main(String[] args) {
        // ---- normalizeQuery
        check("normalizeQuery 去空白转小写", "cf".equals(StoreSearchRules.normalizeQuery("  CF ")));
        check("normalizeQuery null → 空串", "".equals(StoreSearchRules.normalizeQuery(null)));
        check("normalizeQuery 全空白 → 空串", "".equals(StoreSearchRules.normalizeQuery("   ")));

        // ---- matchesName：文件 / 文件夹名称子串匹配（忽略大小写）
        check("文件夹名完全匹配", StoreSearchRules.matchesName("三角洲行动", "三角洲行动"));
        check("文件夹名子串匹配", StoreSearchRules.matchesName("三角洲行动", "行动"));
        check("文件名子串匹配", StoreSearchRules.matchesName("dawan1202.rknn", "dawan"));
        check("大小写不敏感（文件）", StoreSearchRules.matchesName("Dawan1202.RKNN", "DAWAN"));
        check("大小写不敏感（查询大写）", StoreSearchRules.matchesName("cfv26s-256x.rknn", "CFV26"));
        check("查询带首尾空格仍匹配", StoreSearchRules.matchesName("dawan1202.rknn", "  rknn  "));
        check("中文子串匹配文件名", StoreSearchRules.matchesName("单板大碗rk3588.rknn", "大碗"));
        check("不完全匹配不命中", !StoreSearchRules.matchesName("dawan1202.rknn", "dawan1203"));
        check("空查询不匹配", !StoreSearchRules.matchesName("dawan1202.rknn", ""));
        check("空白查询不匹配", !StoreSearchRules.matchesName("dawan1202.rknn", "   "));
        check("null 查询不匹配", !StoreSearchRules.matchesName("dawan1202.rknn", null));
        check("null 名称不匹配", !StoreSearchRules.matchesName(null, "a"));

        // ---- isActiveQuery
        check("有效查询", StoreSearchRules.isActiveQuery("abc"));
        check("带空白有效查询", StoreSearchRules.isActiveQuery(" a "));
        check("空查询无效", !StoreSearchRules.isActiveQuery(""));
        check("空白查询无效", !StoreSearchRules.isActiveQuery("   "));
        check("null 查询无效", !StoreSearchRules.isActiveQuery(null));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
