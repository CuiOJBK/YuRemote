import io

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(p, encoding='utf-8').read()
orig = s

# fields
if 'private View restartButton;' not in s:
    s = s.replace('''    private View toggleCard;''', '''    private View restartButton;
    private View powerButton;
    private Dialog simDialog;
    /** 是否正在播放重启/关机模拟，期间忽略重复点击。 */
    private boolean simulating;

    private View toggleCard;''', 1)

# bind + click
if 'restartButton = findViewById(R.id.restartButton);' not in s:
    s = s.replace('''        toggleCard = findViewById(R.id.toggleCard);''', '''        toggleCard = findViewById(R.id.toggleCard);
        restartButton = findViewById(R.id.restartButton);
        powerButton = findViewById(R.id.powerButton);''', 1)

if 'startSimulation(true)' not in s:
    s = s.replace('''        toggleCard.setOnClickListener(new View.OnClickListener() {''', '''        restartButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSimulation(true);
            }
        });

        powerButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSimulation(false);
            }
        });

        toggleCard.setOnClickListener(new View.OnClickListener() {''', 1)

# onDestroy 清理弹窗
if 'dismissSimDialog();\n        unregisterNetworkCallback();' not in s:
    s = s.replace('''        unregisterNetworkCallback();''', '''        dismissSimDialog();
        unregisterNetworkCallback();''', 1)

# 模拟逻辑
sim = '''    // ------------------------------------------------------------ 重启 / 关机（仅模拟）

    /**
     * 模拟重启 / 关机：只做界面演示，不调用任何系统或设备电源接口，
     * 不关闭 App、不影响轮询与后续操作。重复点击会被忽略。
     */
    private void startSimulation(final boolean restart) {
        if (simulating) {
            return;
        }
        simulating = true;
        setSimButtonsEnabled(false);
        log((restart ? "模拟重启" : "模拟关机") + "开始（仅界面演示，不触碰真实电源）");

        View content = getLayoutInflater().inflate(R.layout.dialog_simulate, null);
        TextView title = (TextView) content.findViewById(R.id.simTitle);
        TextView detail = (TextView) content.findViewById(R.id.simDetail);
        title.setText(restart ? "正在重启…" : "正在关机…");
        detail.setText(restart ? "模拟重启控制台，不会重启设备" : "模拟关闭控制台，不会关闭设备");

        dismissSimDialog();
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

        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                dismissSimDialog();
                simulating = false;
                setSimButtonsEnabled(true);
                toast(restart ? "重启完成（模拟）" : "关机完成（模拟）");
                log((restart ? "模拟重启" : "模拟关机") + "结束，已恢复可操作");
                fetchState();
            }
        }, restart ? 2600L : 2200L);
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

    private void setSimButtonsEnabled(boolean enabled) {
        if (restartButton != null) {
            restartButton.setEnabled(enabled);
            restartButton.setAlpha(enabled ? 1f : 0.45f);
        }
        if (powerButton != null) {
            powerButton.setEnabled(enabled);
            powerButton.setAlpha(enabled ? 1f : 0.45f);
        }
    }

'''
if 'private void startSimulation(' not in s:
    s = s.replace('    // ------------------------------------------------------------ 模型切换',
                  sim + '    // ------------------------------------------------------------ 模型切换', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('changed:', s != orig)
for k in ['startSimulation', 'dismissSimDialog', 'setSimButtonsEnabled', 'simulating']:
    print(k, s.count(k))
