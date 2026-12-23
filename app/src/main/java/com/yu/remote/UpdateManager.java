package com.yu.remote;

import android.content.Context;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

/**
 * 自动更新状态机（下载 → 校验 → 权限 → 安装会话 → 等系统结果），跨 Activity 重建保留状态：
 * IDLE → DOWNLOADING → VERIFYING → [NEED_PERMISSION] → INSTALLING → WAITING_USER → SUCCESS / FAILED / CANCELLED。
 * 后台线程只做下载与写会话；界面通过 Listener 收到主线程回调。
 */
final class UpdateManager {

    static final String ACTION_INSTALL_RESULT = "com.yu.remote.action.INSTALL_RESULT";

    static final int STATE_IDLE = 0;
    static final int STATE_DOWNLOADING = 1;
    static final int STATE_VERIFYING = 2;
    static final int STATE_NEED_PERMISSION = 3;
    static final int STATE_INSTALLING = 4;
    static final int STATE_WAITING_USER = 5;
    static final int STATE_SUCCESS = 6;
    static final int STATE_FAILED = 7;
    static final int STATE_CANCELLED = 8;

    interface Listener {
        void onUpdateState(int state, int progress, String detail);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    private static int state = STATE_IDLE;
    private static int progress = 0;
    private static String detail = "";
    private static Listener listener;
    private static volatile boolean cancelRequested;
    /** 后台线程活跃（下载 / 校验 / 写安装会话），期间忽略重复 start。 */
    private static boolean busy;
    private static UpdateRules.Manifest pendingManifest;
    /** 已通过 SHA-256 与 APK 元数据校验的安装包；空表示还需下载。 */
    private static File verifiedApk;

    private UpdateManager() {
    }

