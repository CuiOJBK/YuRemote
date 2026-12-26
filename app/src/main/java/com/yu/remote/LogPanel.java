package com.yu.remote;

import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 操作日志：只保留最近 N 条，负责时间戳与文本渲染。
 * 首页与设备管理页共用同一个缓冲（{@link #shared()}），切页不丢历史；
 * 方案 B 起改为多视图订阅（弱引用集合）：attach 幂等加入并立即渲染全部历史，detach 移除，add 广播；
 * 未 attach 任何视图时仅存缓冲（保留 MainActivity 只写不挂的现状）。全部方法须在主线程调用。
 */
final class LogPanel {

    private static final LogPanel SHARED = new LogPanel(40);

    /** 全局共享的那份日志缓冲。 */
    static LogPanel shared() {
        return SHARED;
    }

    private final java.util.ArrayDeque<String> lines = new java.util.ArrayDeque<String>();
    private final List<WeakReference<TextView>> views = new ArrayList<WeakReference<TextView>>();
    private final int maxLines;
    private final java.text.SimpleDateFormat clock =
            new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US);

    LogPanel(int maxLines) {
        this.maxLines = maxLines;
    }

    /** 订阅一个日志视图（幂等）：加入后立即渲染当前全部缓冲内容。 */
    void attach(TextView view) {
        if (view == null) {
            return;
        }
        if (!contains(view)) {
            views.add(new WeakReference<TextView>(view));
        }
        renderTo(view);
    }

    /** 退订视图（移除/重装/页面销毁时调用）。 */
    void detach(TextView view) {
        if (view == null) {
            return;
        }
        Iterator<WeakReference<TextView>> it = views.iterator();
        while (it.hasNext()) {
            TextView v = it.next().get();
            if (v == null || v == view) {
                it.remove();
            }
        }
    }

    /** 追加一条日志并广播刷新所有已订阅视图；必须在主线程调用。 */
    void add(String line) {
        lines.addFirst(clock.format(new java.util.Date()) + "  " + line);
        while (lines.size() > maxLines) {
            lines.removeLast();
        }
        renderAll();
    }

    private boolean contains(TextView view) {
        for (WeakReference<TextView> ref : views) {
            if (ref.get() == view) {
                return true;
            }
        }
        return false;
    }

    private String fullText() {
        StringBuilder builder = new StringBuilder();
        for (String item : lines) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(item);
        }
        return builder.toString();
    }

    private void renderTo(TextView view) {
        if (view != null) {
            view.setText(fullText());
        }
    }

    private void renderAll() {
        String text = fullText();
        Iterator<WeakReference<TextView>> it = views.iterator();
        while (it.hasNext()) {
            TextView v = it.next().get();
            if (v == null) {
                it.remove();
            } else {
                v.setText(text);
            }
        }
    }
}
