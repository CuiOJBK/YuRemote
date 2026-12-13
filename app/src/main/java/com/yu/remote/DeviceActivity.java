package com.yu.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 设备管理页（方案一从首页下沉的维护功能）：
 * 网页控制中心入口、资产包导入导出、运行详情（性能 / 授权 / 最后错误）、操作日志。
 *
 * 重启 / 关机按需求回到首页顶栏原位；这里沿用各 Activity 自带 ApiClient 的既有模式。
 */
public class DeviceActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";
    private static final int REQUEST_ASSET_FILE = 2001;
    private static final long POLL_INTERVAL_MS = 3000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService netPool = Executors.newSingleThreadExecutor();
    private final LogPanel logPanel = LogPanel.shared();

    private ApiClient client;
    private TextView statusText;
    private TextView statusDetail;
    private TextView perfValue;
    private TextView licenseValue;
    private TextView errorValue;
    private TextView logView;
    private View exportAssetsButton;
    private View importAssetsButton;

    private boolean assetBusy;
    private boolean polling;
    private Dialog simDialog;
    private Dialog exportDoneDialog;
    private String pendingExportPath;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling || isFinishing()) {
                return;
            }
            fetchDetails();
            main.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_device);
        ThemeKit.applyWindow(this);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        statusText = (TextView) findViewById(R.id.statusText);
        statusDetail = (TextView) findViewById(R.id.statusDetail);
        perfValue = (TextView) findViewById(R.id.perfValue);
        licenseValue = (TextView) findViewById(R.id.licenseValue);
        errorValue = (TextView) findViewById(R.id.errorValue);
        logView = (TextView) findViewById(R.id.logView);
        logPanel.attach(logView);
        exportAssetsButton = findViewById(R.id.exportAssetsButton);
        importAssetsButton = findViewById(R.id.importAssetsButton);

        statusDetail.setText(client.baseUrl());

        findViewById(R.id.deviceBackButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        findViewById(R.id.webConsoleEntry).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(DeviceActivity.this, WebConsoleActivity.class));
            }
        });

        exportAssetsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startExportAssets();
            }
        });
        importAssetsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickAssetBundle();
            }
        });

    }

    @Override
    protected void onResume() {
        super.onResume();
        polling = true;
        main.removeCallbacks(pollTask);
        main.post(pollTask);
    }

    @Override
    protected void onPause() {
        polling = false;
        main.removeCallbacks(pollTask);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        polling = false;
        main.removeCallbacks(pollTask);
        netPool.shutdownNow();
        super.onDestroy();
    }

    /** 轻量状态回读：只刷新性能 / 授权 / 最后错误与状态行。 */
    private void fetchDetails() {
        netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject payload = client.state();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            renderDetails(payload);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            statusText.setText("未连接");
                            statusDetail.setText(e.getMessage());
                            perfValue.setText("--");
                            licenseValue.setText("--");
                            errorValue.setText("--");
                        }
                    });
                }
            }
        });
    }

    private void renderDetails(JSONObject payload) {
        JSONObject runtime = payload == null ? null : payload.optJSONObject("state");
        if (runtime == null) {
            statusText.setText("状态异常");
            statusDetail.setText("返回数据缺少 state 字段");
            return;
        }
        boolean running = runtime.optBoolean("running", false);
        String state = runtime.optString("status", running ? "running" : "stopped");
        statusText.setText("设备 " + stateLabel(state, running));
        statusDetail.setText(client.baseUrl());

        JSONObject detection = runtime.optJSONObject("detection");
        JSONObject latency = runtime.optJSONObject("latency");
        JSONObject capture = runtime.optJSONObject("capture");
        JSONObject license = runtime.optJSONObject("license");

        String perf = "推理线程空闲";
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

    // ------------------------------------------------------------ 资产包

    private void startExportAssets() {
        showAssetConfirm(true, new Runnable() {
            @Override
            public void run() {
                performExportAssets();
            }
        });
    }

    private void pickAssetBundle() {
        showAssetConfirm(false, new Runnable() {
            @Override
            public void run() {
                performPickAssetBundle();
            }
        });
    }

    /** 资产操作二次确认弹窗：只有确认按钮才是唯一入口。 */
    private void showAssetConfirm(final boolean export, final Runnable onConfirm) {
        if (isFinishing()) {
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_asset_confirm, null);
        dialog.setContentView(content);

        ((TextView) content.findViewById(R.id.assetConfirmTitle)).setText(
                export ? R.string.dialog_asset_confirm_export_title
                        : R.string.dialog_asset_confirm_import_title);
        ((TextView) content.findViewById(R.id.assetConfirmScope)).setText(
                export ? R.string.dialog_asset_scope_export : R.string.dialog_asset_scope_import);
        ((TextView) content.findViewById(R.id.assetConfirmRisk)).setText(
                export ? R.string.dialog_asset_risk_export : R.string.dialog_asset_risk_import);

        content.findViewById(R.id.assetConfirmCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        content.findViewById(R.id.assetConfirmOk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                onConfirm.run();
            }
        });
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
    }

    private void performExportAssets() {
        if (assetBusy) {
            toast("有操作正在进行，请稍候");
            return;
        }
        assetBusy = true;
        setActionButtonsEnabled(false);
        showProgressDialog(getString(R.string.status_exporting_assets), "正在从设备读取资产包…");
        log("开始导出资产包");
        final ApiClient activeClient = client;
        new Thread(new Runnable() {
            @Override
            public void run() {
                AssetBackup.export(DeviceActivity.this, activeClient, new AssetBackup.Callback() {
                    @Override
                    public void onStage(final String text, final int percent) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                updateProgressDialog(getString(R.string.status_exporting_assets), text);
                            }
                        });
                    }

                    @Override
                    public void onProgress(final long done, final long total) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                String size = total > 0
                                        ? (done * 100 / total) + "% · " + (done / 1024 / 1024) + " MB"
                                        : (done / 1024) + " KB";
                                updateProgressDialog(getString(R.string.status_exporting_assets), size);
                            }
                        });
                    }

                    @Override
                    public void onSuccess(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                finishAssetAction();
                                log("已导出到 " + message);
                                showExportDoneDialog(message);
                            }
                        });
                    }

                    @Override
                    public void onError(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                finishAssetAction();
                                toast(message);
                                log("导出失败：" + message);
                            }
                        });
                    }
                });
            }
        }, "asset-export").start();
    }

    private void performPickAssetBundle() {
        if (assetBusy) {
            toast("有操作正在进行，请稍候");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_ASSET_FILE);
        } catch (RuntimeException e) {
            toast("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_ASSET_FILE || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri != null) {
            startImportAssets(uri);
        }
    }

    private void startImportAssets(final Uri uri) {
        assetBusy = true;
        setActionButtonsEnabled(false);
        showProgressDialog(getString(R.string.status_importing_assets), "正在上传资产包…");
        log("开始导入资产包");
        final ApiClient activeClient = client;
        new Thread(new Runnable() {
            @Override
            public void run() {
                AssetBackup.importBundle(DeviceActivity.this, activeClient, uri, new AssetBackup.Callback() {
                    @Override
                    public void onStage(final String text, final int percent) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                updateProgressDialog(getString(R.string.status_importing_assets), text);
                            }
                        });
                    }

                    @Override
                    public void onProgress(long done, long total) {
                        // 阶段文案里已经带百分比，这里不重复刷新
                    }

                    @Override
                    public void onSuccess(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                finishAssetAction();
                                toast("导入完成");
                                log(message);
                                fetchDetails();
                            }
                        });
                    }

                    @Override
                    public void onError(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                finishAssetAction();
                                toast(message);
                                log("导入失败：" + message);
                            }
                        });
                    }
                });
            }
        }, "asset-import").start();
    }

    /** 导出完成后的强制确认弹窗：点遮罩和返回键都关不掉。 */
    private void showExportDoneDialog(final String path) {
        if (isFinishing() || path == null) {
            return;
        }
        pendingExportPath = path;
        if (exportDoneDialog != null && exportDoneDialog.isShowing()) {
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_export_done, null);
        dialog.setContentView(content);
        ((TextView) content.findViewById(R.id.exportPathText)).setText(path);
        content.findViewById(R.id.exportDoneConfirm).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pendingExportPath = null;
                exportDoneDialog = null;
                dialog.dismiss();
            }
        });
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        exportDoneDialog = dialog;
        dialog.show();
    }

    private void finishAssetAction() {
        assetBusy = false;
        dismissSimDialog();
        setActionButtonsEnabled(true);
    }

    // ------------------------------------------------------------ 对话框与工具

    private void showProgressDialog(String titleText, String detailText) {
        dismissSimDialog();
        View content = getLayoutInflater().inflate(R.layout.dialog_simulate, null);
        ((TextView) content.findViewById(R.id.simTitle)).setText(titleText);
        ((TextView) content.findViewById(R.id.simDetail)).setText(detailText);
        simDialog = new Dialog(this);
        simDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        simDialog.setContentView(content);
        simDialog.setCancelable(false);
        simDialog.setCanceledOnTouchOutside(false);
        simDialog.show();
        Window window = simDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.6f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            window.setLayout(dp(236), WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private void updateProgressDialog(String titleText, String detailText) {
        if (simDialog == null) {
            return;
        }
        View view = simDialog.getWindow() == null ? null : simDialog.getWindow().getDecorView();
        if (view == null) {
            return;
        }
        TextView title = (TextView) view.findViewById(R.id.simTitle);
        TextView detail = (TextView) view.findViewById(R.id.simDetail);
        if (title != null) {
            title.setText(titleText);
        }
        if (detail != null) {
            detail.setText(detailText);
        }
    }

    private void dismissSimDialog() {
        if (simDialog == null) {
            return;
        }
        try {
            if (simDialog.isShowing()) {
                simDialog.dismiss();
            }
        } catch (Exception ignored) {
            // 窗口已销毁
        }
        simDialog = null;
    }

    private void setActionButtonsEnabled(boolean enabled) {
        setButtonEnabled(exportAssetsButton, enabled);
        setButtonEnabled(importAssetsButton, enabled);
    }

    private static void setButtonEnabled(View view, boolean enabled) {
        if (view != null) {
            view.setEnabled(enabled);
            view.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    private void log(String line) {
        logPanel.add(line);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 供布局引用，保持与其它 Activity 一致的图标加载方式。 */
    @SuppressWarnings("unused")
    private void bindIcon(ImageView view, int resId) {
        view.setImageResource(resId);
    }
}
