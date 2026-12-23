package com.yu.remote;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/**
 * 接收 PackageInstaller 会话的安装结果广播（Manifest 注册，exported=false）：
 * - STATUS_PENDING_USER_ACTION：拉起系统安装确认界面（EXTRA_INTENT）；
 * - STATUS_SUCCESS / 各 STATUS_FAILURE_*：交给 UpdateManager 更新界面状态。
 */
public class UpdateInstallReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            UpdateManager.onInstallPendingUser();
            Intent confirm = null;
            try {
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            } catch (Throwable ignored) {
            }
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Throwable t) {
                    UpdateManager.onInstallStatus(context, PackageInstaller.STATUS_FAILURE,
                            "无法打开系统安装确认界面：" + t.getMessage());
                }
            }
            return;
        }
        UpdateManager.onInstallStatus(context, status, message);
    }
}
