package com.yu.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * YU 遥控台：启动 / 停止实时推理，并按 1.5s 周期回读 /api/state 显示状态。
 * 全部使用匿名内部类实现回调，避免依赖 java.lang.invoke（部分 android.jar 无 LambdaMetafactory）。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "yu_remote";
    /** 上次确认可用的后台地址，用于自动适配时的配置回退。 */
    private static final String KEY_LAST_GOOD = "last_good_base";
    private static final String KEY_BASE = "base_url";
    /** 自动适配扫描用的端口，默认 8080。 */
    private static final String KEY_ADAPT_PORT = "adapt_port";
    /** 一键切换的两个预设模型 ID。 */
    private static final String KEY_QUICK_A = "quick_model_a";
    private static final String KEY_QUICK_B = "quick_model_b";
    /** 预设对应的显示名，避免重启后 lastPayload 未加载时只能显示 id。 */
    private static final String KEY_QUICK_A_NAME = "quick_model_a_name";
    private static final String KEY_QUICK_B_NAME = "quick_model_b_name";
    private static final String KEY_QUICK_A_NOTE = "quick_model_a_note";
    private static final String KEY_QUICK_B_NOTE = "quick_model_b_note";
    private static final InputFilter QUICK_NOTE_FILTER = new InputFilter() {
        @Override
        public CharSequence filter(CharSequence source, int start, int end,
                                   Spanned dest, int dstart, int dend) {
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < end; i++) {
                char c = source.charAt(i);
                // 基本汉字 + 扩展 A；剔除标点、字母、数字、空格与表情
                if ((c >= '\u4e00' && c <= '\u9fa5') || (c >= '\u3400' && c <= '\u4dbf')) {
                    sb.append(c);
                }
            }
            int remain = 4 - (dest.length() - (dend - dstart));
            if (remain <= 0) {
                return "";
            }
            if (sb.length() > remain) {
                sb.setLength(remain);
            }
            return sb.toString();
        }
    };
    /** 旧版本的默认地址，用于一次性迁移。 */
    private static final long POLL_INTERVAL_MS = 1500L;
    private static final int LOG_MAX_LINES = 40;

    private final Handler main = new Handler(Looper.getMainLooper());
    /** 模型仓库打开前的连接校验进行中，避免重复点击触发多次校验。 */
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    /** 网络请求用独立线程池，避免和轻量本地任务互相堵。 */
    private final ExecutorService netPool = Executors.newFixedThreadPool(3);
    private final LogPanel logPanel = LogPanel.shared();

    /** 同一时刻只允许一个状态请求在飞，慢请求不排队。 */
    private volatile boolean pollInFlight;
    /** 地址代际：切换地址后丢弃旧地址的迟到响应。 */
    private int generation;
    /** 网络变化监听：换网 / IP 变化时清缓存并重新适配。 */
    private ConnectivityManager.NetworkCallback networkCallback;

    private EditText addressInput;
    private TextView statusText;
    private TextView statusDetail;
    private LinearLayout adaptProgressBox;
    private ProgressBar adaptProgressBar;
    private TextView adaptProgressText;
    private int adaptPct = -1;
    /** 用户手动取消后的一段时间内，不再自动触发适配，避免“取消完又被拉起”。 */
    private long adaptSuppressedUntil = 0L;
    private int adaptPort = AppConfig.DEFAULT_ADAPT_PORT;
    /** 当前这一轮适配的取消标记；取消后后台线程自行退出。 */
    private java.util.concurrent.atomic.AtomicBoolean adaptCancelFlag;
    private View statusDot;
    private TextView modelValue;
    private View themeButton;
    private LayoutConfigStore layoutStore;
    private ComponentHost componentHost;
    private LayoutEditController editController;
    private ImageView themeButtonIcon;
    private View connectionStrip;
    private View configPanel;
    /** 面板展开意图：null=用户未干预（按连接状态自动引导），true/false=用户手动选择，轮询不得覆盖。 */
    private Boolean configUserChoice;
    /** 上一次连接状态，用于识别「刚断开」的引导时机。 */
    private Boolean lastConnected;
    private View connectionDot;
    private TextView connectionLabel;
    private TextView connectionDetail;
    private View previewContainer;
    /** 预览画面 + 提示语：开关关闭时整体隐藏，开关行保留以便重新开启。 */
    private View previewBody;
    private ImageView previewView;
    private TextView previewPlaceholder;
    private TextView previewStatusText;
    private Switch previewSwitch;
    private TextView metricFpsValue;
    private TextView metricLatencyValue;
    private TextView metricTempValue;
    /** P0-1 低帧预览：解码与断流重连都在 MjpegView 里。 */
    private MjpegView mjpeg;
    /** 点击预览区的全屏弹窗与最近一帧；全屏画面随流刷新，不静止。 */
    private Dialog fullscreenDialog;
    private ImageView fullscreenView;
    private Bitmap lastFrame;
    private View restartButton;
    private View powerButton;
    private Dialog simDialog;
    /** 等待重启重连的线程：Activity 销毁时必须中断，避免持有 Activity 到最长 120 秒。 */
    private volatile Thread rebootWaitThread;
    private final AtomicBoolean rebootWaitCancelled = new AtomicBoolean(false);
    /** 预览手动开关（持久化）：关闭后彻底不拉流。 */
    private boolean previewEnabled;
    /** 移动数据下是否已确认允许预览，只问一次。 */
    private boolean previewMobileConfirmed;
    /** 当前预览流是否在跑，用于占位文案与生命周期判断。 */
    private boolean previewRunning;

    private View toggleCard;
    private TextView toggleTitle;
    private TextView toggleSubtitle;
    private ImageView toggleIcon;
    /** 当前是否处于运行（或正在启动）状态，决定按钮显示启动还是停止。 */
    private boolean runtimeActive;
    /** 热键全部禁用时的红蒙层与平铺水印层。 */
    private View hotkeyDisabledOverlay;
    private View hotkeyWatermarkLayer;

    private TextView localHint;
    private TextView switchModelButton;
    private TextView modelMetaValue;
    /** 模型信息获取失败的提示是否已发过，避免轮询期间反复 toast。 */
    private boolean modelInfoFailedNotified;
    private View quickCardA;
    private View quickCardB;
    private TextView quickLabelA;
    private TextView quickLabelB;
    private TextView quickStatusA;
    private TextView quickStatusB;
    private TextView quickNameA;
    private TextView quickNameB;
    private EditText quickNoteA;
    private EditText quickNoteB;
    private TextView quickConfigButton;
    /** 一键切换进行中，防止重复点击。 */
    private boolean quickSwitching;
    /** 非 null 表示长按卡片进入的预设配置模式，值为目标槽位 A / B。 */
    private String quickConfigSlot;
    /** 最近一次 /api/state 的整包数据，用于取模型列表。 */
    private JSONObject lastPayload;
    private String currentModelId = "";

    private ApiClient client;
    private volatile boolean actionBusy;
    private boolean polling;
    private volatile boolean adapting;
    /** 上次确认可用的后台地址。 */
    private String lastGoodBase = "";

    /** 上次自动适配尝试的时间戳，用于冷却，避免反复扫描。 */
    private long lastAutoAdaptAt;
    private int consecutiveFailures;

    private static final int REQUEST_SCAN = 1001;
    /** 预览手动开关（P0-1 设置项）。 */
    private static final String KEY_PREVIEW_ENABLED = "preview_enabled";
    /** 移动数据下是否已确认开启预览，只问一次。 */
    private static final String KEY_PREVIEW_MOBILE_OK = "preview_mobile_ok";
    private static final int REQUEST_WIFI = 1003;
    /** 自动更新：从「安装未知应用」系统设置页返回。 */
    private static final int REQUEST_INSTALL_PERMISSION = 1004;
    /** 授权返回后权限生效轮询：最多 10 次 × 300ms。 */
    private static final int PERMISSION_RETRY_MAX = 10;
    private static final long PERMISSION_RETRY_DELAY_MS = 300L;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling) {
                return;
            }
            fetchState();
            main.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 必须在 super.onCreate() 之前定主题，窗口背景和控件样式才按当前明暗解析。
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        // 本应用只在局域网用 IPv4：全局禁用 IPv6 协议栈，避免系统解析出 IPv6 后拼 URL / 建 socket 报错。
        // 必须在任何网络类初始化之前设置（这里早于所有 Socket / InetAddress 使用）。
        System.setProperty("java.net.preferIPv4Stack", "true");
        setContentView(R.layout.activity_main);
        ThemeKit.applyWindow(this);
        layoutStore = ComponentHost.createStore(this);
        String failAttachKey = getIntent() == null ? null
                : getIntent().getStringExtra(ComponentHost.TEST_FAIL_ATTACH_EXTRA);
        ComponentHost.setTestFailAttachOnceKey(failAttachKey == null || failAttachKey.isEmpty() ? null : failAttachKey);

        // 每次打开 APP：清理上次异常退出遗留的模型仓库未删除下载文件（含 .part 半成品）
        ModelScopeStore.cleanupLocalFiles(new File(getCacheDir(), "store"));

        MdnsResolver.acquire(this);
        registerNetworkCallback();
        // 安装/更新匿名回执：每个版本每设备一次（随机安装 ID + 版本号），后台静默，失败忽略
        UpdateTelemetry.reportOnce(this);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String savedBase = prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE);
        // 只处理“从未保存过”的情况。用户手动填写的地址（哪怕恰好等于历史上的默认 IP）
        // 必须原样保留，不能再被默认值覆盖。
        if (savedBase == null || savedBase.trim().isEmpty()) {
            savedBase = AppConfig.DEFAULT_BASE;
            prefs.edit().putString(KEY_BASE, savedBase).apply();
        }
        lastGoodBase = prefs.getString(KEY_LAST_GOOD, "");
        adaptPort = prefs.getInt(KEY_ADAPT_PORT, AppConfig.DEFAULT_ADAPT_PORT);
        client = new ApiClient(savedBase);

        addressInput = (EditText) findViewById(R.id.addressInput);
        statusText = (TextView) findViewById(R.id.statusText);
        statusDetail = (TextView) findViewById(R.id.statusDetail);
        statusDot = findViewById(R.id.statusDot);
        adaptProgressBox = findViewById(R.id.adaptProgressBox);
        adaptProgressBar = findViewById(R.id.adaptProgressBar);
        adaptProgressText = findViewById(R.id.adaptProgressText);
        // 整行都是取消热区：28dp 的小按钮在真机上点不稳
        findViewById(R.id.adaptProgressRow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelAdapt();
            }
        });
        modelValue = (TextView) findViewById(R.id.modelValue);
        localHint = (TextView) findViewById(R.id.localHint);
        switchModelButton = (TextView) findViewById(R.id.switchModelButton);
        hotkeyDisabledOverlay = findViewById(R.id.hotkeyDisabledOverlay);
        hotkeyWatermarkLayer = findViewById(R.id.hotkeyWatermarkLayer);
        initHotkeyWatermark();
        hotkeyDisabledOverlay = findViewById(R.id.hotkeyDisabledOverlay);
        hotkeyWatermarkLayer = findViewById(R.id.hotkeyWatermarkLayer);
        initHotkeyWatermark();
        modelMetaValue = (TextView) findViewById(R.id.modelMetaValue);
        modelMetaValue.setText(R.string.model_info_loading);
        quickCardA = findViewById(R.id.quickCardA);
        quickCardB = findViewById(R.id.quickCardB);
        quickLabelA = (TextView) findViewById(R.id.quickLabelA);
        quickLabelB = (TextView) findViewById(R.id.quickLabelB);
        quickStatusA = (TextView) findViewById(R.id.quickStatusA);
        quickStatusB = (TextView) findViewById(R.id.quickStatusB);
        quickNameA = (TextView) findViewById(R.id.quickNameA);
        quickNameB = (TextView) findViewById(R.id.quickNameB);
        quickNoteA = (EditText) findViewById(R.id.quickNoteA);
        quickNoteB = (EditText) findViewById(R.id.quickNoteB);
        bindQuickNote(quickNoteA, KEY_QUICK_A_NOTE);
        bindQuickNote(quickNoteB, KEY_QUICK_B_NOTE);
        installQuickNoteImeWatcher();
        quickConfigButton = (TextView) findViewById(R.id.quickConfigButton);
        toggleCard = findViewById(R.id.toggleCard);
        themeButton = findViewById(R.id.themeButton);
        themeButtonIcon = (ImageView) findViewById(R.id.themeButtonIcon);
        refreshThemeButton();
        themeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 主题只影响资源解析，改完偏好重建界面即可，不需要重启进程。
                ThemeKit.toggle(MainActivity.this);
                recreate();
            }
        });
        restartButton = findViewById(R.id.restartButton);
        powerButton = findViewById(R.id.powerButton);
        restartButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmPowerAction(true);
            }
        });
        powerButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmPowerAction(false);
            }
        });
        // 顶栏版本号：显示当前安装版本，点按拉取 update.json 版本清单并对比
        final TextView appVersionText = (TextView) findViewById(R.id.appVersionText);
        String installedVersion = UpdateChecker.currentVersionName(this);
        if (installedVersion != null && !installedVersion.isEmpty()) {
            appVersionText.setText("v" + installedVersion + " · 点按检查更新");
        }
        appVersionText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdates();
            }
        });
        // 自动更新状态回调：下载/校验/安装进度与结果
        UpdateManager.setListener(updateListener);
        // 每天首次打开 APP 自动检查一次更新：无更新/失败静默；有更新弹「更新 / 取消」，取消后当天不再提示
        maybeDailyUpdateCheck();
        connectionStrip = findViewById(R.id.connectionStrip);
        connectionDot = findViewById(R.id.connectionDot);
        connectionLabel = (TextView) findViewById(R.id.connectionLabel);
        connectionDetail = (TextView) findViewById(R.id.connectionDetail);
        configPanel = findViewById(R.id.configPanel);
        connectionStrip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 方案一：点击展开 / 收起连接配置。用户意图优先，状态轮询不得覆盖
                boolean show = configPanel.getVisibility() != View.VISIBLE;
                configUserChoice = show;
                setConfigPanelVisible(show);
            }
        });
        previewContainer = findViewById(R.id.previewContainer);
        previewBody = findViewById(R.id.previewBody);
        previewView = (ImageView) findViewById(R.id.previewView);
        previewPlaceholder = (TextView) findViewById(R.id.previewPlaceholder);
        previewStatusText = (TextView) findViewById(R.id.previewStatusText);
        previewSwitch = (Switch) findViewById(R.id.previewSwitch);
        metricFpsValue = (TextView) findViewById(R.id.metricFpsValue);
        metricLatencyValue = (TextView) findViewById(R.id.metricLatencyValue);
        metricTempValue = (TextView) findViewById(R.id.metricTempValue);
        if (savedInstanceState != null && savedInstanceState.getBoolean("configUserChoiceSet", false)) {
            configUserChoice = savedInstanceState.getBoolean("configUserChoice");
            setConfigPanelVisible(configUserChoice);
        }
        initPreview();
        toggleTitle = (TextView) findViewById(R.id.toggleTitle);
        toggleSubtitle = (TextView) findViewById(R.id.toggleSubtitle);
        toggleIcon = (ImageView) findViewById(R.id.toggleIcon);



        addressInput.setText(savedBase);
        addressInput.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) {
                    commitAddress();
                }
            }
        });

        findViewById(R.id.saveAddressButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                if (commitAddress()) {
                    log("已切换后台地址：" + client.baseUrl());
                    renderStatus(null);
                    fetchState();
                }
            }
        });

        findViewById(R.id.autoAdaptButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                showAutoAdaptDialog();
            }
        });

        switchModelButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                quickConfigSlot = null;
                showModelPicker();
            }
        });

        quickCardA.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                onQuickCardClick("A");
            }
        });
        quickCardB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                onQuickCardClick("B");
            }
        });
        View.OnLongClickListener quickLongA = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                quickConfigSlot = "A";
                showModelPicker();
                return true;
            }
        };
        View.OnLongClickListener quickLongB = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                quickConfigSlot = "B";
                showModelPicker();
                return true;
            }
        };
        quickCardA.setOnLongClickListener(quickLongA);
        quickCardB.setOnLongClickListener(quickLongB);
        quickConfigButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                quickConfigSlot = null;
                showModelPicker();
            }
        });

        findViewById(R.id.wifiEntryButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivityForResult(new Intent(MainActivity.this, WifiActivity.class), REQUEST_WIFI);
            }
        });

        findViewById(R.id.scanEntryButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), REQUEST_SCAN);
            }
        });

        toggleCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                if (commitAddress()) {
                    perform(!runtimeActive);
                }
            }
        });

        // 方案 B：动态宿区宿主 + 布局编辑控制器（主线程；onCreate 建，onDestroy dispose）
        Map<String, ViewGroup> zones = new LinkedHashMap<String, ViewGroup>();
        zones.put(ComponentRegistry.ZONE_MAIN, (ViewGroup) findViewById(R.id.homeComponentHost));
        HostEnv hostEnv = new HostEnv() {
            @Override
            public Context context() {
                return MainActivity.this;
            }

            @Override
            public String baseUrl() {
                return client.baseUrl();
            }

            @Override
            public void toast(String msg) {
                MainActivity.this.toast(msg);
            }

            @Override
            public void log(String line) {
                MainActivity.this.log(line);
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
        componentHost = new ComponentHost(ComponentRegistry.PAGE_HOME, zones, hostEnv, layoutStore);
        componentHost.install();
        editController = new LayoutEditController(ComponentRegistry.PAGE_HOME,
                findViewById(R.id.homeEditBar), componentHost, layoutStore,
                findScrollAncestor(findViewById(R.id.homeComponentHost)));
        renderStatus(null);
        log("就绪：" + client.baseUrl());
    }

    /** 向上找宿主所在 ScrollView（用于编辑态拖拽边缘自动滚动；不新增布局 id）。 */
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
        refreshLocalHint();
        polling = true;
        main.removeCallbacks(pollTask);
        main.post(pollTask);
        // 前台才拉流（清单红线：后台必须断流）
        refreshPreview();
        // 自动更新进度弹窗与后台状态对齐（可能从系统安装确认/授权页返回）
        syncUpdateUi();
        if (componentHost != null) {
            componentHost.dispatchResume();
        }
    }

    @Override
    protected void onPause() {
        polling = false;
        main.removeCallbacks(pollTask);
        // 后台立即断流，省电省流量；回前台由 refreshPreview 恢复
        stopPreview();
        if (editController != null) {
            editController.onPause();
        }
        if (componentHost != null) {
            componentHost.dispatchPause();
        }
        clearQuickNoteFocus();
        super.onPause();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            clearQuickNoteFocusIfOutside(ev.getRawX(), ev.getRawY());
        }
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
        stopPreview();
        if (componentHost != null) {
            componentHost.dispose();
        }
        rebootWaitCancelled.set(true);
        Thread waiter = rebootWaitThread;
        rebootWaitThread = null;
        if (waiter != null) {
            waiter.interrupt();
        }
        unregisterNetworkCallback();
        MdnsResolver.release();
        UpdateManager.clearListener(updateListener);
        dismissUpdateProgressDialog();
        pool.shutdownNow();
        netPool.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------ 一键切换模型

    private String quickPreset(String key) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(key, "");
    }

    private void saveQuickPreset(String key, String value, String displayName) {
        String nameKey = KEY_QUICK_A.equals(key) ? KEY_QUICK_A_NAME : KEY_QUICK_B_NAME;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(key, value)
                .putString(nameKey, TextUtils.isEmpty(displayName) ? value : displayName)
                .apply();
    }

    /** 绑定预设备注：无边框就地编辑、仅汉字≤4个、按槽位持久化，且不触发卡片点击/长按。 */
    private void bindQuickNote(final EditText note, final String key) {
        note.setFilters(new InputFilter[]{QUICK_NOTE_FILTER});
        note.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString(key, ""));
        note.setCursorVisible(false);
        note.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                note.setCursorVisible(hasFocus);
            }
        });

        note.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                String value = s.toString();
                if (!value.equals(getSharedPreferences(PREFS, MODE_PRIVATE).getString(key, ""))) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(key, value).apply();
                }
            }
        });

        // 消费点击与长按，阻止冒泡到 quickCardA/B 的切换/配置监听器
        note.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 备注编辑不触发模型切换
            }
        });
        note.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return true; // 允许系统文本选择/粘贴菜单，不触发卡片长按配置
            }
        });
        note.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    v.clearFocus();
                    note.setCursorVisible(false);
                    hideKeyboard();
                    return true;
                }
                return false;
            }
        });
    }

    /** 结束备注编辑：清焦点并隐藏光标（不改备注内容）。 */
    private void clearQuickNoteFocus() {
        boolean cleared = false;
        if (quickNoteA != null && quickNoteA.hasFocus()) {
            quickNoteA.clearFocus();
            quickNoteA.setCursorVisible(false);
            cleared = true;
        }
        if (quickNoteB != null && quickNoteB.hasFocus()) {
            quickNoteB.clearFocus();
            quickNoteB.setCursorVisible(false);
            cleared = true;
        }
        if (cleared) {
            hideKeyboard();
        }
    }

    /** 触摸落在备注框之外时结束备注输入（光标消失、键盘收起）。 */
    private void clearQuickNoteFocusIfOutside(float rawX, float rawY) {
        boolean noteFocused = (quickNoteA != null && quickNoteA.hasFocus())
                || (quickNoteB != null && quickNoteB.hasFocus());
        if (!noteFocused) {
            return;
        }
        if (isPointInside(quickNoteA, rawX, rawY) || isPointInside(quickNoteB, rawX, rawY)) {
            return;
        }
        clearQuickNoteFocus();
    }

    private static boolean isPointInside(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
    }

    /** 软键盘收起（返回键等）时若备注仍持有焦点，则结束备注输入，避免光标留在备注框。 */
    private void installQuickNoteImeWatcher() {
        final View root = findViewById(android.R.id.content);
        if (root == null) {
            return;
        }
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            private int lastHeight = -1;

            @Override
            public void onGlobalLayout() {
                int h = root.getHeight();
                if (lastHeight > 0 && h > lastHeight + dp(80)) {
                    if ((quickNoteA != null && quickNoteA.hasFocus())
                            || (quickNoteB != null && quickNoteB.hasFocus())) {
                        clearQuickNoteFocus();
                    }
                }
                lastHeight = h;
            }
        });
    }

    /** 模型名查询：优先用 /api/state 的实时列表，其次用保存预设时缓存的名字，最后用 id。 */
    private String modelName(String id) {
        if (TextUtils.isEmpty(id)) {
            return "";
        }
        org.json.JSONArray models = lastPayload == null ? null : lastPayload.optJSONArray("models");
        if (models != null) {
            for (int i = 0; i < models.length(); i++) {
                JSONObject item = models.optJSONObject(i);
                if (item != null && id.equals(item.optString("id", ""))) {
                    String name = item.optString("display_name", "");
                    if (!TextUtils.isEmpty(name)) {
                        return name;
                    }
                }
            }
        }
        String cached = "";
        if (id.equals(quickPreset(KEY_QUICK_A))) {
            cached = quickPreset(KEY_QUICK_A_NAME);
        } else if (id.equals(quickPreset(KEY_QUICK_B))) {
            cached = quickPreset(KEY_QUICK_B_NAME);
        }
        return TextUtils.isEmpty(cached) ? id : cached;
    }

    /** 从实时模型列表取显示名，不读预设缓存（保存时避免串名）。 */
    private String itemName(String id) {
        org.json.JSONArray models = lastPayload == null ? null : lastPayload.optJSONArray("models");
        if (models != null) {
            for (int i = 0; i < models.length(); i++) {
                JSONObject item = models.optJSONObject(i);
                if (item != null && id.equals(item.optString("id", ""))) {
                    String name = item.optString("display_name", "");
                    return TextUtils.isEmpty(name) ? id : name;
                }
            }
        }
        return id;
    }

    /** 短名：去 .rknn 后缀，按 _ 或 - 切分取前两段，保留原分隔符；不足两段用全名。 */
    static String shortModelName(String displayName) {
        if (TextUtils.isEmpty(displayName)) {
            return "";
        }
        String name = displayName;
        if (name.toLowerCase().endsWith(".rknn")) {
            name = name.substring(0, name.length() - 5);
        }
        if (name.length() <= 12) {
            return name;
        }
        String separator = name.indexOf('_') > 0 ? "_" : (name.indexOf('-') > 0 ? "-" : "");
        if (separator.isEmpty()) {
            return name.length() > 12 ? name.substring(0, 12) : name;
        }
        String[] parts = name.split(java.util.regex.Pattern.quote(separator));
        if (parts.length < 2) {
            return name.length() > 12 ? name.substring(0, 12) : name;
        }
        // 前两段太短（如 HY_CF）时补第三段，保留足够识别度。
        String shortName = parts[0] + separator + parts[1];
        if (shortName.length() <= 5 && parts.length > 2) {
            shortName = shortName + separator + parts[2];
        }
        return shortName.length() > 12 ? shortName.substring(0, 12) : shortName;
    }

    /**
     * 模型是否可切换。lastPayload 尚未加载时不判定为失效——启动/升级后状态包还没到，
     * 这属于「未知」而非「模型被删除」，否则首页会误判成未配置。
     */
    private boolean modelAvailable(String id) {
        if (TextUtils.isEmpty(id)) {
            return false;
        }
        if (lastPayload == null) {
            return true;
        }
        org.json.JSONArray models = lastPayload.optJSONArray("models");
        if (models == null || models.length() == 0) {
            return true;
        }
        for (int i = 0; i < models.length(); i++) {
            JSONObject item = models.optJSONObject(i);
            if (item != null && id.equals(item.optString("id", ""))) {
                return true;
            }
        }
        return false;
    }

    private void renderQuickCard(View card, TextView label, TextView status, TextView name,
                                 String id, String slot) {
        if (card == null || label == null || status == null || name == null) {
            return;
        }
        if (TextUtils.isEmpty(id)) {
            card.setBackgroundResource(R.drawable.bg_quick_slot_unconfigured);
            card.setAlpha(1f);
            label.setText(getString(R.string.quick_preset_a).replace("A", slot));
            label.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            status.setText("");
            name.setText(R.string.quick_not_set);
            name.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            return;
        }
        if (!modelAvailable(id)) {
            card.setBackgroundResource(R.drawable.bg_quick_slot_invalid);
            card.setAlpha(1f);
            label.setText(getString(R.string.quick_preset_a).replace("A", slot));
            label.setTextColor(ThemeKit.color(this, R.attr.yu_danger));
            status.setText("");
            name.setText(R.string.quick_removed);
            name.setTextColor(ThemeKit.color(this, R.attr.yu_danger));
            return;
        }
        boolean current = id.equals(currentModelId);
        card.setBackgroundResource(current
                ? R.drawable.bg_quick_slot_current : R.drawable.bg_quick_slot_idle);
        card.setAlpha(quickSwitching ? 0.55f : 1f);
        label.setText(getString(R.string.quick_preset_a).replace("A", slot)
                + (current ? " · " + getString(R.string.quick_current) : ""));
        label.setTextColor(current
                ? ThemeKit.color(this, R.attr.yu_accent)
                : ThemeKit.color(this, R.attr.yu_text_secondary));
        status.setText(quickSwitching ? getString(R.string.quick_switching)
                : (current ? "" : getString(R.string.quick_tap_switch)));
        status.setTextColor(current || quickSwitching
                ? ThemeKit.color(this, R.attr.yu_accent)
                : ThemeKit.color(this, R.attr.yu_text_secondary));
        name.setText(shortModelName(modelName(id)));
        name.setTextColor(ThemeKit.color(this, R.attr.yu_text_primary));
    }

    /** 刷新主页一键切换双卡片。 */
    private void refreshQuickSwitchButton() {
        String a = quickPreset(KEY_QUICK_A);
        String b = quickPreset(KEY_QUICK_B);
        renderQuickCard(quickCardA, quickLabelA, quickStatusA, quickNameA, a, "A");
        renderQuickCard(quickCardB, quickLabelB, quickStatusB, quickNameB, b, "B");
        boolean needConfig = TextUtils.isEmpty(a) || TextUtils.isEmpty(b)
                || !modelAvailable(a) || !modelAvailable(b);
        if (quickConfigButton != null) {
            quickConfigButton.setVisibility(needConfig ? View.VISIBLE : View.GONE);
        }
    }

    /** 长按配置模式：把选中的模型直接写入对应槽位，返回 false 表示槽位冲突未保存。 */
    private boolean saveQuickPresetForSlot(String slot, String modelId) {
        String key = "A".equals(slot) ? KEY_QUICK_A : KEY_QUICK_B;
        String other = "A".equals(slot) ? quickPreset(KEY_QUICK_B) : quickPreset(KEY_QUICK_A);
        if (modelId.equals(other)) {
            toast(getString(R.string.quick_same_model));
            return false;
        }
        saveQuickPreset(key, modelId, itemName(modelId));
        toast(getString(R.string.quick_saved, slot, itemName(modelId)));
        refreshQuickSwitchButton();
        return true;
    }

    /** 保存当前模型为预设 A 或 B，并校验不重复。 */
    private void saveQuickPresetFromPicker(final String key, final String label) {
        if (TextUtils.isEmpty(currentModelId)) {
            toast("当前没有选中的模型");
            return;
        }
        String other = KEY_QUICK_A.equals(key) ? quickPreset(KEY_QUICK_B) : quickPreset(KEY_QUICK_A);
        if (currentModelId.equals(other)) {
            toast(getString(R.string.quick_same_model));
            return;
        }
        saveQuickPreset(key, currentModelId, modelName(currentModelId));
        toast(getString(R.string.quick_saved, label, modelName(currentModelId)));
        refreshQuickSwitchButton();
    }

    /** 点卡片切换：当前卡不可点，对侧卡点击即切，未配置/失效引导配置。 */
    private void onQuickCardClick(final String slot) {
        if (quickSwitching) {
            return;
        }
        String a = quickPreset(KEY_QUICK_A);
        String b = quickPreset(KEY_QUICK_B);
        if (TextUtils.isEmpty(a) || TextUtils.isEmpty(b)) {
            showModelPicker();
            return;
        }
        String target = "A".equals(slot) ? a : b;
        if (!modelAvailable(target)) {
            toast(getString(R.string.quick_missing_model));
            showModelPicker();
            return;
        }
        if (target.equals(currentModelId)) {
            return;
        }
        quickSwitching = true;
        refreshQuickSwitchButton();
        switchModel(new ModelItem(target, modelName(target)));
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                quickSwitching = false;
                refreshQuickSwitchButton();
            }
        }, 2000L);
    }

    // ------------------------------------------------------------ 模型切换

    /** 当前模型行：优先显示 config.model_id 对应的 display_name，切换后立即生效。 */
    private void renderModelName(JSONObject payload) {
        if (payload == null) {
            return;
        }
        String selectedId = "";
        JSONObject config = payload.optJSONObject("config");
        if (config != null) {
            selectedId = config.optString("model_id", "");
        }
        if (!TextUtils.isEmpty(selectedId)) {
            currentModelId = selectedId;
        }
        String label = "";
        String game = "";
        org.json.JSONArray models = payload.optJSONArray("models");
        if (models != null && !TextUtils.isEmpty(selectedId)) {
            for (int i = 0; i < models.length(); i++) {
                JSONObject item = models.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                if (selectedId.equals(item.optString("id"))) {
                    label = item.optString("display_name", selectedId);
                    game = normalizeGame(item.optString("game_profile", ""));
                    break;
                }
            }
        }
        if (TextUtils.isEmpty(label)) {
            JSONObject runtime = payload.optJSONObject("state");
            JSONObject detection = runtime == null ? null : runtime.optJSONObject("detection");
            if (detection != null) {
                label = detection.optString("model_name", "");
            }
            if (TextUtils.isEmpty(label)) {
                label = selectedId;
            }
        }
        if (!TextUtils.isEmpty(label)) {
            modelValue.setText(label);
            if (modelMetaValue != null) {
                modelMetaValue.setText(TextUtils.isEmpty(game) ? "" : game);
                modelMetaValue.setTextColor(ThemeKit.color(this, R.attr.yu_text_hint));
            }
            modelInfoFailedNotified = false;
        } else {
            // 连接成功但拿不到当前模型：保留旧值，首次失败时提示，不反复 toast/刷屏。
            if (modelMetaValue != null) {
                modelMetaValue.setText(R.string.model_info_failed);
                modelMetaValue.setTextColor(ThemeKit.color(this, R.attr.yu_danger));
            }
            if (!modelInfoFailedNotified) {
                modelInfoFailedNotified = true;
                statusDetail.setText(R.string.model_info_failed);
                toast(getString(R.string.model_info_failed));
                log(getString(R.string.model_info_failed));
            }
        }
    }

    /** 模型选择弹窗：按游戏名分组，只显示模型名。 */
    private void showModelPicker() {
        JSONObject payload = lastPayload;
        if (payload == null) {
            quickConfigSlot = null;
            toast("尚未获取到模型列表，请稍后重试");
            return;
        }
        org.json.JSONArray models = payload.optJSONArray("models");
        if (models == null || models.length() == 0) {
            quickConfigSlot = null;
            toast("设备上没有可用模型");
            return;
        }

        final Map<String, List<ModelItem>> groups = new LinkedHashMap<String, List<ModelItem>>();
        for (int i = 0; i < models.length(); i++) {
            JSONObject item = models.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.optString("id", "");
            String name = item.optString("display_name", "");
            if (id.isEmpty()) {
                continue;
            }
            if (name.isEmpty()) {
                name = id;
            }
            if (!item.optBoolean("enabled", true)) {
                continue;
            }
            String game = normalizeGame(item.optString("game_profile", ""));
            List<ModelItem> list = groups.get(game);
            if (list == null) {
                list = new ArrayList<ModelItem>();
                groups.put(game, list);
            }
            list.add(new ModelItem(id, name));
        }
        if (groups.isEmpty()) {
            toast("设备上没有可用模型");
            return;
        }

        int totalCount = 0;
        for (List<ModelItem> list : groups.values()) {
            totalCount += list.size();
        }

        List<String> gameNames = new ArrayList<String>(groups.keySet());
        Collections.sort(gameNames, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int rankA = gameRank(a);
                int rankB = gameRank(b);
                if (rankA != rankB) {
                    return rankA - rankB;
                }
                return a.compareTo(b);
            }
        });

        final View content = getLayoutInflater().inflate(R.layout.dialog_model_picker, null);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);

        final LinearLayout groupsContainer = (LinearLayout) content.findViewById(R.id.pickerGroups);
        final ScrollView scroll = (ScrollView) content.findViewById(R.id.pickerScroll);
        TextView subtitle = (TextView) content.findViewById(R.id.pickerSubtitle);
        subtitle.setText(quickConfigSlot == null
                ? "共 " + gameNames.size() + " 类 · " + totalCount + " 个模型"
                : "配置预设 " + quickConfigSlot + " · 选中后保存并切换");
        // 一键切换预设：显示当前两个槽位，并可把当前模型存为 A / B
        final TextView presetA = (TextView) content.findViewById(R.id.quickPresetAText);
        final TextView presetB = (TextView) content.findViewById(R.id.quickPresetBText);
        final String idA = quickPreset(KEY_QUICK_A);
        final String idB = quickPreset(KEY_QUICK_B);
        presetA.setText(getString(R.string.quick_preset_a) + "：" + (TextUtils.isEmpty(idA) ? "未配置" : modelName(idA)));
        presetB.setText(getString(R.string.quick_preset_b) + "：" + (TextUtils.isEmpty(idB) ? "未配置" : modelName(idB)));
        content.findViewById(R.id.quickSaveAButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQuickPresetFromPicker(KEY_QUICK_A, "A");
                dialog.dismiss();
            }
        });
        content.findViewById(R.id.quickSaveBButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQuickPresetFromPicker(KEY_QUICK_B, "B");
                dialog.dismiss();
            }
        });

        content.findViewById(R.id.pickerCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        int estimatedHeight = 0;
        boolean firstGroup = true;
        for (final String game : gameNames) {
            TextView header = new TextView(this);
            header.setText(game);
            header.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            header.setTextSize(11);
            header.setPadding(dp(6), firstGroup ? dp(4) : dp(14), dp(6), dp(4));
            groupsContainer.addView(header);
            estimatedHeight += dp(firstGroup ? 26 : 36);
            firstGroup = false;

            for (final ModelItem item : groups.get(game)) {
                boolean current = item.id.equals(currentModelId);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(46));
                row.setPadding(dp(10), dp(6), dp(10), dp(6));
                row.setBackgroundResource(current
                        ? R.drawable.bg_model_row_current : R.drawable.bg_model_row);
                row.setClickable(true);

                TextView name = new TextView(this);
                name.setText(item.name);
                name.setTextSize(15);
                name.setTextColor(current
                        ? ThemeKit.color(this, R.attr.yu_accent)
                        : ThemeKit.color(this, R.attr.yu_text_primary));
                name.setMaxLines(1);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                LinearLayout.LayoutParams nameParams =
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(name, nameParams);

                if (current) {
                    ImageView check = new ImageView(this);
                    check.setImageResource(R.drawable.ic_check);
                    LinearLayout.LayoutParams checkParams =
                            new LinearLayout.LayoutParams(dp(18), dp(18));
                    checkParams.setMarginStart(dp(8));
                    row.addView(check, checkParams);
                }

                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rowParams.bottomMargin = dp(2);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        final String slot = quickConfigSlot;
                        dialog.dismiss();
                        if (slot != null && !saveQuickPresetForSlot(slot, item.id)) {
                            return;
                        }
                        switchModel(item);
                    }
                });
                groupsContainer.addView(row, rowParams);
                estimatedHeight += dp(48);
            }
        }

        // 列表超过 400dp 时固定高度，避免弹窗顶出屏幕
        int maxHeight = dp(400);
        scroll.getLayoutParams().height = Math.min(estimatedHeight + dp(8), maxHeight);

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                quickConfigSlot = null;
                refreshQuickSwitchButton();
            }
        });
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

    /** 调 POST /api/models/select 切换模型。 */
    private void switchModel(final ModelItem item) {
        if (item.id.equals(currentModelId)) {
            return;
        }
        statusDetail.setText("切换模型：" + item.name);
        log("切换模型：" + item.name);
        netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ApiClient activeClient = client;
                    activeClient.selectModel(item.id);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            currentModelId = item.id;
                            modelValue.setText(item.name);
                            if (quickSwitching) {
                                quickSwitching = false;
                                refreshQuickSwitchButton();
                            }
                            toast("已切换：" + item.name);
                            log("切换成功：" + item.name + "（" + item.id + "）");
                            fetchState();
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            quickSwitching = false;
                            refreshQuickSwitchButton();
                            toast("切换失败：" + e.getMessage());
                            log("切换失败 [" + e.status() + "] " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    /** 游戏名归一：cf → CF，generic → 通用。 */
    private static String normalizeGame(String raw) {
        String game = raw == null ? "" : raw.trim();
        if (game.isEmpty()) {
            return "未分类";
        }
        if ("generic".equalsIgnoreCase(game)) {
            return "通用";
        }
        if (game.toLowerCase().startsWith("cf")) {
            return "CF" + game.substring(2);
        }
        return game;
    }

    /** 分组顺序与网页端筛选标签一致。 */
    private static int gameRank(String game) {
        if ("三角洲".equals(game)) {
            return 1;
        }
        if ("三角洲大战场".equals(game)) {
            return 2;
        }
        if ("瓦".equals(game)) {
            return 3;
        }
        if ("CF".equals(game)) {
            return 4;
        }
        if ("CF生化".equals(game)) {
            return 5;
        }
        if ("通用".equals(game)) {
            return 6;
        }
        return 99;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 弹窗里的一行模型。 */
    private static final class ModelItem {
        final String id;
        final String name;

        ModelItem(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    // ------------------------------------------------------------ 网络自动适配

    /** 监听网络变化（切 Wi-Fi、IP 变化、断网恢复）。 */
    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    onNetworkChanged("网络已连接");
                }

                @Override
                public void onLost(Network network) {
                    onNetworkChanged("网络已断开");
                }
            };
            if (Build.VERSION.SDK_INT >= 24) {
                cm.registerDefaultNetworkCallback(networkCallback);
            } else {
                NetworkRequest request = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                        .build();
                cm.registerNetworkCallback(request, networkCallback);
            }
        } catch (Exception ignored) {
            networkCallback = null;
        }
    }

    private void unregisterNetworkCallback() {
        if (networkCallback == null) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.unregisterNetworkCallback(networkCallback);
            }
        } catch (Exception ignored) {
            // 未注册或已注销
        } finally {
            networkCallback = null;
        }
    }

    /** 网络变化后：清 mDNS 缓存、刷新本机提示、必要时立即重新适配。 */
    private void onNetworkChanged(final String reason) {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                MdnsResolver.clearCache();
                refreshLocalHint();
                log(reason + "，重新检测后台地址");
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (actionBusy || adapting || PowerGuard.blocked()) {
                            // 重启/关机过渡期不做后台扫描，避免设备掉线时反复盲扫 254 台。
                            return;
                        }
                        if (System.currentTimeMillis() - lastAutoAdaptAt < 20000L) {
                            return; // 冷却期内不重复扫描
                        }
                        autoAdapt(false);
                    }
                }, 900);
            }
        }, 200);
    }

    /** 底部提示本机当前 IP 与网段。 */
    private void refreshLocalHint() {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final NetworkScanner.LocalNetwork local = NetworkScanner.detectLocal(MainActivity.this);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (TextUtils.isEmpty(local.ip)) {
                            localHint.setText("本机未连接局域网");
                        } else {
                            localHint.setText("本机 " + local.ip + " · 网段 " + local.cidr
                                    + " · 网关 " + local.gateway);
                        }
                    }
                });
            }
        });
    }

    /**
     * 动态适配后台地址：识别本机网段 → 若当前地址可用则保持 → 否则扫本网段对应端口，
     * 命中 YU 设备（/api/state 指纹）即自动切换。
     */
    /** 自动适配任务兜底：异常也要复位 adapting，避免按钮永久失效。 */
    private void runAdaptTask(final Runnable task, final boolean interactive) {
        try {
            task.run();
        } catch (Exception e) {
            android.util.Log.w("MainActivity", "auto adapt crashed", e);
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            adaptFailed("自动适配异常：" + detail, interactive, adaptCancelFlag);
        } finally {
            main.post(new Runnable() {
                @Override
                public void run() {
                    adapting = false;
                }
            });
        }
    }

    /** hits 在扫描回调线程写入，所有读取都需在同一把锁下进行。 */
    private static boolean hitsEmpty(List<NetworkScanner.HostResult> hits) {
        synchronized (hits) {
            return hits.isEmpty();
        }
    }

    /** 点「自动适配地址」先说明并让用户确认端口（默认 8080）。 */
    private void showAutoAdaptDialog() {
        if (adapting) {
            toast("正在自动适配，请稍候");
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_adapt, null);
        dialog.setContentView(content);

        final EditText portInput = (EditText) content.findViewById(R.id.adaptPortInput);
        portInput.setText(String.valueOf(adaptPort));
        portInput.setSelection(portInput.getText().length());

        content.findViewById(R.id.adaptCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        content.findViewById(R.id.adaptOk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String raw = portInput.getText().toString().trim();
                int port;
                try {
                    port = raw.isEmpty() ? AppConfig.DEFAULT_ADAPT_PORT : Integer.parseInt(raw);
                } catch (NumberFormatException e) {
                    toast("端口需为 1–65535 的数字");
                    return;
                }
                if (port < 1 || port > 65535) {
                    toast("端口需为 1–65535 的数字");
                    return;
                }
                hideKeyboard();
                adaptPort = port;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_ADAPT_PORT, port).apply();
                dialog.dismiss();
                autoAdapt(true);
            }
        });

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.62f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            window.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 用户点「取消」：置位标记并立即复位 UI，后台线程会在下一次检查点退出。 */
    private void cancelAdapt() {
        if (!adapting) {
            hideAdaptProgress();
            return;
        }
        if (adaptCancelFlag != null) {
            adaptCancelFlag.set(true);
        }
        adapting = false;
        hideAdaptProgress();
        // 状态文案由 1.5s 轮询刷新，不能用来显示一次性提示，否则立刻被覆盖。
        adaptSuppressedUntil = System.currentTimeMillis() + 5 * 60 * 1000L;
        toast("已取消自动适配");
        log("已取消自动适配（5 分钟内不再自动重试；手动点按钮仍可立即开始）");
    }

    /** 更新首页适配进度（仅手动触发时显示）。 */
    private void showAdaptProgress(final String text, final int pct) {
        final int clamped = Math.max(0, Math.min(100, pct));
        if (clamped == adaptPct) {
            return;
        }
        adaptPct = clamped;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (adaptProgressBox == null) {
                    return;
                }
                adaptProgressBox.setVisibility(View.VISIBLE);
                adaptProgressText.setText(text);
                adaptProgressBar.setProgress(clamped);
            }
        });
    }

    /** 收尾：进度推到 100% 再隐藏，成功/换址两条路径共用。 */
    private void finishAdaptProgress(final boolean interactive, final String message) {
        if (!interactive) {
            return;
        }
        showAdaptProgress(message, 100);
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                hideAdaptProgress();
            }
        }, 800L);
    }

    /** 结束后收起进度，避免占位。 */
    private void hideAdaptProgress() {
        adaptPct = -1;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (adaptProgressBox != null) {
                    adaptProgressBox.setVisibility(View.GONE);
                }
            }
        });
    }

    /**
     * 动态适配后台地址。判定顺序：
     * 1) 以界面输入框为准（不用 client 里可能过期的旧值）；
     * 2) 输入框为空 → 直接自动发现（等同于"地址被删掉"）；
     * 3) 输入框地址可用 → 保持，不做无谓改动；
     * 4) 不可用 → 枚举本机所有网段（多网卡），按候选端口逐个扫描，命中 YU 设备即切换；
     * 5) 原配置是主机名且仍指向同一台设备时保留主机名形式，避免界面被改成 IP。
     */
    private void autoAdapt(final boolean interactive) {
        if (adapting || actionBusy || PowerGuard.ACTION_BUSY.get()) {
            if (interactive) {
                toast(adapting ? "正在自动适配，请稍候" : "设备操作进行中，请稍候再试");
            }
            return;
        }
        if (!interactive && PowerGuard.TRANSITION.get()) {
            // 自动触发的适配必须避开关机后的过渡期；手动点「自动适配」仍允许重新接入。
            return;
        }
        if (!interactive && System.currentTimeMillis() < adaptSuppressedUntil) {
            // 用户刚手动取消过，5 分钟内不自动重试；手动点按钮不受限制。
            return;
        }
        if (!interactive && System.currentTimeMillis() < adaptSuppressedUntil) {
            // 用户刚手动取消过，5 分钟内不自动重试；手动点按钮不受限制。
            return;
        }
        adapting = true;
        final java.util.concurrent.atomic.AtomicBoolean cancel =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        adaptCancelFlag = cancel;
        lastAutoAdaptAt = System.currentTimeMillis();
        if (interactive) {
            showAdaptProgress("校验界面地址…", 5);
        }

        final String typed = ApiClient.normalize(addressInput.getText().toString());
        final String base = typed.isEmpty() ? client.baseUrl() : typed;
        final int configuredPort = adaptPort;
        if (interactive) {
            statusText.setText("自动适配中…");
            statusDetail.setText(typed.isEmpty() ? "正在识别设备 · 端口 " + configuredPort
                    : "校验地址 · 端口 " + configuredPort);
            log("自动适配：识别本机网段，目标端口 " + configuredPort);
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                runAdaptTask(new Runnable() {
                    @Override
                    public void run() {
                // 1) 配置回退链：界面地址 → 上次可用地址 → 内置默认地址
                List<String> candidates = new ArrayList<String>();
                addCandidate(candidates, typed);
                addCandidate(candidates, lastGoodBase);
                addCandidate(candidates, AppConfig.DEFAULT_BASE);
                for (int i = 0; i < candidates.size(); i++) {
                    if (cancel.get()) {
                        return;
                    }
                    // 端口以用户在弹窗里填的为准：主机取自候选链，端口统一替换。
                    String candidate = AddressUtils.withPort(candidates.get(i), adaptPort);
                    if (interactive) {
                        showAdaptProgress("校验 " + candidate, 8 + i * 6);
                    }
                    try {
                        ApiClient probe = candidate.equals(client.baseUrl()) ? client : new ApiClient(candidate);
                        probe.state();
                        String message = candidate.equals(typed) && !typed.isEmpty()
                                ? "地址可用，保持 " + candidate
                                : "配置回退成功：" + candidate;
                        completeAdapt(candidate, message, interactive, cancel);
                        return;
                    } catch (ApiClient.ApiException ignored) {
                        // 该候选不可用，试下一个
                    }
                }

                // 2) 多网卡：拿到全部网段
                final List<NetworkScanner.LocalNetwork> networks = NetworkScanner.detectAll(MainActivity.this);
                if (networks.isEmpty()) {
                    adaptFailed("未连接局域网，无法自动适配", interactive, cancel);
                    return;
                }

                // 3) 多端口：配置端口优先，再兜底 8080 / 80；去重避免重复扫描
                final java.util.LinkedHashSet<Integer> portSet =
                        new java.util.LinkedHashSet<Integer>();
                portSet.add(adaptPort);
                portSet.add(8080);
                portSet.add(80);
                final int[] ports = new int[portSet.size()];
                int portCursor = 0;
                for (Integer port : portSet) {
                    ports[portCursor++] = port;
                }
                final List<NetworkScanner.HostResult> hits = new ArrayList<NetworkScanner.HostResult>();
                for (int i = 0; i < networks.size() && hitsEmpty(hits) && !cancel.get(); i++) {
                    final NetworkScanner.LocalNetwork net = networks.get(i);
                    final int netIndex = i;
                    for (int j = 0; j < ports.length && hitsEmpty(hits); j++) {
                        final int port = ports[j];
                        final int portIndex = j;
                        final int combos = networks.size() * ports.length;
                        if (interactive) {
                            final String tip = "扫描 " + net.cidr + " · 端口 " + port;
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    statusDetail.setText(tip);
                                }
                            });
                        }
                        // 大网段（/23、/22 等）主机多，缩短单机超时以免一轮要几分钟；
                        // 局域网 RTT 通常低于 10ms，200ms 足够。
                        int hostCount = NetworkScanner.hostCount(net.cidr);
                        int probeTimeout = hostCount > 2048 ? 200 : 350;
                        NetworkScanner.scan(net.cidr, port, probeTimeout, 48, new NetworkScanner.Listener() {
                            @Override
                            public void onHost(NetworkScanner.HostResult result) {
                                if (result.isOpen() && result.detail != null && result.detail.startsWith("YU")) {
                                    synchronized (hits) {
                                        hits.add(result);
                                    }
                                }
                            }

                            @Override
                            public void onProgress(int done, int total) {
                                if (!interactive || total <= 0) {
                                    return;
                                }
                                // 扫描阶段占总进度的 25% → 85%
                                int base = 25 + (netIndex * ports.length + portIndex) * 60 / Math.max(1, combos);
                                int step = 60 / Math.max(1, combos);
                                showAdaptProgress("扫描 " + net.cidr + " · 端口 " + port
                                        + " · " + done + "/" + total, base + done * step / total);
                            }

                            @Override
                            public void onFinished(int total) {
                            }

                            @Override
                            public void onError(String message) {
                            }
                        }, cancel);
                    }
                }

                if (cancel.get()) {
                    return;
                }
                if (hitsEmpty(hits)) {
                    StringBuilder scanned = new StringBuilder();
                    for (int i = 0; i < networks.size(); i++) {
                        if (i > 0) {
                            scanned.append("、");
                        }
                        scanned.append(networks.get(i).cidr);
                    }
                    adaptFailed("未发现 YU 服务（已扫 " + scanned + " · 端口 " + AddressUtils.joinPorts(ports) + "）", interactive, cancel);
                    return;
                }

                // 4) 选中目标：上次可用主机 > 当前配置主机 > 排序第一
                String previousHost = AddressUtils.hostOf(base);
                String preferredHost = AddressUtils.hostOf(lastGoodBase);
                if (preferredHost.isEmpty()) {
                    preferredHost = previousHost;
                }
                String preferredIp = preferredHost;
                if (!preferredHost.isEmpty() && !ApiClient.isIpLiteral(preferredHost)) {
                    java.net.InetAddress resolved = MdnsResolver.resolve(preferredHost, 900);
                    if (resolved != null) {
                        preferredIp = resolved.getHostAddress();
                    }
                }
                NetworkScanner.HostResult chosen;
                synchronized (hits) {
                    chosen = hits.get(0);
                    for (NetworkScanner.HostResult candidate : hits) {
                        if (!preferredIp.isEmpty() && candidate.ip.equals(preferredIp)) {
                            chosen = candidate;
                            break;
                        }
                    }
                }
                String host = chosen.ip;
                if (!preferredHost.isEmpty() && !ApiClient.isIpLiteral(preferredHost)
                        && chosen.ip.equals(preferredIp)) {
                    // 主机名仍指向这台设备就保留主机名，界面更稳定
                    host = preferredHost;
                }
                String adopted = "http://" + host + ":" + chosen.port;
                completeAdapt(adopted, "自动适配成功：" + adopted + " · " + chosen.detail, interactive, cancel);
                    }
                }, interactive);
            }
        }, "auto-adapt").start();
    }

    /** 记录最近一次确认可用的地址，供自动适配回退用。 */
    private void rememberGoodBase(String base) {
        if (base == null || base.isEmpty() || base.equals(lastGoodBase)) {
            return;
        }
        lastGoodBase = base;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_GOOD, base).apply();
    }

    private static void addCandidate(List<String> list, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (String existing : list) {
            if (existing.equals(value)) {
                return;
            }
        }
        list.add(value);
    }

    /** 适配成功收尾：地址有变化才切换，否则只刷新状态。 */
    private void completeAdapt(final String base, final String message, final boolean interactive,
                               final java.util.concurrent.atomic.AtomicBoolean token) {
        if (token != null && token.get()) {
            return; // 本轮已被取消，晚到的结果不能覆盖“已取消”
        }
        if (!base.equals(client.baseUrl())) {
            finishAdaptProgress(interactive, message);
            adoptBase(base, message);
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                adapting = false;
                // 成功回读到设备后，关机/重启过渡期结束，恢复失败态渲染。
                PowerGuard.TRANSITION.set(false);
                consecutiveFailures = 0;
                addressInput.setText(base);
                finishAdaptProgress(interactive, message);
                log(message);
                if (interactive) {
                    toast(message);
                }
                statusText.setText("已连接");
                statusDetail.setText(base);
                fetchState();
            }
        });
    }

    private void adaptFailed(final String message, final boolean interactive,
                             final java.util.concurrent.atomic.AtomicBoolean token) {
        if (token != null && token.get()) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                adapting = false;
                if (interactive) {
                    hideAdaptProgress();
                }
                log("自动适配失败：" + message);
                if (interactive) {
                    toast(message);
                    statusText.setText("未找到设备");
                    statusDetail.setText(message);
                }
            }
        });
    }

    /** 切换后台地址并立即回读状态。 */
    private void adoptBase(final String base, final String logLine) {
        main.post(new Runnable() {
            @Override
            public void run() {
                adapting = false;
                // 成功回读到设备后，关机/重启过渡期结束，恢复失败态渲染。
                PowerGuard.TRANSITION.set(false);
                consecutiveFailures = 0;
                generation++;
                addressInput.setText(base);
                client = new ApiClient(base);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BASE, base).apply();
                log(logLine);
                toast(logLine);
                statusText.setText("已切换地址");
                statusDetail.setText(base);
                fetchState();
                refreshLocalHint();
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // 主题切换走 recreate()：面板展开意图要跟着走，否则重建后又被自动收起
        if (configUserChoice != null) {
            outState.putBoolean("configUserChoiceSet", true);
            outState.putBoolean("configUserChoice", configUserChoice);
        }
    }

    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_WIFI && resultCode == RESULT_OK && data != null) {
            String base = data.getStringExtra(WifiActivity.RESULT_BASE_URL);
            if (base != null && !base.isEmpty()) {
                adoptBase(base, "已使用设备 IP：" + base);
            }
            return;
        }
        if (requestCode == REQUEST_SCAN && resultCode == RESULT_OK && data != null) {
            String base = data.getStringExtra(ScanActivity.RESULT_BASE_URL);
            if (base != null && !base.isEmpty()) {
                adoptBase(base, "从扫描结果接入：" + base);
            }
            return;
        }
        if (requestCode == REQUEST_INSTALL_PERMISSION) {
            // 从「安装未知应用」设置页返回：部分 ROM 开关写入 AppOps 有延迟（努比亚 Android 11 实测返回瞬间
            // canRequestPackageInstalls() 仍为 false），轮询几次再判定，避免误报"未授权"逼用户点重试。
            resumeAfterPermissionWithRetry(0);
        }
    }

    /** 从授权设置页返回后确认权限生效：最多轮询 PERMISSION_RETRY_MAX 次（每次 300ms），仍为 false 才判失败。 */
    private void resumeAfterPermissionWithRetry(final int attempt) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (UpdateInstaller.canInstall(this)) {
            UpdateManager.resumeAfterPermission(this);
            return;
        }
        if (attempt < PERMISSION_RETRY_MAX) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    resumeAfterPermissionWithRetry(attempt + 1);
                }
            }, PERMISSION_RETRY_DELAY_MS);
        } else {
            UpdateManager.permissionDenied();
        }
    }

    private boolean commitAddress() {
        String normalized = ApiClient.normalize(addressInput.getText().toString());
        if (TextUtils.isEmpty(normalized)) {
            // 地址被清空：静默走自动识别，界面不留任何提示文案（占位、Toast、状态说明都不出现）
            autoAdapt(false);
            return false;
        }
        addressInput.setText(normalized);
        if (!normalized.equals(client.baseUrl())) {
            client = new ApiClient(normalized);
            consecutiveFailures = 0;
            lastAutoAdaptAt = 0L;
            PowerGuard.TRANSITION.set(false);
            generation++;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BASE, normalized).apply();
        }
        return true;
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(addressInput.getWindowToken(), 0);
            }
        } catch (RuntimeException ignored) {
            // 输入法未初始化时忽略
        }
    }

    /** 执行启动 / 停止请求。 */
    private void perform(final boolean isStart) {
        if (actionBusy) {
            return;
        }
        actionBusy = true;
        final ApiClient activeClient = client;
        setCardsEnabled(false);
        statusText.setText(isStart ? "正在启动…" : "正在停止…");
        statusDetail.setText("");
        log((isStart ? "POST /api/control/start" : "POST /api/control/stop") + " 发送中");

        netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject data = isStart ? activeClient.start() : activeClient.stop();
                    final String state = data.optString("status", isStart ? "starting" : "stopped");
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            actionBusy = false;
                            setCardsEnabled(true);
                            toast(isStart ? "启动指令已下发" : "停止指令已下发");
                            log((isStart ? "启动成功" : "停止成功") + " · status=" + state);
                            applyRuntime(data);
                            main.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    fetchState();
                                }
                            }, 400);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            actionBusy = false;
                            setCardsEnabled(true);
                            String title = isStart ? "启动失败" : "停止失败";
                            toast(title + "：" + e.getMessage());
                            log(title + " [" + e.status() + "] " + e.getMessage());
                            statusText.setText(title);
                            statusDetail.setText("HTTP " + e.status());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_danger));
                            renderConnection(false, title);
                            updatePreviewForState(false);
                        }
                    });
                }
            }
        });
    }

    /** 轮询 /api/state。单飞 + 独立线程池 + 代际校验，避免慢请求排队导致界面陈旧。 */
    private void fetchState() {
        if (actionBusy || pollInFlight) {
            return;
        }
        pollInFlight = true;
        final ApiClient activeClient = client;
        final int generationAtRequest = generation;
        try {
            netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject payload = activeClient.state();
                    final JSONObject stateData = payload;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            pollInFlight = false;
                            if (generationAtRequest != generation) {
                                return; // 地址已切换，丢弃旧响应
                            }
                            consecutiveFailures = 0;
                            PowerGuard.TRANSITION.set(false); // 设备回来了，解除过渡期
                            rememberGoodBase(activeClient.baseUrl());
                            renderStatus(stateData);
                            if (componentHost != null) {
                                componentHost.dispatchState(stateData, null, activeClient.baseUrl());
                            }
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            pollInFlight = false;
                            if (generationAtRequest != generation) {
                                return;
                            }
                            consecutiveFailures++;
                            if (PowerGuard.TRANSITION.get()) {
                                return;
                            }
                            boolean cooling = System.currentTimeMillis() - lastAutoAdaptAt < 20000L;
                            if (consecutiveFailures >= 3 && !adapting && !cooling && !PowerGuard.TRANSITION.get()
                                    && System.currentTimeMillis() >= adaptSuppressedUntil) {
                                log("连续 3 次读取失败，尝试自动适配后台地址");
                                autoAdapt(false);
                            }
                            statusText.setText("未连接");
                            statusDetail.setText(e.getMessage());
                            setDot(ThemeKit.color(MainActivity.this, R.attr.yu_dot_idle));
                            modelValue.setText("--");
                            metricFpsValue.setText("--");
                            metricLatencyValue.setText("--");
                            metricTempValue.setText("--");
                            renderConnection(false, e.getMessage());
                            updatePreviewForState(false);
                            if (componentHost != null) {
                                componentHost.dispatchState(null, e.getMessage(), activeClient.baseUrl());
                            }
                        }
                    });
                }
            }
            });
        } catch (RuntimeException e) {
            // 线程池已关闭（Activity 销毁）时不能让单飞标志永久为 true。
            pollInFlight = false;
            android.util.Log.w("MainActivity", "poll task rejected", e);
        }
    }

    /** 把运行时对象映射到界面。 */
    /**
     * 生成斜向平铺水印：24sp 粗体、红色半透明（alpha 约 15%）、
     * 每块 320x240dp 一个文字，通过 BitmapDrawable 的 REPEAT 模式平铺整页。
     */
    private void initHotkeyWatermark() {
        if (hotkeyWatermarkLayer == null) {
            return;
        }
        int tileW = dp(320);
        int tileH = dp(240);
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                tileW, tileH, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setColor(ThemeKit.color(this, R.attr.yu_overlay_danger));
        paint.setTextSize(dp(24));
        paint.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        paint.setTextAlign(android.graphics.Paint.Align.CENTER);
        String text = "热键已全部禁用";
        float textW = paint.measureText(text);
        canvas.save();
        canvas.translate(tileW / 2f, tileH / 2f);
        canvas.rotate(-25);
        canvas.drawText(text, 0, 0, paint);
        canvas.restore();
        android.graphics.drawable.BitmapDrawable drawable =
                new android.graphics.drawable.BitmapDrawable(getResources(), bitmap);
        drawable.setTileModeXY(android.graphics.Shader.TileMode.REPEAT,
                android.graphics.Shader.TileMode.REPEAT);
        hotkeyWatermarkLayer.setBackgroundDrawable(drawable);
    }

    /** 热键全部禁用时显示红蒙层与平铺水印；否则恢复默认并隐藏。 */
    private void setHotkeysSuspended(boolean suspended) {
        if (hotkeyDisabledOverlay == null || hotkeyWatermarkLayer == null) {
            return;
        }
        int visibility = suspended ? View.VISIBLE : View.GONE;
        hotkeyDisabledOverlay.setVisibility(visibility);
        hotkeyWatermarkLayer.setVisibility(visibility);
    }

    private void applyRuntime(JSONObject runtime) {
        if (runtime == null) {
            return;
        }
        boolean running = runtime.optBoolean("running", false);
        String state = runtime.optString("status", running ? "running" : "stopped");
        JSONObject detection = runtime.optJSONObject("detection");
        JSONObject license = runtime.optJSONObject("license");
        JSONObject latency = runtime.optJSONObject("latency");
        JSONObject capture = runtime.optJSONObject("capture");
        JSONObject aim = runtime.optJSONObject("aim");
        // 与网页端一致：state.aim.hotkeys_suspended === true 即判定热键全部禁用
        setHotkeysSuspended(aim != null && aim.optBoolean("hotkeys_suspended", false));

        statusText.setText(formatState(state, running));
        String detail;
        if ("starting".equals(state)) {
            detail = "模型加载中…";
        } else if (running) {
            detail = "实时推理运行中";
        } else if ("error".equals(state)) {
            detail = "运行故障，请查看最后错误";
        } else {
            detail = "设备空闲，可启动";
        }
        statusDetail.setText(detail);
        setDot(ThemeKit.color(this, running ? R.attr.yu_ok
                : ("error".equals(state) ? R.attr.yu_danger : R.attr.yu_dot_idle)));

        String modelName = detection != null ? detection.optString("model_name", "") : "";
        if (TextUtils.isEmpty(modelName)) {
            modelName = runtime.optString("selected_model_id", "未选择模型");
        }
        modelValue.setText(modelName);

        // 方案一指标条：帧率 / 延迟 / 温度（运行状态在 statusText）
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

        renderToggle(state, running);
        maybePromptActivation(license);
    }

    /**
     * P1-5 授权激活：与网页控制台同一触发条件（license.valid == false 即授权门）。
     * 页面本身不在任何常规界面给入口，只在此同步拉起；
     * 重复触发与取消后的抑制由 ActivationGate 统一管理，避免连环弹窗。
     */
    private void maybePromptActivation(JSONObject license) {
        if (license == null) {
            return;
        }
        boolean valid = license.optBoolean("valid", false);
        ActivationGate.onLicenseValid(valid);
        if (valid || !ActivationGate.mayPrompt()) {
            return;
        }
        Intent intent = new Intent(this, LicenseActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    private void renderStatus(JSONObject payload) {
        if (payload == null) {
            statusText.setText("未连接");
            statusDetail.setText("等待状态回读");
            setDot(ThemeKit.color(this, R.attr.yu_dot_idle));
            return;
        }
        lastPayload = payload;
        JSONObject runtime = payload.optJSONObject("state");
        if (runtime == null) {
            statusText.setText("状态异常");
            statusDetail.setText("返回数据缺少 state 字段");
            setDot(ThemeKit.color(this, R.attr.yu_danger));
            return;
        }
        applyRuntime(runtime);
        renderModelName(payload);
        refreshQuickSwitchButton();
    }

    private static String formatState(String state, boolean running) {
        if (running) {
            return "运行中";
        }
        if ("starting".equals(state)) {
            return "启动中";
        }
        if ("stopped".equals(state)) {
            return "已停止";
        }
        if ("error".equals(state)) {
            return "故障";
        }
        if ("locked".equals(state)) {
            return "已锁定";
        }
        return TextUtils.isEmpty(state) ? "未知" : state;
    }

    private void setCardsEnabled(boolean enabled) {
        toggleCard.setEnabled(enabled);
        toggleCard.setAlpha(enabled ? 1f : 0.55f);
    }

    /** 单个启停按钮的文案与配色：未运行=启动（绿），运行中=停止（红）。 */
    private void renderToggle(String state, boolean running) {
        boolean active = running || "starting".equals(state);
        runtimeActive = active;
        toggleCard.setBackgroundResource(active
                ? R.drawable.bg_button_stop : R.drawable.bg_button_start);
        toggleIcon.setBackgroundResource(active
                ? R.drawable.bg_power_icon_stop : R.drawable.bg_power_icon);
        toggleIcon.setImageResource(active ? R.drawable.ic_power_light : R.drawable.ic_power_dark);
        toggleTitle.setText(active ? "停止" : "启动");
        toggleSubtitle.setText(active ? "停止实时推理" : "启动实时推理");
        toggleTitle.setTextColor(ThemeKit.color(this,
                active ? R.attr.yu_stop_text : R.attr.yu_start_text));
        toggleSubtitle.setTextColor(ThemeKit.color(this,
                active ? R.attr.yu_stop_text_sub : R.attr.yu_start_text_sub));
        String label = active ? "停止实时推理" : "启动实时推理";
        toggleCard.setContentDescription(label);
        toggleIcon.setContentDescription(label);
    }

    /** 深色时显示太阳（点了变浅色），浅色时显示月亮；无障碍描述同步更新。 */
    private void refreshThemeButton() {
        if (themeButtonIcon == null || themeButton == null) {
            return;
        }
        boolean light = ThemeKit.isLight(this);
        themeButtonIcon.setImageResource(light ? R.drawable.ic_theme_moon : R.drawable.ic_theme_sun);
        String label = getString(light ? R.string.action_switch_dark : R.string.action_switch_light);
        themeButtonIcon.setContentDescription(label);
        themeButton.setContentDescription(label);
    }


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
            public void onFrame(Bitmap bitmap) {
                previewRunning = true;
                previewPlaceholder.setVisibility(View.GONE);
                previewStatusText.setText("直播中");
                lastFrame = bitmap;
                // 全屏与普通预览同源同帧：全屏打开时同步刷新，避免画面静止
                if (fullscreenDialog != null && fullscreenDialog.isShowing() && fullscreenView != null) {
                    fullscreenView.setImageBitmap(bitmap);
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
            chevron.setText(show ? "\u2304" : getString(R.string.glyph_chevron_right));
        }
    }

    private void renderConnection(boolean connected, String detail) {
        setConnectionDot(connected
                ? ThemeKit.color(this, R.attr.yu_ok)
                : ThemeKit.color(this, R.attr.yu_danger));
        connectionLabel.setText(connected ? client.baseUrl() : getString(R.string.status_disconnected));
        connectionDetail.setText(detail == null ? "" : detail);

        // 刚断开是新一轮故障：重新做空状态引导（自动展开）
        boolean justDisconnected = lastConnected != null && lastConnected && !connected;
        lastConnected = connected;
        if (justDisconnected) {
            configUserChoice = null;
        }
        // 用户手动定过就听用户的；没定过才按连接状态自动展开 / 收起
        setConfigPanelVisible(configUserChoice != null ? configUserChoice : !connected);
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
                return String.format(Locale.CHINA, "%.0f\u00b0C", value);
            }
        }
        JSONObject fan = runtime.optJSONObject("fan_control");
        if (fan != null) {
            double value = fan.optDouble("temperature_celsius", Double.NaN);
            if (!Double.isNaN(value)) {
                return String.format(Locale.CHINA, "%.0f\u00b0C", value);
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
            showPreviewPlaceholder(getString(R.string.preview_off));
            previewStatusText.setText("已关闭");
            // 需求：开关关闭时预览窗口同步隐藏（开关行保留，随时可再开）
            previewBody.setVisibility(View.GONE);
            return;
        }
        previewBody.setVisibility(View.VISIBLE);
        if (!runtimeActive) {
            stopPreview();
            showPreviewPlaceholder(getString(R.string.preview_idle));
            previewStatusText.setText("");
            return;
        }
        if (!isWifiOrConfirmedMobile()) {
            stopPreview();
            showPreviewPlaceholder("移动数据下预览未启用");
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

    /** 正在拉取版本清单，防止连点重复请求。 */
    private boolean updateChecking;
    /** 更新进度弹窗与其控件（跟随 UpdateManager 状态刷新）。 */
    private AlertDialog updateProgressDialog;
    private ProgressBar updateProgressBar;
    private TextView updateProgressStatus;
    private TextView updateProgressCancel;
    /** 已拉起过「安装未知应用」设置页，避免回到前台时反复跳转。 */
    private boolean updatePermissionRequested;

    /** UpdateManager 状态回调（主线程）。 */
    private final UpdateManager.Listener updateListener = new UpdateManager.Listener() {
        @Override
        public void onUpdateState(int state, int progress, String detail) {
            handleUpdateState(state, progress, detail);
        }
    };

    // ------------------------------------------------------------ 每天首次打开自动检查更新（本地日期）

    /** 上次「已处理」的本地日期（yyyy-MM-dd）：当天已检查无更新，或当天已展示过更新提示。 */
    private static final String KEY_UPDATE_DAILY_DATE = "update_daily_date";
    /** 每日自动检查进行中标志（与手动点版本号的 updateChecking 分开）。 */
    private boolean dailyChecking;

    /**
     * 每天首次打开 APP 自动检查一次更新（以设备本地日期为准）：
     * - 无更新：静默，不显示任何提示，并记下今天已检查（次日再查）；
     * - 检查失败 / 网络异常：静默忽略，不弹提示、不影响使用，也不记日期（当天再次打开可重试）；
     * - 有更新：弹更新提示（「更新」/「取消」）；展示时即记下今天日期 —— 取消（或关掉弹窗）后当天不再提示，
     *   次日首次打开恢复检查与提示；点「更新」进入既有下载/校验/安装流程（UpdateManager.start）。
     */
    private void maybeDailyUpdateCheck() {
        if (dailyChecking || updateChecking || isFinishing()) {
            return;
        }
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String today = UpdateRules.localDateKey(System.currentTimeMillis(), TimeZone.getDefault());
        if (!UpdateRules.shouldRunDailyCheck(prefs.getString(KEY_UPDATE_DAILY_DATE, ""), today)) {
            return;
        }
        dailyChecking = true;
        UpdateChecker.fetch(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(final UpdateRules.Manifest manifest, String sourceUrl) {
                dailyChecking = false;
                if (isFinishing() || isDestroyed() || manifest == null || updateChecking) {
                    return; // 用户正在手动检查时会弹手动结果弹窗，不再重复打扰
                }
                int curCode = UpdateChecker.currentVersionCode(MainActivity.this);
                if (!UpdateRules.isUpdateAvailable(manifest, curCode)) {
                    markDailyUpdateHandled(today); // 已是最新：静默并记今天已检查
                    return;
                }
                SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
                if (!UpdateRules.shouldRunDailyCheck(p.getString(KEY_UPDATE_DAILY_DATE, ""), today)) {
                    return; // 期间已处理过（例如手动流程）
                }
                markDailyUpdateHandled(today); // 展示提示即记日期：取消/关闭后当天不再提示
                showDailyUpdatePrompt(manifest);
            }

            @Override
            public void onError(String message) {
                dailyChecking = false; // 失败/网络异常：静默，不记日期，下次打开重试
            }
        });
    }

    private void markDailyUpdateHandled(String dateKey) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_UPDATE_DAILY_DATE, dateKey).apply();
    }

    /** 每日更新提示弹窗：「更新」→ 既有下载安装流程；「取消」→ 关闭（今日已记录，当天不再提示）。 */
    private void showDailyUpdatePrompt(final UpdateRules.Manifest m) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        int curCode = UpdateChecker.currentVersionCode(this);
        String curName = UpdateChecker.currentVersionName(this);
        if (curName == null || curName.isEmpty()) {
            curName = "?";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前版本：v").append(curName).append("（").append(curCode).append("）\n");
        sb.append("最新版本：v").append(m.versionName).append("（").append(m.versionCode).append("）\n");
        if (UpdateRules.isBelowMinSupported(m, curCode)) {
            sb.append("该版本为必需更新（最低支持 versionCode ")
                    .append(m.minSupportedVersionCode).append("）\n");
        } else if (m.mandatory) {
            sb.append("发布者标记为重要更新\n");
        }
        if (!m.changelog.isEmpty()) {
            sb.append("\n更新内容：\n");
            for (int i = 0; i < m.changelog.size(); i++) {
                sb.append("· ").append(m.changelog.get(i)).append("\n");
            }
        }
        sb.append("\n安装包：").append(m.apkName)
                .append("（").append(UpdateRules.formatSize(m.apkSize)).append("）");
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + m.versionName)
                .setMessage(sb.toString().trim())
                .setCancelable(true)
                .setNegativeButton("取消", null)
                .setPositiveButton("更新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        UpdateManager.start(MainActivity.this, m);
                    }
                })
                .show();
    }

    /** 点按版本号：拉取 update.json，比较 versionCode 后弹窗展示结果；有新版可直接下载安装。 */
    private void checkForUpdates() {
        if (updateChecking) {
            return;
        }
        updateChecking = true;
        Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        UpdateChecker.fetch(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(UpdateRules.Manifest manifest, String sourceUrl) {
                updateChecking = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                showUpdateResult(manifest);
            }

            @Override
            public void onError(String message) {
                updateChecking = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("检查更新失败")
                        .setMessage("无法获取版本清单：\n" + message)
                        .setPositiveButton("确定", null)
                        .show();
            }
        });
    }

    private void showUpdateResult(final UpdateRules.Manifest m) {
        int curCode = UpdateChecker.currentVersionCode(this);
        String curName = UpdateChecker.currentVersionName(this);
        if (curName == null || curName.isEmpty()) {
            curName = "?";
        }
        StringBuilder sb = new StringBuilder();
        String title;
        boolean hasUpdate = UpdateRules.isUpdateAvailable(m, curCode);
        if (hasUpdate) {
            title = "发现新版本 v" + m.versionName;
            sb.append("当前版本：v").append(curName).append("（").append(curCode).append("）\n");
            sb.append("最新版本：v").append(m.versionName).append("（").append(m.versionCode).append("）\n");
            if (UpdateRules.isBelowMinSupported(m, curCode)) {
                sb.append("该版本为必需更新（最低支持 versionCode ")
                        .append(m.minSupportedVersionCode).append("）\n");
            } else if (m.mandatory) {
                sb.append("发布者标记为重要更新\n");
            }
            if (!m.changelog.isEmpty()) {
                sb.append("\n更新内容：\n");
                for (int i = 0; i < m.changelog.size(); i++) {
                    sb.append("· ").append(m.changelog.get(i)).append("\n");
                }
            }
            sb.append("\n安装包：").append(m.apkName)
                    .append("（").append(UpdateRules.formatSize(m.apkSize)).append("）\n");
            if (!m.publishedAt.isEmpty()) {
                sb.append("发布时间：").append(m.publishedAt).append("\n");
            }
            if (!m.sourceHost.isEmpty()) {
                sb.append("数据源：").append(m.sourceHost).append("\n");
            }
            sb.append("\n点击「下载并安装」将下载安装包并校验 SHA-256，随后交给系统安装器确认。");
        } else {
            title = "已是最新版本";
            sb.append("当前版本：v").append(curName).append("（").append(curCode).append("）\n");
            sb.append("清单版本：v").append(m.versionName).append("（").append(m.versionCode).append("）\n");
            if (m.versionCode < curCode) {
                sb.append("（清单版本低于当前安装版本）\n");
            }
            if (!m.publishedAt.isEmpty()) {
                sb.append("发布时间：").append(m.publishedAt).append("\n");
            }
            if (!m.sourceHost.isEmpty()) {
                sb.append("数据源：").append(m.sourceHost);
            }
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(sb.toString().trim())
                .setCancelable(true);
        if (hasUpdate) {
            b.setPositiveButton("下载并安装", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    UpdateManager.start(MainActivity.this, m);
                }
            });
            b.setNegativeButton("稍后", null);
        } else {
            b.setPositiveButton("确定", null);
        }
        b.show();
    }

    private void showUpdateProgressDialog() {
        if (updateProgressDialog != null && updateProgressDialog.isShowing()) {
            return;
        }
        if (isFinishing() || isDestroyed()) {
            return;
        }
        View content = getLayoutInflater().inflate(R.layout.dialog_update_progress, null);
        TextView nameView = (TextView) content.findViewById(R.id.updateProgressName);
        updateProgressBar = (ProgressBar) content.findViewById(R.id.updateProgress);
        updateProgressStatus = (TextView) content.findViewById(R.id.updateStatus);
        updateProgressCancel = (TextView) content.findViewById(R.id.updateCancel);
        updateProgressBar.setMax(1000);
        String ver = UpdateManager.pendingVersionName();
        nameView.setText(ver.isEmpty() ? getString(R.string.update_dialog_name) : "YuRemote v" + ver);
        updateProgressCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UpdateManager.cancel();
            }
        });
        updateProgressDialog = new AlertDialog.Builder(this).setView(content).create();
        // 更新进行中不允许误触关闭；下载阶段点「取消更新」可中断（已下载部分保留）
        updateProgressDialog.setCancelable(false);
        updateProgressDialog.setCanceledOnTouchOutside(false);
        updateProgressDialog.show();
    }

    private void updateProgressUi(int state, int progress, String detail) {
        if (updateProgressBar != null) {
            updateProgressBar.setProgress(Math.max(0, Math.min(1000, progress)));
        }
        if (updateProgressStatus != null) {
            updateProgressStatus.setText(detail == null || detail.isEmpty() ? "" : detail);
        }
        if (updateProgressCancel != null) {
            // 只在下载阶段允许取消；校验/授权/等待系统确认阶段隐藏取消按钮
            updateProgressCancel.setVisibility(state == UpdateManager.STATE_DOWNLOADING ? View.VISIBLE : View.GONE);
        }
    }

    private void dismissUpdateProgressDialog() {
        if (updateProgressDialog != null) {
            try {
                if (updateProgressDialog.isShowing()) {
                    updateProgressDialog.dismiss();
                }
            } catch (Throwable ignored) {
            }
            updateProgressDialog = null;
        }
        updateProgressBar = null;
        updateProgressStatus = null;
        updateProgressCancel = null;
    }

    /** UpdateManager 状态变化（下载进度/校验/授权/等系统确认/成功/失败/取消）。 */
    private void handleUpdateState(final int state, final int progress, final String detail) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        switch (state) {
            case UpdateManager.STATE_DOWNLOADING:
            case UpdateManager.STATE_VERIFYING:
            case UpdateManager.STATE_INSTALLING:
            case UpdateManager.STATE_WAITING_USER:
                showUpdateProgressDialog();
                updateProgressUi(state, progress, detail);
                break;
            case UpdateManager.STATE_NEED_PERMISSION:
                showUpdateProgressDialog();
                updateProgressUi(state, progress, detail);
                if (!updatePermissionRequested) {
                    updatePermissionRequested = true;
                    Intent i = UpdateInstaller.installPermissionIntent(this);
                    if (i == null) {
                        UpdateManager.resumeAfterPermission(this);
                    } else {
                        try {
                            startActivityForResult(i, REQUEST_INSTALL_PERMISSION);
                        } catch (Throwable t) {
                            UpdateManager.permissionDenied();
                        }
                    }
                }
                break;
            case UpdateManager.STATE_SUCCESS:
                updatePermissionRequested = false;
                dismissUpdateProgressDialog();
                new AlertDialog.Builder(this)
                        .setTitle("安装完成")
                        .setMessage("新版本已安装。若界面仍显示旧版本信息，请重新打开应用。")
                        .setPositiveButton("确定", null)
                        .show();
                UpdateManager.consumeTerminalState();
                break;
            case UpdateManager.STATE_FAILED:
                updatePermissionRequested = false;
                dismissUpdateProgressDialog();
                new AlertDialog.Builder(this)
                        .setTitle("更新未完成")
                        .setMessage(detail == null || detail.isEmpty() ? "未知错误" : detail)
                        .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                UpdateManager.retry(MainActivity.this);
                            }
                        })
                        .setNegativeButton("关闭", null)
                        .show();
                UpdateManager.consumeTerminalState();
                break;
            case UpdateManager.STATE_CANCELLED:
                updatePermissionRequested = false;
                dismissUpdateProgressDialog();
                Toast.makeText(this, detail == null || detail.isEmpty() ? "已取消更新" : detail,
                        Toast.LENGTH_SHORT).show();
                UpdateManager.consumeTerminalState();
                break;
            default:
                break;
        }
    }

    /** 回到前台时与 UpdateManager 对齐：进行中则恢复进度弹窗，否则关闭残留弹窗。 */
    private void syncUpdateUi() {
        if (UpdateManager.isInProgress()) {
            int s = UpdateManager.getState();
            if (s == UpdateManager.STATE_NEED_PERMISSION && UpdateInstaller.canInstall(this)) {
                // 兜底：从设置页返回但没拿到 onActivityResult（或权限已生效）时，回前台发现已授权则继续安装
                updatePermissionRequested = false;
                UpdateManager.resumeAfterPermission(this);
                s = UpdateManager.getState();
            }
            if (UpdateManager.isInProgress()) {
                showUpdateProgressDialog();
                updateProgressUi(s, UpdateManager.getProgress(), UpdateManager.getDetail());
                if (s == UpdateManager.STATE_NEED_PERMISSION && !updatePermissionRequested) {
                    handleUpdateState(s, UpdateManager.getProgress(), UpdateManager.getDetail());
                }
            } else {
                dismissUpdateProgressDialog();
            }
        } else {
            dismissUpdateProgressDialog();
            updatePermissionRequested = false;
        }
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

    /** 占位态：清掉残留帧，避免旧画面干扰文案可读性。 */
    private void showPreviewPlaceholder(String text) {
        previewPlaceholder.setVisibility(View.VISIBLE);
        previewPlaceholder.setText(text);
        previewView.setImageDrawable(null);
        lastFrame = null;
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
        fullscreenView = new ImageView(this);
        fullscreenView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        fullscreenView.setImageBitmap(lastFrame);
        fullscreenView.setBackgroundColor(ThemeKit.color(this, R.attr.yu_bg));
        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.setContentView(fullscreenView);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        fullscreenView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                fullscreenDialog = null;
                fullscreenView = null;
            }
        });
        fullscreenDialog = dialog;
        dialog.show();
    }

    // ------------------------------------------------------------ 重启 / 关机（真实设备，首页顶栏）

    /** 点按钮先弹确认，确认后才真正下发指令（原有交互逻辑）。 */
    private void confirmPowerAction(final boolean restart) {
        if (PowerGuard.ACTION_BUSY.get()) {
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_confirm, null);
        dialog.setContentView(content);

        TextView title = (TextView) content.findViewById(R.id.confirmTitle);
        TextView message = (TextView) content.findViewById(R.id.confirmMessage);
        TextView ok = (TextView) content.findViewById(R.id.confirmOk);
        title.setText(restart ? "确认重启设备？" : "确认关闭设备？");
        message.setText(restart
                ? "设备会立即重启，期间连接中断，恢复后自动重连。"
                : "设备会立即断电关机，恢复供电后才能再次连接。");
        ok.setText(restart ? "确认重启" : "确认关机");

        content.findViewById(R.id.confirmCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                runPowerAction(restart);
            }
        });

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.62f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            window.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 下发真实的 reboot / poweroff 指令；重启后等待设备重新上线。 */
    private void runPowerAction(final boolean restart) {
        PowerGuard.ACTION_BUSY.set(true);
        PowerGuard.TRANSITION.set(true);
        setPowerButtonsEnabled(false);
        log((restart ? "重启设备" : "关闭设备") + "指令发送中");

        showProgressDialog(restart ? "正在重启…" : "正在关机…", "指令发送中，请稍候");
        statusText.setText(restart ? "正在重启设备…" : "正在关闭设备…");
        statusDetail.setText(client.baseUrl());

        netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (restart) {
                        client.reboot();
                    } else {
                        client.poweroff();
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            log((restart ? "重启" : "关机") + "指令已下发");
                            toast((restart ? "重启" : "关机") + "指令已发送");
                            if (restart) {
                                updateProgressDialog("等待设备重新连接…", "通常需要 20–60 秒");
                                waitDeviceBack();
                            } else {
                                PowerGuard.TRANSITION.set(false);
                                finishPowerAction();
                                statusText.setText("设备已关机");
                                statusDetail.setText("恢复供电后可点「自动适配地址」重新连接");
                                renderConnection(false, "设备已关机");
                                log("设备已关机，等待手动恢复供电");
                            }
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            log((restart ? "重启失败" : "关机失败") + " [" + e.status() + "] " + e.getMessage());
                            toast((restart ? "重启失败：" : "关机失败：") + e.getMessage());
                            finishPowerAction();
                            statusText.setText(restart ? "重启失败" : "关机失败");
                            statusDetail.setText("HTTP " + e.status());
                            fetchState();
                        }
                    });
                }
            }
        });
    }

    /** 轮询等待设备重新上线，最长 120 秒；Activity 销毁时立即中断。 */
    private void waitDeviceBack() {
        rebootWaitCancelled.set(false);
        Thread waiter = new Thread(new Runnable() {
            @Override
            public void run() {
                long deadline = System.currentTimeMillis() + 120000L;
                boolean back = false;
                while (System.currentTimeMillis() < deadline && !rebootWaitCancelled.get()) {
                    try {
                        Thread.sleep(2500L);
                    } catch (InterruptedException e) {
                        rebootWaitThread = null;
                        return;
                    }
                    try {
                        client.state();
                        back = true;
                        break;
                    } catch (ApiClient.ApiException ignored) {
                        // 设备还在重启
                    }
                }
                if (rebootWaitCancelled.get()) {
                    rebootWaitThread = null;
                    return;
                }
                final boolean online = back;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        rebootWaitThread = null;
                        if (rebootWaitCancelled.get()) {
                            return;
                        }
                        finishPowerAction();
                        if (online) {
                            log("设备已重新连接：" + client.baseUrl());
                            toast("设备已重新连接");
                            statusText.setText("已连接");
                            statusDetail.setText(client.baseUrl());
                            fetchState();
                        } else {
                            log("等待设备重连超时（120 秒），请检查设备或点「自动适配地址」");
                            toast("等待重连超时，请检查设备");
                            statusText.setText("未连接");
                            statusDetail.setText("重启后未在 120 秒内恢复，可点「自动适配地址」");
                            renderConnection(false, "等待重连超时");
                        }
                    }
                });
            }
        }, "wait-reboot");
        rebootWaitThread = waiter;
        waiter.start();
    }

    private void finishPowerAction() {
        dismissSimDialog();
        PowerGuard.ACTION_BUSY.set(false);
        PowerGuard.TRANSITION.set(false);
        setPowerButtonsEnabled(true);
    }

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

    private void setPowerButtonsEnabled(boolean enabled) {
        if (restartButton != null) {
            restartButton.setEnabled(enabled);
            restartButton.setAlpha(enabled ? 1f : 0.45f);
        }
        if (powerButton != null) {
            powerButton.setEnabled(enabled);
            powerButton.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    private void setDot(int color) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        statusDot.setBackground(dot);
    }

    private void log(String line) {
        logPanel.add(line);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
