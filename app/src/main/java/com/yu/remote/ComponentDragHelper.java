package com.yu.remote;

import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;

/**
 * 布局编辑 · P2 长按拖拽手势（方案 B §3.4/§4.5）：
 * 编辑态条目非浮层区域按住 ≥300ms 起拖 → wrapper translationY 跟手、邻项位移动画让位、
 * 靠近 ScrollView 上下边缘 80dp 停 150ms 后自动滚动（6~18dp/tick 随距离线性）、跨区显示落位线；
 * 松手按目标 (zone, index) 回调 {@link Callback#onDrop}（与 ▲/▼ 共用 LayoutConfigRules.move），拖动中不 detach 组件 View。
 */
final class ComponentDragHelper {

    interface Callback {
        void onDrop(String key, String toZoneId, int toIndex);
    }

    private static final long LONG_PRESS_MS = 300L;
    private static final long EDGE_DELAY_MS = 150L;
    private static final long TICK_MS = 16L;
    private static final int EDGE_DP = 80;

    private final ComponentHost host;
    private final ScrollView scrollView;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int touchSlop;
    private final float density;

    private ComponentHost.EditFrame pendingFrame;
    private String pendingKey;
    private float downRawX;
    private float downRawY;
    private float lastPointerY;

    private boolean dragging;
    private ComponentHost.EditFrame dragFrame;
    private String dragKey;
    private String origZone;
    private int origIndex;

    private String targetZone;
    private int targetIndex;
    private boolean hasTarget;
    private View indicator;

    private int edgeDir;
    private long edgeSince;
    private float edgeDist;
    private boolean scrollScheduled;
    private float scrollFrac;

    ComponentDragHelper(ComponentHost host, ScrollView scrollView, Callback callback) {
        this.host = host;
        this.scrollView = scrollView;
        this.callback = callback;
        this.touchSlop = ViewConfiguration.get(host.context).getScaledTouchSlop();
        this.density = host.context.getResources().getDisplayMetrics().density;
    }

    boolean isDragging() {
        return dragging;
    }

