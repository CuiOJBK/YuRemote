package com.yu.remote;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 布局编辑 · 添加组件选择器（方案 B §4.5/§3.4）：只列白名单内允许本页的组件；
 * 已在本页的置灰「已在当前页」；可添加的右侧「添加」，选中后回调 onPick(key)，不直接写配置。
 */
final class ComponentPickerDialog {

    interface Listener {
        void onPick(String key);
    }

    private final Context context;
    private final String pageId;
    private final List<String> existingKeys;
    private final Listener listener;

    ComponentPickerDialog(Context context, String pageId, List<String> existingKeys, Listener listener) {
        this.context = context;
        this.pageId = pageId;
        this.existingKeys = existingKeys;
        this.listener = listener;
    }

    void show() {
        final Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View content = View.inflate(context, R.layout.dialog_component_picker, null);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout list = (LinearLayout) content.findViewById(R.id.componentPickerList);
        TextView empty = (TextView) content.findViewById(R.id.componentPickerEmpty);
        list.removeAllViews();
        int count = 0;
        for (ComponentRegistry.Def def : ComponentRegistry.allowedOn(pageId)) {
            list.addView(buildRow(dialog, def, count));
            count++;
        }
        if (count == 0) {
            list.setVisibility(View.GONE);
            empty.setVisibility(View.VISIBLE);
        }
        content.findViewById(R.id.componentPickerCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.show();
    }

    private View buildRow(final Dialog dialog, final ComponentRegistry.Def def, int index) {
        final boolean added = existingKeys != null && existingKeys.contains(def.key);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_row);
        int padH = dp(12);
        int padV = dp(10);
        row.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (index > 0) {
            rowLp.topMargin = dp(8);
        }
        row.setLayoutParams(rowLp);

        LinearLayout left = new LinearLayout(context);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        left.setLayoutParams(leftLp);

        TextView name = new TextView(context);
        name.setText(displayName(def));
        name.setTextColor(ThemeKit.color(context, R.attr.yu_text_primary));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        left.addView(name);

        TextView source = new TextView(context);
        source.setText(sourceLabel(def));
        source.setTextColor(ThemeKit.color(context, R.attr.yu_text_secondary));
        source.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srcLp.topMargin = dp(2);
        left.addView(source, srcLp);

        if (def.pickerNoteRes != null && noteApplies(def)) {
            TextView note = new TextView(context);
            note.setText(stringRes(def.pickerNoteRes));
            note.setTextColor(ThemeKit.color(context, R.attr.yu_text_secondary));
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            noteLp.topMargin = dp(2);
            left.addView(note, noteLp);
        }
        row.addView(left);

        TextView action = new TextView(context);
        action.setText(added ? R.string.layout_picker_added : R.string.layout_picker_here);
        action.setTextColor(ThemeKit.color(context,
                added ? R.attr.yu_text_secondary : R.attr.yu_accent));
        action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        action.setPadding(dp(10), dp(6), 0, dp(6));
        row.addView(action);

        if (added) {
            row.setClickable(false);
            row.setAlpha(0.55f);
        } else {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    if (listener != null) {
                        listener.onPick(def.key);
                    }
                }
            });
        }
        return row;
    }

    private boolean noteApplies(ComponentRegistry.Def def) {
        if (def.pickerNoteMode == ComponentRegistry.NOTE_WHEN_HOME) {
            return ComponentRegistry.PAGE_HOME.equals(pageId);
        }
        if (def.pickerNoteMode == ComponentRegistry.NOTE_WHEN_NOT_DEVICE) {
            return !ComponentRegistry.PAGE_DEVICE.equals(pageId);
        }
        return false;
    }

    private String sourceLabel(ComponentRegistry.Def def) {
        if (pageId != null && pageId.equals(def.defaultPage)) {
            return context.getString(R.string.layout_picker_source_here);
        }
        if (ComponentRegistry.PAGE_HOME.equals(def.defaultPage)) {
            return context.getString(R.string.layout_picker_source_home);
        }
        return context.getString(R.string.layout_picker_source_device);
    }

    private String displayName(ComponentRegistry.Def def) {
        return stringRes(def.displayNameRes);
    }

    private String stringRes(String name) {
        Resources res = context.getResources();
        int id = res.getIdentifier(name, "string", context.getPackageName());
        return id != 0 ? res.getString(id) : name;
    }

    private int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
