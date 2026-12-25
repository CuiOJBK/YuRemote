package com.yu.remote;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型仓库下载文件的落盘位置与读写辅助：
 * 保存到公共下载目录下与「YUv2资产包」同级的 {@value #FOLDER} 目录（{@code Download/YUv2模型/<仓库内目录>/<文件名>}），
 * 下载完成后长期保留（不再放应用私有缓存，也不再在下载完成后立即删除），只有用户点「导入」成功后才删除本次导入的文件。
 *
 * - Android 10+：经 MediaStore Downloads 写入（新建条目 IS_PENDING=1 → 写并校验通过后 commit 清 pending）；
 * - 低版本：直接写公共目录（先写 .part 再改名）；
 * - 已完成的下载不会被「打开 APP / 进入仓库」的清理逻辑删除；清理只丢弃上次异常退出遗留的未完成条目
 *   （本目录内 IS_PENDING=1 / 遗留 .part），不会影响 YUv2资产包 目录或其它已下载完成的模型。
 */
final class ModelStoreFiles {

    static final String FOLDER = StoreFileRules.MODEL_FOLDER; // "YUv2模型"
    private static final String MIME = "application/octet-stream";

    private ModelStoreFiles() {
    }

    /** 公共下载目录下的模型目录：/storage/emulated/0/Download/YUv2模型 */
    private static File folder() {
        return new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), FOLDER);
    }

    /** 仓库路径 → 公共目录中的目标文件：Download/YUv2模型/<relPath>（下载完成后供导入读取、展示用）。 */
    static File publicFile(String repoPath) {
        return new File(folder(), StoreFileRules.modelRelPathFor(repoPath));
    }

    /** 给用户看的绝对路径（如 /storage/emulated/0/Download/YUv2模型/CF/dawan1202.rknn）。 */
    static String displayPath(String repoPath) {
        return publicFile(repoPath).getAbsolutePath();
    }

    private static String relativeDirFor(String relPath) {
        int slash = relPath.lastIndexOf('/');
        String sub = slash >= 0 ? relPath.substring(0, slash + 1) : "";
        return Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/" + sub;
    }

    private static String baseNameOf(String relPath) {
        int slash = relPath.lastIndexOf('/');
        return slash >= 0 ? relPath.substring(slash + 1) : relPath;
    }

    private static Uri uriOf(long id) {
        return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, String.valueOf(id));
    }

    /**
     * 已下载完成的模型：key = 相对模型目录的路径（如 CF/dawan1202.rknn），value = 文件大小（字节）。
     * Q+ 查 MediaStore（应用只能看到自己写入的条目）；顺带丢弃本目录内 IS_PENDING=1 的遗留未完成条目。
     * 低版本递归扫描公共目录，跳过 .part 半成品文件。
     */
    static Map<String, Long> listCompleted(Context context) {
        Context app = context.getApplicationContext();
        Map<String, Long> out = new HashMap<String, Long>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String prefix = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/";
            String[] projection = new String[]{
                    MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.IS_PENDING};
            String selection = MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
            String[] args = new String[]{prefix + "%"};
            List<Uri> stalePending = new ArrayList<Uri>();
            try (Cursor cursor = app.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
                while (cursor != null && cursor.moveToNext()) {
                    long id = cursor.getLong(0);
                    String name = cursor.getString(1);
                    String dir = cursor.getString(2);
                    long size = cursor.getLong(3);
                    boolean pending = cursor.getInt(4) != 0;
                    if (name == null || dir == null || !dir.startsWith(prefix)) {
                        continue;
                    }
                    if (name.endsWith(".part")) {
                        stalePending.add(uriOf(id));
                        continue;
                    }
                    if (pending) {
                        stalePending.add(uriOf(id)); // 上次异常退出遗留的未完成下载：丢弃
                        continue;
                    }
                    String rel = dir.substring(prefix.length()) + name;
                    if (rel.startsWith("/")) {
                        rel = rel.substring(1);
                    }
                    out.put(rel, size);
                }
            } catch (RuntimeException ignored) {
                return out;
            }
            for (Uri uri : stalePending) {
                try {
                    app.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {
                }
            }
            return out;
        }
        collectRecursive(folder(), "", out);
        return out;
    }

    private static void collectRecursive(File dir, String prefix, Map<String, Long> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File f : children) {
            if (f == null) {
                continue;
            }
            String rel = prefix.isEmpty() ? f.getName() : prefix + "/" + f.getName();
            if (f.isDirectory()) {
                collectRecursive(f, rel, out);
            } else if (f.isFile()) {
                if (f.getName().endsWith(".part")) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete(); // 低版本遗留的 .part 半成品：丢弃
                    continue;
                }
                out.put(rel, f.length());
            }
        }
    }

    /** 某个仓库文件是否已完整下载（存在且大小与服务端一致）。 */
    static boolean isComplete(Map<String, Long> completed, String repoPath, long expectedSize) {
        Long size = completed.get(StoreFileRules.modelRelPathFor(repoPath));
        return size != null && (expectedSize <= 0 || size == expectedSize);
    }

    /** 下载写入句柄：open() 取输出流 → 校验通过 commit() 提交；失败/取消时 abort() 丢弃未完成内容。 */
    static final class Sink {
        private final Context app;
        private final Uri uri;
        private final File partFile;
        private final File finalFile;
        private boolean aborted;

        private Sink(Context app, Uri uri, File partFile, File finalFile) {
            this.app = app;
            this.uri = uri;
            this.partFile = partFile;
            this.finalFile = finalFile;
        }

        OutputStream open() throws IOException {
            if (uri != null) {
                OutputStream out = app.getContentResolver().openOutputStream(uri, "wt");
                if (out == null) {
                    throw new IOException("无法写入下载文件");
                }
                return out;
            }
            File parent = partFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建下载目录");
            }
            return new FileOutputStream(partFile);
        }

        void commit() throws IOException {
            if (uri != null) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                app.getContentResolver().update(uri, done, null, null);
                return;
            }
            if (finalFile.exists() && !finalFile.delete()) {
                throw new IOException("保存下载文件失败");
            }
            if (!partFile.renameTo(finalFile)) {
                throw new IOException("保存下载文件失败");
            }
        }

        void abort() {
            if (aborted) {
                return;
            }
            aborted = true;
            try {
                if (uri != null) {
                    app.getContentResolver().delete(uri, null, null);
                } else if (partFile != null && partFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 打开一个仓库文件的写入句柄：Q+ 若已有同名同目录条目则复用（覆盖写），否则新建 IS_PENDING=1 条目；
     * 低版本写 .part。抛 IOException 表示无法创建/写入。
     */
    static Sink openSink(Context context, String repoPath) throws IOException {
        Context app = context.getApplicationContext();
        String rel = StoreFileRules.modelRelPathFor(repoPath);
        if (rel.isEmpty()) {
            throw new IOException("文件路径为空，无法保存");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String dir = relativeDirFor(rel);
            String name = baseNameOf(rel);
            Uri existing = findEntry(app, dir, name);
            if (existing != null) {
                return new Sink(app, existing, null, null);
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, MIME);
            values.put(MediaStore.Downloads.RELATIVE_PATH, dir);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri created = app.getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (created == null) {
                throw new IOException("无法在 Download/" + FOLDER + " 创建下载文件");
            }
            return new Sink(app, created, null, null);
        }
        File finalFile = publicFile(repoPath);
        File parent = finalFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建下载目录");
        }
        return new Sink(app, null, new File(parent, finalFile.getName() + ".part"), finalFile);
    }

    private static Uri findEntry(Context app, String dir, String name) {
        String[] projection = new String[]{MediaStore.Downloads._ID};
        String selection = MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                + MediaStore.Downloads.DISPLAY_NAME + "=?";
        String[] args = new String[]{dir, name};
        try (Cursor cursor = app.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return uriOf(cursor.getLong(0));
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /**
     * 打开已下载文件的输入流（导入用）：Android 10+ 经 MediaStore 内容 URI 读取
     * （公共目录里由 MediaStore 写入的文件不能按路径直读，否则 EACCES）；低版本直接读文件。
     */
    static InputStream openInput(Context context, String repoPath) throws IOException {
        Context app = context.getApplicationContext();
        String rel = StoreFileRules.modelRelPathFor(repoPath);
        if (rel.isEmpty()) {
            throw new IOException("文件路径为空");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri uri = findEntry(app, relativeDirFor(rel), baseNameOf(rel));
            if (uri == null) {
                throw new IOException("已下载的模型文件不存在，请重新下载");
            }
            InputStream in = app.getContentResolver().openInputStream(uri);
            if (in == null) {
                throw new IOException("无法读取已下载的模型文件");
            }
            return in;
        }
        return new FileInputStream(publicFile(repoPath));
    }

    /**
     * 删除单个已下载完成的文件（仅导入成功后调用；只删本次导入对应的模型/类别文件，不影响其它已下载模型或资产包）。
     */
    static void deleteCompleted(Context context, String repoPath) {
        if (repoPath == null || repoPath.trim().isEmpty()) {
            return;
        }
        Context app = context.getApplicationContext();
        String rel = StoreFileRules.modelRelPathFor(repoPath);
        if (rel.isEmpty()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String dir = relativeDirFor(rel);
            String name = baseNameOf(rel);
            String[] projection = new String[]{MediaStore.Downloads._ID};
            String selection = MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                    + MediaStore.Downloads.DISPLAY_NAME + "=?";
            String[] args = new String[]{dir, name};
            List<Long> ids = new ArrayList<Long>();
            try (Cursor cursor = app.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)) {
                while (cursor != null && cursor.moveToNext()) {
                    ids.add(cursor.getLong(0));
                }
            } catch (RuntimeException ignored) {
            }
            for (Long id : ids) {
                try {
                    app.getContentResolver().delete(uriOf(id), null, null);
                } catch (Exception ignored) {
                }
            }
            return;
        }
        try {
            File f = publicFile(repoPath);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
