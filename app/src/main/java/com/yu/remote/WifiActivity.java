package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.Window;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** 设备端 Wi-Fi 配置：状态、扫描、连接、恢复默认、本机热点引导。 */
public class WifiActivity extends Activity {

    public static final String RESULT_BASE_URL = "wifi_base_url";

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";

    private final Handler main = new Handler();
    private ApiClient client;
    private TextView statusText;
    private TextView wifiIpText;
    private TextView wiredPill;
    private TextView wiredIp;
    private TextView wiredHint;
    private TextView operationText;
    private String deviceIp;
    private LinearLayout networkList;
    private boolean busy;
    private boolean hotspotCheckPending;
    private JSONArray savedNetworks;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wifi);
        ThemeKit.applyWindow(this);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        statusText = (TextView) findViewById(R.id.wifiStatusText);
        wifiIpText = (TextView) findViewById(R.id.wifiIpText);
        wiredPill = (TextView) findViewById(R.id.wifiWiredPill);
        wiredIp = (TextView) findViewById(R.id.wifiWiredIp);
        wiredHint = (TextView) findViewById(R.id.wifiWiredHint);
        operationText = (TextView) findViewById(R.id.wifiOperationStatus);
        networkList = (LinearLayout) findViewById(R.id.wifiList);

        findViewById(R.id.wifiUseIpButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (deviceIp == null || deviceIp.isEmpty()) {
                    toast("设备 IP 不可用");
                    return;
                }
                Intent result = new Intent();
                result.putExtra(RESULT_BASE_URL, deviceIp + ":8080");
                setResult(RESULT_OK, result);
                finish();
            }
        });
        findViewById(R.id.wifiBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.wifiScanButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload(true);
            }
        });

        // 局域网黑名单入口：仅做页面跳转，黑名单管理逻辑在 LanBlockActivity 内
        findViewById(R.id.lanBlockEntryButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(WifiActivity.this, LanBlockActivity.class));
            }
        });
        findViewById(R.id.phoneHotspotButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPhoneHotspotDialog();
            }
        });
        findViewById(R.id.wifiFallbackButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmThen(getString(R.string.wifi_confirm_fallback_title),
                        getString(R.string.wifi_confirm_fallback_message), new Runnable() {
                            @Override
                            public void run() {
                                submit(new Task() {
                                    @Override
                                    public JSONObject call() throws ApiClient.ApiException {
                                        return client.wifiFallback();
                                    }
                                });
                            }
                        });
            }
        });
        reload(false);
    }

    interface Task {
        JSONObject call() throws ApiClient.ApiException;
    }

    // ------------------------------------------------------------ 状态与列表

    private void reload(final boolean scan) {
        if (busy) {
            return;
        }
        operationText.setText("正在读取网络状态…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject state = scan ? client.wifiScan() : client.wifiState();
                    try {
                        savedNetworks = client.wifiSaved().optJSONArray("networks");
                    } catch (ApiClient.ApiException ignored) {
                        savedNetworks = null;
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            operationText.setText("");
                            renderState(state);
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            operationText.setText("读取失败：" + e.getMessage());
                        }
                    });
                }
            }
        }, "wifi-reload").start();
    }

    private void renderState(JSONObject state) {
        JSONObject connected = state.optJSONObject("connected");
        JSONObject ap = state.optJSONObject("ap");
        StringBuilder text = new StringBuilder();
        text.append("模式：").append("ap".equalsIgnoreCase(state.optString("mode", "")) ? "AP 热点" : "客户端");
        if (connected != null) {
            text.append("\n已连接：").append(connected.optString("ssid", "—"));
            text.append("\n信号：").append(connected.optInt("signal", 0)).append("%");
        }
        text.append("\n外网：").append("full".equalsIgnoreCase(state.optString("internet", "")) ? "正常" : "受限");
        if (ap != null && ap.optBoolean("active", false)) {
            text.append("\n热点地址：").append(ap.optString("gateway_url", "—"));
        }
        statusText.setText(text.toString());
        deviceIp = connected == null ? "" : connected.optString("ip4", "");
        wifiIpText.setText(getString(R.string.wifi_ip_label, deviceIp.isEmpty() ? "—" : deviceIp));
        findViewById(R.id.wifiUseIpButton).setVisibility(
                deviceIp.isEmpty() ? View.GONE : View.VISIBLE);
        boolean ethernetConnected = state.optBoolean("ethernet_connected", false);
        String ethernetIp = state.optString("ethernet_ip4", "");
        wiredPill.setText(ethernetConnected ? R.string.ethernet_wired_connected
                : R.string.ethernet_wired_disconnected);
        wiredPill.setTextColor(ThemeKit.color(this,
                ethernetConnected ? R.attr.yu_ok : R.attr.yu_text_secondary));
        wiredPill.setBackgroundResource(ethernetConnected
                ? R.drawable.bg_badge_ok : R.drawable.bg_badge_warn);
        wiredIp.setText(ethernetConnected && !ethernetIp.isEmpty()
                ? ethernetIp : getString(R.string.ethernet_value_dash));
        wiredHint.setText(ethernetConnected && !ethernetIp.isEmpty()
                ? getString(R.string.ethernet_wired_hint_ip)
                : getString(R.string.ethernet_wired_hint_idle));

        networkList.removeAllViews();
        JSONArray networks = state.optJSONArray("networks");
        if (networks == null || networks.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText(R.string.wifi_no_networks);
            empty.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
            empty.setTextSize(13f);
            networkList.addView(empty);
            return;
        }
        for (int i = 0; i < networks.length(); i++) {
            final JSONObject net = networks.optJSONObject(i);
            if (net == null) {
                continue;
            }
            final String ssid = net.optString("ssid", "");
            if (ssid.isEmpty()) {
                continue;
            }
            final String uuid = findUuid(state, ssid);
            View row = makeRow(net, ssid);
            row.findViewById(R.id.wifiConnectRow).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    connect(ssid, uuid, net.optBoolean("saved", false));
                }
            });
            networkList.addView(row);
        }
    }

    private String findUuid(JSONObject state, String ssid) {
        JSONArray list = savedNetworks;
        if (list == null) {
            return "";
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null && ssid.equals(item.optString("ssid", ""))) {
                return item.optString("uuid", "");
            }
        }
        return "";
    }

    private View makeRow(JSONObject net, String ssid) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_card);
        row.setPadding(12, 10, 12, 10);

        TextView name = new TextView(this);
        StringBuilder label = new StringBuilder(ssid);
        if (net.optBoolean("active", false)) {
            label.append("  · ").append(getString(R.string.wifi_active_mark));
        } else if (net.optBoolean("saved", false)) {
            label.append("  · ").append(getString(R.string.wifi_saved_mark));
        }
        name.setText(label.toString());
        name.setTextColor(ThemeKit.color(this, R.attr.yu_text_primary));
        name.setTextSize(13f);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(name);

        TextView signal = new TextView(this);
        signal.setText(net.optInt("signal", 0) + "%");
        signal.setTextColor(ThemeKit.color(this, R.attr.yu_text_secondary));
        signal.setTextSize(12f);
        signal.setPadding(8, 0, 8, 0);
        row.addView(signal);

        TextView connect = new TextView(this);
        connect.setId(R.id.wifiConnectRow);
        connect.setText(R.string.wifi_action_connect);
        connect.setTextColor(ThemeKit.color(this, R.attr.yu_accent));
        connect.setTextSize(13f);
        connect.setPadding(12, 6, 12, 6);
        connect.setBackgroundResource(R.drawable.bg_button_ghost);
        row.addView(connect);

        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrapper.setPadding(0, 0, 0, 8);
        wrapper.addView(row);
        return wrapper;
    }

    // ------------------------------------------------------------ 操作

    private void connect(final String ssid, final String uuid, final boolean saved) {
        if (!saved || uuid.isEmpty()) {
            final EditText input = new EditText(this);
            input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            input.setHint(R.string.wifi_password_hint);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.wifi_password_title)
                    .setMessage(ssid)
                    .setView(input)
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.action_confirm_done,
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int which) {
                                    String password = input.getText().toString();
                                    if (password.length() < 8) {
                                        toast("密码至少 8 位");
                                        return;
                                    }
                                    final String value = password;
                                    submit(new Task() {
                                        @Override
                                        public JSONObject call() throws ApiClient.ApiException {
                                            return client.wifiConnect(ssid, value);
                                        }
                                    });
                                }
                            }).show();
            return;
        }
        confirmThen("连接已保存的网络？", ssid, new Runnable() {
            @Override
            public void run() {
                submit(new Task() {
                    @Override
                    public JSONObject call() throws ApiClient.ApiException {
                        return client.wifiConnectSaved(uuid);
                    }
                });
            }
        });
    }

    private void confirmThen(String title, String message, final Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm_done,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                action.run();
                            }
                        }).show();
    }

    private void submit(final Task task) {
        if (busy) {
            toast("有网络操作正在进行");
            return;
        }
        busy = true;
        operationText.setText("正在提交网络设置…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject initial = task.call();
                    final JSONObject result = WifiOperation.wait(client, initial,
                            new WifiOperation.Progress() {
                                @Override
                                public void onUpdate(final String message) {
                                    main.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            operationText.setText(message);
                                        }
                                    });
                                }
                            });
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            operationText.setText("网络设置已完成");
                            renderState(result);
                            toast("网络设置已完成");
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            operationText.setText("操作失败：" + e.getMessage());
                            toast(e.getMessage());
                            reload(false);
                        }
                    });
                }
            }
        }, "wifi-operation").start();
    }


    // ------------------------------------------------------------ 本机热点

    private void showPhoneHotspotDialog() {
        if (isFinishing()) {
            return;
        }
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = getLayoutInflater().inflate(R.layout.dialog_phone_hotspot, null);
        dialog.setContentView(content);

        content.findViewById(R.id.hotspotCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        content.findViewById(R.id.hotspotCopyName).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("热点名称", PhoneHotspot.TARGET_SSID));
                    toast(getString(R.string.phone_hotspot_name_copied));
                }
            }
        });
        content.findViewById(R.id.hotspotCopyPassword).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("热点密码", PhoneHotspot.TARGET_PASSWORD));
                    toast(getString(R.string.phone_hotspot_password_copied));
                }
            }
        });
        content.findViewById(R.id.hotspotOpenSettings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                hotspotCheckPending = true;
                try {
                    startActivity(PhoneHotspot.settingsIntent(WifiActivity.this));
                } catch (RuntimeException e) {
                    hotspotCheckPending = false;
                    toast("无法打开系统设置，请手动进入设置开启热点");
                }
            }
        });
        // 与 App 内其他弹窗一致：可点遮罩/返回键关闭，取消不产生任何操作
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hotspotCheckPending) {
            hotspotCheckPending = false;
            checkHotspotResult();
        }
    }

    private void checkHotspotResult() {
        String state = PhoneHotspot.state(this);
        if ("enabled".equals(state)) {
            String ssid = PhoneHotspot.ssid(this);
            if (PhoneHotspot.TARGET_SSID.equals(ssid)) {
                toast(getString(R.string.phone_hotspot_ok));
            } else {
                toast(getString(R.string.phone_hotspot_wrong_ssid));
            }
        } else if ("disabled".equals(state)) {
            toast(getString(R.string.phone_hotspot_off));
        } else {
            toast(getString(R.string.phone_hotspot_unknown));
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
