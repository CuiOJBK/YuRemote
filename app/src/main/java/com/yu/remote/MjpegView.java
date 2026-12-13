package com.yu.remote;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 低帧预览（P0-1）：后台线程读 /api/preview.mjpg，按 JPEG SOI/EOI 切帧，
 * 解码后回主线程 setImageBitmap。
 *
 * 约束（见 P0-P1 原生化实施清单 §2）：
 *   - 断流 / 停流自动重连，3 秒退避；
 *   - stop() 后线程与连接必须释放，不能泄漏；
 *   - 不空转解码：没有帧数据就不产生 Bitmap。
 */
final class MjpegView {

    /** 主线程回调：一帧上屏（带位图，供普通与全屏两个画面同源刷新）/ 出错。 */
    interface Callback {
        void onFrame(Bitmap bitmap);

        void onError(String message);
    }

    /** 单帧上限：1080p JPEG 通常 < 512KB，2MB 兜底防止脏流把内存吃光。 */
    private static final int MAX_FRAME_BYTES = 2 * 1024 * 1024;
    private static final int RECONNECT_DELAY_MS = 3000;
    /** 解码缩放：360dp 宽的预览区在 3x 屏上约 1020px，960px 足够且省电。 */
    private static final int DECODE_SAMPLE_SIZE = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ImageView view;
    private final ApiClient client;
    private final Callback callback;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile Thread worker;
    /** 换代：stop() 后旧线程即便还在 read 也会在下一检查点退出。 */
    private volatile int generation;
    private volatile HttpURLConnection active;

    MjpegView(ImageView view, ApiClient client, Callback callback) {
        this.view = view;
        this.client = client;
        this.callback = callback;
    }

    void start() {
        if (running.getAndSet(true)) {
            return;
        }
        final int gen = ++generation;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop(gen);
            }
        }, "mjpeg-preview");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    void stop() {
        running.set(false);
        generation++;
        HttpURLConnection conn = active;
        active = null;
        if (conn != null) {
            // 打断 read()，让线程立刻退出而不是等到读超时
            conn.disconnect();
        }
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    boolean isActive() {
        return running.get();
    }

    private void loop(int gen) {
        while (running.get() && generation == gen) {
            HttpURLConnection conn = null;
            try {
                conn = client.openPreviewStream();
                active = conn;
                readFrames(conn, gen);
            } catch (Exception e) {
                if (!running.get() || generation != gen) {
                    return;
                }
                postError(e.getMessage() == null ? "预览流中断" : e.getMessage());
                sleepQuietly(RECONNECT_DELAY_MS);
            } finally {
                active = null;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                        // 尽力而为
                    }
                }
            }
        }
    }

    /** 按 FF D8 … FF D9 切帧；一次 read 可能含多帧或半帧，逐字节扫状态机。 */
    private void readFrames(HttpURLConnection conn, int gen) throws Exception {
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream frame = new ByteArrayOutputStream(262144);
        byte[] chunk = new byte[16384];
        int prev = -1;
        boolean inFrame = false;
        try {
            while (running.get() && generation == gen) {
                int count = in.read(chunk);
                if (count < 0) {
                    throw new EOFException("预览流已断开");
                }
                for (int i = 0; i < count; i++) {
                    int cur = chunk[i] & 0xFF;
                    if (inFrame) {
                        frame.write(cur);
                        if (prev == 0xFF && cur == 0xD9) {
                            deliver(frame.toByteArray(), gen);
                            frame.reset();
                            inFrame = false;
                        } else if (frame.size() > MAX_FRAME_BYTES) {
                            // 脏数据：丢弃这一帧，重新找 SOI
                            frame.reset();
                            inFrame = false;
                        }
                    } else if (prev == 0xFF && cur == 0xD8) {
                        frame.reset();
                        frame.write(0xFF);
                        frame.write(0xD8);
                        inFrame = true;
                    }
                    prev = cur;
                }
            }
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
                // 尽力而为
            }
        }
    }

    private void deliver(byte[] jpeg, int gen) {
        if (!running.get() || generation != gen) {
            return;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = DECODE_SAMPLE_SIZE;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        final Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        if (bitmap == null) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!running.get()) {
                    bitmap.recycle();
                    return;
                }
                view.setImageBitmap(bitmap);
                if (callback != null) {
                    callback.onFrame(bitmap);
                }
            }
        });
    }

    private void postError(final String message) {
        if (callback == null) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (running.get()) {
                    callback.onError(message);
                }
            }
        });
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
