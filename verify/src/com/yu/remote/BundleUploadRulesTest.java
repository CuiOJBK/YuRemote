package com.yu.remote;

import org.json.JSONObject;

/**
 * 回归测试：资产包上传（方案 A）纯规则——文件校验、仓库 ID、设备码、停机判断、LFS 选择、
 * 提交信息、配置编解码（remember 关闭不写 token）。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/BundleUploadRules.java verify/src/com/yu/remote/BundleUploadRulesTest.java
 *   java -cp "build/verify-out;verify/json.jar" com.yu.remote.BundleUploadRulesTest
 */
public class BundleUploadRulesTest {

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

    public static void main(String[] args) throws Exception {
        // ---- 本地文件校验（8.8 / Q7）
        check("正常 .assets 通过", BundleUploadRules.validateLocalFile("资产包-20261223-012437.assets", 100) == null);
        check("非 .assets 拦截", BundleUploadRules.validateLocalFile("model.onnx", 100) != null);
        check("空文件名拦截", BundleUploadRules.validateLocalFile("", 100) != null);
        check("0 字节拦截", BundleUploadRules.validateLocalFile("a.assets", 0) != null);
        check("等于上限通过", BundleUploadRules.validateLocalFile("a.assets", BundleUploadRules.MAX_ASSET_BYTES) == null);
        check("超过上限拦截", BundleUploadRules.validateLocalFile("a.assets", BundleUploadRules.MAX_ASSET_BYTES + 1) != null);

        // ---- 仓库 ID 解析（不预填、格式校验）
        String[] p = BundleUploadRules.parseRepoId("C995411602/yu_asset_bundles");
        check("合法 repo_id 解析", p != null && "C995411602".equals(p[0]) && "yu_asset_bundles".equals(p[1]));
        check("缺斜杠拒绝", BundleUploadRules.parseRepoId("yu_asset_bundles") == null);
        check("多斜杠拒绝", BundleUploadRules.parseRepoId("a/b/c") == null);
        check("空 owner 拒绝", BundleUploadRules.parseRepoId("/repo") == null);
        check("空 repo 拒绝", BundleUploadRules.parseRepoId("owner/") == null);
        check("非法字符拒绝", BundleUploadRules.parseRepoId("owner/bad name") == null);
        check("首尾空格容忍", BundleUploadRules.parseRepoId(" owner/repo ")[0].equals("owner"));

        // ---- 设备码校验（5.1 / 8.3）
        String dev = "AIMK1_J2tiy6TNKLdyZg9ZBVqOohrBLPxE-TjwShoim09ULXA";
        check("真实格式设备码通过", BundleUploadRules.validateDeviceCode(dev) == null);
        check("空设备码拒绝", BundleUploadRules.validateDeviceCode("") != null);
        check("null 设备码拒绝", BundleUploadRules.validateDeviceCode(null) != null);
        check("含 / 拒绝", BundleUploadRules.validateDeviceCode("a/b") != null);
        check("含 \\ 拒绝", BundleUploadRules.validateDeviceCode("a\\b") != null);
        check("含 .. 拒绝", BundleUploadRules.validateDeviceCode("a..b") != null);
        check("首尾空白拒绝", BundleUploadRules.validateDeviceCode(" abc ") != null);

        // ---- 停机判断（8.4）
        JSONObject stopped = new JSONObject("{\"state\":{\"running\":false,\"status\":\"stopped\",\"core\":{\"status\":\"ready\"}}}");
        check("stopped 不算运行", !BundleUploadRules.isDeviceRunning(stopped));
        JSONObject running1 = new JSONObject("{\"state\":{\"running\":true,\"status\":\"running\",\"core\":{\"status\":\"ready\"}}}");
        check("running=true 判运行", BundleUploadRules.isDeviceRunning(running1));
        JSONObject running2 = new JSONObject("{\"state\":{\"running\":false,\"status\":\"running\"}}");
        check("status=running 判运行", BundleUploadRules.isDeviceRunning(running2));
        JSONObject running3 = new JSONObject("{\"state\":{\"core\":{\"status\":\"starting\"}}}");
        check("core.status=starting 判运行", BundleUploadRules.isDeviceRunning(running3));
        JSONObject running4 = new JSONObject("{\"state\":{\"core\":{\"status\":\"running\"}}}");
        check("core.status=running 判运行", BundleUploadRules.isDeviceRunning(running4));

        // ---- LFS 判定 / 路径 / 提交信息
        check("64 KiB 以内用 inline", !BundleUploadRules.useLfs(64 * 1024));
        check("超过 64 KiB 走 LFS", BundleUploadRules.useLfs(64 * 1024 + 1));
        check("目标路径 = 设备码/文件名", "AIMC/x.assets".equals(BundleUploadRules.targetPath("AIMC", "x.assets")));
        check("合法目标路径", BundleUploadRules.isValidTargetPath("AIMK1_a/b.assets"));
        check("目标路径不允许越级", !BundleUploadRules.isValidTargetPath("AIMK1/../a.assets"));
        check("提交信息格式", "add: x.assets [AIMC]".equals(BundleUploadRules.commitMessage("x.assets", "AIMC")));

        // ---- 重命名文件名校验
        check("重命名合法 .assets", BundleUploadRules.validateTargetFileName("new-name.assets") == null);
        check("重命名非 .assets 拒绝", BundleUploadRules.validateTargetFileName("new-name.onnx") != null);
        check("重命名含 / 拒绝", BundleUploadRules.validateTargetFileName("a/b.assets") != null);
        check("重命名含 .. 拒绝", BundleUploadRules.validateTargetFileName("../a.assets") != null);
        check("重命名空拒绝", BundleUploadRules.validateTargetFileName("  ") != null);

        // ---- 配置编解码（Q2：remember=false 时 token 不落盘）
        String enc = BundleUploadRules.encodeConfig("owner/repo", "ms-secret-xyz", true);
        BundleUploadRules.ConfigData d = BundleUploadRules.parseConfig(enc);
        check("配置回读 repo_id", "owner/repo".equals(d.repoId));
        check("remember=true 保存 token", "ms-secret-xyz".equals(d.token) && d.remember);
        String encNo = BundleUploadRules.encodeConfig("owner/repo", "ms-secret-xyz", false);
        check("remember=false 序列化不含 token", !encNo.contains("ms-secret-xyz"));
        BundleUploadRules.ConfigData dNo = BundleUploadRules.parseConfig(encNo);
        check("remember=false 回读无 token", "".equals(dNo.token) && !dNo.remember);
        BundleUploadRules.ConfigData bad = BundleUploadRules.parseConfig("not json");
        check("非法配置回退默认", "".equals(bad.repoId) && bad.remember);

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
