import io

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(p, encoding='utf-8').read()
orig = s

# ---------- imports ----------
if 'import android.app.AlertDialog;' not in s:
    s = s.replace('import android.app.Activity;',
                  'import android.app.Activity;\nimport android.app.AlertDialog;', 1)
if 'import android.widget.LinearLayout;' not in s:
    s = s.replace('import android.widget.ListView;',
                  'import android.widget.LinearLayout;\nimport android.widget.ListView;', 1) \
        if 'import android.widget.ListView;' in s else s.replace(
                  'import android.widget.EditText;',
                  'import android.widget.EditText;\nimport android.widget.LinearLayout;', 1)
if 'import android.widget.ScrollView;' not in s:
    s = s.replace('import android.widget.TextView;',
                  'import android.widget.ScrollView;\nimport android.widget.TextView;', 1)
if 'import java.util.Collections;' not in s:
    s = s.replace('import java.util.ArrayList;',
                  'import java.util.ArrayList;\nimport java.util.Collections;\nimport java.util.Comparator;\nimport java.util.LinkedHashMap;\nimport java.util.Map;', 1)

# ---------- fields ----------
if 'private TextView switchModelButton;' not in s:
    s = s.replace('    private TextView localHint;',
                  '''    private TextView localHint;
    private TextView switchModelButton;
    /** 最近一次 /api/state 的整包数据，用于取模型列表。 */
    private JSONObject lastPayload;
    private String currentModelId = "";''', 1)

# ---------- bind ----------
if 'switchModelButton = (TextView) findViewById(R.id.switchModelButton);' not in s:
    s = s.replace('        localHint = (TextView) findViewById(R.id.localHint);',
                  '''        localHint = (TextView) findViewById(R.id.localHint);
        switchModelButton = (TextView) findViewById(R.id.switchModelButton);''', 1)

# ---------- click ----------
if 'showModelPicker();' not in s:
    s = s.replace('''        findViewById(R.id.scanEntryButton).setOnClickListener(new View.OnClickListener() {''',
                  '''        switchModelButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                showModelPicker();
            }
        });

        findViewById(R.id.scanEntryButton).setOnClickListener(new View.OnClickListener() {''', 1)

# ---------- renderStatus 记录整包 + 按 config.model_id 显示 ----------
if 'lastPayload = payload;' not in s:
    s = s.replace('''        JSONObject runtime = payload.optJSONObject("state");
        if (runtime == null) {
            statusText.setText("状态异常");
            statusDetail.setText("返回数据缺少 state 字段");
            setDot(0xFFD9536A);
            return;
        }
        applyRuntime(runtime);''',
'''        lastPayload = payload;
        JSONObject runtime = payload.optJSONObject("state");
        if (runtime == null) {
            statusText.setText("状态异常");
            statusDetail.setText("返回数据缺少 state 字段");
            setDot(0xFFD9536A);
            return;
        }
        applyRuntime(runtime);
        renderModelName(payload);''', 1)

# ---------- fetchState 里去掉重复的 applyRuntime ----------
if '''                            renderStatus(stateData);
                            JSONObject runtime = stateData.optJSONObject("state");
                            if (runtime != null) {
                                applyRuntime(runtime);
                            }''' in s:
    s = s.replace('''                            renderStatus(stateData);
                            JSONObject runtime = stateData.optJSONObject("state");
                            if (runtime != null) {
                                applyRuntime(runtime);
                            }''', '''                            renderStatus(stateData);''', 1)

