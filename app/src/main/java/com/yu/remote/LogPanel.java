package com.yu.remote;

import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** 首页操作日志：只保留最近 N 条，负责时间戳与文本渲染。 */
final class LogPanel {

    private final ArrayDeque<String> lines = new ArrayDeque<String>();
    private final int maxLines;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private TextView view;

    LogPanel(int maxLines) {
        this.maxLines = maxLines;
    }

    void attach(TextView view) {
        this.view = view;
    }

    /** 追加一条日志并刷新控件；必须在主线程调用。 */
    void add(String line) {
        lines.addFirst(clock.format(new Date()) + "  " + line);
        while (lines.size() > maxLines) {
            lines.removeLast();
        }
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
