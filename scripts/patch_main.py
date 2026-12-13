import io, re, sys

P = "C:/Users/99541/WorkBuddy/2026-11-27-22-01-53/YuRemote/app/src/main/java/com/yu/remote/MainActivity.java"
s = io.open(P, encoding="utf-8").read()

def rep(old, new, expect=1):
    global s
    n = s.count(old)
    if n != expect:
        print("!! 匹配 %d 处（期望 %d）: %r" % (n, expect, old[:80]))
        sys.exit(1)
    s = s.replace(old, new)

# 1) 日志缓冲改为全局共享（首页 / 设备管理页同一份历史）
rep("    private final LogPanel logPanel = new LogPanel(LOG_MAX_LINES);",
    "    private final LogPanel logPanel = LogPanel.shared();")

# 2) 字段：删掉资产 / 电源 / 详情展示，补预览与仪表盘所需
rep("""    private View statusDot;
    private TextView modelValue;
    private TextView perfValue;
    private TextView licenseValue;
    private TextView errorValue;
    private TextView logView;
    private View restartButton;
    private View powerButton;
    private View themeButton;
    private ImageView themeButtonIcon;
    private Dialog simDialog;
    /** 是否正在执行重启/关机（含等待重连），期间忽略重复点击。 */
    private boolean powerActionBusy;
    /** 电源动作过渡期：抑制自动适配，避免重启期间白扫 254 台主机。 */
    private boolean powerTransition;
    /** 等待重启重连的线程：Activity 销毁时必须中断，避免持有 Activity 到最长 120 秒。 */
    private volatile Thread rebootWaitThread;
    private final AtomicBoolean rebootWaitCancelled = new AtomicBoolean(false);
""",
"""    private View statusDot;
    private TextView modelValue;
    private View themeButton;
    private ImageView themeButtonIcon;
    private View deviceEntryButton;
    private View connectionStrip;
    private View configPanel;
    private View connectionDot;
    private TextView connectionLabel;
    private TextView connectionDetail;
    private View previewContainer;
    private ImageView previewView;
    private TextView previewPlaceholder;
    private TextView previewStatusText;
    private Switch previewSwitch;
    private TextView metricFpsValue;
    private TextView metricLatencyValue;
    private TextView metricTempValue;
    /** P0-1 低帧预览：解码与断流重连都在 MjpegView 里。 */
    private MjpegView mjpeg;
    /** 点击预览区的全屏弹窗与最近一帧。 */
    private Dialog fullscreenDialog;
    private Bitmap lastFrame;
    /** 预览手动开关（持久化）：关闭后彻底不拉流。 */
    private boolean previewEnabled;
    /** 移动数据下是否已确认允许预览，只问一次。 */
    private boolean previewMobileConfirmed;
    /** 当前预览流是否在跑，用于占位文案与生命周期判断。 */
    private boolean previewRunning;
""")

# 3) 移除资产文件选择请求码（已归设备管理页）
rep("    private static final int REQUEST_ASSET_FILE = 1002;\n", "")

# 4) 详情展示 / 日志控件绑定（日志在设备页）
rep("""        modelValue = (TextView) findViewById(R.id.modelValue);
        perfValue = (TextView) findViewById(R.id.perfValue);
        licenseValue = (TextView) findViewById(R.id.licenseValue);
        errorValue = (TextView) findViewById(R.id.errorValue);
        logView = (TextView) findViewById(R.id.logView);
        logPanel.attach(logView);
""",
"""        modelValue = (TextView) findViewById(R.id.modelValue);
""")

# 5) 顶栏：电源按钮换成设备管理入口，并接上仪表盘各控件
rep("""        toggleCard = findViewById(R.id.toggleCard);
        restartButton = findViewById(R.id.restartButton);
        powerButton = findViewById(R.id.powerButton);
        themeButton = findViewById(R.id.themeButton);
""",
"""        toggleCard = findViewById(R.id.toggleCard);
        themeButton = findViewById(R.id.themeButton);
""")

