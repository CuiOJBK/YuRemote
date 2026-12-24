package com.yu.remote;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 资产包上传配置（方案 A，M1）：仓库 ID / 访问令牌 / 记住开关。
 *
 * 存储位置：导出资产包文件夹 {@code Download/YUv2资产包/} 下的 {@value #FILE_NAME}（明文、不加密，Q2）；
 * 「记住」关闭时令牌不落盘，仅在本次 APP 进程内保留（B7 默认）。
 * 只服务本模块，不写 cacheDir/store，不被模型仓库逻辑读取。
 *
 * Android 10+ 存储修复（3.0.15）：
 * 配置文件走 MediaStore Downloads。若目录里已存在非本应用创建的「yu_asset_upload_config.json」
 * （例如用户/电脑拷入、旧安装残留），MediaProvider 会把本应用新建的条目自动改名为
 * 「yu_asset_upload_config (1).json」「(2)…」。旧实现只按「DISPLAY_NAME = 固定名」精确查询，
 * 改名后再也查不到 → 每次保存都新建一个 (n) 副本、读取永远拿不到刚保存的配置（表现为“保存不了、
 * 再进仍要求重新输入”）。现在按「固定名前缀（含 (n) 后缀）」列出全部候选，按修改时间倒序取最新一条
 * 读写，保存成功后顺手清理其余旧副本；读取时跳过不可读/空条目。
 */
final class BundleUploadConfig {

    static final String FILE_NAME = "yu_asset_upload_config.json";
    static final String FOLDER = ExportTarget.FOLDER; // "YUv2资产包"
    private static final String PREFS = "yu_remote";
    private static final String KEY_AUTO_IMPORT_DONE = "upload_config_auto_import_done";

    /** 未开启「记住」时，令牌仅在进程内存中保留，不写文件。 */
    private static volatile String sessionToken = "";

    static final class Config {
        String repoId = "";
        String token = "";
        boolean remember = true;
    }

    /** MediaStore 中的一条配置候选（id / 展示名 / 修改时间秒）。 */
    private static final class Row {
        final long id;
        final String name;
        final long modified;

        Row(long id, String name, long modified) {
            this.id = id;
            this.name = name;
            this.modified = modified;
        }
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

    /** 清除已保存配置（含会话内存中的令牌与全部同名副本）。 */
    static void clear(Context context) {
        sessionToken = "";
        deleteFile(context);
    }

    // ------------------------------------------------------------ 首次打开自动导入目录内的 .json 配置

    /** 是否已经做过「首次打开自动导入」检查（只做一次：之后不再自动扫描/覆盖用户已填写的配置）。 */
    static boolean isAutoImportDone(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_IMPORT_DONE, false);
    }

    static void markAutoImportDone(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_AUTO_IMPORT_DONE, true).apply();
    }

    /**
     * 在资产包下载目录 Download/YUv2资产包/ 里寻找「包含仓库 ID 与访问令牌」的 .json 文件（跳过标准配置文件名），
     * 找到第一个有效文件即保存为上传配置并返回其展示文件名；不存在 / 字段不完整返回 null（调用方保持默认）。
     * 任意异常静默按“未找到”处理。
     */
    static String autoImportFromDir(Context context) {
        Context app = context.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return autoImportFromMediaStore(app);
            }
            return autoImportFromLegacyDir(context);
        } catch (Exception e) {
            return null;
        }
    }

    private static String autoImportFromMediaStore(Context app) {
        String[] projection = new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME};
        String selection = MediaStore.Downloads.RELATIVE_PATH + " LIKE ? AND "
                + MediaStore.Downloads.DISPLAY_NAME + " LIKE ?";
        String[] args = new String[]{relativePath() + "%", "%.json"};
        List<Row> candidates = new ArrayList<Row>();
        try (Cursor cursor = app.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
            while (cursor != null && cursor.moveToNext()) {
                String name = cursor.getString(1);
                if (name == null || !name.toLowerCase(Locale.US).endsWith(".json")) {
                    continue;
                }
                if (BundleUploadRules.isConfigFileName(name)) {
                    continue; // 标准配置文件本身（已由 load() 单独读取）
                }
                candidates.add(new Row(cursor.getLong(0), name, 0));
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        Collections.sort(candidates, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                return a.name.compareTo(b.name);
            }
        });
        for (Row row : candidates) {
            String text;
            try (InputStream in = app.getContentResolver().openInputStream(uriOf(row.id))) {
                text = readAll(in);
            } catch (Exception ignored) {
                continue; // 该文件不可读（如其它应用创建的）：跳过试下一个
            }
            BundleUploadRules.ConfigData d = BundleUploadRules.extractConfigFromJson(text);
            if (d == null) {
                continue; // 字段不完整 / 不含仓库 ID 与访问令牌
            }
            try {
                save(app, d.repoId, d.token, true);
                return row.name;
            } catch (Exception ignored) {
                continue;
            }
        }
        return null;
    }

    private static String autoImportFromLegacyDir(Context context) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), FOLDER);
        File[] files = dir.listFiles();
        if (files == null) {
            return null;
        }
        List<File> candidates = new ArrayList<File>();
        for (File f : files) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String name = f.getName();
            if (!name.toLowerCase(Locale.US).endsWith(".json")) {
                continue;
            }
            if (BundleUploadRules.isConfigFileName(name)) {
                continue;
            }
            candidates.add(f);
        }
        Collections.sort(candidates, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File f : candidates) {
            String text;
            try (InputStream in = new FileInputStream(f)) {
                text = readAll(in);
            } catch (Exception ignored) {
                continue;
            }
            BundleUploadRules.ConfigData d = BundleUploadRules.extractConfigFromJson(text);
            if (d == null) {
                continue;
            }
            try {
                save(context, d.repoId, d.token, true);
                return f.getName();
            } catch (Exception ignored) {
                continue;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 存储（Android 10+ MediaStore / 低版本公共下载目录）

    private static String relativePath() {
        return Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/";
    }

    /** 列出目录内全部配置候选（固定名或其 (n) 副本），修改时间倒序、相同时 id 大者优先。 */
    private static List<Row> findConfigRows(Context app) {
        List<Row> rows = new ArrayList<Row>();
        String[] projection = new String[]{MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.DATE_MODIFIED};
        String selection = MediaStore.Downloads.RELATIVE_PATH + " LIKE ? AND "
                + MediaStore.Downloads.DISPLAY_NAME + " LIKE ?";
        String[] args = new String[]{relativePath() + "%", "yu_asset_upload_config%.json"};
        try (Cursor cursor = app.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
            while (cursor != null && cursor.moveToNext()) {
                String name = cursor.getString(1);
                if (!BundleUploadRules.isConfigFileName(name)) {
                    continue; // 只认固定名 / (n) 副本，其它前缀相似文件忽略
                }
                rows.add(new Row(cursor.getLong(0), name, cursor.getLong(2)));
            }
        } catch (RuntimeException ignored) {
            // 某些 ROM 的 MediaStore 查询异常按未找到处理
        }
        Collections.sort(rows, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                int byTime = Long.compare(b.modified, a.modified);
                return byTime != 0 ? byTime : Long.compare(b.id, a.id);
            }
        });
        return rows;
    }

    private static Uri uriOf(long id) {
        return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, String.valueOf(id));
    }

    private static String readText(Context context) {
        Context app = context.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // 按“最新优先”逐个尝试读取，跳过不可读或内容为空的候选
                for (Row row : findConfigRows(app)) {
                    try (InputStream in = app.getContentResolver().openInputStream(uriOf(row.id))) {
                        String text = readAll(in);
                        if (text != null && !text.trim().isEmpty()) {
                            return text;
                        }
                    } catch (Exception ignored) {
                        // 该条目不可读（例如非本应用创建的残留）：试下一个
                    }
                }
                return null;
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
            List<Row> rows = findConfigRows(app);
            Row used = null;
            for (Row row : rows) {
                try (OutputStream out = app.getContentResolver().openOutputStream(uriOf(row.id), "wt")) {
                    if (out == null) {
                        continue;
                    }
                    out.write(bytes);
                    out.flush();
                    used = row;
                    break;
                } catch (Exception ignored) {
                    // 该条目不可写：尝试下一个候选
                }
            }
            if (used == null) {
                insertNew(app, bytes);
                return;
            }
            // 保存成功：清理其余历史副本（只删本应用可删的条目，非本应用的残留忽略失败）
            for (Row row : rows) {
                if (row.id == used.id) {
                    continue;
                }
                try {
                    app.getContentResolver().delete(uriOf(row.id), null, null);
                } catch (Exception ignored) {
                }
            }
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

    /** 新建一条配置（MediaProvider 遇同名冲突时会自动改名加 (n) 后缀，后续按前缀匹配仍能找到）。 */
    private static void insertNew(Context app, byte[] bytes) throws IOException {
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
    }

    private static void deleteFile(Context context) {
        Context app = context.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                for (Row row : findConfigRows(app)) {
                    try {
                        app.getContentResolver().delete(uriOf(row.id), null, null);
                    } catch (Exception ignored) {
                    }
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
