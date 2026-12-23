package com.yu.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 魔搭 ModelScope 写链路（方案 A，M3/M7）：仅用 HttpURLConnection + org.json，无第三方库。
 *
 * 与官方 modelscope_hub SDK 的实测协议（Q1 自测 2026-12-23）保持一致：
 *   - 鉴权：Authorization: Bearer &lt;token&gt; + Cookie m_session_id=&lt;token&gt;（仅发往 modelscope.cn 及其 LFS 域名）
 *   - 令牌校验：GET /api/v1/users/info
 *   - 仓库可见性：GET /api/v1/models/{owner}/{repo} → Data.Visibility（1=私有 3=内部 5=公开）
 *   - 创建仓库：POST /api/v1/models {Path, Name, Visibility:1, License:"Apache-2.0"}
 *   - 文件列表：GET /api/v1/models/{owner}/{repo}/repo/files?Revision=master&Recursive=true
 *   - LFS 上传：POST /api/v1/repos/models/{owner}/{repo}/info/lfs/objects/batch → PUT 预签名地址（lfs.modelscope.cn）
 *   - 提交：POST /api/v1/repos/models/{owner}/{repo}/commit/master {commit_message, actions:[...]}
 *   - 取消/失败清理：commit delete 动作删除已提交文件（直接 DELETE 接口不支持令牌删除）
 *
 * 安全：token 只放请求头/ Cookie，不写入日志、异常文案或界面文案。
 */
final class ModelScopeWriteClient {

    static final String ENDPOINT = "https://modelscope.cn";
    /** 私有仓库可见性（Visibility 枚举：PRIVATE=1、INTERNAL=3、PUBLIC=5）。 */
    static final int VISIBILITY_PRIVATE = 1;

    // 错误类型（对应文档 8.5 的三类提示与 8.10 限流等）
    static final String KIND_TOKEN_INVALID = "TOKEN_INVALID";
    static final String KIND_NO_PERMISSION = "NO_PERMISSION";
    static final String KIND_REPO_NOT_FOUND = "REPO_NOT_FOUND";
    static final String KIND_PUBLIC_REPO = "PUBLIC_REPO";
    static final String KIND_NAME_EXISTS = "NAME_EXISTS";
    static final String KIND_RATE_LIMIT = "RATE_LIMIT";
    static final String KIND_SERVER = "SERVER";
    static final String KIND_NETWORK = "NETWORK";
    static final String KIND_CANCELLED = "CANCELLED";
    static final String KIND_OTHER = "OTHER";

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int UPLOAD_READ_TIMEOUT_MS = 120000;
    private static final String USER_AGENT = "YuRemote/3.0 (Android; BundleUpload)";

    interface Progress {
        void onProgress(long done, long total);
    }

    interface Cancel {
        boolean isCancelled();
    }

    /** 可重复打开的上传源（Android 侧由 ContentResolver 实现；测试可用本地文件实现）。 */
    interface FileSource {
        InputStream open() throws IOException;
    }

    /** 写链路异常：kind 用于分类提示，message 已脱敏（绝不包含 token）。 */
    static final class WriteException extends Exception {
        final String kind;

        WriteException(String kind, String message) {
            super(message);
            this.kind = kind;
        }
    }

    private ModelScopeWriteClient() {
    }

    // ------------------------------------------------------------ 令牌 / 仓库

    /** 校验访问令牌：GET /api/v1/users/info。令牌无效 → KIND_TOKEN_INVALID。 */
    static void validateToken(String token) throws WriteException {
        Resp r = request("GET", "/api/v1/users/info", token, null, READ_TIMEOUT_MS);
        if (r.ok()) {
            return;
        }
        throw mapError(r, token, "访问令牌无效或已过期");
    }

