package com.yu.remote;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 资产包下载会话（从魔搭仓库下载 .assets 到本机）：进程级单例，下载在独立线程执行。
 * 与 BundleUploadManager 同构：
 * - 切后台 / 换页面继续下载，Activity 每次 onResume 通过 {@link #snapshot()} 恢复进度与结果；
 * - 运行中重复发起返回 false；
 * - 支持取消；失败 / 取消时删除已创建的半成品（不留下损坏的资产包）；
 * - 成功前完成大小与 SHA-256 校验；
 * - 保存位置与「导出资产包」一致：复用 {@link ExportTarget} 写入 Download/YUv2资产包/（不另设目录）。
 */
final class BundleDownloadManager {

    private static final String TAG = "BundleDownload";

    interface Listener {
        void onDownloadStateChanged(State state);
    }

    /** 下载结果。 */
    static final class Result {
        boolean ok;
        boolean cancelled;
        String repoId = "";
        String path = "";
        String fileName = "";
        long sizeBytes;
        String savedUri = "";
        String savedName = "";
        String savedPath = "";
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
    }

    private static final BundleDownloadManager INSTANCE = new BundleDownloadManager();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<Listener>();

    private volatile boolean running;
    private volatile boolean cancelRequested;
    private volatile int progress;
    private volatile String message = "";
    private volatile Result result;

    private BundleDownloadManager() {
    }

    static BundleDownloadManager get() {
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
     * 开始下载（后台线程执行，立即返回）。保存到与「导出资产包」相同的文件夹（Download/YUv2资产包/）。
     *
     * @param fileName 建议的本地文件名（仓库内文件名；重名时由系统自动改名）
     * @return false 表示已有下载进行中（禁止重复发起）
     */
    boolean start(final Context context, final String repoId, final String token, final String repoPath,
                  final long size, final String sha256, final String fileName) {
        synchronized (this) {
            if (running) {
                return false;
            }
            running = true;
            cancelRequested = false;
            progress = 0;
            message = "准备下载…";
            result = null;
        }
        dispatch();
        final Context app = context.getApplicationContext();
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runDownload(app, repoId, token, repoPath, size, sha256, fileName);
            }
        }, "bundle-download");
        worker.start();
        return true;
    }

    /** 用户取消下载：中止流并删除已写入的半成品文件。 */
    void cancel() {
        if (!running) {
            return;
        }
        cancelRequested = true;
        message = "正在取消下载…";
        dispatch();
    }

    private void runDownload(Context app, String repoId, String token, String repoPath, long size,
                             String sha256, String fileName) {
        Result r = new Result();
        r.repoId = repoId;
        r.path = repoPath == null ? "" : repoPath;
        String suggested = BundleDownloadRules.suggestLocalFileName(
                fileName == null || fileName.isEmpty() ? r.path : fileName);
        r.fileName = suggested;
        r.sizeBytes = size;
        r.savedName = suggested;
        ExportTarget target = null;
        OutputStream out = null;
        try {
            updateProgress(0, "正在连接仓库…");
            // 与「导出资产包」共用 ExportTarget：保存位置 = Download/YUv2资产包/
            target = ExportTarget.create(app, suggested);
            out = target.open();
            if (out == null) {
                throw new IOException("无法写入下载文件");
            }
            BundleDownloadClient.download(repoId, token, r.path, size, sha256, out,
                    new BundleDownloadClient.Progress() {
                        @Override
                        public void onProgress(long done, long total) {
                            int pct = total > 0 ? (int) (done * 100 / total) : 0;
                            if (pct > 100) {
                                pct = 100;
                            }
                            updateProgress(pct, "正在下载 " + pct + "% · "
                                    + BundleUploadManager.formatSize(done) + " / "
                                    + BundleUploadManager.formatSize(total));
                        }
                    },
                    new BundleDownloadClient.Cancel() {
                        @Override
                        public boolean isCancelled() {
                            return cancelRequested;
                        }
                    });
            // 关闭输出流（落盘）；关闭失败按保存失败处理，不报告成功
            try {
                out.close();
            } catch (IOException ce) {
                out = null;
                throw new IOException("保存文件失败：" + (ce.getMessage() == null ? "写入未完成" : ce.getMessage()));
            }
            out = null;
            // Android 10+：清除 pending 标记，文件才会出现在文件管理器里
            target.commit();
            r.ok = true;
            r.errorStage = "";
            r.errorKind = "";
            r.errorMessage = "";
            Uri uri = target.uri();
            if (uri != null) {
                r.savedUri = uri.toString();
                String display = queryDisplayName(app, uri, suggested);
                if (display != null && !display.isEmpty()) {
                    r.savedName = display;
                }
            }
            r.savedPath = downloadFolderPath(r.savedName);
            target = null;
            running = false;
            progress = 100;
            message = "下载成功";
            result = r;
            dispatch();
        } catch (ModelScopeWriteClient.WriteException e) {
            closeQuietly(out);
            deleteTarget(target);
            if (ModelScopeWriteClient.KIND_CANCELLED.equals(e.kind)) {
                finishCancelled(r, "已取消下载");
                return;
            }
            finishError(r, "下载", e.kind, e.getMessage());
        } catch (IOException e) {
            closeQuietly(out);
            deleteTarget(target);
            if (cancelRequested) {
                finishCancelled(r, "已取消下载");
                return;
            }
            finishError(r, "下载", ModelScopeWriteClient.KIND_NETWORK,
                    sanitize(e.getMessage() == null ? "下载失败" : e.getMessage(), token));
        } catch (RuntimeException e) {
            // 例如下载目录不可写：任何异常都不允许出现「成功」假象
            closeQuietly(out);
            deleteTarget(target);
            if (cancelRequested) {
                finishCancelled(r, "已取消下载");
                return;
            }
            String detail = e.getMessage() == null ? "" : "：" + sanitize(e.getMessage(), token);
            finishError(r, "保存", ModelScopeWriteClient.KIND_OTHER, "无法写入下载目录" + detail);
        }
    }

    /** 与 ExportTarget 相同的路径约定：Download/YUv2资产包/<文件名>。 */
    private static String downloadFolderPath(String fileName) {
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), ExportTarget.FOLDER);
            return new File(dir, fileName == null ? "" : fileName).getAbsolutePath();
        } catch (Exception e) {
            return fileName == null ? "" : fileName;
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
        r.errorMessage = msg == null ? "下载失败" : msg;
        running = false;
        message = "下载失败：" + r.errorMessage;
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
                        l.onDownloadStateChanged(snap);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });
    }

    /** 失败 / 取消后删除已创建的目标文件（半成品），避免留下损坏的资产包。 */
    private static void deleteTarget(ExportTarget target) {
        if (target != null) {
            try {
                target.delete();
            } catch (Exception ignored) {
            }
        }
    }

    private static String queryDisplayName(Context app, Uri uri, String fallback) {
        try (Cursor c = app.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && !c.isNull(i)) {
                    String name = c.getString(i);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }

    private static void closeQuietly(OutputStream out) {
        if (out != null) {
            try {
                out.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String sanitize(String msg, String token) {
        if (token != null && !token.isEmpty() && msg != null) {
            return msg.replace(token, "***");
        }
        return msg;
    }
}
