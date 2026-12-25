package com.yu.remote;

/**
 * 回归测试：模型仓库「模型文件」判定纯规则（StoreFileRules.isModelFile）。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out \
 *       app/src/main/java/com/yu/remote/StoreFileRules.java \
 *       verify/src/com/yu/remote/StoreFileRulesTest.java
 *   java -cp build/verify-out com.yu.remote.StoreFileRulesTest
 */
public class StoreFileRulesTest {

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
        // 已知模型格式：纳入列表
        check("rknn 纳入", StoreFileRules.isModelFile("CF/dawan1202.rknn"));
        check("onnx 纳入", StoreFileRules.isModelFile("CF/model.onnx"));
        check("hef 纳入", StoreFileRules.isModelFile("CF/model.hef"));
        check("engine 纳入", StoreFileRules.isModelFile("CF/model.engine"));
        check("未知格式兜底纳入", StoreFileRules.isModelFile("CF/model.bin"));
        check("根目录模型纳入", StoreFileRules.isModelFile("model.pt"));
        check("大写后缀仍按模型判定", !StoreFileRules.isModelFile("CF/update.APK"));

        // 非模型文件：排除
        check("txt 排除", !StoreFileRules.isModelFile("CF/dawan1202类别.txt"));
        check("md 排除", !StoreFileRules.isModelFile("README.md"));
        check("json 排除", !StoreFileRules.isModelFile("update.json"));
        check("yaml 排除", !StoreFileRules.isModelFile("config.yaml"));
        check("png 排除", !StoreFileRules.isModelFile("CF/preview.png"));
        check("py 排除", !StoreFileRules.isModelFile("tools/run.py"));
        check("隐藏文件排除", !StoreFileRules.isModelFile(".gitattributes"));
        check("目录内隐藏文件排除", !StoreFileRules.isModelFile("CF/.keep"));

        // 本次新增：安装包 / 资产包类文件不得当模型列出
        check("apk 排除", !StoreFileRules.isModelFile("YuRemote-v3.0.13.apk"));
        check("更新 APK 排除（带目录）", !StoreFileRules.isModelFile("apk/YuRemote-v3.0.13.apk"));
        check("大写 APK 排除", !StoreFileRules.isModelFile("YuRemote-v3.0.13.APK"));
        check("assets 排除", !StoreFileRules.isModelFile("资产包-20261223-033000.assets"));
        check("yuai-assets 排除", !StoreFileRules.isModelFile("backup.yuai-assets"));
        check("zip 排除", !StoreFileRules.isModelFile("bundle.zip"));
        check("带目录 zip 排除", !StoreFileRules.isModelFile("dist/src.zip"));

        // 边界
        check("null 不纳入", !StoreFileRules.isModelFile(null));
        check("空串不纳入", !StoreFileRules.isModelFile(""));
        check("目录路径末尾斜杠不误判", !StoreFileRules.isModelFile("CF/"));
        check("仅文件名含 apk 字样但后缀是模型", StoreFileRules.isModelFile("CF/apk_model.rknn"));

        // 模型下载保存目录与相对路径映射（与资产包目录同级）
        check("模型目录名 = YUv2模型（与 YUv2资产包 同级）", "YUv2模型".equals(StoreFileRules.MODEL_FOLDER));
        check("相对路径保留分类目录", "CF/dawan1202.rknn".equals(StoreFileRules.modelRelPathFor("CF/dawan1202.rknn")));
        check("相对路径多级目录", "三角洲行动/单板大碗rk3588,rknn模型/dawan1202.rknn".equals(
                StoreFileRules.modelRelPathFor("三角洲行动/单板大碗rk3588,rknn模型/dawan1202.rknn")));
        check("相对路径去首尾斜杠", "a/b.assets".equals(StoreFileRules.modelRelPathFor(" /a/b.assets/ ")));
        check("相对路径根级文件", "x.assets".equals(StoreFileRules.modelRelPathFor("x.assets")));
        check("相对路径 null/空 → 空串", "".equals(StoreFileRules.modelRelPathFor(null)) && "".equals(StoreFileRules.modelRelPathFor("  ")));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
