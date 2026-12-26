package com.yu.remote;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONObject;

/** 绿组件「设备管理」入口（方案 B §4.4，仅首页白名单）：点击隐藏键盘并跳转 DeviceActivity（行为与原首页一致）。 */
final class DeviceAdminComponent implements ComponentController {

    private HostEnv env;
    private View root;

    @Override
    public void onAttach(final HostEnv env, View root) {
        this.env = env;
        this.root = root;
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard(env.context());
                env.context().startActivity(new Intent(env.context(), DeviceActivity.class));
            }
        });
    }

    /** 原 MainActivity.hideKeyboard() 的等价行为：无输入框时为空操作。 */
    private static void hideKeyboard(Context context) {
        if (!(context instanceof Activity)) {
            return;
        }
        try {
            View decor = ((Activity) context).getWindow().getDecorView();
            InputMethodManager imm = (InputMethodManager) context.getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (imm != null && decor != null) {
                imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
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
        if (root != null) {
            root.setOnClickListener(null);
            root = null;
        }
        env = null;
    }
}
