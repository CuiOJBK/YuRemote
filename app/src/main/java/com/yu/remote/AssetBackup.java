package com.yu.remote;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * 资产包备份/恢复，协议与网页端 static/asset-backup.js 一致：
 * 导出 = 建任务 → 轮询 job → 下载；导入 = 建上传会话 → 分块 PUT → 建导入任务 → 轮询 job。
 * 所有方法为阻塞调用，必须在后台线程执行。
 */
final class AssetBackup {

    private static final long MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024 + 2 * 1024 * 1024 + 128 * 1024;
    private static final String[] SUFFIXES = {".assets", ".yuai-assets", ".zip"};

    interface Callback {
        void onStage(String text, int percent);

        void onProgress(long done, long total);

        void onSuccess(String message);

        void onError(String message);
    }

    private AssetBackup() {
    }

    // ------------------------------------------------------------ 导出

    static void export(Context context, ApiClient client, Callback callback) {
        ExportTarget target = null;
        try {
            ensureStopped(client, callback);
            callback.onStage("正在准备资产包", 0);
            JSONObject created = client.createBackupExport();
            String jobId = created.optString("id", "");
            if (jobId.isEmpty()) {
                throw new ApiClient.ApiException(0, "创建导出任务失败");
            }
            JSONObject job = waitJob(client, jobId, callback, "正在导出资产包");
            callback.onStage("正在下载资产包", 100);

            String serverName = job.optString("filename", "");
            if (serverName.isEmpty()) {
                serverName = "资产包-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                        .format(new java.util.Date()) + SUFFIXES[0];
            }
            target = ExportTarget.create(context, safeName(serverName));
            try (OutputStream out = target.open()) {
                client.downloadBackup(job.optString("id", jobId), out, new ApiClient.Progress() {
                    @Override
                    public void onProgress(long done, long total) {
                        callback.onProgress(done, total);
                    }
                });
            }
            target.commit();
            callback.onSuccess(target.fullPath(safeName(serverName)));
        } catch (ApiClient.ApiException e) {
            if (target != null) {
                target.delete();
            }
            callback.onError(e.getMessage());
        } catch (IOException e) {
            if (target != null) {
                target.delete();
            }
            callback.onError("写入文件失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 导入

    static void importBundle(Context context, ApiClient client, Uri uri, Callback callback) {
        String filename = displayName(context, uri);
        if (filename == null || !hasValidSuffix(filename)) {
            callback.onError("请选择 .assets / .yuai-assets / .zip 格式的资产包");
            return;
        }
        long size = fileSize(context, uri);
        if (size <= 0 || size > MAX_ARCHIVE_BYTES) {
            callback.onError("资产包为空或超过允许大小，请重新导出后再导入");
            return;
        }

        String uploadId = "";
        try {
            ensureStopped(client, callback);
            callback.onStage("正在准备上传", 0);
            JSONObject session = client.createBackupUpload(filename, size);
            uploadId = session.optString("upload_id", "");
            long chunkSize = session.optLong("chunk_size", 0L);
            if (uploadId.isEmpty() || chunkSize <= 0 || chunkSize > 8L * 1024 * 1024) {
                throw new ApiClient.ApiException(0, "创建资产上传失败，请重试");
            }

            long offset = 0;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new ApiClient.ApiException(0, "无法读取所选文件");
                }
                while (offset < size) {
                    int want = (int) Math.min(chunkSize, size - offset);
                    byte[] chunk = readExactly(in, want);
                    if (chunk.length == 0) {
                        throw new ApiClient.ApiException(0, "文件读取提前结束，请重新选择");
                    }
                    client.putBackupChunk(uploadId, offset, chunk);
                    offset += chunk.length;
                    int percent = (int) Math.min(100, offset * 100 / size);
                    callback.onStage("正在上传资产包 " + percent + "%", percent);
                    callback.onProgress(offset, size);
                }
            }

            callback.onStage("正在恢复模型、预设与绑定", 100);
            JSONObject started = client.importBackup(uploadId);
            String jobId = started.optString("id", "");
            if (jobId.isEmpty()) {
                throw new ApiClient.ApiException(0, "启动导入任务失败");
            }
            JSONObject job = waitJob(client, jobId, callback, "正在恢复模型、预设与绑定");
            uploadId = "";

            int models = job.optInt("model_count", 0);
            int presets = job.optInt("preset_count", 0);
            int bindings = job.optInt("binding_count", 0);
            int skipped = job.optInt("skipped_model_count", 0);
            StringBuilder message = new StringBuilder();
            if (models + presets > 0) {
                message.append("已导入 ").append(models).append(" 个模型、").append(presets)
                        .append(" 个预设、").append(bindings).append(" 个绑定");
            } else {
                message.append("当前包中的模型不适用于这台设备");
            }
            if (skipped > 0) {
                message.append("；跳过 ").append(skipped).append(" 个加密模型、")
                        .append(job.optInt("skipped_preset_count", 0)).append(" 个专用预设");
                JSONArray names = job.optJSONArray("skipped_models");
                if (names != null && names.length() > 0) {
                    message.append("（").append(names.optString(0));
                    if (names.length() > 1) {
                        message.append("等");
                    }
                    message.append("）");
                }
            }
            callback.onSuccess(message.toString());
        } catch (ApiClient.ApiException e) {
            if (!uploadId.isEmpty()) {
                client.deleteBackupUpload(uploadId);
            }
            callback.onError(e.getMessage());
        } catch (IOException e) {
            if (!uploadId.isEmpty()) {
                client.deleteBackupUpload(uploadId);
            }
            callback.onError("读取文件失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 任务轮询

    /** 网页端每 800ms 轮询一次 job，直到 success / failed。 */
    private static JSONObject waitJob(ApiClient client, String jobId, Callback callback,
                                      String defaultStage) throws ApiClient.ApiException {
        for (int attempt = 0; attempt < 900; attempt++) {
            JSONObject job = client.backupJob(jobId);
            String status = job.optString("status", "");
            if ("success".equals(status)) {
                return job;
            }
            if ("failed".equals(status)) {
                throw new ApiClient.ApiException(0, job.optString("error", "资产操作失败"));
            }
            String stage = job.optString("stage", "");
            String label;
            if ("prepare".equals(stage)) {
                label = "正在准备资产";
            } else if ("export".equals(stage)) {
                label = "正在导出资产包";
            } else if ("validate".equals(stage)) {
                label = "正在校验完整资产包";
            } else if ("import".equals(stage)) {
                label = "正在恢复模型、预设与绑定";
            } else {
                label = defaultStage;
            }
            long total = job.optLong("total_bytes", 0L);
            long done = job.optLong("completed_bytes", 0L);
            callback.onStage(label, total > 0 ? (int) Math.min(100, done * 100 / total) : -1);
            try {
                Thread.sleep(800L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiClient.ApiException(0, "资产操作被中断");
            }
        }
        throw new ApiClient.ApiException(0, "资产操作超时，请稍后重试");
    }

    /** 设备要求操作前先停止运行，与网页端提示一致。 */
    private static void ensureStopped(ApiClient client, Callback callback) throws ApiClient.ApiException {
        callback.onStage("正在检查设备状态", -1);
        JSONObject state = client.state();
        JSONObject core = state.optJSONObject("state") == null
                ? null : state.optJSONObject("state").optJSONObject("core");
        String status = core == null ? "" : core.optString("status", "");
        if ("running".equals(status) || "starting".equals(status)) {
            throw new ApiClient.ApiException(0, "请先停止运行，再进行资产操作");
        }
    }

    // ------------------------------------------------------------ 工具

    private static String safeName(String name) {
        String value = name.replace('\\', '_').replace('/', '_').trim();
        return value.isEmpty() ? "资产包.assets" : value;
    }

    private static boolean hasValidSuffix(String filename) {
        String lower = filename.toLowerCase(Locale.US);
        for (String suffix : SUFFIXES) {
            if (lower.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readExactly(InputStream in, int want) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(want);
        byte[] buffer = new byte[Math.min(want, 65536)];
        while (out.size() < want) {
            int n = in.read(buffer, 0, Math.min(buffer.length, want - out.size()));
            if (n < 0) {
                break;
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static String displayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        } catch (RuntimeException ignored) {
            // 部分文件提供方不支持查询
        }
        String path = uri.getLastPathSegment();
        return path == null ? null : path.substring(path.lastIndexOf('/') + 1);
    }

    private static long fileSize(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (RuntimeException ignored) {
            // 同上
        }
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            java.io.File file = new java.io.File(uri.getPath());
            if (file.exists()) {
                return file.length();
            }
        }
        return -1L;
    }
}
