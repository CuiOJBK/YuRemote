package com.yu.remote;

/**
 * 回归测试：资产包下载（从魔搭仓库下载 .assets 到本地）纯规则——
 * 资产包识别、下载直链、重定向解析、鉴权主机判断、建议文件名、保存位置描述。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/BundleDownloadRules.java \
 *       verify/src/com/yu/remote/BundleDownloadRulesTest.java
 *   java -cp "build/verify-out;verify/json.jar" com.yu.remote.BundleDownloadRulesTest
 */
public class BundleDownloadRulesTest {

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
        // ---- 资产包识别
        check("目录前缀 .assets 文件识别", BundleDownloadRules.isAssetFile(
                "AIMK1_J2tiy6TNKLdyZg9ZBVqOohrBLPxE-TjwShoim09ULXA/资产包-20261223-033000.assets"));
        check("大写后缀 .ASSETS 识别", BundleDownloadRules.isAssetFile("a/b.ASSETS"));
        check("根目录 .assets 识别", BundleDownloadRules.isAssetFile("x.assets"));
        check("目录条目（/ 结尾）不识别", !BundleDownloadRules.isAssetFile("dir/"));
        check("非 .assets 文件不识别", !BundleDownloadRules.isAssetFile("README.md"));
        check("空路径不识别", !BundleDownloadRules.isAssetFile(""));
        check("null 不识别", !BundleDownloadRules.isAssetFile(null));

        // ---- 文件名
        check("basename 只取最后一段", "资产包-x.assets".equals(
                BundleDownloadRules.baseName("AIMK1/资产包-x.assets")));
        check("basename 无目录", "x.assets".equals(BundleDownloadRules.baseName("x.assets")));
        check("basename null 为空串", "".equals(BundleDownloadRules.baseName(null)));
        check("建议文件名 = basename", "资产包-x.assets".equals(
                BundleDownloadRules.suggestLocalFileName("AIMK1/资产包-x.assets")));
        check("建议文件名替换非法字符", "a_b_c_.assets".equals(
                BundleDownloadRules.suggestLocalFileName("dev/a:b*c?.assets")));
        check("建议文件名兜底", "bundle.assets".equals(BundleDownloadRules.suggestLocalFileName("")));

        // ---- 下载直链
        String url = BundleDownloadRules.downloadUrl("C995411602/yu_asset_upload_test_tmp",
                "AIMK1/资产包-20261223-033000.assets");
        check("下载直链前缀", url.startsWith(
                "https://modelscope.cn/models/C995411602/yu_asset_upload_test_tmp/resolve/master/AIMK1/"));
        check("下载直链中文 URL 编码", url.endsWith("/%E8%B5%84%E4%BA%A7%E5%8C%85-20261223-033000.assets"));
        String url2 = BundleDownloadRules.downloadUrl("owner/repo", "a b/c (1).assets");
        check("下载直链空格与括号编码", "https://modelscope.cn/models/owner/repo/resolve/master/a%20b/c%20%281%29.assets"
                .equals(url2));

        // ---- 重定向解析
        String base = "https://modelscope.cn/models/owner/repo/resolve/master/a.assets";
        check("绝对地址原样", BundleDownloadRules.resolveRedirect(base, "https://cdn.modelscope.cn/x?y=1")
                .equals("https://cdn.modelscope.cn/x?y=1"));
        check("协议相对地址", BundleDownloadRules.resolveRedirect(base, "//cdn.modelscope.cn/x")
                .equals("https://cdn.modelscope.cn/x"));
        check("站内绝对路径", BundleDownloadRules.resolveRedirect(base, "/api/v1/x")
                .equals("https://modelscope.cn/api/v1/x"));
        check("相对路径", BundleDownloadRules.resolveRedirect(base, "next.assets")
                .equals("https://modelscope.cn/models/owner/repo/resolve/master/next.assets"));
        check("空 Location 保持原地址", BundleDownloadRules.resolveRedirect(base, "")
                .equals(base));

        // ---- 鉴权主机判断（令牌只发给魔搭域名）
        check("主域携带令牌", BundleDownloadRules.shouldSendAuth("modelscope.cn"));
        check("子域携带令牌", BundleDownloadRules.shouldSendAuth("lfs.modelscope.cn"));
        check("modelscope.com 携带令牌", BundleDownloadRules.shouldSendAuth("www.modelscope.com"));
        check("仿冒后缀不携带令牌", !BundleDownloadRules.shouldSendAuth("evilmodelscope.cn"));
        check("他人子域不携带令牌", !BundleDownloadRules.shouldSendAuth("modelscope.cn.evil.com"));
        check("CDN 域名不携带令牌", !BundleDownloadRules.shouldSendAuth("lfs.oss-cn-hangzhou.aliyuncs.com"));
        check("null 主机不携带令牌", !BundleDownloadRules.shouldSendAuth(null));

        // ---- HTTPS 限制
        check("https 允许", BundleDownloadRules.isHttpsUrl("https://modelscope.cn/x"));
        check("http 拒绝", !BundleDownloadRules.isHttpsUrl("http://modelscope.cn/x"));
        check("null 拒绝", !BundleDownloadRules.isHttpsUrl(null));

        // ---- 保存位置描述
        check("外部存储 URI → 可读路径", "/storage/emulated/0/Download/资产包-x.assets".equals(
                BundleDownloadRules.displayPathFromUri(
                        "content://com.android.externalstorage.documents/document/primary%3ADownload%2F%E8%B5%84%E4%BA%A7%E5%8C%85-x.assets",
                        "fallback.assets")));
        check("raw: 路径", "/storage/emulated/0/Download/x.assets".equals(
                BundleDownloadRules.displayPathFromUri(
                        "content://com.android.externalstorage.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fx.assets",
                        "x.assets")));
        check("SD 卡卷路径", "/storage/1234-5678/a.assets".equals(
                BundleDownloadRules.displayPathFromUri(
                        "content://com.android.externalstorage.documents/document/1234-5678%3Aa.assets",
                        "a.assets")));
        check("未知 URI 回退文件名", "a.assets".equals(
                BundleDownloadRules.displayPathFromUri("content://media/msf:123", "a.assets")));
        check("null URI 回退文件名", "a.assets".equals(
                BundleDownloadRules.displayPathFromUri(null, "a.assets")));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
