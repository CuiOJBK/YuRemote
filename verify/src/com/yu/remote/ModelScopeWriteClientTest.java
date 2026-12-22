package com.yu.remote;

import java.util.Base64;

/** 回归测试：ModelScopeWriteClient 的纯逻辑（Base64 手写实现，minSdk 21 不可用 java.util.Base64）。 */
public class ModelScopeWriteClientTest {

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
        byte[][] samples = {
                new byte[0], "a".getBytes(), "ab".getBytes(), "abc".getBytes(),
                "hello-asset-bundle-test".getBytes(), new byte[]{0, (byte) 0xFF, 1, 2, (byte) 0x80}
        };
        for (int i = 0; i < samples.length; i++) {
            String expect = Base64.getEncoder().encodeToString(samples[i]);
            check("base64 #" + i, expect.equals(ModelScopeWriteClient.base64Encode(samples[i])));
        }
        // 业务错误类型常量与成功/取消路径关键字不依赖外网
        check("错误类型常量非空", ModelScopeWriteClient.KIND_TOKEN_INVALID != null
                && ModelScopeWriteClient.KIND_CANCELLED != null);
        check("私有可见性常量 = 1", ModelScopeWriteClient.VISIBILITY_PRIVATE == 1);
        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
