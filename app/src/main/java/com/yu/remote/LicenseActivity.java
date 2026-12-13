package com.yu.remote;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 授权激活向导（P1-5）。
 *
 * 交互约束（需求）：
 *   - 常规页面不提供入口，只由「网页端触发需要输入激活码的授权流程」同步拉起（见 ActivationGate）；
 *   - 保留并展示上次输入记录，一键回填；无历史则整行隐藏；
 *   - 重复触发不叠实例；关闭 / 取消后本轮不再弹（ActivationGate.DISMISSED），状态保持一致。
 */
public class LicenseActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";
    /** 上次提交的激活码与其时间，用于「一键回填」。 */
    private static final String KEY_LAST_LICENSE = "license_key_last";
    private static final String KEY_LAST_LICENSE_AT = "license_key_last_at";

    private final Handler main = new Handler(Looper.getMainLooper());
    private ApiClient client;

    private TextView deviceCodeView;
    private EditText keyInput;
    private TextView resultView;
    private View historyRow;
    private TextView historyText;
    private View activateButton;

    /** 激活成功后关闭不再算「取消」，避免把抑制状态写脏。 */
    private boolean activated;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_license);
        ThemeKit.applyWindow(this);

        ActivationGate.onShowing();

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        deviceCodeView = (TextView) findViewById(R.id.licenseDeviceCode);
        keyInput = (EditText) findViewById(R.id.licenseKeyInput);
        resultView = (TextView) findViewById(R.id.licenseResultText);
        historyRow = findViewById(R.id.licenseHistoryRow);
        historyText = (TextView) findViewById(R.id.licenseHistoryText);
        activateButton = findViewById(R.id.licenseActivateButton);

        findViewById(R.id.licenseCloseButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeAsDismiss();
            }
        });
        findViewById(R.id.licenseCopyButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyDeviceCode();
            }
        });
        activateButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit();
            }
        });
        findViewById(R.id.licenseHistoryFill).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fillLastKey();
            }
        });

        renderHistory(prefs);
        loadDeviceCode();
    }

    @Override
    protected void onDestroy() {
        ActivationGate.onHidden();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        closeAsDismiss();
    }

    /** 关闭 / 取消：本轮未激活状态内不再自动弹出，保证状态一致、不连环打扰。 */
    private void closeAsDismiss() {
        if (!activated) {
            ActivationGate.dismiss();
        }
        finish();
    }

    // ------------------------------------------------------------ 设备码

    private void loadDeviceCode() {
        deviceCodeView.setText("读取中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String code = client.deviceCode();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            deviceCodeView.setText(TextUtils.isEmpty(code) ? "--" : code);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            deviceCodeView.setText("设备码读取失败");
                            resultView.setText(describeError(e));
                        }
                    });
                }
            }
        }, "license-device-code").start();
    }

    private void copyDeviceCode() {
        String code = deviceCodeView.getText() == null ? "" : deviceCodeView.getText().toString().trim();
        if (TextUtils.isEmpty(code) || "读取中…".equals(code) || "设备码读取失败".equals(code)) {
            toast("设备码还不可用");
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("device-code", code));
            toast(getString(R.string.license_copied));
        }
    }

    // ------------------------------------------------------------ 上次输入记录

    /** 展示上次输入（掩码 + 时间）；无历史整行隐藏，不显示空占位。 */
    private void renderHistory(SharedPreferences prefs) {
        String last = prefs.getString(KEY_LAST_LICENSE, "");
        long at = prefs.getLong(KEY_LAST_LICENSE_AT, 0L);
        if (TextUtils.isEmpty(last)) {
            historyRow.setVisibility(View.GONE);
            return;
        }
        historyRow.setVisibility(View.VISIBLE);
        String stamp = at > 0
                ? new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(at))
                : "上次";
        historyText.setText(getString(R.string.label_last_input) + " · " + stamp + " · " + maskKey(last));
    }

    /** 一键回填：把上次提交的激活码原样放回输入框，便于改一两位重试。 */
    private void fillLastKey() {
        String last = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_LICENSE, "");
        if (TextUtils.isEmpty(last)) {
            toast("没有可回填的历史记录");
            return;
        }
        keyInput.setText(last);
        keyInput.setSelection(last.length());
    }

    static String maskKey(String key) {
        if (TextUtils.isEmpty(key)) {
            return "";
        }
        String compact = key.replaceAll("\\s+", "");
        if (compact.length() <= 8) {
            return compact;
        }
        return compact.substring(0, 4) + "****" + compact.substring(compact.length() - 4);
    }

    // ------------------------------------------------------------ 激活

    /** 输入处理：去所有空白（大小写不敏感由服务端保证，这里不改写大小写）。 */
    private static String normalizeKey(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", "");
    }

    private void submit() {
        if (busy) {
            return;
        }
        final String key = normalizeKey(keyInput.getText().toString());
        if (TextUtils.isEmpty(key)) {
            resultView.setText(getString(R.string.license_empty_key));
            return;
        }
        busy = true;
        activateButton.setEnabled(false);
        activateButton.setAlpha(0.45f);
        resultView.setText("正在验证激活码…");

        // 提交即记入历史：回填时可以微调上次输过的码
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_LAST_LICENSE, key)
                .putLong(KEY_LAST_LICENSE_AT, System.currentTimeMillis())
                .apply();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject data = client.activateLicense(key);
                    // 清单要求：成功后回读 GET /api/license 显示 plan / issued_at
                    JSONObject license = null;
                    try {
                        JSONObject back = client.license();
                        license = back == null ? null : back.optJSONObject("license");
                        if (license == null && back != null && back.has("valid")) {
                            license = back;
                        }
                    } catch (ApiClient.ApiException ignored) {
                        // 回读失败不影响激活成功结论，用激活响应兜底
                    }
                    if (license == null && data != null) {
                        license = data.optJSONObject("license");
                    }
                    final JSONObject shown = license;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            activated = true;
                            busy = false;
                            activateButton.setEnabled(true);
                            activateButton.setAlpha(1f);
                            renderActivated(shown);
                            toast("设备已激活");
                            renderHistory(getSharedPreferences(PREFS, MODE_PRIVATE));
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            busy = false;
                            activateButton.setEnabled(true);
                            activateButton.setAlpha(1f);
                            resultView.setText(describeError(e));
                        }
                    });
                }
            }
        }, "license-activate").start();
    }

    private void renderActivated(JSONObject license) {
        String plan = license == null ? "" : license.optString("plan", "");
        String planLabel = "permanent".equals(plan) ? "永久授权"
                : ("trial".equals(plan) ? "试用授权" : (TextUtils.isEmpty(plan) ? "已授权" : plan));
        String issued = license == null ? "" : license.optString("issued_at", "");
        StringBuilder builder = new StringBuilder();
        builder.append("激活成功 · ").append(planLabel);
        if (!TextUtils.isEmpty(issued)) {
            builder.append("\n签发时间：").append(issued);
        }
        builder.append("\n返回首页会自动刷新授权状态。");
        resultView.setText(builder.toString());
        resultView.setTextColor(ThemeKit.color(this, R.attr.yu_ok));
    }

    /** 失败文案：区分网络类错误与服务端业务错误（激活码不正确等）。 */
    private String describeError(ApiClient.ApiException e) {
        if (e.status() == 0) {
            return "网络错误，请检查连接后重试\n" + e.getMessage();
        }
        String message = e.getMessage() == null ? "" : e.getMessage();
        return "激活失败（HTTP " + e.status() + "）\n" + message;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
