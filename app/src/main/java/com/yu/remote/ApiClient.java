package com.yu.remote;

import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 极简 HTTP 客户端，严格复刻 YU v2 控制台前端 app.js 中 api() 的调用行为。
 *
 * 抓包结论（浏览器点击「启动 / 停止」时实际发出的请求）：
 *   POST /api/control/start   —— 无请求体、无 Cookie、无 Authorization
 *   POST /api/control/stop    —— 同上
 *   GET  /api/state           —— 控制台每 1500ms 轮询一次，用于状态反馈
 *
 * 服务端统一返回 {"ok":true,"data":{...}} 或 {"ok":false,"error":"..."}。
 */
public final class ApiClient {

    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 8000;

    private final String baseUrl;
    private final String userAgent;
    private final String host;
    private final int port;
    private final boolean secure;

    /** 主机名解析结果缓存（.local 走 mDNS）；IP 与时间作为整体原子替换。 */
    private static final class Resolution {
        final String ip;
        final long at;

        Resolution(String ip, long at) {
            this.ip = ip;
            this.at = at;
        }
    }

    private final AtomicReference<Resolution> resolution = new AtomicReference<Resolution>();

    public ApiClient(String baseUrl) {
        this.baseUrl = normalize(baseUrl);
        this.secure = this.baseUrl.startsWith("https://");
        String rest = this.baseUrl.replaceFirst("^https?://", "");
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        int firstColon = rest.indexOf(':');
        int lastColon = rest.lastIndexOf(':');
        boolean bareIpv6 = firstColon >= 0 && firstColon != lastColon && !rest.startsWith("[");
        int colon = bareIpv6 ? -1 : lastColon;
        if (colon > 0) {
            this.host = rest.substring(0, colon);
            int parsed;
            try {
                parsed = Integer.parseInt(rest.substring(colon + 1));
            } catch (NumberFormatException e) {
                parsed = secure ? 443 : 80;
            }
            this.port = parsed;
        } else {
            this.host = rest;
            this.port = secure ? 443 : 80;
        }
        this.userAgent = "YuRemote/1.1 (Android " + Build.VERSION.RELEASE + "; " + Build.MODEL + ")";
    }

    public String baseUrl() {
        return baseUrl;
    }

    /**
     * 实际连接用的 base：主机名先解析成 IP。
     *
     * Android 的系统 resolver 不认 .local，直接让 HttpURLConnection 连主机名会 UnknownHost，
     * 这里先走系统解析，失败再走自实现的 mDNS（见 MdnsResolver）。
     */
    private String endpoint() throws ApiException {
        String target = host;
        if (!isIpLiteral(host)) {
            if (host.indexOf(':') >= 0) {
                // 局域网场景只用 IPv4：IPv6 字面量拼进 http:// 会直接抛 MalformedURLException
                throw new ApiException(0, "仅支持局域网 IPv4 地址，当前配置为 IPv6：" + host);
            }
            long now = System.currentTimeMillis();
            Resolution cached = resolution.get();
            if (cached == null || now - cached.at > 60000L) {
                String ip = null;
                try {
                    InetAddress address = InetAddress.getByName(host);
                    // 关键：只接受 IPv4。部分路由器会为设备名发布 AAAA，
                    // 取到 IPv6 后拼成 http://fe80::xx:8080 会抛 MalformedURLException。
                    if (address instanceof Inet4Address) {
                        ip = address.getHostAddress();
                    }
                } catch (Exception ignored) {
                    // 系统解析失败，转 mDNS
                }
                if (ip == null) {
                    InetAddress mdns = MdnsResolver.resolve(host, 1600);
                    if (mdns instanceof Inet4Address) {
                        ip = mdns.getHostAddress();
                    }
                }
                if (ip == null) {
                    throw new ApiException(0, "无法解析 IPv4 地址 " + host
                            + "（本应用仅使用局域网 IPv4，请确认设备在线或改用 IP 地址）");
                }
                // 原子替换整条缓存，并使用本次解析的局部结果，避免被并发 invalidate 改成 null。
                resolution.set(new Resolution(ip, now));
                target = ip;
            } else {
                target = cached.ip;
            }
        }
        return (secure ? "https" : "http") + "://" + target + ":" + port;
    }