# 6) 主题按钮之后补设备入口 / 连接条 / 预览 / 指标条绑定
rep("""                ThemeKit.toggle(MainActivity.this);
                recreate();
            }
        });
""",
"""                ThemeKit.toggle(MainActivity.this);
                recreate();
            }
        });
        deviceEntryButton = findViewById(R.id.deviceEntryButton);
        deviceEntryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivity(new Intent(MainActivity.this, DeviceActivity.class));
            }
        });
        connectionStrip = findViewById(R.id.connectionStrip);
        connectionDot = findViewById(R.id.connectionDot);
        connectionLabel = (TextView) findViewById(R.id.connectionLabel);
        connectionDetail = (TextView) findViewById(R.id.connectionDetail);
        configPanel = findViewById(R.id.configPanel);
        connectionStrip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 方案一：连接状态条点击展开 / 收起连接配置，断连时自动展开
                boolean show = configPanel.getVisibility() != View.VISIBLE;
                configPanel.setVisibility(show ? View.VISIBLE : View.GONE);
                setConfigPanelVisible(show);
            }
        });
        previewContainer = findViewById(R.id.previewContainer);
        previewView = (ImageView) findViewById(R.id.previewView);
        previewPlaceholder = (TextView) findViewById(R.id.previewPlaceholder);
        previewStatusText = (TextView) findViewById(R.id.previewStatusText);
        previewSwitch = (Switch) findViewById(R.id.previewSwitch);
        metricFpsValue = (TextView) findViewById(R.id.metricFpsValue);
        metricLatencyValue = (TextView) findViewById(R.id.metricLatencyValue);
        metricTempValue = (TextView) findViewById(R.id.metricTempValue);
        initPreview();
""")

# 7) 移除导出 / 控制中心 / 电源按钮的旧绑定（已下沉设备页）
rep("""        findViewById(R.id.exportAssetsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startExportAssets();
            }
        });
        findViewById(R.id.importAssetsButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickAssetBundle();
            }
        });


        findViewById(R.id.webConsoleEntry).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivity(new Intent(MainActivity.this, WebConsoleActivity.class));
            }
        });

        findViewById(R.id.scanEntryButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), REQUEST_SCAN);
            }
        });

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
""",
"""        findViewById(R.id.scanEntryButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), REQUEST_SCAN);
            }
        });
""")

# 8) 导出完成弹窗的现场恢复（归设备页）
rep("""
        if (savedInstanceState != null) {
            String path = savedInstanceState.getString("pendingExportPath");
            if (path != null) {
                showExportDoneDialog(path);
            }
        }
""", "\n")

# 9) 删除资产包 + 电源整块（方法与字段全部迁往 DeviceActivity）
start = "    // ------------------------------------------------------------ 重启 / 关机（真实设备）"
end = "    // ------------------------------------------------------------ 一键切换模型"
i, j = s.find(start), s.find(end)
if i < 0 or j < 0 or j < i:
    print("!! 未能定位资产 / 电源代码块")
    sys.exit(1)
s = s[:i] + s[j:]

# 10) onActivityResult 去掉资产文件分支（两段重复）
rep("""        if (requestCode == REQUEST_ASSET_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                startImportAssets(data.getData());
            }
            return;
        }
        if (requestCode == REQUEST_ASSET_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                startImportAssets(data.getData());
            }
            return;
        }
""", "")

# 11) onDestroy 去掉重连等待线程清理（已归设备页），改为停预览
rep("""    protected void onDestroy() {
        dismissSimDialog();
        unregisterNetworkCallback();
""",
"""    protected void onDestroy() {
        stopPreview();
        unregisterNetworkCallback();
""")

io.open(P, "w", encoding="utf-8", newline="").write(s)
print("结构性删改完成，剩余行数:", s.count("\n"))
