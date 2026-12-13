import io, sys

BASE = "C:/Users/99541/WorkBuddy/2026-11-27-22-01-53/YuRemote/app/src/main/java/com/yu/remote/"
P = BASE + "MainActivity.java"
s = io.open(P, encoding="utf-8").read()

def rep(old, new, expect=1):
    global s
    n = s.count(old)
    if n != expect:
        print("!! 匹配 %d 处（期望 %d）: %r" % (n, expect, old[:90]))
        sys.exit(1)
    s = s.replace(old, new)

# ---- PowerGuard 新建 ----
io.open(BASE + "PowerGuard.java", "w", encoding="utf-8", newline="").write(
"""package com.yu.remote;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 电源动作的跨页面标记：设备管理页下发重启 / 关机时置位，
 * 首页据此抑制自动适配与失败态渲染，避免重启期间白扫 254 台主机。
 */
final class PowerGuard {

    /** 电源动作进行中（含等待重连），期间忽略重复点击。 */
    static final AtomicBoolean ACTION_BUSY = new AtomicBoolean(false);
    /** 电源动作过渡期：设备重启 / 关机导致的连接抖动不算真实故障。 */
    static final AtomicBoolean TRANSITION = new AtomicBoolean(false);

    private PowerGuard() {
    }

    static boolean blocked() {
        return ACTION_BUSY.get() || TRANSITION.get();
    }
}
""")

# ---- 预览偏好键 ----
rep("    private static final int REQUEST_SCAN = 1001;",
"""    private static final int REQUEST_SCAN = 1001;
    /** 预览手动开关（P0-1 设置项）。 */
    private static final String KEY_PREVIEW_ENABLED = "preview_enabled";
    /** 移动数据下是否已确认开启预览，只问一次。 */
    private static final String KEY_PREVIEW_MOBILE_OK = "preview_mobile_ok";""")

# ---- onDestroy：重连等待线程已归设备页 ----
rep("""        rebootWaitCancelled.set(true);
        Thread waiter = rebootWaitThread;
        if (waiter != null) {
            waiter.interrupt();
        }
        MdnsResolver.release();""",
"""        MdnsResolver.release();""")

# ---- 电源标记改为跨页面 PowerGuard ----
rep("if (actionBusy || adapting || powerActionBusy || powerTransition) {",
    "if (actionBusy || adapting || PowerGuard.blocked()) {")
rep("if (adapting || actionBusy || powerActionBusy) {",
    "if (adapting || actionBusy || PowerGuard.ACTION_BUSY.get()) {")
rep("if (!interactive && powerTransition) {",
    "if (!interactive && PowerGuard.TRANSITION.get()) {")
rep("powerTransition = false;", "PowerGuard.TRANSITION.set(false);", expect=4)
rep("if (powerTransition) {", "if (PowerGuard.TRANSITION.get()) {")
rep("if (consecutiveFailures >= 3 && !adapting && !cooling && !powerTransition",
    "if (consecutiveFailures >= 3 && !adapting && !cooling && !PowerGuard.TRANSITION.get()")

# ---- 现场保存里去掉资产弹窗字段 ----
rep('        outState.putString("pendingExportPath", pendingExportPath);\n', "")

# ---- 连接失败态：不再写详情区，改为连接条 + 预览占位 ----
rep("""                            statusText.setText("未连接");
                            statusDetail.setText(e.getMessage());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_dot_idle));
                            modelValue.setText("--");
                            perfValue.setText("--");
                            licenseValue.setText("--");
                            errorValue.setText(e.getMessage());""",
"""                            statusText.setText("未连接");
                            statusDetail.setText(e.getMessage());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_dot_idle));
                            modelValue.setText("--");
                            metricFpsValue.setText("--");
                            metricLatencyValue.setText("--");
                            metricTempValue.setText("--");
                            renderConnection(false, e.getMessage());
                            updatePreviewForState(false);""")

rep("""                            errorValue.setText(e.getMessage());
                            statusText.setText(title);
                            statusDetail.setText("HTTP " + e.status());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_danger));""",
"""                            statusText.setText(title);
                            statusDetail.setText("HTTP " + e.status());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_danger));
                            renderConnection(false, title);
                            updatePreviewForState(false);""")