    static void setListener(final Listener l) {
        final int s;
        final int p;
        final String d;
        synchronized (LOCK) {
            listener = l;
            s = state;
            p = progress;
            d = detail;
        }
        if (l != null && s != STATE_IDLE) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    l.onUpdateState(s, p, d);
                }
            });
        }
    }

    static void clearListener(Listener l) {
        synchronized (LOCK) {
            if (listener == l) {
                listener = null;
            }
        }
    }

    static int getState() {
        synchronized (LOCK) {
            return state;
        }
    }

    static int getProgress() {
        synchronized (LOCK) {
            return progress;
        }
    }

    static String getDetail() {
        synchronized (LOCK) {
            return detail;
        }
    }

    /** 当前是否处于需要展示进度弹窗的阶段（下载/校验/授权/安装/等确认）。 */
    static boolean isInProgress() {
        int s = getState();
        return s == STATE_DOWNLOADING || s == STATE_VERIFYING || s == STATE_NEED_PERMISSION
                || s == STATE_INSTALLING || s == STATE_WAITING_USER;
    }

    /**
     * 终态（SUCCESS/FAILED/CANCELLED）已由界面展示并让用户知晓后消费掉，回到 IDLE；
     * 避免 Activity 重建/重新 attach 监听时把同一次结果重复弹窗。保留清单与已校验包以便「重试」。
     */
    static void consumeTerminalState() {
        synchronized (LOCK) {
            if (state == STATE_SUCCESS || state == STATE_FAILED || state == STATE_CANCELLED) {
                state = STATE_IDLE;
                progress = 0;
                detail = "";
            }
        }
    }

    static String pendingVersionName() {
        synchronized (LOCK) {
            return pendingManifest == null ? "" : pendingManifest.versionName;
        }
    }

    private static void setState(final int s, final int p, String d) {
        final String text = d == null ? "" : d;
        final Listener l;
        synchronized (LOCK) {
            state = s;
            progress = p;
            detail = text;
            l = listener;
        }
        if (l != null) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    l.onUpdateState(s, p, text);
                }
            });
        }
    }

    private static void finish(int s, int p, String d) {
        synchronized (LOCK) {
            busy = false;
        }
        setState(s, p, d);
    }

    /** 用户点了「下载并安装」：开始（或重新开始）下载 → 校验 → 安装。 */
    static void start(final Context ctx, final UpdateRules.Manifest m) {
        if (m == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (busy) {
                return;
            }
            if (state == STATE_INSTALLING || state == STATE_WAITING_USER) {
                return;
            }
            busy = true;
            cancelRequested = false;
            pendingManifest = m;
            verifiedApk = null;
        }
        setState(STATE_DOWNLOADING, 0, "准备下载…");
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                downloadAndVerify(app);
            }
        }, "yu-update-dl");
        t.setDaemon(true);
        t.start();
    }

    private static void downloadAndVerify(final Context app) {
        final UpdateRules.Manifest m;
        synchronized (LOCK) {
            m = pendingManifest;
        }
        if (m == null) {
            finish(STATE_FAILED, 0, "缺少版本清单");
            return;
        }
        try {
            File dir = new File(app.getFilesDir(), "update");
            File apk = UpdateDownloader.download(dir, m, new UpdateDownloader.ProgressListener() {
                private int last = -1;

                @Override
                public void onProgress(long downloaded, long total) {
                    int pct = total > 0 ? (int) Math.min(1000L, downloaded * 1000L / total) : 0;
                    if (pct == last) {
                        return;
                    }
                    last = pct;
                    setState(STATE_DOWNLOADING, pct, "下载中 " + UpdateRules.formatSize(downloaded)
                            + " / " + UpdateRules.formatSize(total) + "（" + (pct / 10) + "%）");
                }
            }, new UpdateDownloader.CancelFlag() {
                @Override
                public boolean isCancelled() {
                    return cancelRequested;
                }
            });
            if (cancelRequested) {
                finish(STATE_CANCELLED, 0, "已取消更新，已下载内容保留，下次可继续");
                return;
            }
            setState(STATE_VERIFYING, 1000, "校验安装包…");
            String err = UpdateInstaller.verifyApkFile(app, apk, m);
            if (err != null) {
                apk.delete();
                finish(STATE_FAILED, 0, err);
                return;
            }
            synchronized (LOCK) {
                verifiedApk = apk;
                busy = false;
            }
            if (!UpdateInstaller.canInstall(app)) {
                setState(STATE_NEED_PERMISSION, 1000, "需要开启「安装未知应用」权限");
                return;
            }
            runInstall(app);
        } catch (UpdateDownloader.CancelledException ce) {
            finish(STATE_CANCELLED, 0, "已取消更新，已下载内容保留，下次可继续");
        } catch (Exception e) {
            finish(STATE_FAILED, 0, e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (Throwable t) {
            finish(STATE_FAILED, 0, "更新失败：" + t);
        }
    }

    /** 把已校验的 APK 写入 PackageInstaller 会话并 commit（后台线程）。 */
    private static void runInstall(final Context app) {
        final File apk;
        synchronized (LOCK) {
            if (busy) {
                return;
            }
            apk = verifiedApk;
            if (apk == null || !apk.isFile()) {
                setState(STATE_FAILED, 0, "缺少已校验的安装包，请重试");
                return;
            }
            busy = true;
        }
        setState(STATE_INSTALLING, 1000, "交给系统安装器…");
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    UpdateInstaller.install(app, apk);
                    synchronized (LOCK) {
                        busy = false;
                    }
                    // 结果广播可能先到；只有仍处 INSTALLING 才推进到等确认
                    if (getState() == STATE_INSTALLING) {
                        setState(STATE_WAITING_USER, 1000, "请在系统安装弹窗中确认安装");
                    }
                } catch (Throwable e) {
                    finish(STATE_FAILED, 0, "拉起系统安装失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        }, "yu-update-install");
        t.setDaemon(true);
        t.start();
    }

    /** 系统要求用户在安装确认界面上点「安装」（UpdateInstallReceiver 调用）。 */
    static void onInstallPendingUser() {
        synchronized (LOCK) {
            busy = false;
        }
        setState(STATE_WAITING_USER, 1000, "请在系统安装弹窗中确认安装");
    }

    /** 系统返回安装结果（UpdateInstallReceiver 调用）。 */
    static void onInstallStatus(Context ctx, int status, String message) {
        File apk;
        synchronized (LOCK) {
            busy = false;
            apk = verifiedApk;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            if (apk != null) {
                apk.delete();
            }
            synchronized (LOCK) {
                verifiedApk = null;
            }
            setState(STATE_SUCCESS, 1000, "安装完成");
        } else {
            setState(STATE_FAILED, 0, describeInstallFailure(status, message));
        }
    }

    /** 用户点了取消：仅下载阶段可中断（保留 .part 供下次续传）。 */
    static void cancel() {
        if (getState() == STATE_DOWNLOADING) {
            cancelRequested = true;
        }
    }

    /** 用户从系统设置页返回：若已授权则继续安装已校验的包，否则回到授权提示。 */
    static void resumeAfterPermission(Context ctx) {
        final Context app = ctx.getApplicationContext();
        final File apk;
        synchronized (LOCK) {
            if (state != STATE_NEED_PERMISSION) {
                return;
            }
            apk = verifiedApk;
        }
        if (UpdateInstaller.canInstall(app)) {
            if (apk != null && apk.isFile()) {
                runInstall(app);
            } else {
                synchronized (LOCK) {
                    busy = false;
                }
                start(ctx, getPendingManifest());
            }
        } else {
            setState(STATE_NEED_PERMISSION, 1000, "尚未开启「安装未知应用」权限");
        }
    }

    /** 用户返回后仍未授权（由 Activity 调用）。 */
    static void permissionDenied() {
        finish(STATE_FAILED, 0, "未开启「安装未知应用」权限，无法继续安装");
    }

    /** 失败后点「重试」：已校验的包直接重新拉起安装，否则重新下载（.part 续传）。 */
    static void retry(Context ctx) {
        final Context app = ctx.getApplicationContext();
        final File apk;
        final UpdateRules.Manifest m;
        synchronized (LOCK) {
            apk = verifiedApk;
            m = pendingManifest;
            busy = false;
        }
        if (m == null) {
            return;
        }
        if (apk != null && apk.isFile()) {
            if (UpdateInstaller.canInstall(app)) {
                runInstall(app);
            } else {
                setState(STATE_NEED_PERMISSION, 1000, "需要开启「安装未知应用」权限");
            }
            return;
        }
        start(ctx, m);
    }

    private static UpdateRules.Manifest getPendingManifest() {
        synchronized (LOCK) {
            return pendingManifest;
        }
    }

    private static String describeInstallFailure(int status, String message) {
        String reason;
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                reason = "被系统或设备策略阻止";
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                reason = "安装被取消";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                reason = "安装包无效";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                reason = "与已安装应用冲突（签名或包名不一致）";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                reason = "存储空间不足";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                reason = "与当前系统不兼容";
                break;
            case PackageInstaller.STATUS_FAILURE_TIMEOUT:
                reason = "安装超时";
                break;
            default:
                reason = "系统返回错误（status=" + status + "）";
                break;
        }
        if (message != null && !message.trim().isEmpty()) {
            reason = reason + "：" + message.trim();
        }
        return "安装失败：" + reason;
    }
}
