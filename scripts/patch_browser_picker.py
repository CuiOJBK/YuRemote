import io

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\WebConsoleActivity.java'
s = io.open(p, encoding='utf-8').read()
before = s

# 1) 常量与字段
if 'KEY_BROWSER' not in s:
    s = s.replace('''    private static final String KEY_BASE = "base_url";''',
                  '''    private static final String KEY_BASE = "base_url";
    /** 指定浏览器包名，空串表示使用系统默认。 */
    private static final String KEY_BROWSER = "browser_pkg";''', 1)

if 'private TextView browserButton;' not in s:
    s = s.replace('''    private TextView hostView;''',
                  '''    private TextView hostView;
    private TextView browserButton;''', 1)

# 2) 绑定与点击
if 'browserButton = (TextView) findViewById(R.id.wcBrowser);' not in s:
    s = s.replace('''        hostView = (TextView) findViewById(R.id.wcHost);''',
                  '''        hostView = (TextView) findViewById(R.id.wcHost);
        browserButton = (TextView) findViewById(R.id.wcBrowser);''', 1)

if 'showBrowserPicker();' not in s:
    s = s.replace('''        retry.setOnClickListener(new View.OnClickListener() {''',
'''        browserButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBrowserPicker();
            }
        });
        retry.setOnClickListener(new View.OnClickListener() {''', 1)

# 3) 原来的打开逻辑替换为可回退实现
old_open = '''        openBrowser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(homeUrl)));
                } catch (Exception e) {
                    toast("没有可用的浏览器");
                }
            }
        });'''
new_open = '''        openBrowser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openInBrowser();
            }
        });'''
if old_open in s:
    s = s.replace(old_open, new_open, 1)

# 4) 初始化时刷新按钮文案（在 showEngineWarning/load 之前）
s = s.replace('''        configureWebView();
        if (engineTooOld()) {''', '''        configureWebView();
        updateBrowserUi();
        if (engineTooOld()) {''', 1)

