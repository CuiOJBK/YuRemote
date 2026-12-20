package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 模型商店：数据源为魔搭 ModelScope 公开仓库（{@link ModelScopeStore#REPO_ID}）。
 *
 * 流程约束：
 * 1. 打开页面先校验 YU 系统后台连接（GET /api/state），未连接或校验失败时不展示商店内容并提示用户；
 * 2. 模型下载严格串行：同一时间只下载一个，下载期间其余下载按钮全部禁用并显示进度；
 * 3. 下载完成且 SHA-256 校验通过后按钮变为「导入」；导入成功后删除对应的已下载模型文件。
 */
public class StoreActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";

    private final Handler main = new Handler(Looper.getMainLooper());
    private ApiClient client;

    private TextView statusView;
    private TextView retryButton;
    private LinearLayout listView;
    private LinearLayout filterBox;
    private Spinner categorySpinner;
    private Spinner formatSpinner;

    /** 商店内所有可导入的模型条目（按仓库内模型文件生成）。 */
    private final List<StoreItem> items = new ArrayList<StoreItem>();

    private boolean verifying;
    private boolean loading;
    private boolean downloading;
    private boolean importing;
    private boolean destroyed;
    private StoreItem downloadingItem;
    private Thread downloadThread;

    /** 列表筛选：null 表示「全部」。 */
    private String filterCategory;
    private String filterFormat;

    /** ONNX 导入时的转换动画弹窗与轮询。 */
    private Dialog conversionDialog;
    private TextView convTitleView;
    private TextView convPhaseView;
    private TextView convElapsedView;
    private TextView convNameView;
    private long convStartedAt;
    private boolean convPolling;

    /** 模型详情弹窗（点击下载后立即弹出；内含下载进度条与导入按钮）。 */
    private Dialog detailDialog;
    private StoreItem detailDialogItem;
    private ProgressBar detailProgress;
    private TextView detailStatus;
    private TextView detailImportButton;
    private TextView detailCloseButton;

    private static final int STATE_IDLE = 0;
    private static final int STATE_DOWNLOADING = 1;
    private static final int STATE_DOWNLOADED = 2;
    private static final int STATE_IMPORTING = 3;

    /** 单个可下载模型条目（按分类目录分组展示）。 */
    private static final class StoreItem {
        String category;
        String path;
        String fileName;
        long size;
        String sha256;
        File localModel;
        String labelsPath;
        String labelsFileName;
        long labelsSize;
        String labelsSha256;
        File localLabels;
        int state = STATE_IDLE;
        TextView actionButton;
        TextView stateText;
        ProgressBar progressBar;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_store);
        ThemeKit.applyWindow(this);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        // 进入模型商店时清理上次异常退出遗留的未删除下载文件（含 .part 半成品）
        ModelScopeStore.cleanupLocalFiles(new File(getCacheDir(), "store"));

        statusView = (TextView) findViewById(R.id.storeStatus);
        retryButton = (TextView) findViewById(R.id.storeRetry);
        listView = (LinearLayout) findViewById(R.id.storeList);
        filterBox = (LinearLayout) findViewById(R.id.storeFilterBox);
        categorySpinner = (Spinner) findViewById(R.id.storeCategorySpinner);
        formatSpinner = (Spinner) findViewById(R.id.storeFormatSpinner);
        AdapterView.OnItemSelectedListener filterListener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String picked = position == 0 ? null
                        : String.valueOf(parent.getItemAtPosition(position));
                if (parent == categorySpinner) {
                    if (picked == null ? filterCategory == null : picked.equals(filterCategory)) {
                        return;
                    }
                    filterCategory = picked;
                } else {
                    if (picked == null ? filterFormat == null : picked.equals(filterFormat)) {
                        return;
                    }
                    filterFormat = picked;
                }
                render();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // 无选中项时维持当前筛选状态
            }
        };
        categorySpinner.setOnItemSelectedListener(filterListener);
        formatSpinner.setOnItemSelectedListener(filterListener);

        findViewById(R.id.storeBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startVerify();
            }
        });

        startVerify();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        dismissDetailDialog();
        dismissConversionDialog();
        main.removeCallbacksAndMessages(null);
        if (downloadThread != null) {
            downloadThread.interrupt();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ 连接校验 + 读取目录

    /** 打开商店前先校验是否已连接 YU 系统后台；失败时不展示商店内容并给出重试。 */
    private void startVerify() {
        if (verifying) {
            return;
        }
        verifying = true;
        retryButton.setVisibility(View.GONE);
        listView.setVisibility(View.GONE);
        statusView.setText(getString(R.string.store_connecting));
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    client.state();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            verifying = false;
                            if (!destroyed) {
                                loadCatalog();
                            }
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            verifying = false;
                            if (destroyed) {
                                return;
                            }
                            showError(getString(R.string.store_not_connected, e.getMessage()));
                        }
                    });
                }
            }
        }, "store-verify").start();
    }

    private void showError(String message) {
        statusView.setText(message);
        retryButton.setVisibility(View.VISIBLE);
    }

    /** 读取 ModelScope 仓库文件列表并构建商品。 */
    private void loadCatalog() {
        if (loading) {
            return;
        }
        loading = true;
        statusView.setText(getString(R.string.store_loading));
        listView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONArray files = ModelScopeStore.fetchFiles();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            if (destroyed) {
                                return;
                            }
                            buildItems(files);
                            buildFilters();
                            render();
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            if (destroyed) {
                                return;
                            }
                            showError(getString(R.string.store_load_failed, e.getMessage()));
                        }
                    });
                }
            }
        }, "store-catalog").start();
    }

    /**
     * 模型文件判定：排除标签/说明/元数据/图片等非模型文件后，其余文件都纳入列表。
     * 已知格式分支：.rknn / .onnx / .hef / .engine；
     * 其它格式（未知格式）不归属任何分支，只在「全部」中兜底展示，不被过滤隐藏。
     */
    private static boolean isModelFile(String path) {
        String name = path;
        int slash = path.lastIndexOf('/');
        if (slash >= 0) {
            name = path.substring(slash + 1);
        }
        String lower = name.toLowerCase(Locale.US);
        if (lower.isEmpty() || lower.startsWith(".")) {
            return false; // 隐藏文件 / .gitattributes
        }
        String[] nonModel = {".txt", ".md", ".json", ".yaml", ".yml", ".csv", ".log",
                ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg", ".ico",
                ".pdf", ".py", ".sh", ".bat", ".html", ".htm", ".css", ".js"};
        for (String ext : nonModel) {
            if (lower.endsWith(ext)) {
                return false;
            }
        }
        return true;
    }

    /** 从仓库文件列表筛出模型文件，并配对同目录的类别 txt。 */
    private void buildItems(JSONArray files) {
        items.clear();
        Map<String, JSONObject> byPath = new LinkedHashMap<String, JSONObject>();
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) {
                continue;
            }
            String p = f.optString("Path", "");
            if (!p.isEmpty()) {
                byPath.put(p, f);
            }
        }
        for (Map.Entry<String, JSONObject> entry : byPath.entrySet()) {
            String path = entry.getKey();
            JSONObject f = entry.getValue();
            String type = f.optString("Type", "blob");
            if (!type.isEmpty() && !"blob".equals(type)) {
                continue; // 跳过目录项（tree）
            }
            if (!isModelFile(path)) {
                continue; // 非模型文件（标签 txt / 说明 md / 元数据等）跳过
            }
            StoreItem item = new StoreItem();
            item.path = path;
            int firstSlash = path.indexOf('/');
            item.category = firstSlash > 0 ? path.substring(0, firstSlash)
                    : getString(R.string.store_default_category);
            int lastSlash = path.lastIndexOf('/');
            item.fileName = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
            item.size = f.optLong("Size", 0L);
            item.sha256 = f.optString("Sha256", "");

            // 配对同目录下的类别标签：<同名>类别.txt 或 <同名>.txt
            String dir = lastSlash >= 0 ? path.substring(0, lastSlash + 1) : "";
            String base = item.fileName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
            JSONObject label = byPath.get(dir + base + "类别.txt");
            if (label == null) {
                label = byPath.get(dir + base + ".txt");
            }
            if (label != null) {
                item.labelsPath = label.optString("Path", "");
                item.labelsFileName = item.labelsPath.isEmpty() ? ""
                        : item.labelsPath.substring(item.labelsPath.lastIndexOf('/') + 1);
                item.labelsSize = label.optLong("Size", 0L);
                item.labelsSha256 = label.optString("Sha256", "");
            }
            item.localModel = localFileFor(path);
            item.localLabels = item.labelsPath == null ? null : localFileFor(item.labelsPath);
            if (item.localModel.exists() && item.localModel.length() == item.size) {
                item.state = STATE_DOWNLOADED; // 上次已下载但未删除
            }
            items.add(item);
        }
    }

    private File localFileFor(String repoPath) {
        return ModelScopeStore.localFileFor(new File(getCacheDir(), "store"), repoPath);
    }

    // ------------------------------------------------------------ 渲染

    private void render() {
        listView.removeAllViews();
        if (items.isEmpty()) {
            if (filterBox != null) {
                filterBox.setVisibility(View.GONE);
            }
            statusView.setText(getString(R.string.store_empty));
            listView.setVisibility(View.GONE);
            return;
        }
        List<StoreItem> shown = filteredItems();
        if (shown.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.store_filter_empty);
            empty.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            empty.setTextSize(13f);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            listView.addView(empty);
            updateSummaryText();
            listView.setVisibility(View.VISIBLE);
            return;
        }
        Map<String, List<StoreItem>> groups = new LinkedHashMap<String, List<StoreItem>>();
        for (StoreItem item : shown) {
            List<StoreItem> list = groups.get(item.category);
            if (list == null) {
                list = new ArrayList<StoreItem>();
                groups.put(item.category, list);
            }
            list.add(item);
        }
        for (Map.Entry<String, List<StoreItem>> entry : groups.entrySet()) {
            TextView header = new TextView(this);
            header.setText(entry.getKey());
            header.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            header.setTextSize(12f);
            header.setPadding(dp(4), dp(12), dp(4), dp(4));
            listView.addView(header);
            for (StoreItem item : entry.getValue()) {
                listView.addView(buildItemView(item));
            }
        }
        updateSummaryText();
        listView.setVisibility(View.VISIBLE);
        refreshActionButtons();
    }

    private void updateSummaryText() {
        if (filterCategory == null && filterFormat == null) {
            statusView.setText(getString(R.string.store_summary, items.size(), countCategories()));
        } else {
            statusView.setText(getString(R.string.store_filtered_summary,
                    filteredItems().size(), items.size()));
        }
    }

    private List<StoreItem> filteredItems() {
        List<StoreItem> out = new ArrayList<StoreItem>();
        for (StoreItem item : items) {
            if (filterCategory != null && !filterCategory.equals(item.category)) {
                continue;
            }
            if (filterFormat != null && !filterFormat.equals(formatOf(item.fileName))) {
                continue;
            }
            out.add(item);
        }
        return out;
    }

    private static String formatOf(String fileName) {
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".rknn")) {
            return "RKNN";
        }
        if (lower.endsWith(".onnx")) {
            return "ONNX";
        }
        if (lower.endsWith(".hef")) {
            return "HEF";
        }
        if (lower.endsWith(".engine")) {
            return "ENGINE";
        }
        // 未知格式不归属任何格式分支，仅在「全部」中兜底展示
        return null;
    }

    // ------------------------------------------------------------ 筛选（基于现有模型属性：分类 / 格式，下拉选择框）

    /** 用现有「分类」「格式」选项填充两个下拉框；默认选中「全部」。 */
    private void buildFilters() {
        if (filterBox == null || categorySpinner == null || formatSpinner == null) {
            return;
        }
        if (items.isEmpty()) {
            filterBox.setVisibility(View.GONE);
            return;
        }
        List<String> categories = new ArrayList<String>();
        List<String> formats = new ArrayList<String>();
        for (StoreItem item : items) {
            if (!categories.contains(item.category)) {
                categories.add(item.category);
            }
            String fmt = formatOf(item.fileName);
            if (fmt != null && !formats.contains(fmt)) {
                formats.add(fmt);
            }
        }
        // .engine 分支筛选项：无论当前有无 .engine 文件都展示
        if (!formats.contains("ENGINE")) {
            formats.add("ENGINE");
        }
        filterCategory = setupSpinner(categorySpinner, categories, filterCategory);
        filterFormat = setupSpinner(formatSpinner, formats, filterFormat);
        filterBox.setVisibility(View.VISIBLE);
    }

    /** 选项 = 「全部」+ 现有选项值；当前筛选值失效时回到「全部」（null）。 */
    private String setupSpinner(Spinner spinner, List<String> values, String current) {
        List<String> labels = new ArrayList<String>();
        labels.add(getString(R.string.store_filter_all));
        labels.addAll(values);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                R.layout.item_store_spinner, labels);
        adapter.setDropDownViewResource(R.layout.item_store_spinner_dropdown);
        spinner.setAdapter(adapter);
        int pos = 0;
        if (current != null) {
            int idx = labels.indexOf(current);
            if (idx >= 0) {
                pos = idx;
            } else {
                current = null;
            }
        }
        spinner.setSelection(pos);
        return current;
    }

    private View buildItemView(final StoreItem item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(8);
        card.setLayoutParams(cardParams);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        row.addView(left, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setText(item.fileName);
        name.setTextColor(ThemeKit.color(this, R.attr.yu_text_primary));
        name.setTextSize(14f);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        left.addView(name);

        TextView meta = new TextView(this);
        meta.setText(formatSize(item.size) + " · " + (item.labelsPath != null
                ? getString(R.string.store_has_labels, item.labelsFileName)
                : getString(R.string.store_no_labels)));
        meta.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
        meta.setTextSize(11f);
        meta.setPadding(0, dp(2), 0, 0);
        left.addView(meta);

        TextView state = new TextView(this);
        state.setText("");
        state.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
        state.setTextSize(11f);
        state.setPadding(0, dp(2), 0, 0);
        left.addView(state);

        TextView action = new TextView(this);
        action.setMinWidth(dp(66));
        action.setHeight(dp(32));
        action.setGravity(Gravity.CENTER);
        action.setPadding(dp(12), 0, dp(12), 0);
        action.setBackgroundResource(R.drawable.bg_button_ghost);
        action.setTextColor(ThemeKit.color(this, R.attr.yu_accent));
        action.setTextSize(13f);
        action.setText(R.string.store_download);
        action.setClickable(true);
        action.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onItemAction(item);
            }
        });
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actionParams.setMarginStart(dp(10));
        row.addView(action, actionParams);

        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        bar.setProgressDrawable(getResources().getDrawable(R.drawable.bg_adapt_progress, getTheme()));
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        barParams.topMargin = dp(6);
        card.addView(bar, barParams);

        item.actionButton = action;
        item.stateText = state;
        item.progressBar = bar;
        return card;
    }

    /** 统一刷新动作按钮：下载/导入期间全部禁用，只有已下载的条目显示「导入」。 */
    private void refreshActionButtons() {
        for (StoreItem item : items) {
            if (item.actionButton == null) {
                continue;
            }
            boolean enabled = !downloading && !importing;
            String text;
            if (downloading && item == downloadingItem) {
                text = getString(R.string.store_downloading_label);
            } else if (importing && item.state == STATE_IMPORTING) {
                text = getString(R.string.store_importing_label);
            } else if (item.state == STATE_DOWNLOADED) {
                text = getString(R.string.store_import);
            } else {
                text = getString(R.string.store_download);
            }
            item.actionButton.setText(text);
            item.actionButton.setEnabled(enabled);
            item.actionButton.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    // ------------------------------------------------------------ 下载 / 导入

    private void onItemAction(StoreItem item) {
        if (downloading) {
            toast(getString(R.string.store_busy_downloading));
            return;
        }
        if (importing) {
            toast(getString(R.string.store_busy_importing));
            return;
        }
        // 点击「下载」立即弹出模型详情弹窗；下载进度条与导入按钮都在这同一个弹窗内
        showModelDetailDialog(item);
        if (item.state == STATE_IDLE) {
            startDownload(item);
        } else if (item.state == STATE_DOWNLOADED) {
            updateDetailDialogForDownloaded(item);
        }
    }

    /** 模型详情弹窗：展示模型信息 + 下载进度条 + 导入按钮。 */
    private void showModelDetailDialog(final StoreItem item) {
        if (destroyed || detailDialog != null) {
            return;
        }
        detailDialogItem = item;
        detailDialog = new Dialog(this);
        detailDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_store_download, null);
        detailDialog.setContentView(content);
        // 下载进行中不允许关闭弹窗，避免误触打断下载
        detailDialog.setCancelable(false);
        detailDialog.setCanceledOnTouchOutside(false);

        TextView nameView = (TextView) content.findViewById(R.id.storeDetailName);
        TextView metaView = (TextView) content.findViewById(R.id.storeDetailMeta);
        TextView labelsView = (TextView) content.findViewById(R.id.storeDetailLabels);
        detailProgress = (ProgressBar) content.findViewById(R.id.storeDetailProgress);
        detailStatus = (TextView) content.findViewById(R.id.storeDetailStatus);
        detailImportButton = (TextView) content.findViewById(R.id.storeDetailImport);
        detailCloseButton = (TextView) content.findViewById(R.id.storeDetailClose);

        nameView.setText(item.fileName);
        String fmt = formatOf(item.fileName);
        metaView.setText(getString(R.string.store_detail_meta, item.category,
                fmt == null ? getString(R.string.store_detail_format_unknown) : fmt,
                formatSize(item.size)));
        labelsView.setText(item.labelsPath != null && !item.labelsPath.isEmpty()
                ? getString(R.string.store_has_labels, item.labelsFileName)
                : getString(R.string.store_no_labels));

        detailImportButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (detailDialogItem == null || importing || downloading) {
                    return;
                }
                if (detailDialogItem.state != STATE_DOWNLOADED) {
                    return;
                }
                confirmImport(detailDialogItem);
            }
        });
        detailCloseButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!downloading) {
                    dismissDetailDialog();
                }
            }
        });

        boolean downloaded = item.state == STATE_DOWNLOADED;
        detailProgress.setProgress(downloaded ? 100 : 0);
        detailStatus.setText(downloaded ? getString(R.string.store_downloaded_ready)
                : getString(R.string.store_preparing));
        setDetailImportEnabled(downloaded);
        detailCloseButton.setVisibility(downloaded ? View.VISIBLE : View.GONE);

        detailDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                detailDialog = null;
                detailDialogItem = null;
                detailProgress = null;
                detailStatus = null;
                detailImportButton = null;
                detailCloseButton = null;
            }
        });
        detailDialog.show();
        Window window = detailDialog.getWindow();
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

    /** 弹窗内「导入」按钮态：下载完成 → 蓝色可点击；未完成/失败 → 灰色不可点击。 */
    private void setDetailImportEnabled(boolean enabled) {
        if (detailImportButton == null) {
            return;
        }
        detailImportButton.setEnabled(enabled);
        detailImportButton.setClickable(enabled);
        detailImportButton.setBackgroundResource(enabled
                ? R.drawable.bg_store_import_ready : R.drawable.bg_button_ghost);
        detailImportButton.setTextColor(ThemeKit.color(this,
                enabled ? R.attr.yu_stop_text : R.attr.yu_text_hint));
        detailImportButton.setAlpha(enabled ? 1f : 0.6f);
    }

    /** 已下载条目再次打开弹窗：直接展示完成态，导入按钮蓝色可点。 */
    private void updateDetailDialogForDownloaded(StoreItem item) {
        if (detailDialog == null || detailDialogItem != item) {
            return;
        }
        if (detailProgress != null) {
            detailProgress.setProgress(100);
        }
        if (detailStatus != null) {
            detailStatus.setText(R.string.store_downloaded_ready);
        }
        setDetailImportEnabled(true);
        if (detailCloseButton != null) {
            detailCloseButton.setVisibility(View.VISIBLE);
        }
    }

    private void dismissDetailDialog() {
        if (detailDialog != null) {
            try {
                detailDialog.dismiss();
            } catch (Exception ignored) {
            }
            detailDialog = null;
        }
        detailDialogItem = null;
        detailProgress = null;
        detailStatus = null;
        detailImportButton = null;
        detailCloseButton = null;
    }

    private void startDownload(final StoreItem item) {
        if (downloading || importing) {
            return;
        }
        downloading = true;
        downloadingItem = item;
        item.state = STATE_DOWNLOADING;
        item.progressBar.setVisibility(View.VISIBLE);
        item.progressBar.setProgress(0);
        item.stateText.setText(R.string.store_preparing);
        refreshActionButtons();

        downloadThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final long total = item.size > 0 ? item.size : item.labelsSize;
                    ModelScopeStore.download(ModelScopeStore.resolveUrl(item.path), item.localModel,
                            item.size, item.sha256, new ModelScopeStore.Progress() {
                                @Override
                                public void onProgress(final long done, final long all) {
                                    updateDownloadProgress(item, done, all);
                                }
                            }, new ModelScopeStore.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return destroyed;
                                }
                            });
                    if (item.labelsPath != null && !item.labelsPath.isEmpty()) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!destroyed && item.state == STATE_DOWNLOADING) {
                                    item.stateText.setText(R.string.store_downloading_labels);
                                    if (detailDialog != null && detailDialogItem == item
                                            && detailStatus != null) {
                                        detailStatus.setText(R.string.store_downloading_labels);
                                    }
                                }
                            }
                        });
                        ModelScopeStore.download(ModelScopeStore.resolveUrl(item.labelsPath),
                                item.localLabels, item.labelsSize, item.labelsSha256, null,
                                new ModelScopeStore.CancelSignal() {
                                    @Override
                                    public boolean isCancelled() {
                                        return destroyed;
                                    }
                                });
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onDownloadSuccess(item);
                        }
                    });
                } catch (final IOException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onDownloadError(item, e.getMessage());
                        }
                    });
                }
            }
        }, "store-download");
        downloadThread.start();
    }

    private void updateDownloadProgress(final StoreItem item, final long done, final long total) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (destroyed || item.state != STATE_DOWNLOADING) {
                    return;
                }
                int pct = total > 0 ? (int) (done * 100 / total) : 0;
                if (pct > 100) {
                    pct = 100;
                }
                item.progressBar.setProgress(pct);
                String text = getString(R.string.store_downloading_fmt,
                        pct, formatSize(done), formatSize(total));
                item.stateText.setText(text);
                if (detailDialog != null && detailDialogItem == item) {
                    if (detailProgress != null) {
                        detailProgress.setProgress(pct);
                    }
                    if (detailStatus != null) {
                        detailStatus.setText(text);
                    }
                }
            }
        });
    }

    private void onDownloadSuccess(StoreItem item) {
        if (destroyed) {
            return;
        }
        downloading = false;
        downloadingItem = null;
        item.state = STATE_DOWNLOADED;
        item.progressBar.setProgress(100);
        item.progressBar.setVisibility(View.GONE);
        item.stateText.setText(R.string.store_downloaded_ready);
        refreshActionButtons();
        if (detailDialog != null && detailDialogItem == item) {
            if (detailProgress != null) {
                detailProgress.setProgress(100);
            }
            if (detailStatus != null) {
                detailStatus.setText(R.string.store_downloaded_ready);
            }
            setDetailImportEnabled(true);
            if (detailCloseButton != null) {
                detailCloseButton.setVisibility(View.VISIBLE);
            }
        }
        toast(getString(R.string.store_download_done));
    }

    private void onDownloadError(StoreItem item, String message) {
        downloading = false;
        downloadingItem = null;
        if (destroyed) {
            return;
        }
        item.state = STATE_IDLE;
        item.progressBar.setVisibility(View.GONE);
        item.stateText.setText(getString(R.string.store_download_failed, message));
        refreshActionButtons();
        if (detailDialog != null && detailDialogItem == item) {
            if (detailProgress != null) {
                detailProgress.setProgress(0);
            }
            if (detailStatus != null) {
                detailStatus.setText(getString(R.string.store_download_failed, message));
            }
            setDetailImportEnabled(false);
            if (detailCloseButton != null) {
                detailCloseButton.setVisibility(View.VISIBLE);
            }
        }
        toast(getString(R.string.store_download_failed, message));
    }

    private void confirmImport(final StoreItem item) {
        if (importing || downloading) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.store_confirm_import_title)
                .setMessage(getString(R.string.store_confirm_import_msg, item.fileName)
                        + "\n" + getString(R.string.store_confirm_import_warn))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.store_import, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dismissDetailDialog();
                        startImport(item);
                    }
                })
                .show();
    }

    private void startImport(final StoreItem item) {
        if (importing || downloading) {
            return;
        }
        if (item.state != STATE_DOWNLOADED) {
            return;
        }
        importing = true;
        item.state = STATE_IMPORTING;
        item.progressBar.setVisibility(View.VISIBLE);
        item.progressBar.setProgress(0);
        item.stateText.setText(R.string.store_checking_device);
        refreshActionButtons();
        final String modelType = modelTypeOf(item.fileName);
        // 仅 ONNX 导入需要设备做 ONNX → RKNN 格式转换，其它格式不展示转换动画
        final boolean needsConversion = "onnx".equalsIgnoreCase(modelType);
        final boolean[] conversionShown = new boolean[]{false};
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    stopIfRunning();
                    final int[] lastPct = new int[]{-1};
                    client.importModel(item.localModel, modelType, item.category,
                            item.localLabels, new ApiClient.Progress() {
                                @Override
                                public void onProgress(long done, long total) {
                                    final int pct = total > 0 ? (int) (done * 100 / total) : 0;
                                    if (pct == lastPct[0]) {
                                        return;
                                    }
                                    lastPct[0] = pct;
                                    main.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (destroyed || item.state != STATE_IMPORTING) {
                                                return;
                                            }
                                            item.progressBar.setProgress(pct);
                                            item.stateText.setText(getString(
                                                    R.string.store_importing_fmt, pct));
                                            if (needsConversion && pct >= 100 && !conversionShown[0]) {
                                                conversionShown[0] = true;
                                                item.stateText.setText(R.string.conv_phase_converting);
                                                showConversionDialog(item);
                                            }
                                        }
                                    });
                                }
                            });
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onImportSuccess(item);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onImportFailure(item, e.getMessage());
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onImportFailure(item, e.getMessage());
                        }
                    });
                }
            }
        }, "store-import").start();
    }

    /** 设备在运行推理时先停止（与网页端导入模型前暂停推理一致）。 */
    private void stopIfRunning() throws ApiClient.ApiException {
        JSONObject state = client.state();
        if (!isRunning(state.optJSONObject("state"))) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                statusView.setText(getString(R.string.store_stopping));
            }
        });
        client.stop();
        long deadline = System.currentTimeMillis() + 15000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            JSONObject s = client.state();
            if (!isRunning(s.optJSONObject("state"))) {
                return;
            }
        }
        throw new ApiClient.ApiException(0, "停止推理超时，请先手动停止设备后重试");
    }

    private static boolean isRunning(JSONObject runtime) {
        if (runtime == null) {
            return false;
        }
        if (runtime.optBoolean("running", false)) {
            return true;
        }
        String status = runtime.optString("status", "");
        return "running".equalsIgnoreCase(status) || "starting".equalsIgnoreCase(status);
    }

    private void onImportSuccess(StoreItem item) {
        importing = false;
        dismissConversionDialog();
        if (destroyed) {
            return;
        }
        item.state = STATE_IDLE;
        item.progressBar.setVisibility(View.GONE);
        // 导入成功后自动删除已下载的模型文件（含配对的类别文件）
        deleteQuietly(item.localModel);
        deleteQuietly(item.localLabels);
        item.stateText.setText(R.string.store_import_success);
        refreshActionButtons();
        toast(getString(R.string.store_import_success));
        updateSummaryText();
    }

    private void onImportFailure(StoreItem item, String message) {
        importing = false;
        dismissConversionDialog();
        if (destroyed) {
            return;
        }
        item.state = STATE_DOWNLOADED; // 保留已下载文件，允许重试导入
        item.progressBar.setVisibility(View.GONE);
        item.stateText.setText(getString(R.string.store_import_failed, message));
        refreshActionButtons();
        toast(getString(R.string.store_import_failed, message));
        updateSummaryText();
    }

    // ------------------------------------------------------------ 模型转换动画（仅 ONNX 导入时）

    private void showConversionDialog(final StoreItem item) {
        if (destroyed || conversionDialog != null) {
            return;
        }
        convStartedAt = System.currentTimeMillis();
        conversionDialog = new Dialog(this);
        conversionDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_model_conversion, null);
        conversionDialog.setContentView(content);
        conversionDialog.setCancelable(false);
        conversionDialog.setCanceledOnTouchOutside(false);
        convTitleView = (TextView) content.findViewById(R.id.convTitle);
        convPhaseView = (TextView) content.findViewById(R.id.convPhase);
        convElapsedView = (TextView) content.findViewById(R.id.convElapsed);
        convNameView = (TextView) content.findViewById(R.id.convName);
        convNameView.setText(item.fileName);
        convElapsedView.setText(getString(R.string.conv_elapsed, "0:00"));
        conversionDialog.show();
        Window window = conversionDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.68f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        convPolling = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (convPolling && !destroyed) {
                    JSONObject data = null;
                    try {
                        data = client.modelConversion();
                    } catch (Exception ignored) {
                        // 转换状态查询失败时仍按本地计时刷新已用时间
                    }
                    final JSONObject snapshot = data;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            applyConversionStatus(snapshot);
                        }
                    });
                    try {
                        Thread.sleep(1000L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "store-conv-poll").start();
    }

    private void applyConversionStatus(JSONObject data) {
        if (destroyed || conversionDialog == null) {
            return;
        }
        if (data != null) {
            String label = phaseLabel(data.optString("phase", ""));
            if (label != null) {
                convTitleView.setText(label);
                convPhaseView.setText(label);
            }
            String fileName = data.optString("file_name", "");
            if (!fileName.isEmpty()) {
                convNameView.setText(fileName);
            }
        }
        long elapsed = Math.max(0, (System.currentTimeMillis() - convStartedAt) / 1000L);
        convElapsedView.setText(getString(R.string.conv_elapsed,
                String.format(Locale.US, "%d:%02d", elapsed / 60, elapsed % 60)));
    }

    private String phaseLabel(String phase) {
        if ("pausing".equals(phase)) {
            return getString(R.string.conv_phase_pausing);
        }
        if ("preparing".equals(phase)) {
            return getString(R.string.conv_phase_preparing);
        }
        if ("converting".equals(phase)) {
            return getString(R.string.conv_phase_converting);
        }
        if ("importing".equals(phase)) {
            return getString(R.string.conv_phase_importing);
        }
        if ("complete".equals(phase)) {
            return getString(R.string.conv_phase_complete);
        }
        if ("failed".equals(phase)) {
            return getString(R.string.conv_phase_failed);
        }
        return null;
    }

    private void dismissConversionDialog() {
        convPolling = false;
        if (conversionDialog != null) {
            try {
                conversionDialog.dismiss();
            } catch (Exception ignored) {
            }
            conversionDialog = null;
        }
        convTitleView = null;
        convPhaseView = null;
        convElapsedView = null;
        convNameView = null;
    }

    private int countCategories() {
        List<String> cats = new ArrayList<String>();
        for (StoreItem item : items) {
            if (!cats.contains(item.category)) {
                cats.add(item.category);
            }
        }
        return cats.size();
    }

    // ------------------------------------------------------------ 工具

    private static String modelTypeOf(String fileName) {
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".rknn")) {
            return "rknn";
        }
        if (lower.endsWith(".onnx")) {
            return "onnx";
        }
        if (lower.endsWith(".hef")) {
            return "hef";
        }
        return "rknn";
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) {
                file.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
