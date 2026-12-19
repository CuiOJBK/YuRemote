package com.yu.remote;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * 网络连接详情页：从 Wi-Fi 配置进入，展示当前 Wi-Fi、设备地址与有线网络状态。
 *
 * 字段与文案对齐网页端「网络连接」卡片：
 * - 当前 Wi-Fi：connected.ssid，说明取 Wi-Fi 状态（连接正常 · 重启后自动连接已保存网络）
 * - 设备地址：connected.ip4 或 ethernet_ip4，说明取 internet 状态映射
 * - 有线网络：ethernet_connected 决定「已连接 / 未连接」，IP 取 ethernet_ip4；
 *   无 IP 时显示「Wi-Fi 与有线可同时使用」。
 */
public class EthernetActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";

    private final Handler main = new Handler();
    private ApiClient client;
    private boolean busy;

    private TextView wifiName;
    private TextView wifiStatus;
    private TextView deviceIp;
    private TextView internetText;
    private TextView wiredPill;
    private TextView wiredIp;
    private TextView wiredHint;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ethernet);
        ThemeKit.applyWindow(this);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        client = new ApiClient(prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE));

        wifiName = (TextView) findViewById(R.id.ethernetWifiName);
        wifiStatus = (TextView) findViewById(R.id.ethernetWifiStatus);
        deviceIp = (TextView) findViewById(R.id.ethernetDeviceIp);
        internetText = (TextView) findViewById(R.id.ethernetInternet);
        wiredPill = (TextView) findViewById(R.id.ethernetWiredPill);
        wiredIp = (TextView) findViewById(R.id.ethernetWiredIp);
        wiredHint = (TextView) findViewById(R.id.ethernetWiredHint);
        logView = (TextView) findViewById(R.id.ethernetLog);

        findViewById(R.id.ethernetBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.ethernetRefresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reload();
            }
        });

        reload();
    }

    private void reload() {
        if (busy) {
            return;
        }
        busy = true;
        logView.setText("正在读取网络状态…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject state = client.wifiState();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            render(state);
                            logView.setText("");
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            logView.setText("读取失败：" + e.getMessage());
                        }
                    });
                }
            }
        }, "ethernet-reload").start();
    }

    /** 渲染三块信息，文案与网页端 wifi summary 一致。 */
    private void render(JSONObject state) {
        if (state == null) {
            return;
        }
        JSONObject connected = state.optJSONObject("connected");
        boolean wifiConnected = connected != null && !connected.optString("ssid", "").isEmpty();
        String ssid = wifiConnected ? connected.optString("ssid", "") : "";
        boolean ethernetConnected = state.optBoolean("ethernet_connected", false);
        String ethernetIp = state.optString("ethernet_ip4", "");

        wifiName.setText(wifiConnected ? ssid : getString(R.string.ethernet_wifi_none));
        wifiName.setTextColor(ThemeKit.color(this, R.attr.yu_text_primary));
        if (wifiConnected) {
            wifiStatus.setText(R.string.ethernet_wifi_connected_hint);
        } else if (ethernetConnected) {
            wifiStatus.setText(R.string.ethernet_wired_only_hint);
        } else {
            wifiStatus.setText(R.string.ethernet_wifi_disconnected_hint);
        }

        String ip = wifiConnected ? connected.optString("ip4", "") : "";
        if (ip.isEmpty()) {
            ip = ethernetIp;
        }
        deviceIp.setText(ip.isEmpty() ? getString(R.string.ethernet_value_dash) : ip);
        internetText.setText(internetLabel(state.optString("internet", "")));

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
    }

    private String internetLabel(String value) {
        if ("full".equalsIgnoreCase(value)) {
            return getString(R.string.ethernet_internet_full);
        }
        if ("limited".equalsIgnoreCase(value)) {
            return getString(R.string.ethernet_internet_limited);
        }
        if ("portal".equalsIgnoreCase(value)) {
            return getString(R.string.ethernet_internet_portal);
        }
        if ("none".equalsIgnoreCase(value)) {
            return getString(R.string.ethernet_internet_none);
        }
        return getString(R.string.ethernet_internet_unknown);
    }
}
