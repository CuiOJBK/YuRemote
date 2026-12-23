package com.yu.remote;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 回归测试：UpdateDownloader 纯 Java 下载器（本地 HttpServer，不依赖 Android）——
 * 完整下载 + SHA-256 校验、成品复用、Range 断点续传、服务端忽略 Range 时重下、
 * 哈希不符换源/丢弃、非白名单/重定向越界拒绝、取消保留 .part、短读、残留分片清理。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac --add-modules jdk.httpserver -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/UpdateRules.java \
 *       app/src/main/java/com/yu/remote/UpdateDownloader.java \
 *       verify/src/com/yu/remote/UpdateDownloaderTest.java
 *   java --add-modules jdk.httpserver -cp "build/verify-out;verify/json.jar" com.yu.remote.UpdateDownloaderTest
 */
public class UpdateDownloaderTest {

    private static int passed;
    private static int failed;

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }

    private static final byte[] BODY = new byte[300 * 1024];
    private static final byte[] TAMPERED = new byte[BODY.length];

    static {
        new Random(42).nextBytes(BODY);
        System.arraycopy(BODY, 0, TAMPERED, 0, BODY.length);
        TAMPERED[12345] ^= 0xFF;
    }

    private static final AtomicInteger REQUESTS = new AtomicInteger();
    private static volatile String LAST_RANGE = "<none>";
    private static volatile String LAST_PATH = "";
    private static volatile boolean CANCEL_FLAG = false;

    private static String base;

    private static void writeAll(HttpExchange ex, byte[] src, int off, int len, boolean slow) throws IOException {
        ex.sendResponseHeaders(200, len);
        OutputStream os = ex.getResponseBody();
        try {
            int chunk = 16 * 1024;
            int pos = off;
            int end = off + len;
            while (pos < end) {
                int n = Math.min(chunk, end - pos);
                os.write(src, pos, n);
                os.flush();
                pos += n;
                if (slow) {
                    try {
                        Thread.sleep(30);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
            // 客户端取消/断开
        } finally {
            try {
                os.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void handleRange(HttpExchange ex, boolean honorRange) throws IOException {
        REQUESTS.incrementAndGet();
        String range = ex.getRequestHeaders().getFirst("Range");
        LAST_RANGE = range == null ? "<none>" : range;
        if (honorRange && range != null && range.startsWith("bytes=") && range.endsWith("-")) {
            long start = Long.parseLong(range.substring(6, range.length() - 1));
            if (start >= 0 && start < BODY.length) {
                int len = (int) (BODY.length - start);
                ex.getResponseHeaders().set("Content-Range",
                        "bytes " + start + "-" + (BODY.length - 1) + "/" + BODY.length);
                ex.sendResponseHeaders(206, len);
                OutputStream os = ex.getResponseBody();
                os.write(BODY, (int) start, len);
                os.close();
                return;
            }
        }
        if (honorRange) {
            // 未带 Range 或范围无效：返回 200 全量
            ex.sendResponseHeaders(200, BODY.length);
            OutputStream os = ex.getResponseBody();
            os.write(BODY);
            os.close();
        } else {
            // 忽略 Range：始终 200 全量
            ex.sendResponseHeaders(200, BODY.length);
            OutputStream os = ex.getResponseBody();
            os.write(BODY);
            os.close();
        }
    }

    private static UpdateRules.Manifest manifest(String apkName, String sha, long size, String... urls) {
        UpdateRules.Manifest m = new UpdateRules.Manifest();
        m.versionCode = 308;
        m.versionName = "3.0.8";
        m.apkName = apkName;
        m.apkSize = size;
        m.apkSha256 = sha;
        m.apkUrls = new ArrayList<String>(Arrays.asList(urls));
        return m;
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] readFile(File f) throws IOException {
        return Files.readAllBytes(f.toPath());
    }

    private static void writePart(File dir, String apkName, int bytes) throws IOException {
        File part = new File(dir, apkName + ".part");
        FileOutputStream out = new FileOutputStream(part);
        out.write(BODY, 0, bytes);
        out.close();
    }

    public static void main(String[] args) throws Exception {
        final String goodSha = sha256(BODY);
        final String badSha = sha256(TAMPERED);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/full", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                LAST_PATH = ex.getRequestURI().getPath();
                LAST_RANGE = ex.getRequestHeaders().getFirst("Range") == null
                        ? "<none>" : ex.getRequestHeaders().getFirst("Range");
                writeAll(ex, BODY, 0, BODY.length, false);
            }
        });
        server.createContext("/range", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                LAST_PATH = ex.getRequestURI().getPath();
                handleRange(ex, true);
            }
        });
        server.createContext("/norange", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                LAST_PATH = ex.getRequestURI().getPath();
                handleRange(ex, false);
            }
        });
        server.createContext("/badhash", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                LAST_PATH = ex.getRequestURI().getPath();
                ex.sendResponseHeaders(200, TAMPERED.length);
                OutputStream os = ex.getResponseBody();
                os.write(TAMPERED);
                os.close();
            }
        });
        server.createContext("/short", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                LAST_PATH = ex.getRequestURI().getPath();
                int len = BODY.length - 1000;
                ex.sendResponseHeaders(200, len);
                OutputStream os = ex.getResponseBody();
                os.write(BODY, 0, len);
                os.close();
            }
        });
        server.createContext("/slow", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                LAST_PATH = ex.getRequestURI().getPath();
                writeAll(ex, BODY, 0, BODY.length, true);
            }
        });
        server.createContext("/redir-ok", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                ex.getResponseHeaders().set("Location", "/full");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            }
        });
        server.createContext("/redir-bad", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                ex.getResponseHeaders().set("Location", "http://evil.example.com/update.apk");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            }
        });
        server.createContext("/404", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                REQUESTS.incrementAndGet();
                ex.sendResponseHeaders(404, -1);
                ex.close();
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();

        UpdateDownloader.UrlGate localGate = new UpdateDownloader.UrlGate() {
            @Override
            public boolean isAllowed(String url) {
                return url.startsWith("http://127.0.0.1:") || url.startsWith("https://github.com/");
            }
        };
        UpdateDownloader.CancelFlag noCancel = new UpdateDownloader.CancelFlag() {
            @Override
            public boolean isCancelled() {
                return false;
            }
        };

        File dir = Files.createTempDirectory("yur-upd-").toFile();

        // ---- 1. 完整下载 + 校验 + 正式文件名
        final long[] lastProgress = {0, 0};
        File apk = UpdateDownloader.download(dir,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/full"),
                new UpdateDownloader.ProgressListener() {
                    @Override
                    public void onProgress(long downloaded, long total) {
                        lastProgress[0] = downloaded;
                        lastProgress[1] = total;
                    }
                }, noCancel, localGate);
        check("完整下载得到正式文件名", "YuRemote-v3.0.8.apk".equals(apk.getName()) && apk.isFile());
        check("完整下载大小正确", apk.length() == BODY.length);
        check("完整下载 SHA-256 与期望一致", goodSha.equals(UpdateDownloader.sha256Hex(apk)));
        check("下载完成回调到 total", lastProgress[0] == BODY.length && lastProgress[1] == BODY.length);
        check("下载完成后无残留 .part", !new File(dir, "YuRemote-v3.0.8.apk.part").exists());

        // ---- 2. 成品复用（不再发请求）
        int before = REQUESTS.get();
        File again = UpdateDownloader.download(dir,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/range"),
                null, noCancel, localGate);
        check("已存在完整成品直接复用", again.equals(apk) && REQUESTS.get() == before);

        // ---- 3. Range 断点续传
        File dir3 = Files.createTempDirectory("yur-upd-").toFile();
        writePart(dir3, "YuRemote-v3.0.8.apk", 100000);
        LAST_RANGE = "<none>";
        File resumed = UpdateDownloader.download(dir3,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/range"),
                null, noCancel, localGate);
        check("续传发送 Range 起点", "bytes=100000-".equals(LAST_RANGE));
        check("续传结果 SHA-256 一致", goodSha.equals(UpdateDownloader.sha256Hex(resumed))
                && resumed.length() == BODY.length);
        check("续传完成后 .part 改名为正式文件", !new File(dir3, "YuRemote-v3.0.8.apk.part").exists());

        // ---- 4. 服务端忽略 Range（200）→ 从 0 重下
        File dir4 = Files.createTempDirectory("yur-upd-").toFile();
        writePart(dir4, "YuRemote-v3.0.8.apk", 50000);
        File restarted = UpdateDownloader.download(dir4,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/norange"),
                null, noCancel, localGate);
        check("服务端忽略 Range 仍成功", goodSha.equals(UpdateDownloader.sha256Hex(restarted))
                && restarted.length() == BODY.length);

        // ---- 5. 第一个源内容被篡改 → 丢弃分片换下一个源
        File dir5 = Files.createTempDirectory("yur-upd-").toFile();
        File fallback = UpdateDownloader.download(dir5,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/badhash", base + "/range"),
                null, noCancel, localGate);
        check("哈希不符换源后成功", goodSha.equals(UpdateDownloader.sha256Hex(fallback)));

        // ---- 6. 全部源哈希不符 → IOException，且不留 .part / 成品
        File dir6 = Files.createTempDirectory("yur-upd-").toFile();
        String err6 = null;
        try {
            UpdateDownloader.download(dir6,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/badhash", base + "/404"),
                    null, noCancel, localGate);
        } catch (IOException e) {
            err6 = e.getMessage();
        }
        check("哈希不符全部失败报错", err6 != null && err6.contains("SHA-256"));
        check("哈希不符后无残留文件", dir6.list() == null || dir6.list().length == 0);

        // ---- 7. 白名单（生产 STRICT_GATE）：http 地址直接拒绝
        File dir7 = Files.createTempDirectory("yur-upd-").toFile();
        String err7 = null;
        try {
            UpdateDownloader.download(dir7,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/full"), null, noCancel);
        } catch (IOException e) {
            err7 = e.getMessage();
        }
        check("STRICT_GATE 拒绝非白名单地址", err7 != null && err7.contains("白名单"));

        // ---- 8. 重定向：站内相对 Location 允许；站外/非白名单主机拒绝
        File dir8 = Files.createTempDirectory("yur-upd-").toFile();
        File redirOk = UpdateDownloader.download(dir8,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/redir-ok"),
                null, noCancel, localGate);
        check("重定向到允许主机成功", goodSha.equals(UpdateDownloader.sha256Hex(redirOk)));
        File dir8b = Files.createTempDirectory("yur-upd-").toFile();
        String err8 = null;
        try {
            UpdateDownloader.download(dir8b,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/redir-bad"),
                    null, noCancel, localGate);
        } catch (IOException e) {
            err8 = e.getMessage();
        }
        check("重定向到非白名单主机拒绝", err8 != null && err8.contains("白名单"));

        // ---- 9. 取消：抛 CancelledException 且保留 .part
        File dir9 = Files.createTempDirectory("yur-upd-").toFile();
        CANCEL_FLAG = false;
        boolean cancelled = false;
        try {
            UpdateDownloader.download(dir9,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/slow"),
                    new UpdateDownloader.ProgressListener() {
                        @Override
                        public void onProgress(long downloaded, long total) {
                            CANCEL_FLAG = true;
                        }
                    }, new UpdateDownloader.CancelFlag() {
                        @Override
                        public boolean isCancelled() {
                            return CANCEL_FLAG;
                        }
                    }, localGate);
        } catch (UpdateDownloader.CancelledException ce) {
            cancelled = true;
        }
        File part9 = new File(dir9, "YuRemote-v3.0.8.apk.part");
        check("取消抛 CancelledException", cancelled);
        check("取消后保留 .part 供续传", part9.isFile() && part9.length() > 0 && part9.length() < BODY.length);
        check("取消后没有正式成品", !new File(dir9, "YuRemote-v3.0.8.apk").exists());

        // ---- 10. 残留分片比清单还大 → 丢弃重下
        File dir10 = Files.createTempDirectory("yur-upd-").toFile();
        FileOutputStream big = new FileOutputStream(new File(dir10, "YuRemote-v3.0.8.apk.part"));
        big.write(new byte[BODY.length + 10]);
        big.close();
        LAST_RANGE = "<none>";
        File afterBig = UpdateDownloader.download(dir10,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/range"),
                null, noCancel, localGate);
        check("超大残留分片被丢弃且不带 Range", "<none>".equals(LAST_RANGE)
                && goodSha.equals(UpdateDownloader.sha256Hex(afterBig)));

        // ---- 11. 短读（大小不符）→ 报错且保留已下部分
        File dir11 = Files.createTempDirectory("yur-upd-").toFile();
        String err11 = null;
        try {
            UpdateDownloader.download(dir11,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/short"),
                    null, noCancel, localGate);
        } catch (IOException e) {
            err11 = e.getMessage();
        }
        File part11 = new File(dir11, "YuRemote-v3.0.8.apk.part");
        check("短读报大小不符", err11 != null && err11.contains("大小不符"));
        check("短读后保留 .part", part11.isFile() && part11.length() == BODY.length - 1000);

        // ---- 12. 404 → 报错含 HTTP 404
        File dir12 = Files.createTempDirectory("yur-upd-").toFile();
        String err12 = null;
        try {
            UpdateDownloader.download(dir12,
                    manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/404"),
                    null, noCancel, localGate);
        } catch (IOException e) {
            err12 = e.getMessage();
        }
        check("HTTP 404 报错", err12 != null && err12.contains("HTTP 404"));

        // ---- 13. 已有同名成品但内容不对 → 删除并重下
        File dir13 = Files.createTempDirectory("yur-upd-").toFile();
        File wrong = new File(dir13, "YuRemote-v3.0.8.apk");
        FileOutputStream w = new FileOutputStream(wrong);
        w.write(TAMPERED);
        w.close();
        File fixed = UpdateDownloader.download(dir13,
                manifest("YuRemote-v3.0.8.apk", goodSha, BODY.length, base + "/full"),
                null, noCancel, localGate);
        check("损坏的旧成品被替换", goodSha.equals(UpdateDownloader.sha256Hex(fixed)));

        server.stop(0);
        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
