package com.yu.remote;

import android.content.Intent;
import android.view.View;

import org.json.JSONObject;

/** 绿组件「网页控制中心」入口（方案 B §4.4）：点击跳转 WebConsoleActivity，行为与原设备页一致。 */
final class WebConsoleComponent implements ComponentController {

    private HostEnv env;
    private View root;

    @Override
    public void onAttach(final HostEnv env, View root) {
        this.env = env;
        this.root = root;
        View entry = root.findViewById(R.id.comp_web_console_entry);
        if (entry == null) {
            entry = root;
        }
        this.root = entry;
        entry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                env.context().startActivity(new Intent(env.context(), WebConsoleActivity.class));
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
        if (root != null) {
            root.setOnClickListener(null);
            root = null;
        }
        env = null;
    }
}
