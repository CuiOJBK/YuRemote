package com.yu.remote;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

/**
 * 回归测试：打开 APP / 进入模型商店时清理本地下载目录中遗留（异常退出未删除）的下载文件。
 *
 * 运行（仓库根目录）：
 *   javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/ModelScopeStore.java verify/src/com/yu/remote/StoreCleanupTest.java
 *   java -cp "build/verify-out;verify/json.jar" com.yu.remote.StoreCleanupTest
 */
public class StoreCleanupTest {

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

    private static File writeFile(File f, String content) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes("UTF-8"));
        }
        return f;
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("yu-store-cleanup-test").toFile();
        File store = new File(root, "store");
        String nested = "三角洲行动/单板大碗rk3588,rknn模型/dawan1202.rknn";
        File model = ModelScopeStore.localFileFor(store, nested);
        File part = new File(model.getParentFile(), model.getName() + ".part");
        File labels = ModelScopeStore.localFileFor(store, "三角洲行动/单板大碗rk3588,rknn模型/dawan1202类别.txt");
        // 旧版本命名遗留：路径下划线拼接的文件直接放在 store 根下
        File legacy = new File(store, "三角洲行动_单板大碗rk3588,rknn模型_dawan1202.rknn");
        writeFile(model, "model");
        writeFile(part, "partial");
        writeFile(labels, "labels");
        writeFile(legacy, "legacy");
        File emptyDir = new File(store, "empty-subdir");
        emptyDir.mkdirs();

        check("清理前下载文件存在", model.isFile() && part.isFile() && labels.isFile() && legacy.isFile());
        check("清理前子目录存在", model.getParentFile().isDirectory());

        ModelScopeStore.cleanupLocalFiles(store);

        check("清理后 store 目录整体删除（含哈希子目录）", !store.exists());
        check("清理后已下载模型文件不存在", !model.exists());
        check("清理后 .part 半成品不存在", !part.exists());
        check("清理后标签文件不存在", !labels.exists());
        check("清理后历史命名的遗留文件不存在", !legacy.exists());
        check("清理后空子目录不存在", !emptyDir.exists());

        // 幂等：目录不存在时再次清理不抛异常
        boolean ok = true;
        try {
            ModelScopeStore.cleanupLocalFiles(store);
            ModelScopeStore.cleanupLocalFiles(null);
        } catch (Exception e) {
            ok = false;
        }
        check("再次清理/空路径不抛异常（幂等）", ok);

        // 清理后同一路径仍可重新创建用于下载
        File after = ModelScopeStore.localFileFor(store, nested);
        check("清理后可重新创建同路径文件", after.getAbsolutePath().equals(model.getAbsolutePath()));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
