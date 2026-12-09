package com.yu.remote;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本机网段识别 + 网段端口扫描。
 *
 * 设计要点：
 * 1. 网段识别走 NetworkInterface（不需要定位权限，不依赖已废弃的 WifiManager 取 IP）；
 * 2. 扫描只做 TCP connect，时间可控；端口开放后再追加一次 /api/state 指纹请求判断是否 YU 设备；
 * 3. 按网卡真实掩码扫描整个子网（/23、/22 等也全扫），仅对超大网段设上限：
 *    /16 及更小掩码截到 /16，避免 /8 之类把手机和路由器打满。
 */
public final class NetworkScanner {

    /** 单个网段最多探测的主机数：/16 的可用地址数，低于此掩码才截断。 */
    private static final int MAX_HOSTS = 65534;

    private NetworkScanner() {
    }

    // ---------------------------------------------------------------- 本机网络

    public static final class LocalNetwork {
        public String interfaceName = "";
        public String ip = "";
        public int prefixLength = 0;
        public String cidr = "";
        public String gateway = "";
        public String netmask = "";
        public boolean truncated = false;

        public String describe() {
            if (ip.isEmpty()) {
                return "未检测到可用 IPv4 网络，请确认已连接 Wi-Fi";
            }
            return ip + " / " + prefixLength;
        }
    }

