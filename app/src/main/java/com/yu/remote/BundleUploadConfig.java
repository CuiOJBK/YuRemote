package com.yu.remote;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 资产包上传配置（方案 A，M1）：仓库 ID / 访问令牌 / 记住开关。
 *
 * 存储位置：导出资产包文件夹 {@code Download/YUv2资产包/} 下的 {@value #FILE_NAME}（明文、不加密，Q2）；
 * 「记住」关闭时令牌不落盘，仅在本次 APP 进程内保留（B7 默认）。
 * 只服务本模块，不写 cacheDir/store，不被模型仓库逻辑读取。
 */
final class BundleUploadConfig {

    static final String FILE_NAME = "yu_asset_upload_config.json";
    static final String FOLDER = ExportTarget.FOLDER; // "YUv2资产包"

    /** 未开启「记住」时，令牌仅在进程内存中保留，不写文件。 */
    private static volatile String sessionToken = "";

    static final class Config {
        String repoId = "";
        String token = "";
        boolean remember = true;
    }

    private BundleUploadConfig() {
    }

    static Config load(Context context) {
        Config cfg = new Config();
        String text = readText(context);
        BundleUploadRules.ConfigData d = BundleUploadRules.parseConfig(text);
        cfg.repoId = d.repoId;
        cfg.remember = d.remember;
        if (d.remember) {
            cfg.token = d.token;
        } else {
            cfg.token = sessionToken == null ? "" : sessionToken;
        }
        return cfg;
    }

    /** 保存配置；remember=false 时令牌只进内存、不写入配置文件。 */
    static void save(Context context, String repoId, String token, boolean remember) throws IOException {
        String safeRepo = repoId == null ? "" : repoId.trim();
        String safeToken = token == null ? "" : token.trim();
        sessionToken = remember ? safeToken : (safeToken.isEmpty() ? "" : safeToken);
        String text = BundleUploadRules.encodeConfig(safeRepo, safeToken, remember);
        writeText(context, text);
    }

    /** 清除已保存配置（含会话内存中的令牌）。 */
    static void clear(Context context) {
        sessionToken = "";
        deleteFile(context);
    }

    // ------------------------------------------------------------ 存储（Android 10+ MediaStore / 低版本公共下载目录）

    private static String relativePath() {
        return Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/";
    }

    private static String readText(Context context) {
        Context app = context.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri uri = findConfigUri(app);
                if (uri == null) {
                    return null;
                }
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    return readAll(in);
                }
            }
            File f = legacyFile();
            if (f == null || !f.isFile()) {
                return null;
            }
            try (InputStream in = new FileInputStream(f)) {
                return readAll(in);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeText(Context context, String text) throws IOException {
        Context app = context.getApplicationContext();
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri existing = findConfigUri(app);
            if (existing != null) {
                try (OutputStream out = app.getContentResolver().openOutputStream(existing, "wt")) {
                    if (out == null) {
                        throw new IOException("无法写入上传配置");
                    }
                    out.write(bytes);
                    out.flush();
                }
                return;
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            values.put(MediaStore.Downloads.RELATIVE_PATH, relativePath());
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri created = app.getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (created == null) {
                throw new IOException("无法在 Download/" + FOLDER + " 创建上传配置文件");
            }
            try (OutputStream out = app.getContentResolver().openOutputStream(created)) {
                if (out == null) {
                    throw new IOException("无法写入上传配置");
                }
                out.write(bytes);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            app.getContentResolver().update(created, done, null, null);
            return;
        }
        File f = legacyFile();
        if (f == null) {
            throw new IOException("无法创建文件夹 Download/" + FOLDER);
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(bytes);
            out.flush();
        }
    }

    private static void deleteFile(Context context) {
        Context app = context.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri uri = findConfigUri(app);
                if (uri != null) {
                    app.getContentResolver().delete(uri, null, null);
                }
            } else {
                File f = legacyFile();
                if (f != null && f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Exception ignored) {
            // 清理失败不影响主流程
        }
    }

    private static Uri findConfigUri(Context app) {
        String[] projection = new String[]{MediaStore.Downloads._ID};
        String selection = MediaStore.Downloads.DISPLAY_NAME + "=? AND "
                + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
        String[] args = new String[]{FILE_NAME, relativePath() + "%"};
        try (Cursor cursor = app.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, String.valueOf(id));
            }
        } catch (RuntimeException ignored) {
            // 某些 ROM 的 MediaStore 查询异常按未找到处理
        }
        return null;
    }

    private static File legacyFile() {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), FOLDER);
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        return new File(dir, FILE_NAME);
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toString("UTF-8");
    }
}
