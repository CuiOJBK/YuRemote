package com.yu.remote;

import java.io.File;
import java.nio.file.Files;

/**
 * 回归测试：模型商店导入时的文件名不能拼接父目录 / 路径。
 *
 * 背景：曾因本地缓存文件名 = 仓库路径（'/' 换 '_'），上传 multipart 的 filename 带上了文件夹名，
 * 设备端模型显示名变成「三角洲行动_单板大碗rk3588,rknn模型_dawan1202.rknn」。
 *
 * 运行（仓库根目录，JDK 17）：
 *   $JAVA/javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/ModelScopeStore.java verify/src/com/yu/remote/StoreNamingTest.java
 *   $JAVA/java -cp "build/verify-out;verify/json.jar" com.yu.remote.StoreNamingTest
 */
public class StoreNamingTest {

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
        String nested = "三角洲行动/单板大碗rk3588,rknn模型/dawan1202.rknn";

        // 1) 文件名提取：只保留 basename
        check("localFileName 取纯文件名", "dawan1202.rknn".equals(ModelScopeStore.localFileName(nested)));
        check("localFileName 不含 /", !ModelScopeStore.localFileName(nested).contains("/"));
        check("localFileName 不含拼接的父目录", !ModelScopeStore.localFileName(nested).contains("三角洲行动"));
        check("localFileName 不产生下划线拼接", !ModelScopeStore.localFileName(nested).contains("_"));
        check("单层路径取文件名", "model.onnx".equals(ModelScopeStore.localFileName("model.onnx")));
        check(".engine 文件名保留扩展名", "x.engine".equals(ModelScopeStore.localFileName("三角洲行动/x.engine")));

        // 2) 本地缓存文件：文件名 = 模型文件名；哈希子目录隔离同名文件
        File root = Files.createTempDirectory("yu-store-naming-test").toFile();
        File f1 = ModelScopeStore.localFileFor(root, nested);
        check("localFileFor 文件名 = dawan1202.rknn", "dawan1202.rknn".equals(f1.getName()));
        check("localFileFor 文件路径不含父目录名", !f1.getPath().contains("单板大碗") && !f1.getPath().contains("三角洲行动"));
        check("localFileFor 放在路径哈希子目录", f1.getParentFile() != null
                && !f1.getParentFile().equals(root));

        File other = ModelScopeStore.localFileFor(root, "Apex 英雄/dawan1202.rknn");
        check("不同分类同名文件不冲突", !f1.getAbsolutePath().equals(other.getAbsolutePath()));
        check("不同分类同名文件 basename 相同", "dawan1202.rknn".equals(other.getName()));

        // 3) 类别标签文件同样只取 basename
        File labels = ModelScopeStore.localFileFor(root, "三角洲行动/单板大碗rk3588,rknn模型/dawan1202类别.txt");
        check("labels 本地文件名 = dawan1202类别.txt", "dawan1202类别.txt".equals(labels.getName()));
        check("labels 路径不含父目录名", !labels.getPath().contains("单板大碗") && !labels.getPath().contains("三角洲行动"));

        // 4) 上传文件名来源：multipart filename 用本地文件 getName()，即上面验证的纯文件名
        check("上传 filename 预期 = dawan1202.rknn", "dawan1202.rknn".equals(f1.getName()));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
