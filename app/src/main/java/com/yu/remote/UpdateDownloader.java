package com.yu.remote;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.List;

/**
 * 更新包下载器（纯 Java，不依赖 Android，可在 JVM 用本地 HttpServer 回归测试）：
 * - 逐源尝试（UpdateRules 主机白名单，HTTPS，重定向逐跳校验）；
 * - 断点续传：残留 .part + Range（206 校验 Content-Range 起点；服务端忽略 Range 返回 200 时从 0 重下）；
 * - 边下边写盘，完成后校验 size + SHA-256，再原子改名为正式文件；校验失败删除 .part 并换源；
 * - 取消/网络中断保留 .part，下次续传；已存在且校验通过的成品直接复用。
 */
final class UpdateDownloader {

    interface ProgressListener {
        void onProgress(long downloaded, long total);
    }

    interface CancelFlag {
        boolean isCancelled();
    }

    /** 下载地址准入（生产用 STRICT_GATE；测试可注入本地 HTTP）。 */
    interface UrlGate {
        boolean isAllowed(String url);
    }

    static final class CancelledException extends Exception {
        CancelledException() {
            super("已取消");
        }
    }

    private static final class DigestMismatchException extends IOException {
        DigestMismatchException(String message) {
            super(message);
        }
    }

    static final UrlGate STRICT_GATE = new UrlGate() {
        @Override
        public boolean isAllowed(String url) {
            return UpdateRules.isAllowedApkUrl(url);
        }
    };

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_REDIRECTS = 5;
    private static final int BUF_SIZE = 64 * 1024;
    private static final long PROGRESS_INTERVAL_MS = 200L;

    private UpdateDownloader() {
    }

    /** 生产入口：只允许 UpdateRules.APK_HOSTS 的 HTTPS 地址。 */
    static File download(File destDir, UpdateRules.Manifest m, ProgressListener listener, CancelFlag cancel)
            throws IOException, CancelledException {
        return download(destDir, m, listener, cancel, STRICT_GATE);
    }

