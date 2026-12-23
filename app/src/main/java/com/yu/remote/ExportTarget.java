package com.yu.remote;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * 导出目标：Android 10+ 走 MediaStore 写入 Download/YUv2资产包/，
 * 更低版本直接写公共下载目录下的同名文件夹。
 */
final class ExportTarget {

    static final String FOLDER = "YUv2资产包";

    private final ContentResolver resolver;
    private final Uri uri;
    private final File file;

    private ExportTarget(ContentResolver resolver, Uri uri, File file) {
        this.resolver = resolver;
        this.uri = uri;
        this.file = file;
    }

    static ExportTarget create(Context context, String filename) throws IOException {
        Context app = context.getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri created = app.getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (created == null) {
                throw new IOException("无法在下载目录创建文件");
            }
            return new ExportTarget(app.getContentResolver(), created, null);
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), FOLDER);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建文件夹 " + dir.getAbsolutePath());
        }
        return new ExportTarget(null, null, new File(dir, filename));
    }

    /** Android 10+ 创建的 MediaStore 条目 URI；低版本为 null。 */
    Uri uri() {
        return uri;
    }

    OutputStream open() throws IOException {
        if (uri != null) {
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) {
                throw new IOException("无法写入导出文件");
            }
            return out;
        }
        return new FileOutputStream(file);
    }

    /** 写入完成后调用：Android 10+ 需要清除 pending 标记，文件才会出现在文件管理器里。 */
    void commit() {
        if (uri == null) {
            return;
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
    }

    void delete() {
        try {
            if (uri != null) {
                resolver.delete(uri, null, null);
            } else if (file != null) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        } catch (RuntimeException ignored) {
            // 清理失败不影响主流程
        }
    }

    /** 给用户看的绝对路径，弹窗里直接复制即可找到文件。 */
    String fullPath(String filename) {
        if (uri != null) {
            File download = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            return new File(new File(download, FOLDER), filename).getAbsolutePath();
        }
        return file == null ? filename : new File(file.getParentFile(), filename).getAbsolutePath();
    }

    String label() {
        if (uri != null) {
            return "/Download/" + FOLDER;
        }
        return file == null ? FOLDER : file.getParent();
    }
}
