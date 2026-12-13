package com.yu.remote;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 网段扫描页：识别本机网段，按指定端口扫描网段内主机，展示 IP / 端口 / 状态 / 响应时间。
 * 点击可达设备可直接设为主界面的后台地址。
 */
public class ScanActivity extends Activity {

    public static final String RESULT_BASE_URL = "base_url";

    private static final String PREFS = "yu_remote";
    private static final String KEY_SCAN_PORT = "scan_port";
    private static final String KEY_SCAN_TIMEOUT = "scan_timeout";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<NetworkScanner.HostResult> allResults = new ArrayList<NetworkScanner.HostResult>();
    private final List<NetworkScanner.HostResult> visibleResults = new ArrayList<NetworkScanner.HostResult>();

    private TextView localIpValue;
    private TextView localSubnetValue;
    private TextView localGatewayValue;
    private EditText portInput;
    private EditText timeoutInput;
    private EditText cidrInput;
    private TextView scanButton;
    private TextView stopButton;
    private TextView progressText;
    private CheckBox openOnlyCheck;
    private ListView resultList;

    private HostAdapter adapter;
    private NetworkScanner.LocalNetwork local;
    private volatile boolean scanning;
    private volatile int doneCount;
    private volatile int totalCount;
    private final java.util.concurrent.atomic.AtomicInteger openCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean refreshScheduled =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
        refreshScheduled.set(false);
        rebuildVisible();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scan);
        ThemeKit.applyWindow(this);

        localIpValue = (TextView) findViewById(R.id.localIpValue);
        localSubnetValue = (TextView) findViewById(R.id.localSubnetValue);
        localGatewayValue = (TextView) findViewById(R.id.localGatewayValue);
        portInput = (EditText) findViewById(R.id.portInput);
        timeoutInput = (EditText) findViewById(R.id.timeoutInput);
        cidrInput = (EditText) findViewById(R.id.cidrInput);
        scanButton = (TextView) findViewById(R.id.scanButton);
        stopButton = (TextView) findViewById(R.id.stopButton);
        progressText = (TextView) findViewById(R.id.progressText);
        openOnlyCheck = (CheckBox) findViewById(R.id.openOnlyCheck);
        resultList = (ListView) findViewById(R.id.resultList);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        portInput.setText(String.valueOf(prefs.getInt(KEY_SCAN_PORT, 8080)));
        timeoutInput.setText(String.valueOf(prefs.getInt(KEY_SCAN_TIMEOUT, 300)));

        adapter = new HostAdapter();
        resultList.setAdapter(adapter);
        resultList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                adopt(visibleResults.get(position));
            }
        });

        findViewById(R.id.closeButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        findViewById(R.id.redetectButton).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                detectNetwork(true);
            }
        });

        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });

        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelScan("已取消扫描");
            }
        });

        openOnlyCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                rebuildVisible();
            }
        });

        detectNetwork(false);
    }

    @Override
    protected void onDestroy() {
        cancelled.set(true);
        scanning = false;
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------ 网段识别

    private void detectNetwork(final boolean fromButton) {
        localIpValue.setText("检测中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final NetworkScanner.LocalNetwork detected = NetworkScanner.detectLocal(ScanActivity.this);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        applyLocal(detected, fromButton);
                    }
                });
            }
        }, "detect-network").start();
    }

    private void applyLocal(NetworkScanner.LocalNetwork detected, boolean fromButton) {
        local = detected;
        if (TextUtils.isEmpty(detected.ip)) {
            localIpValue.setText("--");
            localSubnetValue.setText("未连接局域网");
            localGatewayValue.setText("--");
            progressText.setText("未检测到 IPv4 网络，请先连接 Wi-Fi");
            cidrInput.setText(fromButton ? "" : cidrInput.getText().toString());
            return;
        }
        localIpValue.setText(detected.ip);
        localSubnetValue.setText(detected.cidr + (detected.truncated ? "（超 /16，已截到 /16）" : ""));
        localGatewayValue.setText(detected.gateway + " · " + detected.interfaceName);
        cidrInput.setText(detected.cidr);
        if (fromButton) {
            progressText.setText("已识别网段 " + detected.cidr);
            toast("当前网段：" + detected.cidr);
        } else if (TextUtils.isEmpty(progressText.getText()) || "等待扫描".contentEquals(progressText.getText())) {
            progressText.setText("已就绪，可开始扫描 " + detected.cidr);
        }
    }

    // ------------------------------------------------------------ 扫描

    private void startScan() {
        if (scanning) {
            toast("扫描进行中，请先停止");
            return;
        }
        final int port;
        final int timeout;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            fail("端口必须是数字，范围 1–65535");
            portInput.requestFocus();
            return;
        }
        if (port < 1 || port > 65535) {
            fail("端口超出范围：需在 1–65535 之间");
            portInput.requestFocus();
            return;
        }
        try {
            timeout = Integer.parseInt(timeoutInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            fail("超时必须是数字，建议 200–1000 ms");
            return;
        }
        if (timeout < 50 || timeout > 10000) {
            fail("超时需在 50–10000 ms 之间");
            return;
        }
        final String cidr = cidrInput.getText().toString().trim();
        if (TextUtils.isEmpty(cidr)) {
            fail("请填写网段，例如 192.168.1.0/24");
            cidrInput.requestFocus();
            return;
        }
        try {
            NetworkScanner.hostsInCidr(cidr);
        } catch (IllegalArgumentException e) {
            fail(e.getMessage());
            cidrInput.requestFocus();
            return;
        }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt(KEY_SCAN_PORT, port)
                .putInt(KEY_SCAN_TIMEOUT, timeout)
                .apply();

        synchronized (allResults) {
            allResults.clear();
        }
        visibleResults.clear();
        adapter.notifyDataSetChanged();
        doneCount = 0;
        openCount.set(0);
        totalCount = 0;
        cancelled.set(false);
        scanning = true;
        setScanningUi(true);
        progressText.setText("扫描 " + cidr + " · 端口 " + port + " …");

        new Thread(new Runnable() {
            @Override
            public void run() {
                NetworkScanner.scan(cidr, port, timeout, 64, new NetworkScanner.Listener() {
                    @Override
                    public void onHost(final NetworkScanner.HostResult result) {
                        synchronized (allResults) {
                            allResults.add(result);
                        }
                        if (result.isOpen()) {
                            openCount.incrementAndGet();
                        }
                        scheduleRefresh();
                    }

                    @Override
                    public void onProgress(final int done, final int total) {
                        doneCount = done;
                        totalCount = total;
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (scanning) {
                                    progressText.setText("扫描中 " + done + "/" + total
                                            + " · 已发现 " + openCount.get() + " 台开放");
                                }
                            }
                        });
                    }

                    @Override
                    public void onFinished(final int total) {
                        // 用户已点停止或已出错时，不能让完成回调覆盖取消提示。
                        if (cancelled.get() || !scanning) {
                            return;
                        }
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                scanning = false;
                                cancelled.set(true);
                                setScanningUi(false);
                                rebuildVisible();
                                progressText.setText("扫描完成 · 共 " + total + " 台 · 开放 "
                                        + openCount.get() + " 台"
                                        + (openCount.get() == 0 ? "（可换端口再试）" : ""));
                            }
                        });
                    }

                    @Override
                    public void onError(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                scanning = false;
                                cancelled.set(true);
                                setScanningUi(false);
                                fail(message);
                            }
                        });
                    }
                }, cancelled);
            }
        }, "network-scan").start();
    }

    private void cancelScan(String message) {
        if (!scanning) {
            return;
        }
        cancelled.set(true);
        scanning = false;
        setScanningUi(false);
        progressText.setText(message + " · 已完成 " + doneCount + "/" + (totalCount == 0 ? "?" : totalCount));
        rebuildVisible();
    }

    private void setScanningUi(boolean active) {
        scanButton.setEnabled(!active);
        scanButton.setAlpha(active ? 0.5f : 1f);
        stopButton.setEnabled(active);
        stopButton.setAlpha(active ? 1f : 0.4f);
        portInput.setEnabled(!active);
        timeoutInput.setEnabled(!active);
        cidrInput.setEnabled(!active);
    }

    private void fail(String message) {
        progressText.setText(message);
        toast(message);
    }

    // ------------------------------------------------------------ 列表渲染

    private void scheduleRefresh() {
        if (!refreshScheduled.compareAndSet(false, true)) {
            return;
        }
        main.postDelayed(refreshTask, 200);
    }

    private void rebuildVisible() {
        List<NetworkScanner.HostResult> snapshot;
        synchronized (allResults) {
            snapshot = new ArrayList<NetworkScanner.HostResult>(allResults);
        }
        NetworkScanner.sortHosts(snapshot);
        boolean openOnly = openOnlyCheck.isChecked();
        visibleResults.clear();
        for (NetworkScanner.HostResult item : snapshot) {
            if (!openOnly || item.isOpen()) {
                visibleResults.add(item);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void adopt(NetworkScanner.HostResult result) {
        if (result == null) {
            return;
        }
        if (!result.isOpen()) {
            toast(result.ip + ":" + result.port + " " + result.status + "，无法接入");
            return;
        }
        String base = "http://" + result.ip + ":" + result.port;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("base_url", base).apply();
        Intent data = new Intent();
        data.putExtra(RESULT_BASE_URL, base);
        setResult(RESULT_OK, data);
        toast("已设为后台地址：" + base);
        finish();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** 结果行适配器：状态用不同配色区分开放 / 关闭 / 超时。 */
    private final class HostAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return visibleResults.size();
        }

        @Override
        public NetworkScanner.HostResult getItem(int position) {
            return visibleResults.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = getLayoutInflater().inflate(R.layout.item_scan_host, parent, false);
            }
            NetworkScanner.HostResult item = visibleResults.get(position);

            TextView ip = (TextView) row.findViewById(R.id.rowIp);
            TextView port = (TextView) row.findViewById(R.id.rowPort);
            TextView detail = (TextView) row.findViewById(R.id.rowDetail);
            TextView status = (TextView) row.findViewById(R.id.rowStatus);
            TextView elapsed = (TextView) row.findViewById(R.id.rowElapsed);

            ip.setText(item.ip);
            port.setText(":" + item.port);
            detail.setText(TextUtils.isEmpty(item.detail) ? " " : item.detail);
            elapsed.setText(item.elapsedMs == 0 ? "--" : item.elapsedMs + " ms");

            status.setText(item.status);
            if ("开放".equals(item.status)) {
                status.setTextColor(ThemeKit.color(ScanActivity.this, R.attr.yu_ok));
                status.setBackgroundResource(R.drawable.bg_badge_ok);
            } else if ("超时".equals(item.status) || "关闭".equals(item.status)) {
                status.setTextColor(ThemeKit.color(ScanActivity.this, R.attr.yu_warn));
                status.setBackgroundResource(R.drawable.bg_badge_warn);
            } else {
                status.setTextColor(ThemeKit.color(ScanActivity.this, R.attr.yu_danger));
                status.setBackgroundResource(R.drawable.bg_badge_fail);
            }

            boolean isLocal = local != null && item.ip.equals(local.ip);
            if (isLocal) {
                ip.setText(item.ip + "（本机）");
            }
            return row;
        }
    }
}