    /** EditFrame 编辑态非浮层触摸转发到此处。 */
    void onTouch(ComponentHost.EditFrame frame, String key, MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelInternal();
            pendingFrame = frame;
            pendingKey = key;
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
            lastPointerY = ev.getRawY();
            main.postDelayed(startRunnable, LONG_PRESS_MS);
        } else if (action == MotionEvent.ACTION_MOVE) {
            lastPointerY = ev.getRawY();
            if (dragging) {
                updateDrag();
            } else if (pendingFrame != null) {
                float dx = ev.getRawX() - downRawX;
                float dy = ev.getRawY() - downRawY;
                if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                    cancelPending();
                }
            }
        } else if (action == MotionEvent.ACTION_UP) {
            lastPointerY = ev.getRawY();
            if (dragging) {
                updateDrag();
                finishDrag(true);
            } else {
                cancelPending();
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            if (dragging) {
                finishDrag(false);
            } else {
                cancelPending();
            }
        }
    }

    /** 退出编辑/页面暂停时取消拖动（不落位）。 */
    void cancel() {
        cancelInternal();
    }

    private final Runnable startRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingFrame == null || !host.isEditMode()) {
                return;
            }
            beginDrag(pendingFrame, pendingKey);
        }
    };

    private void cancelPending() {
        main.removeCallbacks(startRunnable);
        pendingFrame = null;
        pendingKey = null;
    }

    private void cancelInternal() {
        cancelPending();
        if (dragging) {
            finishDrag(false);
        }
    }

    private void beginDrag(ComponentHost.EditFrame frame, String key) {
        pendingFrame = null;
        pendingKey = null;
        if (!host.isEditMode()) {
            return;
        }
        List<ComponentHost.Entry> entries = host.entries();
        String zone = null;
        for (ComponentHost.Entry e : entries) {
            if (e.wrapper == frame) {
                zone = e.zoneId;
                break;
            }
        }
        if (zone == null) {
            return;
        }
        dragging = true;
        dragFrame = frame;
        dragKey = key;
        origZone = zone;
        origIndex = host.itemKeysIn(zone).indexOf(key);
        hasTarget = false;
        targetZone = null;
        targetIndex = 0;
        edgeDir = 0;
        scrollScheduled = false;
        scrollFrac = 0f;
        frame.setTranslationZ(dp(8));
        frame.setAlpha(0.95f);
        frame.requestDisallowInterceptTouchEvent(true);
        lastPointerY = downRawY;
        updateDrag();
    }

    private void updateDrag() {
        if (!dragging || dragFrame == null) {
            return;
        }
        dragFrame.setTranslationY(lastPointerY - downRawY);
        computeTarget(lastPointerY);
        updateEdgeState(lastPointerY);
    }

    private void computeTarget(float pointerY) {
        List<String> zoneIds = host.zoneIds();
        if (zoneIds.isEmpty()) {
            return;
        }
        String newZone = null;
        int newIndex = 0;
        outer:
        for (String z : zoneIds) {
            int idx = 0;
            for (ComponentHost.Entry e : host.entries()) {
                if (!e.zoneId.equals(z) || e.wrapper == dragFrame) {
                    continue;
                }
                float center = restedTop(e.wrapper) + e.wrapper.getHeight() / 2f;
                if (pointerY < center) {
                    newZone = z;
                    newIndex = idx;
                    break outer;
                }
                idx++;
            }
        }
        if (newZone == null) {
            newZone = zoneIds.get(zoneIds.size() - 1);
            newIndex = siblingCount(newZone);
        }
        if (!hasTarget || !newZone.equals(targetZone) || newIndex != targetIndex) {
            targetZone = newZone;
            targetIndex = newIndex;
            hasTarget = true;
            applyShifts(targetZone, targetIndex);
            updateIndicator();
        }
    }

    private int siblingCount(String zone) {
        int n = 0;
        for (ComponentHost.Entry e : host.entries()) {
            if (e.zoneId.equals(zone) && e.wrapper != dragFrame) {
                n++;
            }
        }
        return n;
    }

    private int siblingIndex(ComponentHost.Entry entry) {
        int idx = 0;
        for (ComponentHost.Entry e : host.entries()) {
            if (e.wrapper == dragFrame) {
                continue;
            }
            if (e == entry) {
                return idx;
            }
            if (e.zoneId.equals(entry.zoneId)) {
                idx++;
            }
        }
        return idx;
    }

    private float restedTop(View v) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return loc[1] - v.getTranslationY();
    }

    private float dragGap() {
        int topMargin = 0;
        ViewGroup.LayoutParams lp = dragFrame.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            topMargin = ((ViewGroup.MarginLayoutParams) lp).topMargin;
        }
        return dragFrame.getHeight() + topMargin;
    }

    private void applyShifts(String tz, int ti) {
        if (dragFrame == null) {
            return;
        }
        float gap = dragGap();
        boolean sameZone = origZone.equals(tz);
        for (ComponentHost.Entry e : host.entries()) {
            if (e.wrapper == dragFrame) {
                continue;
            }
            int sib = siblingIndex(e);
            float shift = 0f;
            if (sameZone) {
                if (ti < origIndex) {
                    if (sib >= ti && sib < origIndex) {
                        shift = gap;
                    }
                } else if (ti > origIndex) {
                    if (sib >= origIndex && sib < ti) {
                        shift = -gap;
                    }
                }
            } else if (e.zoneId.equals(origZone)) {
                if (sib >= origIndex) {
                    shift = -gap;
                }
            } else if (e.zoneId.equals(tz)) {
                if (sib >= ti) {
                    shift = gap;
                }
            }
            if (e.wrapper.getTranslationY() != shift) {
                e.wrapper.animate().translationY(shift).setDuration(120L).start();
            }
        }
    }

    private void updateIndicator() {
        removeIndicator();
        if (!hasTarget) {
            return;
        }
        ViewGroup zone = host.zoneView(targetZone);
        if (zone == null) {
            return;
        }
        int physical;
        if (targetZone.equals(origZone)) {
            physical = targetIndex + (origIndex <= targetIndex ? 1 : 0);
        } else {
            physical = targetIndex;
        }
        physical = Math.max(0, Math.min(physical, zone.getChildCount()));
        if (indicator == null) {
            indicator = new View(host.context);
            indicator.setBackgroundColor(ThemeKit.color(host.context, R.attr.yu_accent));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        zone.addView(indicator, physical, lp);
    }

    private void removeIndicator() {
        if (indicator != null && indicator.getParent() instanceof ViewGroup) {
            ((ViewGroup) indicator.getParent()).removeView(indicator);
        }
    }

    // ------------------------------------------------------------ 边缘自动滚动

    private void updateEdgeState(float pointerY) {
        if (scrollView == null) {
            return;
        }
        int[] loc = new int[2];
        scrollView.getLocationOnScreen(loc);
        int h = scrollView.getHeight();
        if (h <= 0) {
            return;
        }
        float edge = dp(EDGE_DP);
        int dir = 0;
        float dist = 0f;
        float topBoundary = loc[1] + edge;
        float bottomBoundary = loc[1] + h - edge;
        if (pointerY < topBoundary) {
            dir = -1;
            dist = Math.min(edge, topBoundary - pointerY);
        } else if (pointerY > bottomBoundary) {
            dir = 1;
            dist = Math.min(edge, pointerY - bottomBoundary);
        }
        if (dir != edgeDir) {
            edgeDir = dir;
            edgeSince = System.currentTimeMillis();
            scrollFrac = 0f;
        }
        edgeDist = dist;
        if (edgeDir != 0 && !scrollScheduled) {
            scrollScheduled = true;
            main.postDelayed(scrollRunnable, TICK_MS);
        }
    }

    private final Runnable scrollRunnable = new Runnable() {
        @Override
        public void run() {
            scrollScheduled = false;
            if (!dragging || edgeDir == 0 || scrollView == null) {
                return;
            }
            long now = System.currentTimeMillis();
            long wait = edgeSince + EDGE_DELAY_MS - now;
            if (wait > 0) {
                scrollScheduled = true;
                main.postDelayed(this, wait);
                return;
            }
            float edge = dp(EDGE_DP);
            float ratio = edge <= 0 ? 0f : Math.max(0f, Math.min(1f, edgeDist / edge));
            float speedDp = 6f + 12f * ratio;
            scrollFrac += edgeDir * speedDp * density;
            int dy = (int) scrollFrac;
            scrollFrac -= dy;
            if (dy != 0) {
                int before = scrollView.getScrollY();
                scrollView.scrollBy(0, dy);
                int actual = scrollView.getScrollY() - before;
                if (actual != 0 && dragFrame != null) {
                    dragFrame.setTranslationY(dragFrame.getTranslationY() + actual);
                    computeTarget(lastPointerY);
                }
            }
            if (dragging && edgeDir != 0) {
                scrollScheduled = true;
                main.postDelayed(this, TICK_MS);
            }
        }
    };

    // ------------------------------------------------------------ 收尾

    private void finishDrag(boolean commit) {
        if (!dragging) {
            return;
        }
        boolean changed = hasTarget && targetZone != null
                && !(targetZone.equals(origZone) && targetIndex == origIndex);
        String dropKey = dragKey;
        String dropZone = targetZone;
        int dropIndex = targetIndex;

        dragging = false;
        scrollScheduled = false;
        edgeDir = 0;
        main.removeCallbacks(scrollRunnable);
        removeIndicator();
        // 复位所有条目位移/层级（位移动画取消后立即归零，避免残留）
        for (ComponentHost.Entry e : host.entries()) {
            e.wrapper.animate().cancel();
            e.wrapper.setTranslationY(0f);
            e.wrapper.setTranslationZ(0f);
            e.wrapper.setAlpha(1f);
        }
        if (dragFrame != null) {
            dragFrame.setTranslationY(0f);
            dragFrame.setTranslationZ(0f);
            dragFrame.setAlpha(1f);
            dragFrame.requestDisallowInterceptTouchEvent(false);
        }
        dragFrame = null;
        dragKey = null;
        hasTarget = false;
        targetZone = null;
        targetIndex = 0;

        if (commit && changed && dropZone != null && callback != null) {
            callback.onDrop(dropKey, dropZone, dropIndex);
        }
    }

    private int dp(int value) {
        return (int) (value * density + 0.5f);
    }
}