# ---------- 新方法 ----------
methods = '''    // ------------------------------------------------------------ 模型切换

    /** 当前模型行：优先显示 config.model_id 对应的 display_name，切换后立即生效。 */
    private void renderModelName(JSONObject payload) {
        if (payload == null) {
            return;
        }
        String selectedId = "";
        JSONObject config = payload.optJSONObject("config");
        if (config != null) {
            selectedId = config.optString("model_id", "");
        }
        if (!TextUtils.isEmpty(selectedId)) {
            currentModelId = selectedId;
        }
        String label = "";
        org.json.JSONArray models = payload.optJSONArray("models");
        if (models != null && !TextUtils.isEmpty(selectedId)) {
            for (int i = 0; i < models.length(); i++) {
                JSONObject item = models.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                if (selectedId.equals(item.optString("id"))) {
                    label = item.optString("display_name", selectedId);
                    break;
                }
            }
        }
        if (TextUtils.isEmpty(label)) {
            JSONObject runtime = payload.optJSONObject("state");
            JSONObject detection = runtime == null ? null : runtime.optJSONObject("detection");
            if (detection != null) {
                label = detection.optString("model_name", "");
            }
            if (TextUtils.isEmpty(label)) {
                label = selectedId;
            }
        }
        if (!TextUtils.isEmpty(label)) {
            modelValue.setText(label);
        }
    }

    /** 模型选择弹窗：按游戏名分组，只显示模型名。 */
    private void showModelPicker() {
        JSONObject payload = lastPayload;
        if (payload == null) {
            toast("尚未获取到模型列表，请稍后重试");
            return;
        }
        org.json.JSONArray models = payload.optJSONArray("models");
        if (models == null || models.length() == 0) {
            toast("设备上没有可用模型");
            return;
        }

        final Map<String, List<ModelItem>> groups = new LinkedHashMap<String, List<ModelItem>>();
        for (int i = 0; i < models.length(); i++) {
            JSONObject item = models.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.optString("id", "");
            String name = item.optString("display_name", "");
            if (id.isEmpty()) {
                continue;
            }
            if (name.isEmpty()) {
                name = id;
            }
            if (!item.optBoolean("enabled", true)) {
                continue;
            }
            String game = normalizeGame(item.optString("game_profile", ""));
            List<ModelItem> list = groups.get(game);
            if (list == null) {
                list = new ArrayList<ModelItem>();
                groups.put(game, list);
            }
            list.add(new ModelItem(id, name));
        }
        if (groups.isEmpty()) {
            toast("设备上没有可用模型");
            return;
        }

        List<String> gameNames = new ArrayList<String>(groups.keySet());
        Collections.sort(gameNames, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int rankA = gameRank(a);
                int rankB = gameRank(b);
                if (rankA != rankB) {
                    return rankA - rankB;
                }
                return a.compareTo(b);
            }
        });

        LinearLayout container = new LinearLayout(this);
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
        dialog.show();
    }

    /** 调 POST /api/models/select 切换模型。 */
    private void switchModel(final ModelItem item) {
        if (item.id.equals(currentModelId)) {
            return;
        }
        statusDetail.setText("切换模型：" + item.name);
        log("切换模型：" + item.name);
        netPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ApiClient activeClient = client;
                    activeClient.selectModel(item.id);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            currentModelId = item.id;
                            modelValue.setText(item.name);
                            toast("已切换：" + item.name);
                            log("切换成功：" + item.name + "（" + item.id + "）");
                            fetchState();
                        }
                    });
                } catch (final ApiClient.ApiException e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("切换失败：" + e.getMessage());
                            log("切换失败 [" + e.status() + "] " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    /** 游戏名归一：cf → CF，generic → 通用。 */
    private static String normalizeGame(String raw) {
        String game = raw == null ? "" : raw.trim();
        if (game.isEmpty()) {
            return "未分类";
        }
        if ("generic".equalsIgnoreCase(game)) {
            return "通用";
        }
        if (game.toLowerCase().startsWith("cf")) {
            return "CF" + game.substring(2);
        }
        return game;
    }

    /** 分组顺序与网页端筛选标签一致。 */
    private static int gameRank(String game) {
        if ("三角洲".equals(game)) {
            return 1;
        }
        if ("三角洲大战场".equals(game)) {
            return 2;
        }
        if ("瓦".equals(game)) {
            return 3;
        }
        if ("CF".equals(game)) {
            return 4;
        }
        if ("CF生化".equals(game)) {
            return 5;
        }
        if ("通用".equals(game)) {
            return 6;
        }
        return 99;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 弹窗里的一行模型。 */
    private static final class ModelItem {
        final String id;
        final String name;

        ModelItem(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

'''
if 'private void showModelPicker()' not in s:
    s = s.replace('    // ------------------------------------------------------------ 网络自动适配',
                  methods + '    // ------------------------------------------------------------ 网络自动适配', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('changed:', s != orig)
for k in ['switchModelButton', 'showModelPicker', 'selectModel', 'normalizeGame', 'lastPayload']:
    print(k, s.count(k))
