package com.yu.remote;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;

/**
 * 安装/升级触发（Android 平台侧）：
 * - 安装前复核 APK 元数据：包名 == 本应用、versionCode == 清单声明且高于当前、签名证书 == 当前应用；
 * - 权限：Android 8.0+ 需「安装未知应用」，由 Activity 跳系统设置授权后回来继续；
 * - 安装：PackageInstaller 会话（MODE_FULL_INSTALL）写入 APK → commit 带 PendingIntent 广播 → UpdateInstallReceiver 收结果；
 *   系统安装器会再弹一次确认，用户确认后完成覆盖安装。
 */
final class UpdateInstaller {

    private static final int COPY_BUF = 64 * 1024;

    private UpdateInstaller() {
    }

    /** Android 8.0+ 是否已获准安装未知来源应用。 */
    static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) {
            return true;
        }
        try {
            return ctx.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 跳转「安装未知应用」系统设置页的 Intent；低版本返回 null（无需授权）。
     * 注意：不要加 FLAG_ACTIVITY_NEW_TASK——带 NEW_TASK 用 startActivityForResult 拉起时，
     * 系统会立刻以 RESULT_CANCELED 回调，导致返回后误判"未授权"（真机 Android 11 实测踩坑）。
     */
    static Intent installPermissionIntent(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) {
            return null;
        }
        try {
            return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 当前已安装应用的签名证书 SHA-256（小写 hex）；取不到返回空串。 */
    static String ownCertSha256(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = (Build.VERSION.SDK_INT >= 28)
                    ? pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES)
                    : pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            return certSha256(pi);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String certSha256(PackageInfo pi) {
        try {
            if (pi == null) {
                return "";
            }
            byte[] cert = null;
            if (Build.VERSION.SDK_INT >= 28) {
                SigningInfo si = pi.signingInfo;
                if (si != null) {
                    Signature[] arr = si.hasMultipleSigners()
                            ? si.getApkContentsSigners()
                            : si.getSigningCertificateHistory();
                    if (arr != null && arr.length > 0) {
                        cert = arr[0].toByteArray();
                    }
                }
            }
            if (cert == null && pi.signatures != null && pi.signatures.length > 0) {
                cert = pi.signatures[0].toByteArray();
            }
            if (cert == null) {
                return "";
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(cert);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                sb.append(Character.forDigit((v >> 4) & 0xF, 16));
                sb.append(Character.forDigit(v & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 安装前复核 APK 文件（调用前应已通过 size + SHA-256 下载校验）。
     * 返回 null 表示通过；否则返回可直接展示给用户的原因。
     */
    static String verifyApkFile(Context ctx, File apk, UpdateRules.Manifest m) {
        if (apk == null || !apk.isFile()) {
            return "安装包文件不存在";
        }
        if (m == null) {
            return "缺少版本清单";
        }
        if (apk.length() != m.apkSize) {
            return "安装包大小与清单不一致";
        }
        PackageManager pm = ctx.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo info;
        try {
            info = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        } catch (Throwable t) {
            info = null;
        }
        if (info == null) {
            return "安装包无法解析（文件损坏或不是有效 APK）";
        }
        if (!ctx.getPackageName().equals(info.packageName)) {
            return "安装包包名不符：" + info.packageName;
        }
        int apkCode = Build.VERSION.SDK_INT >= 28 ? (int) info.getLongVersionCode() : info.versionCode;
        if (apkCode != m.versionCode) {
            return "安装包版本号与清单不一致（清单 " + m.versionCode + "，安装包 " + apkCode + "）";
        }
        int curCode = UpdateChecker.currentVersionCode(ctx);
        if (apkCode <= curCode) {
            return "安装包版本不高于当前版本（" + apkCode + " ≤ " + curCode + "），无需更新";
        }
        String apkCert = certSha256(info);
        if (apkCert.isEmpty()) {
            return "安装包缺少签名信息";
        }
        String own = ownCertSha256(ctx);
        if (own.isEmpty()) {
            return "无法读取当前应用签名，已中止安装";
        }
        if (!own.equalsIgnoreCase(apkCert)) {
            return "安装包签名与当前应用不一致（旧版本为旧证书签名时，需先卸载重装本版本）";
        }
        return null;
    }

    /**
     * 通过 PackageInstaller 会话提交安装。写入会话副本后 commit；结果由系统通过
     * UpdateManager.ACTION_INSTALL_RESULT 广播回 UpdateInstallReceiver。
     */
    static void install(Context ctx, File apk) throws IOException {
        PackageInstaller installer;
        try {
            // PackageManager.getPackageInstaller()（API 21+），无对应 Context 服务常量
            installer = ctx.getPackageManager().getPackageInstaller();
        } catch (Throwable t) {
            installer = null;
        }
        if (installer == null) {
            throw new IOException("系统没有 PackageInstaller 服务");
        }
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apk.length());
        int sessionId = -1;
        PackageInstaller.Session session = null;
        try {
            sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);
            FileInputStream in = new FileInputStream(apk);
            try {
                OutputStream out = session.openWrite("base.apk", 0, apk.length());
                try {
                    byte[] buf = new byte[COPY_BUF];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                    session.fsync(out);
                } finally {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                    }
                }
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            Intent intent = new Intent(UpdateManager.ACTION_INSTALL_RESULT).setPackage(ctx.getPackageName());
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, intent, piFlags);
            session.commit(pi.getIntentSender());
        } catch (RuntimeException e) {
            if (session != null) {
                try {
                    session.abandon();
                } catch (Throwable ignored) {
                }
            }
            if (sessionId >= 0) {
                try {
                    installer.abandonSession(sessionId);
                } catch (Throwable ignored) {
                }
            }
            String msg = e.getMessage();
            if (e instanceof SecurityException) {
                msg = "缺少安装权限（" + (msg == null ? "SecurityException" : msg) + "）";
            }
            throw new IOException(msg == null ? e.toString() : msg);
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
