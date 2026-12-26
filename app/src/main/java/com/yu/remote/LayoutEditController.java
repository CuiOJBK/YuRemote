package com.yu.remote;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 布局编辑控制器（方案 B §4.5/§3.4）：编辑态状态机、工具行切换、添加选择器、移除、▲/▼ 排序、
 * 恢复默认（确认弹窗）、返回键/pause/配置变化退出；并作为 ComponentHost.EditCallback 与 P2 拖拽落位回调。
 */
final class LayoutEditController implements ComponentHost.EditCallback, ComponentDragHelper.Callback {

    private final String pageId;
    private final ComponentHost host;
    private final LayoutConfigStore store;
    private final ComponentDragHelper dragHelper;

    private final TextView entryButton;
    private final TextView addButton;
    private final TextView resetButton;
    private final TextView doneButton;
    private final TextView hintText;
    private final ScrollView scrollView;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final int touchSlop;

    private boolean editing;
    /** 常态长按判定（页面级触摸分发）：候选组件 key / 按下坐标 / 是否已触发。 */
    private String pressCandidateKey;
    private float pressDownRawX;
    private float pressDownRawY;
    private boolean pressFired;

    LayoutEditController(String pageId, View editBar, ComponentHost host, LayoutConfigStore store,
                         ScrollView scrollView) {
        this.pageId = pageId;
        this.host = host;
        this.store = store;
        this.scrollView = scrollView;
        this.touchSlop = ViewConfiguration.get(host.context).getScaledTouchSlop();
        this.dragHelper = new ComponentDragHelper(host, scrollView, this);
        host.setEditCallback(this);

        entryButton = (TextView) editBar.findViewById(R.id.layoutEditEntryButton);
        addButton = (TextView) editBar.findViewById(R.id.layoutEditAddButton);
        resetButton = (TextView) editBar.findViewById(R.id.layoutEditResetButton);
        doneButton = (TextView) editBar.findViewById(R.id.layoutEditDoneButton);
        hintText = (TextView) editBar.findViewById(R.id.layoutEditHintText);

        entryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterEdit();
            }
        });
        doneButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitEdit();
            }
        });
        addButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onAdd();
            }
        });
        resetButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onReset();
            }
        });
        updateBar();
    }

    boolean isEditing() {
        return editing;
    }

    void enterEdit() {
        if (editing) {
            return;
        }
        editing = true;
        host.setEditMode(true);
        updateBar();
    }

    void exitEdit() {
        if (!editing) {
            return;
        }
        dragHelper.cancel();
        cancelNormalPress();
        editing = false;
        host.setEditMode(false);
        host.reload();
        updateBar();
    }

    // ------------------------------------------------------------ 常态长按进入编辑（页面级触摸分发）

    private final Runnable normalLongPress = new Runnable() {
        @Override
        public void run() {
            if (editing || pressCandidateKey == null || pressFired) {
                return;
            }
            String key = pressCandidateKey;
            pressCandidateKey = null;
            pressFired = true;
            onLongPressNormal(key);
        }
    };

    /**
     * Activity.dispatchTouchEvent 转发：常态下在页面级判定「长按任一绿组件 ≥600ms 进入编辑」；
     * 触摸位移超过 touchSlop（含 ScrollView 接管滑动）或抬起/取消即撤销计时，
     * 避免触摸起点落在非可点击组件上时 wrapper 收不到 MOVE/UP/CANCEL 而残留定时器误进编辑态。
     */
    void onPageTouch(MotionEvent ev) {
        if (editing) {
            return;
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelNormalPress();
            pressCandidateKey = findEntryKeyAt(ev.getRawX(), ev.getRawY());
            if (pressCandidateKey != null) {
                pressDownRawX = ev.getRawX();
                pressDownRawY = ev.getRawY();
                pressFired = false;
                uiHandler.postDelayed(normalLongPress, 600L);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (pressCandidateKey != null && !pressFired) {
                float dx = ev.getRawX() - pressDownRawX;
                float dy = ev.getRawY() - pressDownRawY;
                if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                    cancelNormalPress();
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelNormalPress();
        }
    }

    private void cancelNormalPress() {
        uiHandler.removeCallbacks(normalLongPress);
        pressCandidateKey = null;
        pressFired = false;
    }

    /** 屏幕坐标命中的绿组件条目 key（仅滚动区可视范围内；固定底栏/工具行不命中）。 */
    private String findEntryKeyAt(float rawX, float rawY) {
        if (scrollView != null) {
            int[] sLoc = new int[2];
            scrollView.getLocationOnScreen(sLoc);
            if (rawX < sLoc[0] || rawX > sLoc[0] + scrollView.getWidth()
                    || rawY < sLoc[1] || rawY > sLoc[1] + scrollView.getHeight()) {
                return null;
            }
        }
        int[] loc = new int[2];
        for (ComponentHost.Entry entry : host.entries()) {
            View wrapper = entry.wrapper;
            if (wrapper.getVisibility() != View.VISIBLE || wrapper.getWidth() <= 0) {
                continue;
            }
            wrapper.getLocationOnScreen(loc);
            if (rawX >= loc[0] && rawX <= loc[0] + wrapper.getWidth()
                    && rawY >= loc[1] && rawY <= loc[1] + wrapper.getHeight()) {
                return entry.key;
            }
        }
        return null;
    }

    /** 系统返回键：编辑态优先退出编辑（不退出页面），返回 true 表示已消费。 */
    boolean handleBack() {
        if (editing) {
            exitEdit();
            return true;
        }
        return false;
    }

    /** 页面 onPause / 配置变化时自动退出编辑（配置已落盘保留）。 */
    void onPause() {
        exitEdit();
    }

    void onConfigurationChanged() {
        dragHelper.cancel();
        exitEdit();
    }

    private void updateBar() {
        if (entryButton != null) {
            entryButton.setVisibility(editing ? View.GONE : View.VISIBLE);
        }
        if (addButton != null) {
            addButton.setVisibility(editing ? View.VISIBLE : View.GONE);
        }
        if (resetButton != null) {
            resetButton.setVisibility(editing ? View.VISIBLE : View.GONE);
        }
        if (doneButton != null) {
            doneButton.setVisibility(editing ? View.VISIBLE : View.GONE);
        }
        if (hintText != null) {
            hintText.setVisibility(editing ? View.VISIBLE : View.GONE);
        }
    }

    // ------------------------------------------------------------ 添加

    void onAdd() {
        if (!editing) {
            return;
        }
        LayoutConfig current = store.current(pageId);
        List<String> existing = new ArrayList<String>();
        for (List<String> zone : current.zones().values()) {
            existing.addAll(zone);
        }
        new ComponentPickerDialog(host.context, pageId, existing, new ComponentPickerDialog.Listener() {
            @Override
            public void onPick(String key) {
                addComponent(key);
            }
        }).show();
    }

    private void addComponent(String key) {
        if (!editing) {
            return;
        }
        LayoutConfig current = store.current(pageId);
        String zoneId = ComponentRegistry.targetZoneFor(pageId, key);
        LayoutConfigRules.OpResult r = LayoutConfigRules.add(current, pageId, key, zoneId);
        if (!apply(r, "add " + key)) {
            return;
        }
        toast(host.context.getString(R.string.layout_toast_added, host.displayName(key)));
    }

    // ------------------------------------------------------------ 移除 / 排序 / 恢复默认

    @Override
    public void onRemove(String key) {
        if (!editing) {
            return;
        }
        LayoutConfigRules.OpResult r = LayoutConfigRules.remove(store.current(pageId), pageId, key);
        if (!apply(r, "remove " + key)) {
            return;
        }
        toast(host.context.getString(R.string.layout_toast_removed, host.displayName(key)));
    }

    @Override
    public void onMoveDirection(String key, int dir) {
        if (!editing) {
            return;
        }
        LayoutConfig current = store.current(pageId);
        LayoutConfigRules.Target target = LayoutConfigRules.nextDirection(current, pageId, key, dir);
        if (target == null) {
            return;
        }
        LayoutConfigRules.OpResult r = LayoutConfigRules.move(current, pageId, key,
                target.zoneId, target.index);
        apply(r, "move " + key);
    }

    void onReset() {
        if (!editing) {
            return;
        }
        new AlertDialog.Builder(host.context)
                .setTitle(R.string.layout_reset_title)
                .setMessage(R.string.layout_reset_message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.layout_reset_confirm, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        resetConfirmed();
                    }
                })
                .show();
    }

    private void resetConfirmed() {
        if (!editing) {
            return;
        }
        LayoutConfig def = store.resetToDefault(pageId);
        if (def == null) {
            toast(host.context.getString(R.string.layout_save_failed));
            host.log("布局保存失败 reset");
            return;
        }
        host.reload();
        toast(host.context.getString(R.string.layout_toast_reset));
    }

    /** 校验/保存/重装统一收口：拒绝仅记日志；保存失败 toast 且不重装；成功 reload。 */
    private boolean apply(LayoutConfigRules.OpResult r, String what) {
        if (!r.ok) {
            host.log("布局操作被拒绝 " + what + "：" + r.reasonCode);
            return false;
        }
        if (!store.save(pageId, r.config)) {
            toast(host.context.getString(R.string.layout_save_failed));
            host.log("布局保存失败 " + what);
            return false;
        }
        host.reload();
        return true;
    }

    // ------------------------------------------------------------ EditCallback / Drag Callback

    @Override
    public void onLongPressNormal(String key) {
        if (!editing) {
            enterEdit();
        }
    }

    @Override
    public void onEditItemTouch(ComponentHost.EditFrame frame, String key, MotionEvent ev) {
        dragHelper.onTouch(frame, key, ev);
    }

    @Override
    public void onDrop(String key, String toZoneId, int toIndex) {
        if (!editing) {
            return;
        }
        LayoutConfigRules.OpResult r = LayoutConfigRules.move(store.current(pageId), pageId, key,
                toZoneId, toIndex);
        apply(r, "drag-move " + key);
    }

    private void toast(String message) {
        HostEnv env = host.env();
        if (env != null) {
            env.toast(message);
        }
    }
}
