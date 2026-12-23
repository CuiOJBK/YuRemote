package com.yu.remote;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 魔搭仓库资产包下载（只读，与 ModelScopeWriteClient 共用同一套鉴权与错误分类）：
 *   GET /models/{repoId}/resolve/master/{path}
 * - 令牌只发给 modelscope.cn / modelscope.com 及其子域；302 到其它 CDN 域名时不携带，且拒绝降级为 http；
 * - 手动跟随最多 5 次重定向；
 * - 流式写入调用方提供的输出流，边写边算 SHA-256，完成后校验大小与 SHA-256；
 * - 取消 / 超时 / 断网按分类抛 WriteException；调用方负责清理半成品文件。
 */
final class BundleDownloadClient {

    /** 文件校验失败（大小不一致或 SHA-256 不匹配）。 */
    static final String KIND_VERIFY = "VERIFY";

    interface Progress {
        void onProgress(long done, long total);
    }

    interface Cancel {
        boolean isCancelled();
    }

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 60000;
    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT = "YuRemote/3.0 (Android; BundleDownload)";

    private BundleDownloadClient() {
    }

    /**
     * 下载单个仓库文件到 out。成功返回；失败 / 取消抛 WriteException（kind 见 ModelScopeWriteClient 常量）。
     * out 由调用方打开与关闭（本方法在完成时 flush）。
     */
    static void download(String repoId, String token, String repoPath, long expectedSize,
                         String expectedSha, OutputStream out, Progress progress, Cancel cancel)
            throws ModelScopeWriteClient.WriteException {
        String url = BundleDownloadRules.downloadUrl(repoId, repoPath);
        if (!BundleDownloadRules.isHttpsUrl(url)) {
            throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER, "下载地址不合法");
        }
        int hops = 0;
        while (true) {
            checkCancelled(cancel);
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setUseCaches(false);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept", "*/*");
                if (token != null && !token.isEmpty()
                        && BundleDownloadRules.shouldSendAuth(conn.getURL().getHost())) {
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                    conn.setRequestProperty("Cookie", "m_session_id=" + token);
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER,
                                "仓库返回了无效的跳转地址");
                    }
                    hops++;
                    if (hops > MAX_REDIRECTS) {
                        throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER,
                                "下载跳转次数过多，已中止");
                    }
                    String next = BundleDownloadRules.resolveRedirect(url, location);
                    if (!BundleDownloadRules.isHttpsUrl(next)) {
                        throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER,
                                "下载地址被重定向到非 HTTPS 地址，已中止");
                    }
                    url = next;
                    continue;
                }
                if (code == 401) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_TOKEN_INVALID,
                            "访问令牌无效或已过期，请重新填写");
                }
                if (code == 403) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_NO_PERMISSION,
                            "当前令牌无权限下载该资产包");
                }
                if (code == 404) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_REPO_NOT_FOUND,
                            "仓库或资产包不存在，或当前令牌无权访问");
                }
                if (code == 429) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_RATE_LIMIT,
                            "请求过于频繁，请稍后再试");
                }
                if (code / 100 == 5) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_SERVER,
                            "模型仓库服务暂时不可用（HTTP " + code + "），请稍后再试");
                }
                if (code / 100 != 2) {
                    throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER,
                            "下载失败（HTTP " + code + "）");
                }
                streamTo(conn, expectedSize, expectedSha, out, progress, cancel);
                return;
            } catch (ModelScopeWriteClient.WriteException e) {
                throw e;
            } catch (SocketTimeoutException e) {
                if (cancel != null && cancel.isCancelled()) {
                    throw cancelled();
                }
                throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_NETWORK,
                        "下载超时，请检查网络后重试");
            } catch (IOException e) {
                if (cancel != null && cancel.isCancelled()) {
                    throw cancelled();
                }
                throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_NETWORK,
                        "下载中断：网络异常，请检查网络后重试");
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    private static void streamTo(HttpURLConnection conn, long expectedSize, String expectedSha,
                                 OutputStream out, Progress progress, Cancel cancel)
            throws IOException, ModelScopeWriteClient.WriteException {
        long total = conn.getContentLengthLong();
        if (total <= 0) {
            total = expectedSize;
        }
        MessageDigest md = newSha256();
        long done = 0L;
        long lastReport = 0L;
        try (InputStream in = conn.getInputStream()) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancel != null && cancel.isCancelled()) {
                    throw cancelled();
                }
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (progress != null && (now - lastReport >= 120 || (total > 0 && done >= total))) {
                    lastReport = now;
                    progress.onProgress(done, total);
                }
            }
            out.flush();
        }
        if (expectedSize > 0 && done != expectedSize) {
            throw new ModelScopeWriteClient.WriteException(KIND_VERIFY,
                    "文件大小不一致（应为 " + expectedSize + " 字节，实际 " + done + " 字节），下载不完整");
        }
        if (expectedSha != null && !expectedSha.isEmpty()) {
            String got = hex(md.digest());
            if (!got.equalsIgnoreCase(expectedSha)) {
                throw new ModelScopeWriteClient.WriteException(KIND_VERIFY,
                        "文件校验失败（SHA-256 不一致）");
            }
        }
        if (progress != null) {
            progress.onProgress(done, total > 0 ? total : done);
        }
    }

    private static MessageDigest newSha256() throws ModelScopeWriteClient.WriteException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_OTHER, "SHA-256 不可用");
        }
    }

    private static ModelScopeWriteClient.WriteException cancelled() {
        return new ModelScopeWriteClient.WriteException(ModelScopeWriteClient.KIND_CANCELLED, "已取消下载");
    }

    private static void checkCancelled(Cancel cancel) throws ModelScopeWriteClient.WriteException {
        if (cancel != null && cancel.isCancelled()) {
            throw cancelled();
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
}
