package com.yu.remote;

import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** 操作日志：只保留最近 N 条，负责时间戳与文本渲染。
 *  首页与设备管理页共用同一个缓冲（{@link #shared()}），切页不丢历史。 */
final class LogPanel {

    private static final LogPanel SHARED = new LogPanel(40);

    /** 全局共享的那份日志缓冲。 */
    static LogPanel shared() {
        return SHARED;
    }

    private final ArrayDeque<String> lines = new ArrayDeque<String>();
    private final int maxLines;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private TextView view;

    LogPanel(int maxLines) {
        this.maxLines = maxLines;
    }

    void attach(TextView view) {
        this.view = view;
        render();
    }

    /** 追加一条日志并刷新控件；必须在主线程调用。 */
    void add(String line) {
        lines.addFirst(clock.format(new Date()) + "  " + line);
        while (lines.size() > maxLines) {
            lines.removeLast();
        }
        render();
    }

    private void render() {
        if (view == null) {
            return;
        }
        StringBuilder builder = new StringBuilder();
        for (String item : lines) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(item);
        }
        view.setText(builder.toString());
    }
}