    /** 读取仓库可见性（Visibility）；失败按 8.5 分类抛出。 */
    static int getRepoVisibility(String repoId, String token) throws WriteException {
        Resp r = request("GET", "/api/v1/models/" + repoId, token, null, READ_TIMEOUT_MS);
        if (r.ok()) {
            JSONObject data = r.json == null ? null : r.json.optJSONObject("Data");
            int vis = data == null ? -1 : data.optInt("Visibility", -1);
            if (vis < 0) {
                throw new WriteException(KIND_OTHER, "无法读取仓库信息（缺少可见性字段）");
            }
            return vis;
        }
        long code = r.bizCode();
        if (r.http == 404 && code == 10010205001L) {
            throw new WriteException(KIND_REPO_NOT_FOUND, "仓库不存在，请检查仓库 ID 是否填写正确");
        }
        if (r.http == 404 && code == 10010200001L) {
            // 私有仓库对无效令牌与无权访问都返回该码：先校验令牌，再给出分类提示
            validateToken(token);
            throw new WriteException(KIND_REPO_NOT_FOUND,
                    "仓库不存在，或当前令牌无权访问该仓库（仓库需为本人账号下的私有仓库）");
        }
        throw mapError(r, token, "读取仓库信息失败");
    }

    /** 一键创建私有模型仓库：POST /api/v1/models。 */
    static void createRepo(String owner, String repoName, String token) throws WriteException {
        try {
            JSONObject body = new JSONObject();
            body.put("Path", owner);
            body.put("Name", repoName);
            body.put("Visibility", VISIBILITY_PRIVATE);
            body.put("License", "Apache-2.0");
            Resp r = request("POST", "/api/v1/models", token, body, READ_TIMEOUT_MS);
            if (r.ok()) {
                return;
            }
            if (r.http == 400 && r.bizCode() == 10010202004L) {
                throw new WriteException(KIND_NAME_EXISTS, "该仓库名已被使用，请更换名称");
            }
            throw mapError(r, token, "创建仓库失败");
        } catch (org.json.JSONException e) {
            throw new WriteException(KIND_OTHER, "构造创建仓库请求失败");
        }
    }

