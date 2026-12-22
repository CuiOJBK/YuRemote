package com.yu.remote;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 资产包上传会话（方案 A，M7/M8）：进程级单例，上传在独立线程中执行。
 *
 * - 「切后台继续上传」（8.12）：上传不属于任何 Activity，界面销毁/退后台后仍继续；
 *   Activity 每次 onResume 通过 {@link #snapshot()} 恢复进度/结果显示。
 * - 重复点击禁止再次发起：{@link #start} 在运行中返回 false。
 * - 取消（8.11）：置 cancel 标志，写链路中止并由 {@link ModelScopeWriteClient} 在必要时清理服务端文件。
 * - 成功（Q9）：按调用方决定是否删除本地导出文件；由本类在后台完成删除，避免依赖 Activity 存活。
 */
final class BundleUploadManager {

    private static final String TAG = "BundleUpload";

    interface Listener {
        void onUploadStateChanged(State state);
    }

    /** 上传结果（字段对应文档 5.4）。 */
    static final class Result {
        boolean ok;
        boolean cancelled;
        boolean localDeleteRequested;
        boolean localDeleted;
        String repoId = "";
        String deviceCode = "";
        String targetPath = "";
        String fileName = "";
        long sizeBytes;
        String errorStage = "";
        String errorKind = "";
        String errorMessage = "";
    }

    /** 给 UI 读取的状态快照。 */
    static final class State {
        boolean running;
        int progress;
        String message = "";
        Result result;

        boolean hasVisibleState() {
            return running || result != null;
        }
    }

    private static final BundleUploadManager INSTANCE = new BundleUploadManager();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();

    private volatile boolean running;
    private volatile boolean cancelRequested;
    private volatile int progress;
    private volatile String message = "";
    private volatile Result result;
    private volatile Thread worker;

    private BundleUploadManager() {
    }

    static BundleUploadManager get() {
        return INSTANCE;
    }

    boolean isRunning() {
        return running;
    }

    State snapshot() {
        State s = new State();
        s.running = running;
        s.progress = progress;
        s.message = message == null ? "" : message;
        s.result = result;
        return s;
    }

    void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /**
     * 开始上传（在后台线程执行，立即返回）。
     *
     * @param deleteLocalOnSuccess 成功后是否删除本次选择的本地文件（导出文件/临时文件，Q9）
     * @return false 表示已有上传进行中（禁止重复发起，8.12）
     */
    boolean start(final Context context, final String repoId, final String token, final Uri uri,
                  final String fileName, final long size, final String deviceCode,
                  final boolean deleteLocalOnSuccess) {
        synchronized (this) {
            if (running) {
                return false;
            }
            running = true;
            cancelRequested = false;
            progress = 0;
            message = "准备上传…";
            result = null;
        }
        dispatch();
        final Context app = context.getApplicationContext();
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runUpload(app, repoId, token, uri, fileName, size, deviceCode, deleteLocalOnSuccess);
            }
        }, "bundle-upload");
        worker.start();
        return true;
    }

    /** 用户取消上传（8.11）：由写链路中止流/清理已提交文件后返回「已取消」。 */
    void cancel() {
        if (!running) {
            return;
        }
        cancelRequested = true;
        message = "正在取消上传…";
        dispatch();
    }

    private void runUpload(Context app, String repoId, String token, Uri uri, String fileName,
                           long size, String deviceCode, boolean deleteLocalOnSuccess) {
        Result r = new Result();
        r.repoId = repoId;
        r.deviceCode = deviceCode;
        r.fileName = fileName;
        r.targetPath = BundleUploadRules.targetPath(deviceCode, fileName);
        r.sizeBytes = size;
        r.localDeleteRequested = deleteLocalOnSuccess;
        final ModelScopeWriteClient.FileSource source = new ModelScopeWriteClient.FileSource() {
            @Override
            public InputStream open() throws IOException {
                InputStream in = app.getContentResolver().openInputStream(uri);
                if (in == null) {
                    throw new IOException("无法读取所选文件");
                }
                return in;
            }
        };
        try {
            updateProgress(0, "正在校验文件…");
            String sha256 = sha256(source, size, app, uri);
            if (cancelRequested) {
                finishCancelled(r, "已取消上传");
                return;
            }
            updateProgress(0, "正在上传…");
            ModelScopeWriteClient.uploadFile(repoId, token, r.targetPath, fileName, deviceCode,
                    size, sha256, source,
                    new ModelScopeWriteClient.Progress() {
                        @Override
                        public void onProgress(long done, long total) {
                            int pct = total > 0 ? (int) (done * 100 / total) : 0;
                            if (pct > 100) {
                                pct = 100;
                            }
                            updateProgress(pct, "正在上传 " + pct + "% · "
                                    + formatSize(done) + " / " + formatSize(total));
                        }
                    },
                    new ModelScopeWriteClient.Cancel() {
                        @Override
                        public boolean isCancelled() {
                            return cancelRequested;
                        }
                    });
            // 成功（Q11：以接口返回成功为准）
            r.ok = true;
            r.errorStage = "";
            r.errorKind = "";
            r.errorMessage = "";
            if (deleteLocalOnSuccess) {
                r.localDeleted = deleteLocalFile(app, uri, fileName);
                Log.i(TAG, "local export delete " + fileName + " -> " + r.localDeleted);
            }
            running = false;
            progress = 100;
            message = "上传成功";
            result = r;
            dispatch();
        } catch (ModelScopeWriteClient.WriteException e) {
            if (ModelScopeWriteClient.KIND_CANCELLED.equals(e.kind)) {
                finishCancelled(r, "已取消上传");
                return;
            }
            finishError(r, "上传", e.kind, e.getMessage());
        } catch (Exception e) {
            // 任何未预期异常都不允许出现「成功」假象（8.9）
            finishError(r, "上传", ModelScopeWriteClient.KIND_OTHER,
                    e.getMessage() == null ? "上传失败" : sanitize(e.getMessage(), token));
        }
    }

    private void finishCancelled(Result r, String text) {
        r.ok = false;
        r.cancelled = true;
        r.errorKind = ModelScopeWriteClient.KIND_CANCELLED;
        r.errorMessage = text;
        running = false;
        message = text;
        result = r;
        dispatch();
    }

    private void finishError(Result r, String stage, String kind, String msg) {
        r.ok = false;
        r.errorStage = stage;
        r.errorKind = kind == null ? ModelScopeWriteClient.KIND_OTHER : kind;
        r.errorMessage = msg == null ? "上传失败" : msg;
        running = false;
        message = "上传失败：" + r.errorMessage;
        result = r;
        dispatch();
    }

    private void updateProgress(int pct, String text) {
        progress = pct;
        message = text;
        dispatch();
    }

    private void dispatch() {
        final State snap = snapshot();
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    try {
                        l.onUploadStateChanged(snap);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });
    }

    /** 计算 SHA-256（8.14：每次上传都重新计算，文件被改过也能发现并重新校验）。 */
    private String sha256(ModelScopeWriteClient.FileSource source, long expectedSize,
                          Context app, Uri uri) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 不可用");
        }
        long read = 0;
        try (InputStream in = source.open()) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                read += n;
            }
        }
        if (expectedSize > 0 && read != expectedSize) {
            throw new IOException("文件大小在读取过程中发生变化，请重新选择文件");
        }
        return hex(md.digest());
    }

    /**
     * 上传成功后删除本地导出文件（Q9）。选择器返回的是 SAF 文档 URI，不同系统/提供方
     * 对删除的支持不一致，按以下顺序尝试，任一成功即算已删除：
     * 1) file:// 直接删；2) DocumentsContract 删除文档；3) ContentResolver 按 URI 删；
     * 4) MediaStore Downloads 中本应用导出的同名条目（限定在导出目录内）；5) 公共下载目录兜底。
     * 用户手工放入、非本应用导出的文件可能全部失败，此时返回 false 由界面提示手动清理。
     */
    private static boolean deleteLocalFile(Context app, Uri uri, String fileName) {
        if (uri == null) {
            return false;
        }
        if ("file".equals(uri.getScheme())) {
            String path = uri.getPath();
            if (path != null && new File(path).delete()) {
                return true;
            }
        }
        ContentResolver cr = app.getContentResolver();
        // 2) SAF 文档删除（DocumentsProvider 支持 delete 且在本次授权范围内）
        try {
            if (DocumentsContract.isDocumentUri(app, uri)
                    && DocumentsContract.deleteDocument(cr, uri)) {
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "deleteDocument failed: " + e);
        }
        // 3) 按 content URI 删除
        try {
            if (cr.delete(uri, null, null) > 0) {
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "content delete failed: " + e);
        }
        // 4) MediaStore Downloads：本应用导出的条目（owner 为本应用）可直接删除
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fileName != null && !fileName.isEmpty()) {
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.RELATIVE_PATH},
                        MediaStore.Downloads.DISPLAY_NAME + "=?",
                        new String[]{fileName}, null);
                while (c != null && c.moveToNext()) {
                    long id = c.getLong(0);
                    String rel = c.getString(1);
                    if (rel == null || !rel.contains(ExportTarget.FOLDER)) {
                        continue;
                    }
                    Uri item = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                    try {
                        if (cr.delete(item, null, null) > 0) {
                            return true;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "media delete failed: " + e);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "media query failed: " + e);
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        // 5) 兜底：公共下载目录下的导出文件
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), ExportTarget.FOLDER);
            File f = new File(dir, fileName);
            if (f.exists() && f.delete()) {
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "file delete failed: " + e);
        }
        return false;
    }

    private static String sanitize(String msg, String token) {
        if (token != null && !token.isEmpty() && msg != null) {
            return msg.replace(token, "***");
        }
        return msg;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(java.util.Locale.US, "%.1f MB", mb);
        }
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0);
    }
}