# 5) 浏览器相关实现，插到类尾辅助方法前
impl = '''
    // ------------------------------------------------------------ 浏览器选择

    private String browserPackage() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BROWSER, "");
    }

    private void setBrowserPackage(String pkg) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BROWSER, pkg).apply();
        updateBrowserUi();
    }

    private void updateBrowserUi() {
        if (browserButton == null || openBrowser == null) {
            return;
        }
        String pkg = browserPackage();
        if (pkg.isEmpty()) {
            browserButton.setText("浏览器：系统默认");
            browserButton.setTextColor(color(R.color.text_secondary));
            openBrowser.setText("用系统浏览器打开");
            return;
        }
        String label = labelOf(pkg);
        boolean available = isInstalled(pkg);
        browserButton.setText("浏览器：" + (available ? label : "已失效"));
        browserButton.setTextColor(color(available ? R.color.accent : R.color.danger));
        openBrowser.setText("用「" + (available ? label : "系统浏览器") + "」打开");
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String labelOf(String pkg) {
        try {
            android.content.pm.ApplicationInfo info =
                    getPackageManager().getApplicationInfo(pkg, 0);
            return String.valueOf(getPackageManager().getApplicationLabel(info));
        } catch (Exception e) {
            return pkg;
        }
    }

    /** 收集能打开 http 的浏览器（按包名去重）。 */
    private List<android.content.pm.ResolveInfo> resolveBrowsers() {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com"));
        List<android.content.pm.ResolveInfo> raw = getPackageManager()
                .queryIntentActivities(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        List<android.content.pm.ResolveInfo> out = new ArrayList<android.content.pm.ResolveInfo>();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<String>();
        for (android.content.pm.ResolveInfo ri : raw) {
            String pkg = ri.activityInfo == null ? null : ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) {
                continue;
            }
            out.add(ri);
        }
        return out;
    }

    private void openInBrowser() {
        String pkg = browserPackage();
        if (!pkg.isEmpty()) {
            if (!isInstalled(pkg)) {
                setBrowserPackage("");
                toast("指定的浏览器已卸载，已回退到系统默认浏览器");
            } else {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(homeUrl));
                intent.setPackage(pkg);
                try {
                    startActivity(intent);
                    return;
                } catch (Exception e) {
                    setBrowserPackage("");
                    toast("「" + labelOf(pkg) + "」无法打开网页，已回退到系统默认浏览器");
                }
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(homeUrl)));
        } catch (Exception e) {
            toast("设备上没有可用的浏览器，请先安装一个");
        }
    }

    private void showBrowserPicker() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("选择打开方式");
        title.setTextSize(15);
        title.setTextColor(color(R.color.text_primary));
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("选定后作为默认，下次直接用它打开；选「系统默认」恢复原行为。");
        hint.setTextSize(11);
        hint.setTextColor(color(R.color.text_secondary));
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(4);
        box.addView(hint, hintLp);

        String current = browserPackage();
        box.addView(browserRow(dialog, "", "系统默认", "交给系统的默认浏览器", current.isEmpty()));

        List<android.content.pm.ResolveInfo> list = resolveBrowsers();
        for (android.content.pm.ResolveInfo ri : list) {
            final String pkg = ri.activityInfo.packageName;
            String label = String.valueOf(ri.loadLabel(getPackageManager()));
            box.addView(browserRow(dialog, pkg, label, pkg, pkg.equals(current)));
        }
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("设备上没有检测到可用的浏览器");
            empty.setTextSize(12);
            empty.setTextColor(color(R.color.text_secondary));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            box.addView(empty, lp);
        }

        dialog.setContentView(box);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = w.getAttributes();
            params.dimAmount = 0.6f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setAttributes(params);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.88f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private View browserRow(final Dialog dialog, final String pkg, String label,
                            String subtitle, boolean selected) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_button_ghost);
        int v = dp(10);
        row.setPadding(dp(12), v, dp(12), v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(13);
        name.setTextColor(color(selected ? R.color.accent : R.color.text_primary));
        texts.addView(name);
        if (!subtitle.isEmpty()) {
            TextView sub = new TextView(this);
            sub.setText(subtitle);
            sub.setTextSize(10);
            sub.setTextColor(color(R.color.text_hint));
            texts.addView(sub);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            TextView mark = new TextView(this);
            mark.setText("● 当前");
            mark.setTextSize(11);
            mark.setTextColor(color(R.color.accent));
            row.addView(mark);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBrowserPackage(pkg);
                dialog.dismiss();
                toast(pkg.isEmpty() ? "已设为系统默认浏览器" : "已设为「" + labelOf(pkg) + "」");
            }
        });
        return row;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private int color(int res) {
        return getResources().getColor(res);
    }

'''
if 'showBrowserPicker' not in s:
    idx = s.rindex('    // ------------------------------------------------------------ 工具')
    s = s[:idx] + impl + s[idx:]

# 6) import 补齐
for imp, anchor in [
    ('import android.app.Dialog;', 'import android.app.Activity;'),
    ('import android.widget.LinearLayout;', 'import android.widget.ProgressBar;'),
]:
    if imp not in s:
        s = s.replace(anchor, anchor + '\n' + imp, 1)
if 'import java.util.ArrayList;' not in s:
    s = s.replace('import android.widget.Toast;', 'import android.widget.Toast;\n\nimport java.util.ArrayList;\nimport java.util.List;', 1)
if 'import android.graphics.drawable.ColorDrawable;' not in s:
    s = s.replace('import android.graphics.Bitmap;', 'import android.graphics.Bitmap;\nimport android.graphics.drawable.ColorDrawable;', 1)
if 'import android.view.Window;' not in s:
    s = s.replace('import android.view.ViewGroup;', 'import android.view.ViewGroup;\nimport android.view.Window;\nimport android.view.WindowManager;', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('changed:', s != before)
for k in ['KEY_BROWSER', 'showBrowserPicker', 'openInBrowser', 'resolveBrowsers']:
    print(k, s.count(k))
