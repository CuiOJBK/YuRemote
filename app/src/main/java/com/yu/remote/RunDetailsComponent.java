package com.yu.remote;

import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 绿组件「运行详情」（方案 B §4.4）：原 DeviceActivity.renderDetails() 中 perf/license/error 三段解析，逐字迁移。
 * 只在 onState 写值；失败态三项均为 "--"；payload 缺 state 字段时保持原值（同原 renderDetails 提前 return 行为）。
 */
final class RunDetailsComponent implements ComponentController {

    private TextView perfValue;
    private TextView licenseValue;
    private TextView errorValue;

    @Override
    public void onAttach(HostEnv env, View root) {
        perfValue = (TextView) root.findViewById(R.id.comp_run_details_perf);
        licenseValue = (TextView) root.findViewById(R.id.comp_run_details_license);
        errorValue = (TextView) root.findViewById(R.id.comp_run_details_error);
    }

    @Override
    public void onState(JSONObject payload, String error, String baseUrl) {
        if (error != null || payload == null) {
            if (perfValue != null) {
                perfValue.setText("--");
            }
            if (licenseValue != null) {
                licenseValue.setText("--");
            }
            if (errorValue != null) {
                errorValue.setText("--");
            }
            return;
        }
        JSONObject runtime = payload.optJSONObject("state");
        if (runtime == null) {
            // 原 renderDetails 在缺 state 字段时只改状态卡并提前返回；运行详情保持原值
            return;
        }
        boolean running = runtime.optBoolean("running", false);
        JSONObject detection = runtime.optJSONObject("detection");
        JSONObject latency = runtime.optJSONObject("latency");
        JSONObject capture = runtime.optJSONObject("capture");
        JSONObject license = runtime.optJSONObject("license");

        String perf = "推理线程空闲";
        if (running && detection != null) {
            perf = String.format(java.util.Locale.CHINA, "推理 %.0f 帧/秒 · %.1f ms",
                    detection.optDouble("inference_fps", 0), detection.optDouble("inference_ms", 0));
            if (capture != null) {
                perf += String.format(java.util.Locale.CHINA, " · 采集 %.0f 帧/秒",
                        capture.optDouble("capture_fps", 0));
            }
            if (latency != null) {
                perf += String.format(java.util.Locale.CHINA, " · 端到端 %.1f ms",
                        latency.optDouble("preprocess_to_track_ms", 0));
            }
        }
        if (perfValue != null) {
            perfValue.setText(perf);
        }

        boolean valid = license != null && license.optBoolean("valid", false);
        if (licenseValue != null) {
            licenseValue.setText(valid ? "授权有效" : "未激活 / 已失效");
        }

        String lastError = runtime.optString("last_error", "");
        if (errorValue != null) {
            errorValue.setText(TextUtils.isEmpty(lastError) ? "无" : lastError);
        }
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
    }

    @Override
    public void onDetach() {
        perfValue = null;
        licenseValue = null;
        errorValue = null;
    }
}