    /** 仓库全部文件路径（用于同名检查）。 */
    static List<String> listRepoPaths(String repoId, String token) throws WriteException {
        Resp r = request("GET", "/api/v1/models/" + repoId
                + "/repo/files?Revision=master&Recursive=true", token, null, READ_TIMEOUT_MS);
        if (!r.ok()) {
            throw mapError(r, token, "读取仓库文件列表失败");
        }
        List<String> paths = new ArrayList<String>();
        JSONObject data = r.json == null ? null : r.json.optJSONObject("Data");
        JSONArray files = data == null ? null : data.optJSONArray("Files");
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                JSONObject f = files.optJSONObject(i);
                if (f != null) {
                    String p = f.optString("Path", "");
                    if (!p.isEmpty()) {
                        paths.add(p);
                    }
                }
            }
        }
        return paths;
    }

    /** 仓库内资产包条目（资产包下载用）：路径、大小与服务端给出的 SHA-256。 */
    static final class AssetFile {
        final String path;
        final long size;
        final String sha256;

        AssetFile(String path, long size, String sha256) {
            this.path = path == null ? "" : path;
            this.size = size;
            this.sha256 = sha256 == null ? "" : sha256;
        }

        String fileName() {
            return BundleDownloadRules.baseName(path);
        }
    }

    /**
     * 列出仓库中全部可下载的 .assets 资产包（与上传同一套鉴权 / 错误分类），按路径排序。
     * 目录（Type=tree）与非 .assets 文件被忽略。
     */
    static List<AssetFile> listAssetFiles(String repoId, String token) throws WriteException {
        Resp r = request("GET", "/api/v1/models/" + repoId
                + "/repo/files?Revision=master&Recursive=true", token, null, READ_TIMEOUT_MS);
        if (!r.ok()) {
            throw mapError(r, token, "读取仓库文件列表失败");
        }
        List<AssetFile> out = new ArrayList<AssetFile>();
        JSONObject data = r.json == null ? null : r.json.optJSONObject("Data");
        JSONArray files = data == null ? null : data.optJSONArray("Files");
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                JSONObject f = files.optJSONObject(i);
                if (f == null) {
                    continue;
                }
                if ("tree".equalsIgnoreCase(f.optString("Type", ""))) {
                    continue;
                }
                String path = f.optString("Path", "");
                if (!BundleDownloadRules.isAssetFile(path)) {
                    continue;
                }
                out.add(new AssetFile(path, f.optLong("Size", 0L), f.optString("Sha256", "")));
            }
        }
        Collections.sort(out, new Comparator<AssetFile>() {
            @Override
            public int compare(AssetFile a, AssetFile b) {
                return a.path.compareTo(b.path);
            }
        });
        return out;
    }

    // ------------------------------------------------------------ 上传

    /**
     * 上传 .assets 文件到 &lt;设备码&gt;/&lt;原文件名&gt;（字节不变）：
     * 文件 > 64 KiB 走 LFS（batch → PUT → commit lfs action）；否则 inline base64 commit。
     * 成功后返回 null；失败/取消抛 WriteException。
     */
    static void uploadFile(String repoId, String token, String targetPath, String fileName,
                           String deviceCode, long size, String sha256, FileSource source,
                           Progress progress, Cancel cancel) throws WriteException {
        if (!BundleUploadRules.isValidTargetPath(targetPath)) {
            throw new WriteException(KIND_OTHER, "目标路径不合法：" + targetPath);
        }
        checkCancelled(cancel);
        try {
            if (BundleUploadRules.useLfs(size)) {
                String href = lfsUploadUrl(repoId, token, sha256, size);
                if (href != null && !href.isEmpty()) {
                    putBlob(href, token, source, size, progress, cancel);
                }
                checkCancelled(cancel);
                JSONObject op = new JSONObject();
                op.put("action", "create");
                op.put("path", targetPath);
                op.put("type", "lfs");
                op.put("size", size);
                op.put("sha256", sha256);
                op.put("content", "");
                op.put("encoding", "");
                commit(repoId, token, BundleUploadRules.commitMessage(fileName, deviceCode),
                        new JSONArray().put(op));
            } else {
                byte[] bytes = readAllBytes(source);
                JSONObject op = new JSONObject();
                op.put("action", "create");
                op.put("path", targetPath);
                op.put("type", "normal");
                op.put("size", bytes.length);
                op.put("sha256", "");
                op.put("content", base64Encode(bytes));
                op.put("encoding", "base64");
                commit(repoId, token, BundleUploadRules.commitMessage(fileName, deviceCode),
                        new JSONArray().put(op));
                if (progress != null) {
                    progress.onProgress(size, size);
                }
            }
        } catch (org.json.JSONException e) {
            throw new WriteException(KIND_OTHER, "构造上传请求失败");
        }
        // 提交后用户才点取消：清理刚提交的文件，保证服务端不残留（8.11）
        if (cancel != null && cancel.isCancelled()) {
            try {
                deleteFile(repoId, token, targetPath, fileName, deviceCode);
            } catch (WriteException ignored) {
                // 清理失败仍按已取消返回，由用户重试/手动处理
            }
            throw new WriteException(KIND_CANCELLED, "已取消上传");
        }
    }

    /** LFS batch：返回预签名上传地址；对象已存在时返回 null。 */
    private static String lfsUploadUrl(String repoId, String token, String sha256, long size)
            throws WriteException {
        try {
            JSONObject obj = new JSONObject();
            obj.put("oid", sha256);
            obj.put("size", size);
            JSONObject body = new JSONObject();
            body.put("operation", "upload");
            body.put("objects", new JSONArray().put(obj));
            Resp r = request("POST", "/api/v1/repos/models/" + repoId + "/info/lfs/objects/batch",
                    token, body, READ_TIMEOUT_MS);
            if (!r.ok()) {
                throw mapError(r, token, "LFS 上传预校验失败");
            }
            JSONObject data = r.json.optJSONObject("Data");
            JSONArray objects = data == null ? null : data.optJSONArray("objects");
            if (objects == null) {
                return null;
            }
            for (int i = 0; i < objects.length(); i++) {
                JSONObject o = objects.optJSONObject(i);
                if (o == null || !sha256.equals(o.optString("oid", ""))) {
                    continue;
                }
                JSONObject actions = o.optJSONObject("actions");
                JSONObject upload = actions == null ? null : actions.optJSONObject("upload");
                if (upload == null) {
                    return null; // 已存在（reused）
                }
                return upload.optString("href", "");
            }
            return null;
        } catch (org.json.JSONException e) {
            throw new WriteException(KIND_OTHER, "构造 LFS 请求失败");
        }
    }

    private static void putBlob(String href, String token, FileSource source, long size,
                                Progress progress, Cancel cancel) throws WriteException {
        if (!href.startsWith("https://")) {
            throw new WriteException(KIND_OTHER, "LFS 上传地址不是 HTTPS，已中止");
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(href).openConnection();
            conn.setRequestMethod("PUT");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(UPLOAD_READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setFixedLengthStreamingMode(size);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("X-Request-ID", UUID.randomUUID().toString().replace("-", ""));
            // 与官方 SDK 一致：LFS 域名需要 Bearer + m_session_id Cookie
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Cookie", "m_session_id=" + token);

            long done = 0L;
            long lastReport = 0L;
            try (InputStream in = source.open(); OutputStream out = conn.getOutputStream()) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel != null && cancel.isCancelled()) {
                        throw new WriteException(KIND_CANCELLED, "已取消上传");
                    }
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastReport >= 120 || done >= size)) {
                        lastReport = now;
                        progress.onProgress(done, size);
                    }
                }
                out.flush();
            }

            int code = conn.getResponseCode();
            String respBody = readBody(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code / 100 != 2) {
                long biz = 0L;
                try {
                    biz = new JSONObject(respBody).optLong("Code", 0L);
                } catch (Exception ignored) {
                }
                if (code == 401 || biz == 10010101003L) {
                    throw new WriteException(KIND_TOKEN_INVALID, "访问令牌无效或已过期，请重新填写");
                }
                if (code == 403) {
                    throw new WriteException(KIND_NO_PERMISSION, "当前令牌无写入权限");
                }
                if (code == 429) {
                    throw new WriteException(KIND_RATE_LIMIT, "请求过于频繁，请稍后再试");
                }
                if (code / 100 == 5) {
                    throw new WriteException(KIND_SERVER, "模型仓库服务暂时不可用（HTTP " + code + "），请稍后再试");
                }
                throw new WriteException(KIND_OTHER, "上传数据失败（HTTP " + code + "）");
            }
        } catch (WriteException e) {
            throw e;
        } catch (SocketTimeoutException e) {
            if (cancel != null && cancel.isCancelled()) {
                throw new WriteException(KIND_CANCELLED, "已取消上传");
            }
            throw new WriteException(KIND_NETWORK, "上传超时，请检查网络后重试");
        } catch (IOException e) {
            if (cancel != null && cancel.isCancelled()) {
                throw new WriteException(KIND_CANCELLED, "已取消上传");
            }
            throw new WriteException(KIND_NETWORK, "上传中断：网络异常，请检查网络后重试");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 提交（create / delete 动作）：POST /api/v1/repos/models/{repo_id}/commit/master。 */
    private static void commit(String repoId, String token, String message, JSONArray actions)
            throws WriteException {
        try {
            JSONObject body = new JSONObject();
            body.put("commit_message", message);
            body.put("actions", actions);
            Resp r = request("POST", "/api/v1/repos/models/" + repoId + "/commit/master",
                    token, body, READ_TIMEOUT_MS);
            if (r.ok()) {
                return;
            }
            long code = r.bizCode();
            if (r.http == 404 && code == 10030000001L) {
                throw new WriteException(KIND_NO_PERMISSION, "仓库不存在或当前令牌无写入权限");
            }
            if (r.http == 429 || code == 10030000001L) {
                throw new WriteException(KIND_RATE_LIMIT, "提交过于频繁或仓库正忙，请稍后再试");
            }
            throw mapError(r, token, "提交到仓库失败");
        } catch (org.json.JSONException e) {
            throw new WriteException(KIND_OTHER, "构造提交请求失败");
        }
    }

    /** 删除仓库内文件（取消/失败清理）：commit delete 动作。 */
    static void deleteFile(String repoId, String token, String targetPath, String fileName,
                           String deviceCode) throws WriteException {
        try {
            JSONObject op = new JSONObject();
            op.put("action", "delete");
            op.put("path", targetPath);
            op.put("type", "normal");
            op.put("size", 0);
            op.put("sha256", "");
            op.put("content", "");
            op.put("encoding", "");
            commit(repoId, token, "remove: " + fileName + " [" + deviceCode + "]",
                    new JSONArray().put(op));
        } catch (org.json.JSONException e) {
            throw new WriteException(KIND_OTHER, "构造清理请求失败");
        }
    }

    // ------------------------------------------------------------ HTTP 基础

    private static final class Resp {
        final int http;
        final String body;
        final JSONObject json;

        Resp(int http, String body, JSONObject json) {
            this.http = http;
            this.body = body == null ? "" : body;
            this.json = json;
        }

        boolean ok() {
            if (http / 100 != 2) {
                return false;
            }
            if (json == null) {
                return true;
            }
            if (json.has("Success")) {
                return json.optBoolean("Success", false);
            }
            return json.optInt("Code", 200) == 200;
        }

        long bizCode() {
            return json == null ? 0L : json.optLong("Code", 0L);
        }
    }

    private static Resp request(String method, String path, String token, JSONObject body,
                                int readTimeoutMs) throws WriteException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(ENDPOINT + path).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("X-Request-ID", UUID.randomUUID().toString().replace("-", ""));
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
                // 旧版 /api/v1 端点依赖 m_session_id Cookie（与官方 SDK 一致，两者都带）
                conn.setRequestProperty("Cookie", "m_session_id=" + token);
            }
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                    out.flush();
                }
            }
            int code = conn.getResponseCode();
            String text = readBody(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            JSONObject json = null;
            try {
                json = new JSONObject(text);
            } catch (Exception ignored) {
                // 非 JSON 响应按 HTTP 状态码处理
            }
            return new Resp(code, text, json);
        } catch (SocketTimeoutException e) {
            throw new WriteException(KIND_NETWORK, "请求超时，请检查网络后重试");
        } catch (IOException e) {
            throw new WriteException(KIND_NETWORK, "网络异常，请检查网络后重试");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** HTTP / 业务码 → 分类异常（8.5 令牌无效 / 无写入权限 / 仓库不存在，8.10 限流）。 */
    private static WriteException mapError(Resp r, String token, String fallback) {
        long code = r.bizCode();
        String msg = r.json == null ? "" : r.json.optString("Message", "");
        if (r.http == 401 || code == 10010101003L || code == 10010103009L) {
            return new WriteException(KIND_TOKEN_INVALID, "访问令牌无效或已过期，请重新填写");
        }
        if (r.http == 403) {
            return new WriteException(KIND_NO_PERMISSION, "当前令牌无权限执行该操作");
        }
        if (r.http == 429 || code == 10030000001L) {
            return new WriteException(KIND_RATE_LIMIT, "请求过于频繁，请稍后再试");
        }
        if (r.http / 100 == 5) {
            return new WriteException(KIND_SERVER, "模型仓库服务暂时不可用，请稍后再试");
        }
        if (r.http == 404) {
            return new WriteException(KIND_REPO_NOT_FOUND, "仓库不存在或当前令牌无权访问");
        }
        String safe = msg.isEmpty() ? fallback : msg;
        if (token != null && !token.isEmpty()) {
            safe = safe.replace(token, "***");
        }
        return new WriteException(KIND_OTHER, safe);
    }

    private static void checkCancelled(Cancel cancel) throws WriteException {
        if (cancel != null && cancel.isCancelled()) {
            throw new WriteException(KIND_CANCELLED, "已取消上传");
        }
    }

    private static String readBody(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    private static byte[] readAllBytes(FileSource source) throws WriteException {
        try (InputStream in = source.open()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new WriteException(KIND_NETWORK, "读取资产包文件失败");
        }
    }

    /** 手写 Base64（minSdk 21 不可用 java.util.Base64）。 */
    static String base64Encode(byte[] data) {
        final char[] TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < data.length ? (data[i++] & 0xFF) : -1;
            int b2 = i < data.length ? (data[i++] & 0xFF) : -1;
            sb.append(TABLE[b0 >> 2]);
            if (b1 < 0) {
                sb.append(TABLE[(b0 & 0x03) << 4]).append("==");
            } else {
                sb.append(TABLE[((b0 & 0x03) << 4) | (b1 >> 4)]);
                if (b2 < 0) {
                    sb.append(TABLE[(b1 & 0x0F) << 2]).append('=');
                } else {
                    sb.append(TABLE[((b1 & 0x0F) << 2) | (b2 >> 6)]);
                    sb.append(TABLE[b2 & 0x3F]);
                }
            }
        }
        return sb.toString();
    }
}