# ---- applyRuntime：详情三行 → 指标条 + 连接条 ----
rep("""        String perf = "推理线程空闲";
        if (running && detection != null) {
            perf = String.format(Locale.CHINA, "推理 %.0f 帧/秒 · %.1f ms",
                    detection.optDouble("inference_fps", 0), detection.optDouble("inference_ms", 0));
            if (capture != null) {
                perf += String.format(Locale.CHINA, " · 采集 %.0f 帧/秒",
                        capture.optDouble("capture_fps", 0));
            }
            if (latency != null) {
                perf += String.format(Locale.CHINA, " · 端到端 %.1f ms",
                        latency.optDouble("preprocess_to_track_ms", 0));
            }
        }
        perfValue.setText(perf);

        boolean valid = license != null && license.optBoolean("valid", false);
        licenseValue.setText(valid ? "授权有效" : "未激活 / 已失效");

        String lastError = runtime.optString("last_error", "");
        errorValue.setText(TextUtils.isEmpty(lastError) ? "无" : lastError);

        renderToggle(state, running);""",
"""        // 方案一指标条：帧率 / 延迟 / 温度（运行状态在 statusText）
        metricFpsValue.setText(running && detection != null
                ? String.format(Locale.CHINA, "%.0f", detection.optDouble("inference_fps", 0))
                : "--");
        metricLatencyValue.setText(running && latency != null
                ? String.format(Locale.CHINA, "%.0f ms", latency.optDouble("preprocess_to_track_ms", 0))
                : "--");
        metricTempValue.setText(formatTemperature(runtime));

        String lastError = runtime.optString("last_error", "");
        renderConnection(true, TextUtils.isEmpty(lastError) ? "运行正常" : lastError);
        updatePreviewForState(running);

        renderToggle(state, running);""")

