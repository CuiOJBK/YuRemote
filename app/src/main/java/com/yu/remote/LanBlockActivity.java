package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 局域网黑名单：复刻网页端行为。
 *
 * 业务规则与网页端一致：
 * - IPv4 格式校验，拒绝 0 / 127 / ≥224 段；
 * - 列表从 /api/system/lan-blocklist 读取，扫描走 /scan；
 * - 拉黑走 POST {ip}，清除走 DELETE，均二次确认；
 * - supported=false 时按钮禁用并给出提示，避免做无效操作；
 * - 最近一次结果缓存到本地，网络异常时展示缓存而不是空白。
 */
public class LanBlockActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";
    private static final String KEY_LAN_BLOCK_CACHE = "lan_block_cache";

    private final Handler main = new Handler();
    private ApiClient client;
    private SharedPreferences prefs;

    private TextView statusPill;
    private TextView currentIp;
    private TextView summary;
    private TextView deviceHint;
    private TextView inputError;
    private TextView log;
    private EditText ipInput;
    private Spinner deviceSelect;
    private TextView scanButton;
    private TextView applyButton;
    private TextView clearButton;

    private JSONArray devices = new JSONArray();
    private boolean busy;
    private boolean cachedUnavailable;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_lan_block);
        ThemeKit.applyWindow(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        statusPill = (TextView) findViewById(R.id.lanBlockStatusPill);
        currentIp = (TextView) findViewById(R.id.lanBlockCurrentIp);
        summary = (TextView) findViewById(R.id.lanBlockSummary);
        deviceHint = (TextView) findViewById(R.id.lanBlockDeviceHint);
        inputError = (TextView) findViewById(R.id.lanBlockInputError);
        log = (TextView) findViewById(R.id.lanBlockLog);
        ipInput = (EditText) findViewById(R.id.lanBlockIpInput);
        deviceSelect = (Spinner) findViewById(R.id.lanBlockDeviceSelect);
        scanButton = (TextView) findViewById(R.id.lanBlockScanButton);
        applyButton = (TextView) findViewById(R.id.lanBlockApplyButton);
        clearButton = (TextView) findViewById(R.id.lanBlockClearButton);

        findViewById(R.id.lanBlockBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanDevices();
            }
        });
        applyButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmApply();
            }
        });
        clearButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClear();
            }
        });
        ipInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard();
                    confirmApply();
                    return true;
                }
                return false;
            }
        });
        ipInput.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(android.text.Editable s) {
                inputError.setVisibility(View.GONE);
                updateApplyButton();
            }
        });
        deviceSelect.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(AdapterView<?> parent) { }
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // 选中设备自动带到手动输入框，和网页端下拉联动行为一致
                Object item = deviceSelect.getSelectedItem();
                if (item == null) {
                    return;
                }
                String value = item.toString();
                if (!value.isEmpty() && value.indexOf(" · ") > 0) {
                    ipInput.setText(value.substring(0, value.indexOf(" · ")));
                }
            }
        });

        // 先展示缓存，再拉取实时数据；离线时至少能看到上次状态
        JSONObject cached = loadCache();
        if (cached != null) {
            render(cached, true);
        }
        refresh();
    }

    /** 与网页端 validateLanBlockIp 完全一致的地址校验。 */
    private String validateIp(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (!text.matches("^(\\d{1,3}\\.){3}\\d{1,3}$")) {
            throw new IllegalArgumentException("请输入有效的 IPv4 地址");
        }
        String[] parts = text.split("\\.");
        for (String part : parts) {
            int value;
            try {
                value = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("请输入有效的 IPv4 地址");
            }
            if (value < 0 || value > 255) {
                throw new IllegalArgumentException("请输入有效的 IPv4 地址");
            }
        }
        int first = Integer.parseInt(parts[0]);
        if (first == 0 || first == 127 || first >= 224) {
            throw new IllegalArgumentException("不能拉黑本机、组播或无效地址");
        }
        return text;
    }

    private void updateApplyButton() {
        String text = ipInput.getText() == null ? "" : ipInput.getText().toString().trim();
        boolean valid;
        try {
            validateIp(text);
            valid = true;
        } catch (IllegalArgumentException ignored) {
            valid = false;
        }
        applyButton.setEnabled(valid && !busy && !cachedUnavailable);
    }

    private void setBusy(boolean value) {
        busy = value;
        scanButton.setEnabled(!value);
        applyButton.setEnabled(!value);
        clearButton.setEnabled(!value);
        if (!value) {
            updateApplyButton();
        }
    }

    private void refresh() {
        setBusy(true);
        appendLog("正在读取黑名单状态…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject envelope = client.lanBlocklist();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            JSONObject data = dataOf(envelope);
                            if (data != null) {
                                saveCache(data);
                                render(data, false);
                            }
                            setBusy(false);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            JSONObject cached = loadCache();
                            if (cached != null) {
                                render(cached, true);
                            } else {
                                renderFailure("读取失败：" + e.getMessage());
                            }
                            setBusy(false);
                        }
                    });
                }
            }
        }, "lan-block-refresh").start();
    }

    private void scanDevices() {
        setBusy(true);
        appendLog("正在扫描局域网设备…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject envelope = client.lanBlockScan();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            JSONObject data = dataOf(envelope);
                            if (data != null) {
                                saveCache(data);
                                render(data, false);
                                toast(data.optJSONArray("devices") == null
                                        || data.optJSONArray("devices").length() == 0
                                        ? getString(R.string.lan_block_scan_empty)
                                        : getString(R.string.lan_block_scan_done));
                            }
                            setBusy(false);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("扫描失败：" + e.getMessage());
                            appendLog("扫描失败：" + e.getMessage());
                            setBusy(false);
                        }
                    });
                }
            }
        }, "lan-block-scan").start();
    }

    private void confirmApply() {
        final String ip;
        try {
            ip = validateIp(ipInput.getText() == null ? "" : ipInput.getText().toString());
        } catch (IllegalArgumentException e) {
            inputError.setText(e.getMessage());
            inputError.setVisibility(View.VISIBLE);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.lan_block_apply)
                .setMessage(getString(R.string.lan_block_confirm_apply, ip))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm_done, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        apply(ip);
                    }
                })
                .show();
    }

    private void apply(final String ip) {
        setBusy(true);
        appendLog("正在拉黑 " + ip + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject envelope = client.lanBlockApply(ip);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            JSONObject data = dataOf(envelope);
                            if (data != null) {
                                saveCache(data);
                                render(data, false);
                            }
                            toast(getString(R.string.lan_block_apply_done, ip));
                            appendLog("已拉黑 " + ip);
                            setBusy(false);
                            refresh();
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            toast(e.getMessage());
                            appendLog("拉黑失败：" + e.getMessage());
                            setBusy(false);
                        }
                    });
                }
            }
        }, "lan-block-apply").start();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.lan_block_clear)
                .setMessage(R.string.lan_block_confirm_clear)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm_done, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clear();
                    }
                })
                .show();
    }

    private void clear() {
        setBusy(true);
        appendLog("正在清除黑名单…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject envelope = client.lanBlockClear();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            JSONObject data = dataOf(envelope);
                            if (data != null) {
                                saveCache(data);
                                render(data, false);
                            }
                            toast(getString(R.string.lan_block_clear_done));
                            appendLog(getString(R.string.lan_block_clear_done));
                            setBusy(false);
                            refresh();
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("清除失败：" + e.getMessage());
                            appendLog("清除失败：" + e.getMessage());
                            setBusy(false);
                        }
                    });
                }
            }
        }, "lan-block-clear").start();
    }

    /** ApiClient.request 已拆掉 {ok, data} 信封，这里拿到的就是 data。 */
    private JSONObject dataOf(JSONObject data) {
        return data;
    }

    /** 渲染状态、列表、按钮可用性，行为与网页端 renderLanBlocklist 对齐。 */
    private void render(JSONObject payload, boolean fromCache) {
        if (payload == null) {
            return;
        }
        JSONArray blocked = payload.optJSONArray("blocked_ips");
        if (blocked == null) {
            blocked = new JSONArray();
        }
        devices = payload.optJSONArray("devices") == null ? devices : payload.optJSONArray("devices");
        boolean supported = payload.optBoolean("supported", true);
        boolean firewall = payload.optBoolean("firewall_supported", false);
        cachedUnavailable = !supported;
        String message = payload.optString("message", "未设置局域网黑名单");
        String current = blocked.length() > 0 ? blocked.optString(0) : "--";

        if (!supported) {
            statusPill.setText(R.string.lan_block_status_unavailable);
        } else if (blocked.length() > 0) {
            statusPill.setText(R.string.lan_block_status_on);
        } else {
            statusPill.setText(R.string.lan_block_status_off);
        }
        // 与网页端一致：大号 IP + 灰色说明；无数据时显示 -- 与「未设置局域网黑名单」
        currentIp.setText(blocked.length() > 0 ? current : getString(R.string.lan_block_ip_empty));
        StringBuilder text = new StringBuilder();
        if (blocked.length() > 0) {
            text.append(message);
        } else {
            text.append(getString(R.string.lan_block_no_data));
        }
        if (fromCache) {
            text.append("\n").append(getString(R.string.lan_block_cached));
        }
        summary.setText(text.toString());

        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, deviceLabels());
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        deviceSelect.setAdapter(adapter);
        deviceHint.setText(devices.length() > 0
                ? getString(R.string.lan_block_device_hint_ready)
                : getString(R.string.lan_block_device_hint_empty));

        clearButton.setEnabled(blocked.length() > 0 && !busy && supported);
        updateApplyButton();
    }

    private String[] deviceLabels() {
        String[] labels = new String[devices.length() + 1];
        labels[0] = "选择扫描到的设备";
        for (int i = 0; i < devices.length(); i++) {
            JSONObject item = devices.optJSONObject(i);
            if (item == null) {
                labels[i + 1] = "";
                continue;
            }
            StringBuilder label = new StringBuilder(item.optString("ip", ""));
            String mac = item.optString("mac", "");
            String iface = item.optString("interface", "");
            String state = item.optString("state", "");
            if (!mac.isEmpty()) {
                label.append(" · ").append(mac);
            }
            if (!iface.isEmpty()) {
                label.append(" · ").append(iface);
            }
            if (!state.isEmpty()) {
                label.append(" · ").append(state);
            }
            labels[i + 1] = label.toString();
        }
        return labels;
    }

    private void renderFailure(String message) {
        statusPill.setText(R.string.lan_block_status_unknown);
        currentIp.setText(R.string.lan_block_ip_empty);
        summary.setText(message);
        clearButton.setEnabled(false);
        applyButton.setEnabled(false);
        appendLog(message);
    }

    private JSONObject loadCache() {
        String raw = prefs.getString(KEY_LAN_BLOCK_CACHE, "");
        if (raw.isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void saveCache(JSONObject data) {
        prefs.edit().putString(KEY_LAN_BLOCK_CACHE, data.toString()).apply();
    }

    private void appendLog(String line) {
        String text = log.getText().toString() + line + "\n";
        String[] lines = text.split("\\n");
        if (lines.length > 30) {
            StringBuilder trimmed = new StringBuilder();
            for (int i = lines.length - 30; i < lines.length; i++) {
                trimmed.append(lines[i]).append("\n");
            }
            text = trimmed.toString();
        }
        log.setText(text);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && ipInput != null) {
            imm.hideSoftInputFromWindow(ipInput.getWindowToken(), 0);
        }
    }

    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }
}