    /** 地址变了就丢弃解析缓存。 */
    private void invalidateResolution() {
        resolution.set(null);
    }

    public static boolean isIpLiteral(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        String[] parts = value.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            try {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /** 补全协议、补默认端口、去掉结尾斜杠。 */
    public static String normalize(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            return "";
        }
        boolean secure = value.startsWith("https://");
        if (!secure && !value.startsWith("http://")) {
            value = "http://" + value;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        // 没写端口时补默认端口：YU 控制台默认 8080，https 补 443。
        // 不补的话 http://192.168.3.144 会走 80，与自动适配推断出的端口对不上。
        int schemeEnd = value.indexOf("://");
        if (schemeEnd > 0) {
            int pathStart = value.indexOf('/', schemeEnd + 3);
            int authorityEnd = pathStart < 0 ? value.length() : pathStart;
            String authority = value.substring(schemeEnd + 3, authorityEnd);
            if (!authority.isEmpty() && authority.indexOf(':') < 0) {
                value = value.substring(0, authorityEnd) + (secure ? ":443" : ":8080")
                        + value.substring(authorityEnd);
            }
        }
        return value;
    }

    /** POST /api/control/start —— 返回运行时状态对象（含 running/status 等）。 */
    public JSONObject start() throws ApiException {
        return request("POST", "/api/control/start");
    }

    /** POST /api/control/stop —— 返回运行时状态对象。 */
    public JSONObject stop() throws ApiException {
        return request("POST", "/api/control/stop");
    }

    /** POST /api/system/reboot —— 真实重启设备（与网页端 rebootSystemButton 一致）。 */
    public JSONObject reboot() throws ApiException {
        return request("POST", "/api/system/reboot");
    }

    /** POST /api/system/poweroff —— 真实关机（与网页端 poweroffSystemButton 一致）。 */
    public JSONObject poweroff() throws ApiException {
        return request("POST", "/api/system/poweroff");
    }

    /**
     * POST /api/models/select —— 切换模型。
     * 与网页端 applySelectedModel() 一致：{"model_id": "..."} + Content-Type: application/json
     */
    public JSONObject selectModel(String modelId) throws ApiException {
        if (modelId == null || modelId.trim().isEmpty()) {
            throw new ApiException(0, "没有可用模型");
        }
        byte[] body;
        try {
            JSONObject json = new JSONObject();
            json.put("model_id", modelId);
            body = json.toString().getBytes("UTF-8");
        } catch (Exception e) {
            throw new ApiException(0, "请求体构造失败：" + e.getMessage());
        }
        return request("POST", "/api/models/select", body);
    }

    /** GET /api/state —— 整包状态，运行时数据在 data.state 下。 */
    // ------------------------------------------------------------ 资产包备份/恢复

    /** 创建导出任务：data.id 为 job id。 */
    public JSONObject createBackupExport() throws ApiException {
        return request("POST", "/api/models/backup/export", null);
    }

    /** 查询导出/导入任务进度。 */
    public JSONObject backupJob(String id) throws ApiException {
        return request("GET", "/api/models/backup/jobs/" + java.net.URLEncoder.encode(id));
    }

    /** 创建资产包上传会话：data.upload_id / data.chunk_size。 */
    public JSONObject createBackupUpload(String filename, long sizeBytes) throws ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("filename", filename);
            body.put("size_bytes", sizeBytes);
        } catch (JSONException e) {
            throw new ApiException(0, "构造上传请求失败");
        }
        return request("POST", "/api/models/backup/uploads", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 上传一个分块；网页端不校验返回体，只负责发送。 */
    public JSONObject putBackupChunk(String uploadId, long offset, byte[] chunk) throws ApiException {
        String path = "/api/models/backup/uploads/" + java.net.URLEncoder.encode(uploadId)
                + "?offset=" + offset;
        return request("PUT", path, chunk, "application/octet-stream");
    }

    /** 用上传会话启动导入任务。 */
    public JSONObject importBackup(String uploadId) throws ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("upload_id", uploadId);
        } catch (JSONException e) {
            throw new ApiException(0, "构造导入请求失败");
        }
        return request("POST", "/api/models/backup/import", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 清理失败/取消的上传会话。 */
    public void deleteBackupUpload(String uploadId) {
        try {
            request("DELETE", "/api/models/backup/uploads/" + java.net.URLEncoder.encode(uploadId), null);
        } catch (ApiException ignored) {
            // 尽力而为
        }
    }

    /**
     * 从设备流式下载已生成的资产包；服务器用 Content-Disposition 指定文件名。
     */
    public String downloadBackup(String id, java.io.OutputStream out, Progress progress) throws ApiException {
        HttpURLConnection conn = null;
        try {
            String target = endpoint();
            conn = (HttpURLConnection) new URL(target + "/api/models/backup/download/"
                    + java.net.URLEncoder.encode(id)).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(180000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/octet-stream, */*");
            conn.setRequestProperty("Origin", target);
            conn.setRequestProperty("Referer", target + "/");
            int code = conn.getResponseCode();
            if (code / 100 != 2) {
                throw new ApiException(code, "下载资产包失败：HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            byte[] buffer = new byte[65536];
            long written = 0;
            try (java.io.InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    written += n;
                    if (progress != null) {
                        progress.onProgress(written, total);
                    }
                }
            }
            out.flush();
            return dispositionFilename(conn.getHeaderField("Content-Disposition"));
        } catch (ApiException e) {
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            throw new ApiException(0, "下载资产包超时");
        } catch (IOException e) {
            throw new ApiException(0, "下载中断：" + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 解析 Content-Disposition 的 filename*（RFC 5987）或普通 filename。 */
    private static String dispositionFilename(String header) {
        if (header == null) {
            return "";
        }
        java.util.regex.Matcher star = java.util.regex.Pattern
                .compile("filename\\*=UTF-8''([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(header);
        if (star.find()) {
            try {
                return java.net.URLDecoder.decode(star.group(1).trim().replace("\"", ""), "UTF-8");
            } catch (java.io.UnsupportedEncodingException ignored) {
                // 退回普通 filename
            }
        }
        java.util.regex.Matcher plain = java.util.regex.Pattern
                .compile("filename=\"?([^;\"]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(header);
        return plain.find() ? plain.group(1).trim() : "";
    }

    /** 传输进度回调。 */
    public interface Progress {
        void onProgress(long done, long total);
    }

    /**
     * 待导入文件的数据来源（本地 File 或 MediaStore 内容 URI 均可）：文件名、字节长度与可重复打开的输入流。
     * Android 10+ 公共目录里的下载文件不能按 File 路径直读（EACCES），需由调用方用 ContentResolver 打开。
     */
    public interface FileSource {
        String name();

        long length();

        InputStream open() throws IOException;
    }

    private static FileSource fileSource(final File f) {
        return new FileSource() {
            @Override
            public String name() {
                return f.getName();
            }

            @Override
            public long length() {
                return f.length();
            }

            @Override
            public InputStream open() throws IOException {
                return new FileInputStream(f);
            }
        };
    }


    // ------------------------------------------------------------ Wi-Fi 配置

    public JSONObject wifiState() throws ApiException {
        return request("GET", "/api/network/wifi");
    }

    public JSONObject wifiSaved() throws ApiException {
        return request("GET", "/api/network/wifi/saved");
    }

    public JSONObject wifiScan() throws ApiException {
        return request("POST", "/api/network/wifi/scan");
    }

    public JSONObject wifiConnect(String ssid, String password) throws ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("ssid", ssid);
            body.put("password", password);
        } catch (JSONException e) {
            throw new ApiException(0, "构造连接请求失败");
        }
        return request("POST", "/api/network/wifi/connect", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    public JSONObject wifiConnectSaved(String uuid) throws ApiException {
        return request("POST", "/api/network/wifi/saved/" + java.net.URLEncoder.encode(uuid) + "/connect");
    }

    public JSONObject wifiFallback() throws ApiException {
        return request("POST", "/api/network/wifi/fallback");
    }

    public JSONObject wifiOperation() throws ApiException {
        return request("GET", "/api/network/wifi/operation");
    }

    public JSONObject state() throws ApiException {
        return request("GET", "/api/state");
    }

    // ------------------------------------------------------------ 局域网黑名单

    /** 读取黑名单状态、当前拦截 IP 与可用状态。 */
    public JSONObject lanBlocklist() throws ApiException {
        return request("GET", "/api/system/lan-blocklist");
    }

    /** 扫描同网段可拉黑设备。 */
    public JSONObject lanBlockScan() throws ApiException {
        return request("POST", "/api/system/lan-blocklist/scan");
    }

    /** 拉黑单个 IPv4；设备端会再次校验地址合法性。 */
    public JSONObject lanBlockApply(String ip) throws ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("ip", ip);
        } catch (JSONException e) {
            throw new ApiException(0, "构造拉黑请求失败");
        }
        return request("POST", "/api/system/lan-blocklist",
                body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 清空黑名单。 */
    public JSONObject lanBlockClear() throws ApiException {
        return request("DELETE", "/api/system/lan-blocklist");
    }

    /** 读取设备端模型转换进度（导入 ONNX 时用于展示转换动画）。 */
    public JSONObject modelConversion() throws ApiException {
        return request("GET", "/api/models/conversion");
    }

    // ------------------------------------------------------------ 模型导入（multipart/form-data）

    /**
     * POST /api/models/import（multipart/form-data）。
     * 字段与网页端 modelImportForm 一致：model_type、game_profile、file、labels_file（可选）。
     * ONNX 上传后由设备现场转 RKNN，读超时放宽到 10 分钟；其余类型 2 分钟。
     */
    public JSONObject importModel(File modelFile, String modelType, String gameProfile,
                                  File labelsFile, Progress progress) throws ApiException {
        if (modelFile == null || !modelFile.isFile()) {
            throw new ApiException(0, "模型文件不存在");
        }
        return importModel(fileSource(modelFile), modelType, gameProfile,
                labelsFile == null ? null : fileSource(labelsFile), progress);
    }

    /** 同 {@link #importModel(File, String, String, File, Progress)}，但文件由流式源提供（支持 MediaStore URI）。 */
    public JSONObject importModel(FileSource modelFile, String modelType, String gameProfile,
                                  FileSource labelsFile, Progress progress) throws ApiException {
        if (modelFile == null || modelFile.length() <= 0) {
            throw new ApiException(0, "模型文件不存在");
        }
        HttpURLConnection conn = null;
        try {
            String target = endpoint();
            String boundary = "----YuRemoteStore" + System.currentTimeMillis();
            byte[] partModelType = multipartField(boundary, "model_type",
                    modelType == null ? "" : modelType);
            byte[] partGame = multipartField(boundary, "game_profile",
                    gameProfile == null || gameProfile.isEmpty() ? "generic" : gameProfile);
            byte[] partFileHead = multipartFileHead(boundary, "file", modelFile.name(),
                    "application/octet-stream");
            byte[] partLabelsHead = labelsFile == null ? null
                    : multipartFileHead(boundary, "labels_file", labelsFile.name(), "text/plain");
            byte[] crlf = "\r\n".getBytes(StandardCharsets.UTF_8);
            byte[] tail = ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);

            long modelLen = modelFile.length();
            long labelsLen = labelsFile == null ? 0L : labelsFile.length();
            long total = partModelType.length + partGame.length + partFileHead.length + modelLen
                    + crlf.length + tail.length;
            if (labelsFile != null) {
                total += partLabelsHead.length + labelsLen + crlf.length;
            }

            conn = (HttpURLConnection) new URL(target + "/api/models/import").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setFixedLengthStreamingMode(total);
            conn.setReadTimeout("onnx".equalsIgnoreCase(modelType) ? 600000 : 120000);
            conn.setRequestProperty("Accept", "application/json, */*");
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("Origin", target);
            conn.setRequestProperty("Referer", target + "/");
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            long dataTotal = modelLen + labelsLen;
            long done = 0L;
            long[] throttle = new long[]{0L};
            try (OutputStream out = conn.getOutputStream()) {
                out.write(partModelType);
                out.write(partGame);
                if (labelsFile != null) {
                    out.write(partLabelsHead);
                    done = writeFileTo(out, labelsFile, done, dataTotal, progress, throttle);
                    out.write(crlf);
                }
                out.write(partFileHead);
                done = writeFileTo(out, modelFile, done, dataTotal, progress, throttle);
                out.write(crlf);
                out.write(tail);
                out.flush();
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readAll(stream);
            JSONObject envelope = null;
            try {
                envelope = new JSONObject(body);
            } catch (JSONException ignored) {
                // 非 JSON 响应按 HTTP 状态码处理
            }
            boolean ok = envelope != null ? envelope.optBoolean("ok", code / 100 == 2) : code / 100 == 2;
            if (code / 100 != 2 || !ok) {
                String message = envelope != null ? envelope.optString("error", "") : "";
                if (message.isEmpty()) {
                    message = "HTTP " + code + (body.isEmpty() ? "" : " · " + snippet(body));
                }
                throw new ApiException(code, message);
            }
            JSONObject data = envelope != null ? envelope.optJSONObject("data") : null;
            return data != null ? data : new JSONObject();
        } catch (ApiException e) {
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            invalidateResolution();
            throw new ApiException(0, "导入超时，请确认设备在线后重试");
        } catch (java.net.ConnectException e) {
            invalidateResolution();
            throw new ApiException(0, "无法连接后台，请检查地址与端口");
        } catch (IOException e) {
            throw new ApiException(0, "导入失败：" + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] multipartField(String boundary, String name, String value) {
        return ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] multipartFileHead(String boundary, String name, String filename,
                                           String contentType) {
        String safe = filename == null ? "file" : filename.replace("\"", "_")
                .replace("\r", "").replace("\n", "");
        return ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"; filename=\"" + safe + "\"\r\nContent-Type: " + contentType
                + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static long writeFileTo(OutputStream out, FileSource file, long done, long total,
                                    Progress progress, long[] throttle) throws IOException {
        try (InputStream in = file.open()) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (progress != null && (now - throttle[0] >= 120 || done >= total)) {
                    throttle[0] = now;
                    progress.onProgress(done, total);
                }
            }
        }
        return done;
    }

    private JSONObject request(String method, String path) throws ApiException {
        return request(method, path, null);
    }

    /** body 为 null 时发空请求体（与浏览器 fetch 的 POST 行为一致）。 */
    private JSONObject request(String method, String path, byte[] requestBody) throws ApiException {
        return request(method, path, requestBody, "application/json");
    }

    private JSONObject request(String method, String path, byte[] requestBody, String contentType)
            throws ApiException {
        HttpURLConnection conn = null;
        try {
            String target = endpoint();
            conn = (HttpURLConnection) new URL(target + path).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json, */*");
            conn.setRequestProperty("User-Agent", userAgent);
            // Origin/Referer 必须与真实连接的 Host 一致：设备端的控制接口会校验同源，
            // 用主机名连接但 Origin 写 IP（或反之）会被判为跨站请求并返回 403。
            conn.setRequestProperty("Origin", target);
            conn.setRequestProperty("Referer", target + "/");
            if (requestBody != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(requestBody.length);
                conn.setRequestProperty("Content-Type", contentType);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(requestBody);
                    out.flush();
                }
            } else if ("POST".equals(method)) {
                // 与浏览器 fetch(path, {method:"POST"}) 等价：空请求体，Content-Length: 0
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(0);
                try (OutputStream ignored = conn.getOutputStream()) {
                    ignored.flush();
                }
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readAll(stream);

            JSONObject envelope = null;
            try {
                envelope = new JSONObject(body);
            } catch (JSONException ignored) {
                // 非 JSON（例如 nginx 的 405 错误页）按 HTTP 状态码处理
            }

            boolean ok = envelope != null ? envelope.optBoolean("ok", code / 100 == 2) : code / 100 == 2;
            if (code / 100 != 2 || !ok) {
                String message = envelope != null ? envelope.optString("error", "") : "";
                if (message.isEmpty()) {
                    message = "HTTP " + code + (body.isEmpty() ? "" : " · " + snippet(body));
                }
                throw new ApiException(code, message);
            }
            JSONObject data = envelope != null ? envelope.optJSONObject("data") : null;
            return data != null ? data : new JSONObject();
        } catch (ApiException e) {
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            invalidateResolution();
            throw new ApiException(0, "连接超时，请确认手机与设备在同一局域网");
        } catch (java.net.ConnectException e) {
            invalidateResolution();
            throw new ApiException(0, "无法连接后台，请检查地址与端口");
        } catch (java.net.UnknownHostException e) {
            throw new ApiException(0, "地址无法解析：" + baseUrl);
        } catch (IOException e) {
            throw new ApiException(0, "网络异常：" + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ------------------------------------------------------------ 授权（P1-5）

    /** GET /api/license：回读授权状态（valid / plan / issued_at / message）。 */
    public JSONObject license() throws ApiException {
        return request("GET", "/api/license");
    }

    /** GET /api/models/device-code：设备码，响应形如 {"code":"..."}。 */
    public String deviceCode() throws ApiException {
        JSONObject data = request("GET", "/api/models/device-code");
        String code = data == null ? "" : data.optString("code", "").trim();
        if (code.isEmpty() && data != null) {
            // 兜底：直接把整个 data 当字符串返回的情况
            code = data.optString("device_code", "").trim();
        }
        return code;
    }

    /** POST /api/license/activate：提交激活码（服务端大小写不敏感，这里只去空格）。 */
    public JSONObject activateLicense(String licenseKey) throws ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("license_key", licenseKey == null ? "" : licenseKey.trim());
        } catch (JSONException e) {
            throw new ApiException(0, "无法构造激活请求");
        }
        return request("POST", "/api/license/activate",
                body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/json");
    }

    /**
     * 打开低帧预览 MJPEG 流（GET /api/preview.mjpg，state.preview_path）。
     * 不走 JSON 解析路径：这是长连接，读超时只用于判定「停流」，
     * 连接、输入流的关闭与 disconnect 由调用方负责（MjpegView）。
     */
    public HttpURLConnection openPreviewStream() throws ApiException {
        HttpURLConnection conn = null;
        try {
            String target = endpoint();
            conn = (HttpURLConnection) new URL(target + "/api/preview.mjpg").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            // MJPEG 持续有数据不会触发；彻底停流 15s 判定失败，交给上层 3s 退避重连
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "multipart/x-mixed-replace, image/jpeg, */*");
            conn.setRequestProperty("User-Agent", userAgent);
            // 与 JSON 接口同源规则一致：Origin/Referer 必须等于真实连接地址
            conn.setRequestProperty("Origin", target);
            conn.setRequestProperty("Referer", target + "/");
            int code = conn.getResponseCode();
            if (code / 100 != 2) {
                throw new ApiException(code, "预览流打开失败：HTTP " + code);
            }
            return conn;
        } catch (ApiException e) {
            if (conn != null) {
                conn.disconnect();
            }
            throw e;
        } catch (Exception e) {
            if (conn != null) {
                conn.disconnect();
            }
            throw new ApiException(0, "预览流打开失败：" + e.getMessage());
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        }
    }

    private static String snippet(String body) {
        String text = body.replaceAll("\\s+", " ").trim();
        return text.length() > 80 ? text.substring(0, 80) + "…" : text;
    }

    /** 接口调用失败：携带 HTTP 状态码与服务端错误文案。 */
    public static final class ApiException extends Exception {
        private final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }
}
