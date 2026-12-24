package com.yu.remote;

import org.json.JSONObject;

/**
 * 回归测试：资产包上传（方案 A）纯规则——文件校验、仓库 ID、停机判断、LFS 选择、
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

        // ---- LFS 判定 / 路径 / 提交信息（直接上传到仓库根目录，不再使用设备码目录）
        check("64 KiB 以内用 inline", !BundleUploadRules.useLfs(64 * 1024));
        check("超过 64 KiB 走 LFS", BundleUploadRules.useLfs(64 * 1024 + 1));
        check("目标路径 = 原文件名", "x.assets".equals(BundleUploadRules.targetPath("x.assets")));
        check("目标路径中文文件名", "资产包-20261223-033000.assets".equals(BundleUploadRules.targetPath("资产包-20261223-033000.assets")));
        check("目标路径非法输入返回空串", "".equals(BundleUploadRules.targetPath(null)));
        check("合法目标路径", BundleUploadRules.isValidTargetPath("x.assets"));
        check("合法目标路径（大写后缀）", BundleUploadRules.isValidTargetPath("x.ASSETS"));
        check("目标路径不允许子目录", !BundleUploadRules.isValidTargetPath("AIMK1_a/b.assets"));
        check("目标路径不允许越级", !BundleUploadRules.isValidTargetPath("../a.assets"));
        check("目标路径不允许反斜杠", !BundleUploadRules.isValidTargetPath("a\\b.assets"));
        check("目标路径必须 .assets", !BundleUploadRules.isValidTargetPath("a.onnx"));
        check("目标路径空拒绝", !BundleUploadRules.isValidTargetPath(""));
        check("提交信息格式", "add: x.assets".equals(BundleUploadRules.commitMessage("x.assets")));

        // ---- 重命名文件名校验
        check("重命名合法 .assets", BundleUploadRules.validateTargetFileName("new-name.assets") == null);
        check("重命名非 .assets 拒绝", BundleUploadRules.validateTargetFileName("new-name.onnx") != null);
        check("重命名含 / 拒绝", BundleUploadRules.validateTargetFileName("a/b.assets") != null);
        check("重命名含 .. 拒绝", BundleUploadRules.validateTargetFileName("../a.assets") != null);
        check("重命名空拒绝", BundleUploadRules.validateTargetFileName("  ") != null);

        // ---- 从任意 .json 提取上传配置（首次打开自动导入用）
        BundleUploadRules.ConfigData c1 = BundleUploadRules.extractConfigFromJson(
                "{\"repo_id\":\"C995411602/yu_asset_bundles\",\"access_token\":\"ms-abc\",\"remember\":true}");
        check("标准格式提取 repo", c1 != null && "C995411602/yu_asset_bundles".equals(c1.repoId));
        check("标准格式提取 token", c1 != null && "ms-abc".equals(c1.token));
        BundleUploadRules.ConfigData c2 = BundleUploadRules.extractConfigFromJson(
                "{\"repoId\":\"a/b\",\"accessToken\":\"tk\"}");
        check("驼峰字段 repoId/accessToken", c2 != null && "a/b".equals(c2.repoId) && "tk".equals(c2.token));
        BundleUploadRules.ConfigData c3 = BundleUploadRules.extractConfigFromJson(
                "{\"repo\":\"owner/repo\",\"token\":\"ms-x\"}");
        check("短字段 repo/token", c3 != null && "owner/repo".equals(c3.repoId) && "ms-x".equals(c3.token));
        BundleUploadRules.ConfigData c4 = BundleUploadRules.extractConfigFromJson(
                "{\"repository\":\" owner/repo \",\"access_token\":\" ms-y \"}");
        check("repository 字段 + 去空白", c4 != null && "owner/repo".equals(c4.repoId) && "ms-y".equals(c4.token));
        check("缺 token → null", BundleUploadRules.extractConfigFromJson("{\"repo_id\":\"a/b\"}") == null);
        check("缺 repo → null", BundleUploadRules.extractConfigFromJson("{\"access_token\":\"ms-x\"}") == null);
        check("repo 格式非法 → null", BundleUploadRules.extractConfigFromJson("{\"repo_id\":\"not-a-repo\",\"access_token\":\"ms-x\"}") == null);
        check("空字符串字段 → null", BundleUploadRules.extractConfigFromJson("{\"repo_id\":\"  \",\"access_token\":\"ms-x\"}") == null);
        check("数值型 token → null", BundleUploadRules.extractConfigFromJson("{\"repo_id\":\"a/b\",\"token\":123}") == null);
        check("非法 JSON → null", BundleUploadRules.extractConfigFromJson("not json") == null);
        check("空文本 → null", BundleUploadRules.extractConfigFromJson("   ") == null && BundleUploadRules.extractConfigFromJson(null) == null);

        // ---- 上传配置文件名判定（固定名 / MediaStore 自动改名副本）
        check("配置固定名识别", BundleUploadRules.isConfigFileName("yu_asset_upload_config.json"));
        check("配置 (1) 副本识别", BundleUploadRules.isConfigFileName("yu_asset_upload_config (1).json"));
        check("配置 (12) 副本识别", BundleUploadRules.isConfigFileName("yu_asset_upload_config (12).json"));
        check("其它文件不识别", !BundleUploadRules.isConfigFileName("资产包-20261223-033000.assets"));
        check("同前缀非编号不识别", !BundleUploadRules.isConfigFileName("yu_asset_upload_config (a).json"));
        check("无括号后缀不识别", !BundleUploadRules.isConfigFileName("yu_asset_upload_config-1.json"));
        check("非 json 后缀不识别", !BundleUploadRules.isConfigFileName("yu_asset_upload_config (1).txt"));
        check("空 / null 不识别", !BundleUploadRules.isConfigFileName(null) && !BundleUploadRules.isConfigFileName(""));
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