# ---- 追加预览 / 连接条方法 ----
methods = '''
    // ------------------------------------------------------------ 低帧预览（P0-1）

    /**
     * 预览开关语义（P0-P1 清单 §2 + 手动开关需求）：
     *   开关关 → 一律不拉流，显示「预览已关闭」；
     *   开关开 + 前台 + 运行中 +（WiFi 或已确认移动数据）→ 拉流；
     *   停止推理 → 显示「预览未输出」，不空转解码；
     *   移动数据只问一次，答案持久化。
     */
    private void initPreview() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        previewEnabled = prefs.getBoolean(KEY_PREVIEW_ENABLED, true);
        previewMobileConfirmed = prefs.getBoolean(KEY_PREVIEW_MOBILE_OK, false);
        previewSwitch.setChecked(previewEnabled);
        previewSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                previewEnabled = isChecked;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_PREVIEW_ENABLED, isChecked).apply();
                log(isChecked ? "预览已开启" : "预览已关闭");
                refreshPreview();
            }
        });
        previewContainer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastFrame != null) {
                    showFullscreenPreview();
                }
            }
        });
        mjpeg = new MjpegView(previewView, client, new MjpegView.Callback() {
            @Override
            public void onFrame() {
                previewRunning = true;
                previewPlaceholder.setVisibility(View.GONE);
                previewStatusText.setText("直播中");
                android.graphics.drawable.Drawable drawable = previewView.getDrawable();
                if (drawable instanceof android.graphics.drawable.BitmapDrawable) {
                    lastFrame = ((android.graphics.drawable.BitmapDrawable) drawable).getBitmap();
                }
            }

            @Override
            public void onError(String message) {
                previewStatusText.setText(message);
                if (lastFrame == null) {
                    previewPlaceholder.setVisibility(View.VISIBLE);
                    previewPlaceholder.setText(getString(R.string.preview_connecting));
                }
            }
        });
        refreshPreview();
    }

    /** 连接条 / 配置面板的展开收起（未连接时自动展开）。 */
    private void setConfigPanelVisible(boolean show) {
        configPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        TextView chevron = (TextView) findViewById(R.id.connectionChevron);
        if (chevron != null) {
            chevron.setText(show ? "\\u2304" : getString(R.string.glyph_chevron_right));
        }
    }

    private void renderConnection(boolean connected, String detail) {
        setConnectionDot(connected
                ? ThemeKit.color(this, R.attr.yu_ok)
                : ThemeKit.color(this, R.attr.yu_danger));
        connectionLabel.setText(connected ? client.baseUrl() : getString(R.string.status_disconnected));
        connectionDetail.setText(detail == null ? "" : detail);
        // 方案一空状态引导：连不上就把连接配置摊开，别让用户找入口
        setConfigPanelVisible(!connected);
    }

    private void setConnectionDot(int color) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        connectionDot.setBackground(dot);
    }

    /** 温度：优先 Hailo 传感器，其次风扇传感器。 */
    private String formatTemperature(JSONObject runtime) {
        JSONObject hailo = runtime.optJSONObject("hailo_temperature");
        if (hailo != null && hailo.optBoolean("available", false)) {
            double ts0 = hailo.optDouble("ts0_celsius", Double.NaN);
            double ts1 = hailo.optDouble("ts1_celsius", Double.NaN);
            double max = hailo.optDouble("max_celsius", Double.NaN);
            double value = !Double.isNaN(max) ? max
                    : (!Double.isNaN(ts0) ? ts0 : ts1);
            if (!Double.isNaN(value)) {
                return String.format(Locale.CHINA, "%.0f\\u00b0C", value);
            }
        }
        JSONObject fan = runtime.optJSONObject("fan_control");
        if (fan != null) {
            double value = fan.optDouble("temperature_celsius", Double.NaN);
            if (!Double.isNaN(value)) {
                return String.format(Locale.CHINA, "%.0f\\u00b0C", value);
            }
        }
        return "--";
    }

    /** 运行状态变化时决定预览行为：非 running 不空转解码。 */
    private void updatePreviewForState(boolean running) {
        runtimeActive = running;
        refreshPreview();
    }

    /** 预览总开关：综合手动开关 / 运行状态 / 网络类型 / 前后台决定是否拉流。 */
    private void refreshPreview() {
        if (mjpeg == null) {
            return;
        }
        if (!previewEnabled) {
            stopPreview();
            previewPlaceholder.setVisibility(View.VISIBLE);
            previewPlaceholder.setText(getString(R.string.preview_off));
            previewStatusText.setText("已关闭");
            return;
        }
        if (!runtimeActive) {
            stopPreview();
            previewPlaceholder.setVisibility(View.VISIBLE);
            previewPlaceholder.setText(getString(R.string.preview_idle));
            previewStatusText.setText("");
            return;
        }
        if (!isWifiOrConfirmedMobile()) {
            stopPreview();
            previewPlaceholder.setVisibility(View.VISIBLE);
            previewPlaceholder.setText("移动数据下预览未启用");
            previewStatusText.setText("等待 WiFi 或确认");
            return;
        }
        startPreview();
    }

    /** 前台 + WiFi 才默认开；移动数据弹一次确认，答案记住。 */
    private boolean isWifiOrConfirmedMobile() {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (manager == null) {
            return true;
        }
        Network network = manager.getActiveNetwork();
        if (network == null) {
            return true;
        }
        NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        if (caps == null) {
            return true;
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return true;
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            if (previewMobileConfirmed) {
                return true;
            }
            askMobilePreviewConsent();
            return false;
        }
        return true;
    }

    private void askMobilePreviewConsent() {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("移动数据下开启预览？")
                .setMessage("预览是持续 MJPEG 流，会消耗流量。仅本次会话记住选择，随时可在开关里关闭。")
                .setPositiveButton("开启", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        previewMobileConfirmed = true;
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putBoolean(KEY_PREVIEW_MOBILE_OK, true).apply();
                        refreshPreview();
                    }
                })
                .setNegativeButton("仅 WiFi", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        refreshPreview();
                    }
                })
                .show();
    }

    private void startPreview() {
        if (mjpeg == null || previewRunning) {
            return;
        }
        previewRunning = true;
        previewPlaceholder.setVisibility(lastFrame == null ? View.VISIBLE : View.GONE);
        if (lastFrame == null) {
            previewPlaceholder.setText(getString(R.string.preview_connecting));
        }
        previewStatusText.setText("连接中…");
        mjpeg.start();
    }

    private void stopPreview() {
        previewRunning = false;
        if (mjpeg != null) {
            mjpeg.stop();
        }
    }

    /** 点击预览区全屏查看最近一帧（清单要求：简单 Dialog 全屏即可）。 */
    private void showFullscreenPreview() {
        if (isFinishing() || lastFrame == null || (fullscreenDialog != null && fullscreenDialog.isShowing())) {
            return;
        }
        ImageView big = new ImageView(this);
        big.setScaleType(ImageView.ScaleType.FIT_CENTER);
        big.setImageBitmap(lastFrame);
        big.setBackgroundColor(ThemeKit.color(this, R.attr.yu_bg));
        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.setContentView(big);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        big.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        fullscreenDialog = dialog;
        dialog.show();
    }

    private void setDot(int color) {'''

rep("    private void setDot(int color) {", methods)

io.open(P, "w", encoding="utf-8", newline="").write(s)
print("补丁完成，行数:", s.count("\n"))
