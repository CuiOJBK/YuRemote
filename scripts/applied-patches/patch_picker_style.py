import io

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(p, encoding='utf-8').read()
orig = s

# ---------- imports ----------
if 'import android.app.Dialog;' not in s:
    s = s.replace('import android.app.AlertDialog;', 'import android.app.Dialog;', 1)
if 'import android.graphics.drawable.ColorDrawable;' not in s:
    s = s.replace('import android.graphics.drawable.GradientDrawable;',
                  'import android.graphics.drawable.ColorDrawable;\nimport android.graphics.drawable.GradientDrawable;', 1)
if 'import android.view.Window;' not in s:
    s = s.replace('import android.view.View;',
                  'import android.view.Gravity;\nimport android.view.View;\nimport android.view.Window;\nimport android.view.WindowManager;', 1)
if 'import android.widget.ImageView;' not in s:
    s = s.replace('import android.widget.EditText;',
                  'import android.widget.EditText;\nimport android.widget.ImageView;', 1)

old = '''        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(8), dp(2), dp(8), dp(6));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(container);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("切换模型")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();

        for (final String game : gameNames) {
            TextView header = new TextView(this);
            header.setText(game);
            header.setTextColor(0xFF7E948C);
            header.setTextSize(11);
            header.setPadding(dp(6), dp(12), dp(6), dp(4));
            container.addView(header);

            for (final ModelItem item : groups.get(game)) {
                TextView row = new TextView(this);
                row.setText(item.name);
                row.setTextSize(15);
                row.setPadding(dp(6), dp(11), dp(6), dp(11));
                boolean current = item.id.equals(currentModelId);
                // 当前模型只用颜色区分，不额外增加文字信息
                row.setTextColor(current ? 0xFF7FE3B8 : 0xFFE8F2ED);
                row.setBackgroundColor(current ? 0x1A7FE3B8 : 0x00000000);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        switchModel(item);
                    }
                });
                container.addView(row);
            }
        }
        dialog.show();'''

new = '''        final View content = getLayoutInflater().inflate(R.layout.dialog_model_picker, null);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);

        final LinearLayout groupsContainer = (LinearLayout) content.findViewById(R.id.pickerGroups);
        final ScrollView scroll = (ScrollView) content.findViewById(R.id.pickerScroll);
        TextView subtitle = (TextView) content.findViewById(R.id.pickerSubtitle);
        subtitle.setText("共 " + gameNames.size() + " 类 · " + totalCount + " 个模型");
        content.findViewById(R.id.pickerCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        int estimatedHeight = 0;
        boolean firstGroup = true;
        for (final String game : gameNames) {
            TextView header = new TextView(this);
            header.setText(game);
            header.setTextColor(0xFF7E948C);
            header.setTextSize(11);
            header.setPadding(dp(6), firstGroup ? dp(4) : dp(14), dp(6), dp(4));
            groupsContainer.addView(header);
            estimatedHeight += dp(firstGroup ? 26 : 36);
            firstGroup = false;

            for (final ModelItem item : groups.get(game)) {
                boolean current = item.id.equals(currentModelId);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(46));
                row.setPadding(dp(10), dp(6), dp(10), dp(6));
                row.setBackgroundResource(current
                        ? R.drawable.bg_model_row_current : R.drawable.bg_model_row);
                row.setClickable(true);

                TextView name = new TextView(this);
                name.setText(item.name);
                name.setTextSize(15);
                name.setTextColor(current ? 0xFF7FE3B8 : 0xFFE8F2ED);
                name.setMaxLines(1);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                LinearLayout.LayoutParams nameParams =
                        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(name, nameParams);

                if (current) {
                    ImageView check = new ImageView(this);
                    check.setImageResource(R.drawable.ic_check);
                    LinearLayout.LayoutParams checkParams =
                            new LinearLayout.LayoutParams(dp(18), dp(18));
                    checkParams.setMarginStart(dp(8));
                    row.addView(check, checkParams);
                }

                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rowParams.bottomMargin = dp(2);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dialog.dismiss();
                        switchModel(item);
                    }
                });
                groupsContainer.addView(row, rowParams);
                estimatedHeight += dp(48);
            }
        }

        // 列表超过 400dp 时固定高度，避免弹窗顶出屏幕
        int maxHeight = dp(400);
        scroll.getLayoutParams().height = Math.min(estimatedHeight + dp(8), maxHeight);

        dialog.show();

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.68f;
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setAttributes(params);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }'''

if old in s:
    s = s.replace(old, new, 1)

# totalCount 变量：统计过滤后的模型总数
if 'int totalCount = 0;' not in s:
    s = s.replace('''        List<String> gameNames = new ArrayList<String>(groups.keySet());''',
'''        int totalCount = 0;
        for (List<ModelItem> list : groups.values()) {
            totalCount += list.size();
        }

        List<String> gameNames = new ArrayList<String>(groups.keySet());''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('changed:', s != orig)
for k in ['dialog_model_picker', 'R.id.pickerGroups', 'ic_check', 'totalCount', 'AlertDialog']:
    print(k, s.count(k))
