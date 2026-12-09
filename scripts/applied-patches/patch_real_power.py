import io
import re

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# 1) 字段语义更新
s = s.replace('''    /** 是否正在播放重启/关机模拟，期间忽略重复点击。 */
    private boolean simulating;''', '''    /** 是否正在执行重启/关机（含等待重连），期间忽略重复点击。 */
    private boolean powerActionBusy;
    /** 电源动作过渡期：抑制自动适配，避免重启期间白扫 254 台主机。 */
    private boolean powerTransition;''', 1)

# 2) 整段替换：模拟 -> 真实
start = s.index('    // ------------------------------------------------------------ 重启 / 关机（仅模拟）')
end = s.index('    // ------------------------------------------------------------ 模型切换')

new_block = '''    // ------------------------------------------------------------ 重启 / 关机（真实设备）

    /** 点按钮先弹确认，确认后才真正下发指令。 */
    private void confirmPowerAction(final boolean restart) {
        if (powerActionBusy) {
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
        powerActionBusy = true;
        powerTransition = true;
        setSimButtonsEnabled(false);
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
                                finishPowerAction(false);
                                statusText.setText("设备已关机");
                                statusDetail.setText("恢复供电后可点「自动适配地址」重新连接");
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
                            if (restart) {
                                statusText.setText("重启失败");
                                statusDetail.setText("HTTP " + e.status());
                            } else {
                                finishPowerAction(true);
                                statusText.setText("关机失败");
                                statusDetail.setText("HTTP " + e.status());
                                fetchState();
                            }
                        }
                    });
                }
            }
        });
    }

    /** 轮询等待设备重新上线，最长 120 秒。 */
    private void waitDeviceBack() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                long deadline = System.currentTimeMillis() + 120000L;
                boolean back = false;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(2500L);
                    } catch (InterruptedException e) {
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
                final boolean online = back;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        finishPowerAction(true);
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
                        }
                    }
                });
            }
        }, "wait-reboot").start();
    }

    private void finishPowerAction(final boolean clearTransition) {
        dismissSimDialog();
        powerActionBusy = false;
        if (clearTransition) {
            powerTransition = false;
        }
        setSimButtonsEnabled(true);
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

s = s[:start] + new_block + s[end:]

# 3) 点击入口改为确认流程
s = s.replace('''                startSimulation(true);''', '''                confirmPowerAction(true);''', 1)
s = s.replace('''                startSimulation(false);''', '''                confirmPowerAction(false);''', 1)

# 4) 过渡期不要触发自动适配
s = s.replace('''                            if (consecutiveFailures >= 3 && !adapting && !cooling) {''',
              '''                            if (consecutiveFailures >= 3 && !adapting && !cooling && !powerTransition) {''', 1)

# 5) 过渡期内轮询失败不刷新状态文案（避免把"正在重启"覆盖成"未连接"）
s = s.replace('''                            consecutiveFailures++;
                            boolean cooling''', '''                            consecutiveFailures++;
                            if (powerTransition) {
                                return;
                            }
                            boolean cooling''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('patched:', 'runPowerAction' in s, '| startSimulation left:', 'startSimulation' in s)
