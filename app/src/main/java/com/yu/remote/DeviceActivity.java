package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.Executor;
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
    private static final int REQUEST_UPLOAD_FILE = 2002;
    private static final long POLL_INTERVAL_MS = 3000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService netPool = Executors.newSingleThreadExecutor();
    private final LogPanel logPanel = LogPanel.shared();

    private ApiClient client;
    private LayoutConfigStore layoutStore;
    private ComponentHost componentHost;
    private LayoutEditController editController;
    private View exportAssetsButton;
    private View importAssetsButton;

    // 资产包上传到魔搭仓库（方案 A）
    private View uploadAssetsButton;
    private View uploadConfigButton;
    private View uploadProgressBox;
    private TextView uploadProgressText;
    private ProgressBar uploadProgressBar;
    private TextView uploadCancelButton;
    private boolean uploadPreparing;
    private boolean uploadDeleteLocalOnSuccess;
    private final BundleUploadManager.Listener uploadListener = new BundleUploadManager.Listener() {
        @Override
        public void onUploadStateChanged(BundleUploadManager.State state) {
            renderUploadState(state);
        }
    };

    // 从魔搭仓库下载资产包到本地（与上传同构）
    private View downloadAssetsButton;
    private View downloadProgressBox;
    private TextView downloadProgressText;
    private ProgressBar downloadProgressBar;
    private TextView downloadCancelButton;
    private boolean downloadPreparing;
    private final BundleDownloadManager.Listener downloadListener = new BundleDownloadManager.Listener() {
        @Override
        public void onDownloadStateChanged(BundleDownloadManager.State state) {
            renderDownloadState(state);
        }
    };

    private boolean assetBusy;
    /** 已写入操作日志的最近一次上传结果（避免 onResume 恢复显示时重复记日志）。 */
    private BundleUploadManager.Result lastLoggedUploadResult;
    /** 已写入操作日志的最近一次下载结果（同上）。 */
    private BundleDownloadManager.Result lastLoggedDownloadResult;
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
        layoutStore = ComponentHost.createStore(this);
        String failAttachKey = getIntent() == null ? null
                : getIntent().getStringExtra(ComponentHost.TEST_FAIL_ATTACH_EXTRA);
        ComponentHost.setTestFailAttachOnceKey(failAttachKey == null || failAttachKey.isEmpty() ? null : failAttachKey);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        exportAssetsButton = findViewById(R.id.exportAssetsButton);
        importAssetsButton = findViewById(R.id.importAssetsButton);
        uploadAssetsButton = findViewById(R.id.uploadAssetsButton);
        uploadConfigButton = findViewById(R.id.uploadConfigButton);
        uploadProgressBox = findViewById(R.id.uploadProgressBox);
        uploadProgressText = (TextView) findViewById(R.id.uploadProgressText);
        uploadProgressBar = (ProgressBar) findViewById(R.id.uploadProgressBar);
        uploadCancelButton = (TextView) findViewById(R.id.uploadCancelButton);
        downloadAssetsButton = findViewById(R.id.downloadAssetsButton);
        downloadProgressBox = findViewById(R.id.downloadProgressBox);
        downloadProgressText = (TextView) findViewById(R.id.downloadProgressText);
        downloadProgressBar = (ProgressBar) findViewById(R.id.downloadProgressBar);
        downloadCancelButton = (TextView) findViewById(R.id.downloadCancelButton);

        findViewById(R.id.deviceBackButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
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

        uploadConfigButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(DeviceActivity.this, BundleUploadConfigActivity.class));
            }
        });
        uploadAssetsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPickUploadAsset();
            }
        });
        uploadCancelButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BundleUploadManager.get().cancel();
            }
        });
        downloadAssetsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDownloadAssets();
            }
        });
        downloadCancelButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BundleDownloadManager.get().cancel();
            }
        });

        // 方案 B：设备页双宿区（upper/lower，被锁定的资产包区分隔）+ 布局编辑控制器
        Map<String, ViewGroup> zones = new LinkedHashMap<String, ViewGroup>();
        zones.put(ComponentRegistry.ZONE_UPPER, (ViewGroup) findViewById(R.id.deviceHostUpper));
        zones.put(ComponentRegistry.ZONE_LOWER, (ViewGroup) findViewById(R.id.deviceHostLower));
        HostEnv hostEnv = new HostEnv() {
            @Override
            public Context context() {
                return DeviceActivity.this;
            }

            @Override
            public String baseUrl() {
                return client.baseUrl();
            }

            @Override
            public void toast(String msg) {
                DeviceActivity.this.toast(msg);
            }

            @Override
            public void log(String line) {
                DeviceActivity.this.log(line);
            }

            @Override
            public void postUi(Runnable r) {
                main.post(r);
            }

            @Override
            public Executor io() {
                return netPool;
            }
        };
        componentHost = new ComponentHost(ComponentRegistry.PAGE_DEVICE, zones, hostEnv, layoutStore);
        componentHost.install();
        editController = new LayoutEditController(ComponentRegistry.PAGE_DEVICE,
                findViewById(R.id.deviceEditBar), componentHost, layoutStore,
                findScrollAncestor(findViewById(R.id.deviceHostUpper)));
    }

    /** 向上找宿主所在 ScrollView（编辑态拖拽边缘自动滚动；不新增布局 id）。 */
    private static ScrollView findScrollAncestor(View view) {
        if (view == null) {
            return null;
        }
        ViewParent parent = view.getParent();
        while (parent != null) {
            if (parent instanceof ScrollView) {
                return (ScrollView) parent;
            }
            if (!(parent instanceof View)) {
                return null;
            }
            parent = parent.getParent();
        }
        return null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        polling = true;
        main.removeCallbacks(pollTask);
        main.post(pollTask);
        // 上传在进程级单例中执行：回到页面时恢复进度/结果显示（切后台继续上传）
        BundleUploadManager.get().addListener(uploadListener);
        renderUploadState(BundleUploadManager.get().snapshot());
        BundleDownloadManager.get().addListener(downloadListener);
        renderDownloadState(BundleDownloadManager.get().snapshot());
        if (componentHost != null) {
            componentHost.dispatchResume();
        }
    }

    @Override
    protected void onPause() {
        polling = false;
        main.removeCallbacks(pollTask);
        BundleUploadManager.get().removeListener(uploadListener);
        BundleDownloadManager.get().removeListener(downloadListener);
        if (editController != null) {
            editController.onPause();
        }
        if (componentHost != null) {
            componentHost.dispatchPause();
        }
        super.onPause();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (editController != null) {
            editController.onPageTouch(ev);
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        if (editController != null && editController.handleBack()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (editController != null) {
            editController.onConfigurationChanged();
        }
    }

    @Override
    protected void onDestroy() {
        polling = false;
        main.removeCallbacks(pollTask);
        if (componentHost != null) {
            componentHost.dispose();
        }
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
                            if (componentHost != null) {
                                componentHost.dispatchState(payload, null, client.baseUrl());
                            }
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            if (componentHost != null) {
                                componentHost.dispatchState(null, e.getMessage(), client.baseUrl());
                            }
                        }
                    });
                }
            }
        });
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
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        if (requestCode == REQUEST_ASSET_FILE) {
            startImportAssets(uri);
        } else if (requestCode == REQUEST_UPLOAD_FILE) {
            onUploadAssetPicked(uri);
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

    // ------------------------------------------------------------ 资产包上传到魔搭仓库（方案 A）

    /** 设备管理页「上传本机资产包」：先查配置（8.1），未配置跳配置页且不发起网络请求，再选文件。 */
    private void startPickUploadAsset() {
        if (BundleUploadManager.get().isRunning() || uploadPreparing) {
            toast(getString(R.string.upload_busy));
            return;
        }
        BundleUploadConfig.Config cfg = BundleUploadConfig.load(this);
        if (TextUtils.isEmpty(cfg.repoId) || TextUtils.isEmpty(cfg.token)
                || BundleUploadRules.parseRepoId(cfg.repoId) == null) {
            toast(getString(R.string.upload_need_config));
            startActivity(new Intent(DeviceActivity.this, BundleUploadConfigActivity.class));
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_UPLOAD_FILE);
        } catch (RuntimeException e) {
            toast(getString(R.string.upload_pick_none));
        }
    }

    /** 文件选择器回传：读取文件名/大小并做前置校验（8.8），随后进入设备状态检查。 */
    private void onUploadAssetPicked(final Uri uri) {
        if (BundleUploadManager.get().isRunning() || uploadPreparing) {
            toast(getString(R.string.upload_busy));
            return;
        }
        String name = null;
        long size = -1;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (ni >= 0) {
                    name = cursor.getString(ni);
                }
                int si = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (si >= 0 && !cursor.isNull(si)) {
                    size = cursor.getLong(si);
                }
            }
        } catch (RuntimeException ignored) {
            // 部分文件提供方不支持查询
        }
        if (name == null || name.isEmpty()) {
            String last = uri.getLastPathSegment();
            name = last == null ? "" : last.substring(last.lastIndexOf('/') + 1);
        }
        if (size < 0) {
            try (android.content.res.AssetFileDescriptor fd =
                         getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (fd != null) {
                    size = fd.getLength();
                }
            } catch (Exception ignored) {
            }
        }
        if (size < 0) {
            showUploadMessage(getString(R.string.upload_pick_invalid, "无法读取文件大小"));
            return;
        }
        final String fileName = name;
        final long fileSize = size;
        String err = BundleUploadRules.validateLocalFile(fileName, fileSize);
        if (err != null) {
            showUploadMessage(getString(R.string.upload_pick_invalid, err));
            return;
        }
        // Q9：仅「导出目录/导出命名」的资产包在成功后删除；用户自选的其他文件默认保留（B2 默认）
        uploadDeleteLocalOnSuccess = isExportAssetFile(uri, fileName);
        precheckDeviceAndAsk(uri, fileName, fileSize);
    }

    /** 导出文件判定：资产包-*.assets 命名，或文档路径位于 Download/YUv2资产包/。 */
    private boolean isExportAssetFile(Uri uri, String name) {
        if (name != null && name.startsWith("资产包-")) {
            return true;
        }
        if (uri == null) {
            return false;
        }
        String text = uri.toString();
        return text.contains("YUv2资产包") || text.contains("YUv2%E8%B5%84%E4%BA%A7%E5%8C%85");
    }

    /** 设备状态检查（8.2 / 8.4）：离线或读取失败中止；运行中拦截并提示先停止。 */
    private void precheckDeviceAndAsk(final Uri uri, final String fileName, final long fileSize) {
        uploadPreparing = true;
        showUploadPreparing(R.string.upload_preparing);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                boolean running = false;
                try {
                    JSONObject state = client.state();
                    running = BundleUploadRules.isDeviceRunning(state);
                } catch (ApiClient.ApiException e) {
                    error = getString(R.string.upload_device_state_failed, e.getMessage());
                }
                final String finalError = error;
                final boolean finalRunning = running;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        uploadPreparing = false;
                        hideUploadBox();
                        if (isFinishing()) {
                            return;
                        }
                        if (finalError != null) {
                            showUploadMessage(finalError);
                            return;
                        }
                        if (finalRunning) {
                            showUploadMessage(getString(R.string.upload_device_running));
                            return;
                        }
                        showPrivacyDialog(uri, fileName, fileSize);
                    }
                });
            }
        }, "bundle-upload-precheck").start();
    }

    /** 隐私提示（Q12）：确认按钮强制 3 秒倒计时后才可点击。 */
    private void showPrivacyDialog(final Uri uri, final String fileName, final long fileSize) {
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.upload_privacy_title)
                .setMessage(R.string.upload_privacy_message)
                .setNegativeButton(R.string.upload_privacy_cancel, null)
                .setPositiveButton(R.string.upload_continue, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        startRepoPrecheck(uri, fileName, fileSize);
                    }
                })
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                final Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positive.setEnabled(false);
                positive.setText(getString(R.string.upload_countdown, 3));
                main.postDelayed(new Runnable() {
                    int remain = 3;

                    @Override
                    public void run() {
                        if (!dialog.isShowing()) {
                            return;
                        }
                        remain--;
                        if (remain > 0) {
                            positive.setText(getString(R.string.upload_countdown, remain));
                            main.postDelayed(this, 1000L);
                        } else {
                            positive.setText(R.string.upload_continue);
                            positive.setEnabled(true);
                        }
                    }
                }, 1000L);
            }
        });
        dialog.show();
    }

    /** 仓库可见性检查（仅私有仓库）→ 同名检查（仓库根目录下的同名文件，弹窗重命名或取消）。 */
    private void startRepoPrecheck(final Uri uri, final String fileName, final long fileSize) {
        uploadPreparing = true;
        showUploadPreparing(R.string.upload_preparing);
        final BundleUploadConfig.Config cfg = BundleUploadConfig.load(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                List<String> paths = null;
                try {
                    int visibility = ModelScopeWriteClient.getRepoVisibility(cfg.repoId, cfg.token);
                    if (visibility != ModelScopeWriteClient.VISIBILITY_PRIVATE) {
                        error = getString(R.string.upload_public_repo);
                    }
                } catch (ModelScopeWriteClient.WriteException e) {
                    error = e.getMessage();
                }
                if (error == null) {
                    try {
                        paths = ModelScopeWriteClient.listRepoPaths(cfg.repoId, cfg.token);
                    } catch (ModelScopeWriteClient.WriteException e) {
                        error = e.getMessage();
                    }
                }
                final String finalError = error;
                final List<String> finalPaths = paths;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        uploadPreparing = false;
                        if (isFinishing()) {
                            hideUploadBox();
                            return;
                        }
                        if (finalError != null) {
                            hideUploadBox();
                            showUploadMessage(finalError);
                            return;
                        }
                        String target = BundleUploadRules.targetPath(fileName);
                        if (finalPaths != null && finalPaths.contains(target)) {
                            hideUploadBox();
                            showDuplicateDialog(uri, fileName, fileSize, cfg, finalPaths);
                            return;
                        }
                        beginUpload(uri, fileName, fileSize, cfg);
                    }
                });
            }
        }, "bundle-upload-repo-check").start();
    }

    /** 同名文件（8.7 / Q10）：仓库根目录已有同名文件时弹窗提示，由用户选择重命名或取消，不静默覆盖。 */
    private void showDuplicateDialog(final Uri uri, final String fileName, final long fileSize,
                                     final BundleUploadConfig.Config cfg,
                                     final List<String> existingPaths) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.upload_duplicate_title)
                .setMessage(getString(R.string.upload_duplicate_message,
                        BundleUploadRules.targetPath(fileName)))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.upload_rename, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        showRenameDialog(uri, fileName, fileSize, cfg, existingPaths);
                    }
                })
                .show();
    }

    /** 重命名上传文件：只改仓库目标文件名，本地文件不改名、内容不变。 */
    private void showRenameDialog(final Uri uri, final String fileName, final long fileSize,
                                  final BundleUploadConfig.Config cfg,
                                  final List<String> existingPaths) {
        final EditText input = new EditText(this);
        input.setText(fileName);
        input.setSingleLine(true);
        input.setSelection(input.getText().length());
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.upload_rename_title)
                .setView(input)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.upload_rename_confirm, null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                String newName = input.getText().toString().trim();
                                String err = BundleUploadRules.validateTargetFileName(newName);
                                if (err != null) {
                                    toast(getString(R.string.upload_rename_invalid, err));
                                    return;
                                }
                                if (existingPaths.contains(
                                        BundleUploadRules.targetPath(newName))) {
                                    toast(getString(R.string.upload_rename_duplicate));
                                    return;
                                }
                                dialog.dismiss();
                                beginUpload(uri, newName, fileSize, cfg);
                            }
                        });
            }
        });
        dialog.show();
    }

    /** 启动后台上传（BundleUploadManager 单例；进度/结果通过 onUploadStateChanged 回传）。 */
    private void beginUpload(final Uri uri, final String targetFileName, final long fileSize,
                             final BundleUploadConfig.Config cfg) {
        boolean started = BundleUploadManager.get().start(this, cfg.repoId, cfg.token, uri,
                targetFileName, fileSize, uploadDeleteLocalOnSuccess);
        if (!started) {
            toast(getString(R.string.upload_busy));
            return;
        }
        log("开始上传资产包到魔搭仓库：" + cfg.repoId);
        renderUploadState(BundleUploadManager.get().snapshot());
    }

    private void showUploadPreparing(int textRes) {
        uploadProgressBox.setVisibility(View.VISIBLE);
        uploadProgressBar.setProgress(0);
        uploadProgressText.setText(textRes);
        uploadCancelButton.setVisibility(View.GONE);
        refreshUploadButtons();
    }

    private void hideUploadBox() {
        uploadProgressBox.setVisibility(View.GONE);
        refreshUploadButtons();
    }

    private void refreshUploadButtons() {
        boolean running = BundleUploadManager.get().isRunning();
        setButtonEnabled(uploadAssetsButton, !running && !uploadPreparing);
        setButtonEnabled(uploadConfigButton, !running);
    }

    /** 上传状态/结果显示（后台上传与会话恢复共用）。 */
    private void renderUploadState(BundleUploadManager.State st) {
        if (uploadProgressBox == null) {
            return;
        }
        if (!st.running && st.result == null) {
            uploadProgressBox.setVisibility(View.GONE);
            refreshUploadButtons();
            return;
        }
        uploadProgressBox.setVisibility(View.VISIBLE);
        if (st.running) {
            uploadProgressBar.setProgress(st.progress);
            uploadProgressText.setText(st.message);
            uploadCancelButton.setVisibility(View.VISIBLE);
            uploadCancelButton.setEnabled(true);
            uploadCancelButton.setText(R.string.upload_cancel);
            refreshUploadButtons();
            return;
        }
        BundleUploadManager.Result r = st.result;
        uploadCancelButton.setVisibility(View.GONE);
        if (r.ok) {
            uploadProgressBar.setProgress(100);
            StringBuilder sb = new StringBuilder(getString(R.string.upload_success_summary,
                    r.repoId, r.targetPath, BundleUploadManager.formatSize(r.sizeBytes)));
            sb.append("\n");
            if (r.localDeleteRequested) {
                sb.append(getString(r.localDeleted
                        ? R.string.upload_local_deleted : R.string.upload_local_delete_failed));
            } else {
                sb.append(getString(R.string.upload_local_kept));
            }
            uploadProgressText.setText(sb.toString());
            if (r != lastLoggedUploadResult) {
                lastLoggedUploadResult = r;
                log("上传成功：" + r.repoId + "/" + r.targetPath);
            }
        } else if (r.cancelled) {
            uploadProgressBar.setProgress(0);
            uploadProgressText.setText(R.string.upload_cancelled);
            if (r != lastLoggedUploadResult) {
                lastLoggedUploadResult = r;
                log("已取消上传资产包");
            }
        } else {
            uploadProgressBar.setProgress(0);
            uploadProgressText.setText(getString(R.string.upload_failed, r.errorMessage));
            if (r != lastLoggedUploadResult) {
                lastLoggedUploadResult = r;
                log("上传失败：" + r.errorMessage);
            }
        }
        refreshUploadButtons();
    }

    private void showUploadMessage(String message) {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.upload_progress_title)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm_done, null)
                .show();
    }

    // ------------------------------------------------------------ 从魔搭仓库下载资产包到本地

    /** 设备管理页「从仓库下载资产包」：复用魔搭配置（未配置跳配置页），读取仓库中的 .assets 列表供选择。 */
    private void startDownloadAssets() {
        if (BundleDownloadManager.get().isRunning() || downloadPreparing) {
            toast(getString(R.string.download_busy));
            return;
        }
        final BundleUploadConfig.Config cfg = BundleUploadConfig.load(this);
        if (TextUtils.isEmpty(cfg.repoId) || TextUtils.isEmpty(cfg.token)
                || BundleUploadRules.parseRepoId(cfg.repoId) == null) {
            toast(getString(R.string.upload_need_config));
            startActivity(new Intent(DeviceActivity.this, BundleUploadConfigActivity.class));
            return;
        }
        downloadPreparing = true;
        showDownloadPreparing(R.string.download_listing);
        final String repoId = cfg.repoId;
        final String token = cfg.token;
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                List<ModelScopeWriteClient.AssetFile> files = null;
                try {
                    files = ModelScopeWriteClient.listAssetFiles(repoId, token);
                } catch (ModelScopeWriteClient.WriteException e) {
                    error = e.getMessage();
                }
                final String finalError = error;
                final List<ModelScopeWriteClient.AssetFile> finalFiles = files;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        downloadPreparing = false;
                        hideDownloadBox();
                        if (isFinishing()) {
                            return;
                        }
                        if (finalError != null) {
                            log("读取仓库资产包失败：" + finalError);
                            showDownloadMessage(getString(R.string.download_list_failed, finalError));
                            return;
                        }
                        if (finalFiles == null || finalFiles.isEmpty()) {
                            showDownloadMessage(getString(R.string.download_none_in_repo));
                            return;
                        }
                        showDownloadAssetPicker(repoId, token, finalFiles);
                    }
                });
            }
        }, "bundle-download-list").start();
    }

    /** 资产包选择弹窗（与模型选择等弹窗同一套卡片风格）：列出仓库中全部 .assets，点击即开始下载。 */
    private void showDownloadAssetPicker(final String repoId, final String token,
                                         final List<ModelScopeWriteClient.AssetFile> files) {
        if (isFinishing()) {
            return;
        }
        final View content = getLayoutInflater().inflate(R.layout.dialog_bundle_download_picker, null);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);

        TextView subtitle = (TextView) content.findViewById(R.id.downloadPickerSubtitle);
        subtitle.setText(getString(R.string.download_picker_subtitle, repoId, files.size()));
        final LinearLayout list = (LinearLayout) content.findViewById(R.id.downloadPickerList);
        ScrollView scroll = (ScrollView) content.findViewById(R.id.downloadPickerScroll);
        content.findViewById(R.id.downloadPickerCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        int estimatedHeight = 0;
        for (int i = 0; i < files.size(); i++) {
            final ModelScopeWriteClient.AssetFile f = files.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(52));
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackgroundResource(R.drawable.bg_model_row);
            row.setClickable(true);

            TextView name = new TextView(this);
            name.setText(f.fileName());
            name.setTextSize(15);
            name.setTextColor(ThemeKit.color(this, R.attr.yu_text_primary));
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            row.addView(name);

            TextView meta = new TextView(this);
            meta.setText(getString(R.string.download_asset_item, f.path,
                    BundleUploadManager.formatSize(f.size)));
            meta.setTextSize(11);
            meta.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            meta.setMaxLines(1);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            meta.setPadding(0, dp(2), 0, 0);
            row.addView(meta);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    onDownloadAssetChosen(repoId, token, f);
                }
            });
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(2);
            list.addView(row, rowParams);
            estimatedHeight += dp(54);
        }
        // 列表超过 400dp 时固定高度，避免弹窗顶出屏幕
        int maxHeight = dp(400);
        scroll.getLayoutParams().height = Math.min(estimatedHeight + dp(8), maxHeight);

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.68f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 用户指定资产包后直接开始后台下载（保存位置与「导出资产包」相同：Download/YUv2资产包/）。 */
    private void onDownloadAssetChosen(String repoId, String token,
                                       ModelScopeWriteClient.AssetFile file) {
        if (file == null || TextUtils.isEmpty(repoId) || TextUtils.isEmpty(token)) {
            return;
        }
        startBundleDownload(repoId, token, file);
    }

    private void startBundleDownload(String repoId, String token,
                                     ModelScopeWriteClient.AssetFile file) {
        boolean started = BundleDownloadManager.get().start(this, repoId, token, file.path,
                file.size, file.sha256, BundleDownloadRules.suggestLocalFileName(file.path));
        if (!started) {
            toast(getString(R.string.download_busy));
            return;
        }
        log("开始从仓库下载资产包：" + repoId + "/" + file.path);
        renderDownloadState(BundleDownloadManager.get().snapshot());
    }

    private void showDownloadPreparing(int textRes) {
        downloadProgressBox.setVisibility(View.VISIBLE);
        downloadProgressBar.setProgress(0);
        downloadProgressText.setText(textRes);
        downloadCancelButton.setVisibility(View.GONE);
        refreshDownloadButtons();
    }

    private void hideDownloadBox() {
        downloadProgressBox.setVisibility(View.GONE);
        refreshDownloadButtons();
    }

    private void refreshDownloadButtons() {
        boolean running = BundleDownloadManager.get().isRunning();
        setButtonEnabled(downloadAssetsButton, !running && !downloadPreparing);
    }

    /** 下载状态 / 结果显示（与后台上传共用同一套展示风格）。 */
    private void renderDownloadState(BundleDownloadManager.State st) {
        if (downloadProgressBox == null) {
            return;
        }
        if (!st.running && st.result == null) {
            downloadProgressBox.setVisibility(View.GONE);
            refreshDownloadButtons();
            return;
        }
        downloadProgressBox.setVisibility(View.VISIBLE);
        if (st.running) {
            downloadProgressBar.setProgress(st.progress);
            downloadProgressText.setText(st.message);
            downloadCancelButton.setVisibility(View.VISIBLE);
            downloadCancelButton.setEnabled(true);
            downloadCancelButton.setText(R.string.download_cancel);
            refreshDownloadButtons();
            return;
        }
        BundleDownloadManager.Result r = st.result;
        downloadCancelButton.setVisibility(View.GONE);
        if (r.ok) {
            downloadProgressBar.setProgress(100);
            downloadProgressText.setText(getString(R.string.download_success_summary,
                    r.repoId, r.path, BundleUploadManager.formatSize(r.sizeBytes),
                    TextUtils.isEmpty(r.savedPath) ? r.savedName : r.savedPath));
            if (r != lastLoggedDownloadResult) {
                lastLoggedDownloadResult = r;
                log("下载成功：" + r.savedPath);
            }
        } else if (r.cancelled) {
            downloadProgressBar.setProgress(0);
            downloadProgressText.setText(R.string.download_cancelled);
            if (r != lastLoggedDownloadResult) {
                lastLoggedDownloadResult = r;
                log("已取消下载资产包");
            }
        } else {
            downloadProgressBar.setProgress(0);
            downloadProgressText.setText(getString(R.string.download_failed, r.errorMessage));
            if (r != lastLoggedDownloadResult) {
                lastLoggedDownloadResult = r;
                log("下载失败：" + r.errorMessage);
            }
        }
        refreshDownloadButtons();
    }

    private void showDownloadMessage(String message) {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.download_progress_title)
                .setMessage(message)
                .setPositiveButton(R.string.action_confirm_done, null)
                .show();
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
