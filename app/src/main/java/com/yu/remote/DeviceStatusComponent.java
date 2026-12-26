package com.yu.remote;

import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 绿组件「设备状态卡」（方案 B §4.4）：原设备页状态行卡片 + stateLabel() 逐字迁移。
 * attach 先显示 baseUrl；成功写「设备 X / baseUrl」；失败「未连接 / error」；缺 state 字段「状态异常 / 返回数据缺少 state 字段」。
 */
final class DeviceStatusComponent implements ComponentController {

    private TextView titleView;
    private TextView detailView;

    @Override
    public void onAttach(HostEnv env, View root) {
        titleView = (TextView) root.findViewById(R.id.comp_device_status_title);
        detailView = (TextView) root.findViewById(R.id.comp_device_status_detail);
        String baseUrl = env == null ? null : env.baseUrl();
        if (detailView != null) {
            detailView.setText(baseUrl == null ? "" : baseUrl);
        }
    }

    @Override
    public void onState(JSONObject payload, String error, String baseUrl) {
        if (payload == null) {
            if (titleView != null) {
                titleView.setText("未连接");
            }
            if (detailView != null) {
                detailView.setText(error == null ? "" : error);
            }
            return;
        }
        JSONObject runtime = payload.optJSONObject("state");
        if (runtime == null) {
            if (titleView != null) {
                titleView.setText("状态异常");
            }
            if (detailView != null) {
                detailView.setText("返回数据缺少 state 字段");
            }
            return;
        }
        boolean running = runtime.optBoolean("running", false);
        String state = runtime.optString("status", running ? "running" : "stopped");
        if (titleView != null) {
            titleView.setText("设备 " + stateLabel(state, running));
        }
        if (detailView != null) {
            detailView.setText(baseUrl == null ? "" : baseUrl);
        }
    }

    private static String stateLabel(String state, boolean running) {
        if (running) {
            return "运行中";
        }
        if ("starting".equals(state)) {
            return "启动中";
        }
        if ("error".equals(state)) {
            return "运行故障";
        }
        return "空闲";
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
    }

    @Override
    public void onDetach() {
        titleView = null;
        detailView = null;
    }
}
