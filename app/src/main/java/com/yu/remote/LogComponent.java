package com.yu.remote;

import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

/** 绿组件「操作日志」（方案 B §4.4）：attach 即渲染 LogPanel 共享缓冲全部历史；detach 退订视图。 */
final class LogComponent implements ComponentController {

    private TextView view;

    @Override
    public void onAttach(HostEnv env, View root) {
        view = (TextView) root.findViewById(R.id.comp_log_view);
        if (view != null) {
            LogPanel.shared().attach(view);
        }
    }

    @Override
    public void onState(JSONObject payload, String error, String baseUrl) {
        // 日志组件忽略状态分发（仅随 LogPanel.add 广播刷新）
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
    }

    @Override
    public void onDetach() {
        if (view != null) {
            LogPanel.shared().detach(view);
            view = null;
        }
    }
}
