package com.yu.remote;

import android.app.AlertDialog;
import android.content.Intent;
import android.view.View;

import org.json.JSONObject;

/**
 * 绿组件「模型仓库」入口（方案 B §4.4）：迁移原 MainActivity.openModelStore()——防重入、toast、后台 state() 校验、
 * 成功跳 StoreActivity、失败弹 AlertDialog（文案与现状一致）。
 */
final class ModelStoreComponent implements ComponentController {

    private HostEnv env;
    private View root;
    private boolean storeChecking;
    private boolean detached;

    @Override
    public void onAttach(final HostEnv env, View root) {
        this.env = env;
        this.detached = false;
        this.storeChecking = false;
        this.root = root;
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openModelStore(env);
            }
        });
    }

    private void openModelStore(final HostEnv host) {
        if (storeChecking || detached) {
            return;
        }
        storeChecking = true;
        host.toast("正在校验设备连接…");
        final ApiClient active = new ApiClient(host.baseUrl());
        host.io().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    active.state();
                    host.postUi(new Runnable() {
                        @Override
                        public void run() {
                            if (detached) {
                                return;
                            }
                            storeChecking = false;
                            host.context().startActivity(new Intent(host.context(), StoreActivity.class));
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    host.postUi(new Runnable() {
                        @Override
                        public void run() {
                            if (detached) {
                                return;
                            }
                            storeChecking = false;
                            new AlertDialog.Builder(host.context())
                                    .setTitle("无法打开模型仓库")
                                    .setMessage("未连接 YU 系统后台：" + e.getMessage())
                                    .setPositiveButton(R.string.action_confirm_done, null)
                                    .show();
                        }
                    });
                }
            }
        });
    }

    @Override
    public void onState(JSONObject payload, String error, String baseUrl) {
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
    }

    @Override
    public void onDetach() {
        detached = true;
        storeChecking = false;
        if (root != null) {
            root.setOnClickListener(null);
            root = null;
        }
        env = null;
    }
}
