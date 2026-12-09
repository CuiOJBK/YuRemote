package com.yu.remote;

import org.json.JSONObject;

/** Wi-Fi 操作的异步任务轮询，与网页端 wifi-operation.js 行为一致。 */
final class WifiOperation {

    interface Progress {
        void onUpdate(String message);
    }

    private WifiOperation() {
    }

    /**
     * 操作提交后可能立即返回 operation；每 1.2 秒轮询一次，最长 210 秒。
     * 网络切换期间查询可能失败，容忍 3 次后判定为无法确认。
     */
    static JSONObject wait(ApiClient client, JSONObject initial, Progress progress)
            throws ApiClient.ApiException {
        JSONObject op = initial.optJSONObject("operation");
        if (op == null) {
            return initial;
        }
        String id = op.optString("id", "");
        long deadline = System.currentTimeMillis() + 210000L;
        int misses = 0;
        while (System.currentTimeMillis() < deadline) {
            progress.onUpdate(op.optString("message", "正在处理网络设置…"));
            String status = op.optString("status", "");
            if ("success".equals(status)) {
                JSONObject result = op.optJSONObject("result");
                return result != null ? result : new JSONObject();
            }
            if ("failed".equals(status)) {
                throw new ApiClient.ApiException(0, op.optString("message", "网络操作失败"));
            }
            try {
                Thread.sleep(1200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiClient.ApiException(0, "网络操作被中断");
            }
            try {
                JSONObject next = client.wifiOperation().optJSONObject("operation");
                if (next == null || id.isEmpty() || !id.equals(next.optString("id", ""))) {
                    throw new ApiClient.ApiException(0, "暂时无法确认连接结果，请接入同一网络后重新打开");
                }
                op = next;
                misses = 0;
            } catch (ApiClient.ApiException e) {
                if (++misses >= 3) {
                    throw new ApiClient.ApiException(0, "暂时无法确认连接结果，请接入同一网络后重新打开");
                }
                progress.onUpdate("连接正在切换，正在确认结果…");
            }
        }
        throw new ApiClient.ApiException(0, "网络操作超时，请查看设备当前连接状态");
    }
}