    /** 识别本机当前 IPv4 地址与所在网段；无网络时返回空对象（不抛异常）。 */
    /**
     * 本机所有可用 IPv4 网段（多网卡时可能不止一个：Wi-Fi + USB 共享 / 有线 / 热点）。
     * 返回按优先级排序的列表：wlan > eth > ap > 其它；无网络时返回空列表。
     */
    public static List<LocalNetwork> detectAll(Context context) {
        List<LocalNetwork> result = new ArrayList<LocalNetwork>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) {
                    continue; // 跳过 VPN / 蜂窝接口
                }
                for (InterfaceAddress addr : ni.getInterfaceAddresses()) {
                    InetAddress address = addr.getAddress();
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) {
                        continue;
                    }
                    int prefix = addr.getNetworkPrefixLength();
                    if (prefix <= 0 || prefix > 30) {
                        continue;
                    }
                    int mask = prefix == 0 ? 0 : (0xFFFFFFFF << (32 - prefix));
                    String cidr = fromInt(toInt(address.getAddress()) & mask) + "/" + prefix;
                    boolean duplicated = false;
                    for (LocalNetwork existing : result) {
                        if (existing.cidr.equals(cidr)) {
                            duplicated = true; // 同一网段多个地址（别名）只保留一个
                            break;
                        }
                    }
                    if (duplicated) {
                        continue;
                    }
                    LocalNetwork network = new LocalNetwork();
                    network.interfaceName = name;
                    network.ip = address.getHostAddress();
                    network.prefixLength = prefix;
                    network.netmask = fromInt(mask);
                    network.cidr = cidr;
                    network.truncated = prefix < 16;
                    result.add(network);
                }
            }
        } catch (Exception ignored) {
            // 网络枚举失败按未连接处理
        }
        Collections.sort(result, new java.util.Comparator<LocalNetwork>() {
            @Override
            public int compare(LocalNetwork a, LocalNetwork b) {
                int scoreA = scoreOf(a.interfaceName);
                int scoreB = scoreOf(b.interfaceName);
                if (scoreA != scoreB) {
                    return scoreB - scoreA;
                }
                try {
                    return Integer.compare(parseIp(a.ip), parseIp(b.ip));
                } catch (IllegalArgumentException e) {
                    return a.ip.compareTo(b.ip);
                }
            }
        });
        return result;
    }

    /** 主网段（兼容旧调用）：取优先级最高的接口；无网络时返回空对象，便于调用方判空。 */
    public static LocalNetwork detectLocal(Context context) {
        List<LocalNetwork> all = detectAll(context);
        LocalNetwork primary = all.isEmpty() ? new LocalNetwork() : all.get(0);
        primary.gateway = guessGateway(context);
        return primary;
    }

    /** 从活动网络的默认路由取网关（需 ACCESS_NETWORK_STATE，无需定位权限）。 */
    private static String gatewayFromConnectivity(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return "";
            }
            Network network = cm.getActiveNetwork();
            if (network == null) {
                return "";
            }
            LinkProperties lp = cm.getLinkProperties(network);
            if (lp == null) {
                return "";
            }
            for (RouteInfo route : lp.getRoutes()) {
                if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                    return route.getGateway().getHostAddress();
                }
            }
        } catch (Exception ignored) {
            // 权限或系统实现差异按未知处理
        }
        return "";
    }

    /** DhcpInfo 不可用时读 /proc/net/route 取默认网关（无需权限）。 */
    private static String gatewayFromRoute() {
        java.io.BufferedReader reader = null;
        try {
            reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream("/proc/net/route"), "UTF-8"));
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (header) {
                    header = false;
                    continue;
                }
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 3 || !"00000000".equals(parts[1])) {
                    continue;
                }
                long value = Long.parseLong(parts[2], 16);
                return (value & 0xFF) + "." + ((value >> 8) & 0xFF) + "."
                        + ((value >> 16) & 0xFF) + "." + ((value >> 24) & 0xFF);
            }
        } catch (Exception ignored) {
            // 无该文件或解析失败按未知处理
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignored) {
                }
            }
        }
        return "";
    }

    private static int scoreOf(String name) {
        if (name.startsWith("wlan")) {
            return 100;
        }
        if (name.startsWith("eth")) {
            return 90;
        }
        if (name.startsWith("ap")) {
            return 80;
        }
        return 10;
    }

    private static String guessGateway(Context context) {
        if (context == null) {
            return "未知";
        }
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) {
                return "未知";
            }
            String fromLink = gatewayFromConnectivity(context);
            if (!fromLink.isEmpty()) {
                return fromLink;
            }
            DhcpInfo info = wifi.getDhcpInfo();
            if (info == null || info.gateway == 0) {
                String fromRoute = gatewayFromRoute();
                return fromRoute.isEmpty() ? "未知" : fromRoute;
            }
            // DhcpInfo.gateway 为小端序整数
            int g = info.gateway;
            String ip = (g & 0xFF) + "." + ((g >> 8) & 0xFF) + "." + ((g >> 16) & 0xFF) + "." + ((g >> 24) & 0xFF);
            return ip;
        } catch (Exception e) {
            return "未知";
        }
    }

    // ---------------------------------------------------------------- 网段展开

    /** 把 CIDR 展开成待扫描的主机列表（去掉网络地址与广播地址，/16 为上限）。 */
    public static List<String> hostsInCidr(String cidr) {
        if (cidr == null) {
            throw new IllegalArgumentException("网段为空");
        }
        String value = cidr.trim();
        int slash = value.indexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("网段格式应为 192.168.1.0/24");
        }
        String base = value.substring(0, slash).trim();
        int prefix;
        try {
            prefix = Integer.parseInt(value.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("掩码位数不是数字");
        }
        if (prefix < 1 || prefix > 30) {
            throw new IllegalArgumentException("掩码位数需在 1–30 之间");
        }
        int ipInt = parseIp(base);
        int effectivePrefix = Math.max(prefix, 16); // 真实掩码；仅 /15 及更小截到 /16
        int mask = 0xFFFFFFFF << (32 - effectivePrefix);
        int network = ipInt & mask;
        int broadcast = network | ~mask;
        List<String> hosts = new ArrayList<String>();
        for (long h = (network & 0xFFFFFFFFL) + 1; h < (broadcast & 0xFFFFFFFFL) && hosts.size() < MAX_HOSTS; h++) {
            hosts.add(fromInt((int) h));
        }
        return hosts;
    }

    /** 不解包列表，直接算出待扫描主机数（用于按网段大小选超时/并发）。 */
    public static int hostCount(String cidr) {
        try {
            String value = cidr == null ? "" : cidr.trim();
            int slash = value.indexOf('/');
            if (slash <= 0) {
                return 0;
            }
            int prefix = Integer.parseInt(value.substring(slash + 1).trim());
            if (prefix < 1 || prefix > 30) {
                return 0;
            }
            int effective = Math.max(prefix, 16);
            long count = (1L << (32 - effective)) - 2;
            return (int) Math.min(count, MAX_HOSTS);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** 判断 CIDR 是否因为掩码小于 /16 而被截断。 */
    public static boolean isTruncated(String cidr) {
        int slash = cidr == null ? -1 : cidr.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        try {
            return Integer.parseInt(cidr.substring(slash + 1).trim()) < 16;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 扫描

    public static final class HostResult {
        public final String ip;
        public final int port;
        public String status = "错误";
        public long elapsedMs = 0;
        public String detail = "";

        public HostResult(String ip, int port) {
            this.ip = ip;
            this.port = port;
        }

        public boolean isOpen() {
            return "开放".equals(status);
        }
    }

    public interface Listener {
        void onHost(HostResult result);

        void onProgress(int done, int total);

        void onFinished(int total);

        void onError(String message);
    }

    /**
     * 扫描网段。必须在后台线程调用（内部会阻塞等待全部任务结束）。
     *
     * @param cidr          网段，如 192.168.3.0/24
     * @param port          目标端口 1–65535
     * @param timeoutMs     单主机连接超时
     * @param threadCount   并发线程数
     * @param cancelled     取消标记
     */
    public static void scan(String cidr, int port, int timeoutMs, int threadCount,
                            final Listener listener, final AtomicBoolean cancelled) {
        final List<String> hosts;
        try {
            hosts = hostsInCidr(cidr);
        } catch (IllegalArgumentException e) {
            listener.onError(e.getMessage());
            return;
        }
        if (hosts.isEmpty()) {
            listener.onError("该网段没有可扫描的主机地址");
            return;
        }
        final int total = hosts.size();
        final AtomicInteger done = new AtomicInteger();
        // 大网段（如 /22 及以上）自动提高并发，否则一轮扫完要几分钟
        int threads = Math.max(4, Math.min(threadCount, 256));
        if (total > 2048) {
            threads = 256;
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (final String host : hosts) {
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        if (cancelled.get()) {
                            return;
                        }
                        HostResult result = probe(host, port, timeoutMs);
                        if (cancelled.get()) {
                            return;
                        }
                        listener.onHost(result);
                        listener.onProgress(done.incrementAndGet(), total);
                    }
                });
            }
            pool.shutdown();
            // 等待上限按“主机数 × 超时 ÷ 并发”估算，至少 120 秒，避免大网段被提前中断
            long budgetMs = (long) total * timeoutMs / threads * 3L + 30000L;
            pool.awaitTermination(Math.max(120000L, budgetMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        listener.onFinished(total);
    }

    /** 单主机探测：TCP 连接，开放后再取一次设备指纹。 */
    public static HostResult probe(String ip, int port, int timeoutMs) {
        HostResult result = new HostResult(ip, port);
        Socket socket = new Socket();
        long started = System.nanoTime();
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByName(ip), port), timeoutMs);
            result.elapsedMs = (System.nanoTime() - started) / 1000000L;
            result.status = "开放";
            result.detail = fingerprint(ip, port);
        } catch (SocketTimeoutException e) {
            result.elapsedMs = (System.nanoTime() - started) / 1000000L;
            result.status = "超时";
            result.detail = "无响应（" + timeoutMs + " ms）";
        } catch (ConnectException e) {
            result.elapsedMs = (System.nanoTime() - started) / 1000000L;
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("refused") || message.contains("拒绝")) {
                result.status = "关闭";
                result.detail = "端口拒绝连接";
            } else {
                result.status = "不可达";
                result.detail = "主机无响应";
            }
        } catch (IOException e) {
            result.elapsedMs = (System.nanoTime() - started) / 1000000L;
            result.status = "错误";
            result.detail = e.getClass().getSimpleName();
        } catch (RuntimeException e) {
            result.elapsedMs = (System.nanoTime() - started) / 1000000L;
            result.status = "错误";
            result.detail = e.getClass().getSimpleName();
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        return result;
    }

    /** 端口开放后尝试识别 YU 设备；识别失败返回空串。 */
    private static String fingerprint(String ip, int port) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/state").openConnection();
            conn.setConnectTimeout(1200);
            conn.setReadTimeout(1500);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setUseCaches(false);
            if (conn.getResponseCode() / 100 != 2) {
                return "非 YU 服务";
            }
            String body = readLimited(conn.getInputStream(), 262144);
            JSONObject envelope = new JSONObject(body);
            if (!envelope.optBoolean("ok", false)) {
                return "非 YU 服务";
            }
            JSONObject data = envelope.optJSONObject("data");
            if (data == null) {
                return "非 YU 服务";
            }
            String version = data.optString("app_version", "");
            JSONObject runtime = data.optJSONObject("state");
            String model = runtime != null && runtime.optJSONObject("detection") != null
                    ? runtime.optJSONObject("detection").optString("model_name", "") : "";
            boolean running = runtime != null && runtime.optBoolean("running", false);
            StringBuilder detail = new StringBuilder("YU 控制台");
            if (!version.isEmpty()) {
                detail.append(" ").append(version);
            }
            if (!model.isEmpty()) {
                detail.append(" · ").append(model);
            }
            detail.append(running ? " · 运行中" : " · 已停止");
            return detail.toString();
        } catch (Exception e) {
            return "非 YU 服务";
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readLimited(InputStream stream, int limit) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[2048];
            int read;
            while ((read = in.read(buffer)) != -1 && out.size() < limit) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        }
    }

    // ---------------------------------------------------------------- 工具

    public static int parseIp(String ip) {
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) {
            throw new IllegalArgumentException("IP 格式不正确：" + ip);
        }
        int value = 0;
        for (String part : parts) {
            int octet;
            try {
                octet = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("IP 格式不正确：" + ip);
            }
            if (octet < 0 || octet > 255) {
                throw new IllegalArgumentException("IP 段超出 0–255：" + ip);
            }
            value = (value << 8) | octet;
        }
        return value;
    }

    private static String fromInt(int value) {
        return ((value >>> 24) & 0xFF) + "." + ((value >>> 16) & 0xFF) + "."
                + ((value >>> 8) & 0xFF) + "." + (value & 0xFF);
    }

    private static int toInt(byte[] bytes) {
        return ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF);
    }

    /** 结果排序：开放优先，其次按 IP 数值升序。 */
    public static void sortHosts(List<HostResult> results) {
        Collections.sort(results, new java.util.Comparator<HostResult>() {
            @Override
            public int compare(HostResult a, HostResult b) {
                if (a.isOpen() != b.isOpen()) {
                    return a.isOpen() ? -1 : 1;
                }
                try {
                    return Integer.compare(parseIp(a.ip), parseIp(b.ip));
                } catch (IllegalArgumentException e) {
                    return a.ip.compareTo(b.ip);
                }
            }
        });
    }
}
