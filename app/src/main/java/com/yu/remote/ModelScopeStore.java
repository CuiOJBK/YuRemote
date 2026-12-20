package com.yu.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 魔搭 ModelScope 公开模型仓库客户端（模型商店数据源）。
 *
 * 只使用公开接口，不携带登录态：
 *   - 文件列表：GET /api/v1/models/{repoId}/repo/files?Revision=master&Recursive=true
 *   - 文件下载：GET /models/{repoId}/resolve/master/{path}（支持 Range / 302 到 CDN）
 */
final class ModelScopeStore {

    /** 商店仓库：CuiOJBK 之外由用户账号创建；分类目录见仓库内文件夹。 */
    static final String REPO_ID = "C995411602/yu_models_yolo_onnx";
    static final String REVISION = "master";

    private static final String API_BASE = "https://modelscope.cn";
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final String UA = "YuRemote/2.1 (Android; ModelStore)";

    interface Progress {
        void onProgress(long done, long total);
    }

    interface CancelSignal {
        boolean isCancelled();
    }

    private ModelScopeStore() {
    }

    /** 读取仓库全部文件元数据（Data.Files[]，含 Path / Size / Sha256 / Type）。 */
    static JSONArray fetchFiles() throws IOException {
        String url = API_BASE + "/api/v1/models/" + encodePath(REPO_ID)
                + "/repo/files?Revision=" + encodeSegment(REVISION) + "&Recursive=true";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json, */*");
            int code = conn.getResponseCode();
            InputStream in = code / 100 == 2 ? conn.getInputStream() : conn.getErrorStream();
            String body = readAll(in);
            if (code / 100 != 2) {
                throw new IOException("HTTP " + code);
            }
            JSONObject root;
            try {
                root = new JSONObject(body);
            } catch (Exception e) {
                throw new IOException("响应不是 JSON");
            }
            if (root.optInt("Code", 200) != 200) {
                String message = root.optString("Message", "读取失败");
                throw new IOException(message);
            }
            JSONObject data = root.optJSONObject("Data");
            JSONArray files = data == null ? null : data.optJSONArray("Files");
            return files == null ? new JSONArray() : files;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * 仓库路径 → 本地缓存文件名：只取最后一段文件名，不拼接任何父目录 / 路径。
     * 导入上传（multipart 的 filename）使用的是本地文件名，设备端因此以纯模型文件名作为显示名。
     */
    static String localFileName(String repoPath) {
        if (repoPath == null) {
            return "";
        }
        int slash = repoPath.lastIndexOf('/');
        return slash >= 0 ? repoPath.substring(slash + 1) : repoPath;
    }

    /**
     * 仓库路径 → 本地缓存文件：用路径哈希建子目录（不同分类下的同名模型不冲突），
     * 文件名保持仓库里的原始模型文件名（仅 basename）。
     */
    static File localFileFor(File cacheStoreDir, String repoPath) {
        File dir = new File(cacheStoreDir, String.format(Locale.US, "%08x", repoPath.hashCode()));
        return new File(dir, localFileName(repoPath));
    }

    /**
     * 清理本地下载目录：删除上次异常退出遗留的未删除已下载文件 / .part 半成品 / 历史遗留命名文件。
     * 调用时机：每次打开 APP 与每次进入模型商店时；目录不存在直接忽略。
     */
    static void cleanupLocalFiles(File cacheStoreDir) {
        deleteTree(cacheStoreDir);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    /** 拼接公开下载直链；仓库内路径逐段 URL 编码（中文、空格、括号）。 */
    static String resolveUrl(String path) {
        return API_BASE + "/models/" + encodePath(REPO_ID) + "/resolve/"
                + encodeSegment(REVISION) + "/" + encodePath(path);
    }

    /**
     * 流式下载到 target：先写 .part，校验大小与 SHA-256 通过后再改名；
     * 失败/取消时清理 .part，不留半成品。
     */
    static void download(String url, File target, long expectedSize, String expectedSha,
                         Progress progress, CancelSignal cancel) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建下载目录");
        }
        File part = new File(parent, target.getName() + ".part");
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 不可用");
        }
        HttpURLConnection conn = null;
        long done = 0L;
        long lastReport = 0L;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code / 100 != 2) {
                throw new IOException("HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = expectedSize;
            }
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel != null && cancel.isCancelled()) {
                        throw new IOException("已取消下载");
                    }
                    out.write(buf, 0, n);
                    sha256.update(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastReport >= 120 || (total > 0 && done >= total))) {
                        lastReport = now;
                        progress.onProgress(done, total);
                    }
                }
            }
        } catch (IOException e) {
            deleteQuietly(part);
            throw e;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        if (expectedSize > 0 && done != expectedSize) {
            deleteQuietly(part);
            throw new IOException("文件大小不一致");
        }
        if (expectedSha != null && !expectedSha.isEmpty()) {
            String got = hex(sha256.digest());
            if (!got.equalsIgnoreCase(expectedSha)) {
                deleteQuietly(part);
                throw new IOException("文件校验失败（SHA-256 不一致）");
            }
        }
        if (target.exists()) {
            deleteQuietly(target);
        }
        if (!part.renameTo(target)) {
            deleteQuietly(part);
            throw new IOException("保存下载文件失败");
        }
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) {
                file.delete();
            }
        } catch (Exception ignored) {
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

    private static String encodePath(String path) {
        String[] segments = path.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(encodeSegment(segments[i]));
        }
        return sb.toString();
    }

    private static String encodeSegment(String segment) {
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return segment;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** 读文件字节（供流式上传用，业务代码一般不直接调用）。 */
    static InputStream openFile(File file) throws IOException {
        return new FileInputStream(file);
    }
}