    static File download(File destDir, UpdateRules.Manifest m, ProgressListener listener, CancelFlag cancel, UrlGate gate)
            throws IOException, CancelledException {
        if (m == null) {
            throw new IOException("缺少版本清单");
        }
        if (destDir == null) {
            throw new IOException("下载目录不可用");
        }
        if (!destDir.isDirectory() && !destDir.mkdirs() && !destDir.isDirectory()) {
            throw new IOException("无法创建下载目录");
        }
        File target = new File(destDir, UpdateRules.safeApkFileName(m.apkName));
        File part = new File(destDir, target.getName() + ".part");

        // 已存在且完整（大小 + SHA-256 都对）→ 直接复用，免重新下载
        if (target.isFile() && target.length() == m.apkSize
                && UpdateRules.digestEquals(m.apkSha256, sha256Hex(target))) {
            if (listener != null) {
                listener.onProgress(m.apkSize, m.apkSize);
            }
            return target;
        }
        if (target.exists()) {
            target.delete();
        }

        StringBuilder errs = new StringBuilder();
        List<String> urls = m.apkUrls;
        for (int i = 0; i < urls.size(); i++) {
            if (cancel != null && cancel.isCancelled()) {
                throw new CancelledException();
            }
            String url = urls.get(i);
            if (gate == null || !gate.isAllowed(url)) {
                appendErr(errs, url, "下载地址不在白名单");
                continue;
            }
            try {
                return fetchFromUrl(url, target, part, m, listener, cancel, gate);
            } catch (CancelledException ce) {
                throw ce;
            } catch (DigestMismatchException de) {
                // 该源内容不对：丢弃分片，换下一个源从 0 重下
                if (part.exists()) {
                    part.delete();
                }
                appendErr(errs, url, de.getMessage());
            } catch (IOException e) {
                appendErr(errs, url, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
        throw new IOException(errs.length() == 0 ? "没有可用的下载地址" : errs.toString());
    }

    private static File fetchFromUrl(String url, File target, File part, UpdateRules.Manifest m,
                                     ProgressListener listener, CancelFlag cancel, UrlGate gate)
            throws IOException, CancelledException {
        long offset = part.isFile() ? part.length() : 0L;
        if (offset > m.apkSize) {
            part.delete();
            offset = 0L;
        }
        String cur = url;
        int redirects = 0;
        while (true) {
            HttpURLConnection conn = null;
            try {
                if (!gate.isAllowed(cur)) {
                    throw new IOException("下载地址不在白名单（主机 " + UpdateRules.hostOf(cur) + "）");
                }
                conn = (HttpURLConnection) new java.net.URL(cur).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                // 不让底层自动 gzip/解压，Range 偏移才与磁盘字节一致
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("User-Agent", "YuRemote-updater");
                if (offset > 0) {
                    conn.setRequestProperty("Range", UpdateRules.rangeHeader(offset));
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        throw new IOException("HTTP " + code + " 缺少 Location");
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        throw new IOException("重定向次数过多");
                    }
                    cur = UpdateRules.resolveUrl(cur, loc);
                    continue;
                }
                boolean append;
                if (code == 206) {
                    long start = UpdateRules.contentRangeStart(conn.getHeaderField("Content-Range"));
                    if (offset <= 0 || start != offset) {
                        throw new IOException("服务器续传范围不匹配（期望从 " + offset + " 起，返回 "
                                + conn.getHeaderField("Content-Range") + "）");
                    }
                    append = true;
                } else if (code == 200) {
                    // 服务端忽略 Range：丢弃残留分片，从 0 完整重下
                    append = false;
                    offset = 0L;
                } else if (code == 416) {
                    part.delete();
                    throw new IOException("续传范围被拒绝（HTTP 416），已丢弃残留分片");
                } else {
                    throw new IOException("HTTP " + code);
                }

                InputStream in = conn.getInputStream();
                long downloaded = offset;
                long lastNotify = 0L;
                FileOutputStream out = new FileOutputStream(part, append);
                try {
                    byte[] buf = new byte[BUF_SIZE];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancel != null && cancel.isCancelled()) {
                            throw new CancelledException();
                        }
                        out.write(buf, 0, n);
                        downloaded += n;
                        if (downloaded > m.apkSize) {
                            throw new IOException("下载数据超过清单大小，已中止");
                        }
                        long now = System.currentTimeMillis();
                        if (listener != null && now - lastNotify >= PROGRESS_INTERVAL_MS) {
                            lastNotify = now;
                            listener.onProgress(downloaded, m.apkSize);
                        }
                    }
                    out.flush();
                    try {
                        out.getFD().sync();
                    } catch (IOException ignored) {
                    }
                } finally {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
                if (listener != null) {
                    listener.onProgress(downloaded, m.apkSize);
                }
                if (downloaded != m.apkSize) {
                    throw new IOException("下载大小不符（" + downloaded + " / " + m.apkSize + "）");
                }
                String sha = sha256Hex(part);
                if (!UpdateRules.digestEquals(m.apkSha256, sha)) {
                    throw new DigestMismatchException("SHA-256 校验失败（实际 " + sha + "），已丢弃该源下载内容");
                }
                if (target.exists()) {
                    target.delete();
                }
                if (!part.renameTo(target)) {
                    copyFile(part, target);
                    part.delete();
                }
                return target;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    private static void appendErr(StringBuilder sb, String url, String reason) {
        if (sb.length() > 0) {
            sb.append("\n");
        }
        String host = UpdateRules.hostOf(url);
        sb.append(host.isEmpty() ? url : host).append("：").append(reason == null ? "未知错误" : reason);
    }

    /** 文件 SHA-256（小写 hex）。 */
    static String sha256Hex(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[BUF_SIZE];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return toHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("设备缺少 SHA-256 实现");
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            sb.append(Character.forDigit((v >> 4) & 0xF, 16));
            sb.append(Character.forDigit(v & 0xF, 16));
        }
        return sb.toString();
    }

    private static void copyFile(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        try {
            FileOutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[BUF_SIZE];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
                try {
                    out.getFD().sync();
                } catch (IOException ignored) {
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }
}
