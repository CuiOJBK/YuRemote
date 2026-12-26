package com.yu.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 动态宿区宿主（方案 B §4.3）：按页面配置装配绿组件、异常隔离、状态分发与回放、编辑态条目包装器与触摸拦截。
 * 所有方法主线程调用；组件/控制器异常只影响自身（显示占位并记日志）。
 */
final class ComponentHost {

    private static final String TAG = "YuLayout";
    /** 测试钩子：adb 通过启动 Intent extra 指定某 key，下一次装配时强制其 attach 抛异常一次（A-20）。 */
    static final String TEST_FAIL_ATTACH_EXTRA = "yu_layout_test_fail_attach";
    private static String failAttachOnceKey;

    static void setTestFailAttachOnceKey(String key) {
        failAttachOnceKey = key;
    }

    /** 编辑层回调（LayoutEditController 实现）。 */
    interface EditCallback {
        void onRemove(String key);

        void onMoveDirection(String key, int dir);

        /** 常态长按绿组件（≥600ms）进入编辑。 */
        void onLongPressNormal(String key);

        /** 编辑态条目触摸（除右上角浮层按钮外的区域）：由拖拽助手处理长按起拖/跟手/落位。 */
        void onEditItemTouch(EditFrame frame, String key, MotionEvent ev);
    }

    /** 组件片段顶部间距（附录 A.2，dp）：按 key 固定，非默认位置沿用。 */
    private static final Map<String, Integer> TOP_MARGIN_DP = new LinkedHashMap<String, Integer>();

    static {
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_MODEL_STORE, 12);
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_DEVICE_ADMIN, 12);
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_WEB_CONSOLE, 0);
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_DEVICE_STATUS, 12);
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_RUN_DETAILS, 12);
        // 与基线对齐（附录 A.2 注：偏差以基线为准）：原设备页「操作日志」标题 marginTop=18dp；
        // 片段内部不再自带 18dp，统一由 wrapper 给 18dp（避免 12+18 双重间距）
        TOP_MARGIN_DP.put(ComponentRegistry.KEY_LOG, 18);
    }

    /** Android 侧 store 构造：独立 SharedPreferences("yu_layout")，同步 commit。 */
    static LayoutConfigStore createStore(Context context) {
        final SharedPreferences sp = context.getApplicationContext()
                .getSharedPreferences(LayoutConfigStore.PREFS_NAME, Context.MODE_PRIVATE);
        return new LayoutConfigStore(new LayoutConfigStore.Prefs() {
            @Override
            public String read(String key) {
                return sp.getString(key, null);
            }

            @Override
            public boolean write(String key, String value) {
                return sp.edit().putString(key, value).commit();
            }
        });
    }

    /** 单个已装配条目（编辑层/拖拽助手可见）。 */
    static final class Entry {
        final String key;
        final String zoneId;
        final EditFrame wrapper;
        View contentRoot;
        ComponentController controller;
        boolean attached;
        boolean failed;

        Entry(String key, String zoneId, EditFrame wrapper) {
            this.key = key;
            this.zoneId = zoneId;
            this.wrapper = wrapper;
        }
    }

    /**
     * 条目包装器：常态仅承载组件 View（不拦截事件，长按进入编辑由页面级触摸分发判定）；
     * 编辑态显示虚线框/浮层按钮，拦截非浮层区域触摸（不向子 View 分发点击），并把触摸交给拖拽助手。
     */
    static final class EditFrame extends FrameLayout {
        final ComponentHost host;
        final String key;
        LinearLayout overlay;
        TextView removeButton;
        TextView upButton;
        TextView downButton;
        boolean editChrome;
        private boolean touchOnOverlay;

        EditFrame(ComponentHost host, String key) {
            super(host.context);
            this.host = host;
            this.key = key;
            setClipChildren(false);
            setClipToPadding(false);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (host.editMode) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    touchOnOverlay = isOnOverlay(ev);
                }
                if (touchOnOverlay) {
                    boolean r = super.dispatchTouchEvent(ev);
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        touchOnOverlay = false;
                    }
                    return r;
                }
                EditCallback cb = host.editCallback;
                if (cb != null) {
                    cb.onEditItemTouch(this, key, ev);
                }
                return true;
            }
            // 常态：不拦截，组件正常点击/滑动；常态长按由页面级触摸分发（LayoutEditController.onPageTouch）统一判定，
            // 避免非可点击组件把事件交给 ScrollView 后 wrapper 收不到 MOVE/UP/CANCEL 导致定时器残留误进编辑态
            return super.dispatchTouchEvent(ev);
        }

        private boolean isOnOverlay(MotionEvent ev) {
            if (overlay == null || overlay.getVisibility() != VISIBLE) {
                return false;
            }
            int[] loc = new int[2];
            overlay.getLocationOnScreen(loc);
            int x = (int) ev.getRawX();
            int y = (int) ev.getRawY();
            return x >= loc[0] && x <= loc[0] + overlay.getWidth()
                    && y >= loc[1] && y <= loc[1] + overlay.getHeight();
        }

        void applyChrome(boolean edit, boolean upEnabled, boolean downEnabled) {
            editChrome = edit;
            if (edit) {
                setBackgroundResource(R.drawable.bg_layout_edit_frame);
                int pad = host.dp(2);
                setPadding(pad, pad, pad, pad);
                if (overlay != null) {
                    overlay.setVisibility(VISIBLE);
                }
                updateMoveButtons(upEnabled, downEnabled);
            } else {
                setBackground(null);
                setPadding(0, 0, 0, 0);
                if (overlay != null) {
                    overlay.setVisibility(GONE);
                }
                if (getTranslationY() != 0f) {
                    setTranslationY(0f);
                }
                setTranslationZ(0f);
                setAlpha(1f);
            }
        }

        void updateMoveButtons(boolean upEnabled, boolean downEnabled) {
            if (upButton != null) {
                upButton.setEnabled(upEnabled);
                upButton.setAlpha(upEnabled ? 1f : 0.35f);
            }
            if (downButton != null) {
                downButton.setEnabled(downEnabled);
                downButton.setAlpha(downEnabled ? 1f : 0.35f);
            }
        }
    }

    private final String pageId;
    private final LinkedHashMap<String, ViewGroup> zones;
    private final HostEnv env;
    private final LayoutConfigStore store;
    final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final List<Entry> entries = new ArrayList<Entry>();
    private final Map<String, TextView> placeholders = new LinkedHashMap<String, TextView>();
    private final Map<String, Integer> layoutCache = new LinkedHashMap<String, Integer>();

    private EditCallback editCallback;
    private boolean editMode;
    private boolean disposed;
    private boolean hasState;
    private JSONObject lastPayload;
    private String lastError;
    private String lastBaseUrl;

    ComponentHost(String pageId, Map<String, ViewGroup> zones, HostEnv env, LayoutConfigStore store) {
        this.pageId = pageId;
        this.env = env;
        this.store = store;
        this.context = env.context();
        this.zones = new LinkedHashMap<String, ViewGroup>();
        for (Map.Entry<String, ViewGroup> e : zones.entrySet()) {
            this.zones.put(e.getKey(), e.getValue());
            e.getValue().setClipChildren(false);
            e.getValue().setClipToPadding(false);
        }
    }

    String pageId() {
        return pageId;
    }

    boolean isEditMode() {
        return editMode;
    }

    void setEditCallback(EditCallback callback) {
        this.editCallback = callback;
    }

    EditCallback editCallback() {
        return editCallback;
    }

    LayoutConfigStore store() {
        return store;
    }

    HostEnv env() {
        return env;
    }

    ViewGroup zoneView(String zoneId) {
        return zones.get(zoneId);
    }

    List<String> zoneIds() {
        return new ArrayList<String>(zones.keySet());
    }

    List<Entry> entries() {
        return entries;
    }

    List<String> itemKeysIn(String zoneId) {
        List<String> out = new ArrayList<String>();
        for (Entry e : entries) {
            if (e.zoneId.equals(zoneId)) {
                out.add(e.key);
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 装配

    void install() {
        if (disposed) {
            return;
        }
        LayoutConfigStore.LoadResult result = store.load(pageId);
        logLoadResult(result);
        LayoutConfig config = result.cfg;
        List<String> pageZoneOrder = ComponentRegistry.zoneOrder(pageId);
        for (Map.Entry<String, ViewGroup> ze : zones.entrySet()) {
            String zoneId = ze.getKey();
            ViewGroup zone = ze.getValue();
            List<String> keys = config.zone(zoneId);
            boolean firstZone = pageZoneOrder.indexOf(zoneId) == 0;
            int renderedIndex = 0;
            for (String key : keys) {
                ComponentRegistry.Def def = ComponentRegistry.def(key);
                if (def == null || !def.allowedOn(pageId)) {
                    // 未知 key（C4）与白名单外 key：保留在配置里，跳过渲染
                    continue;
                }
                // 页面首个槽位 = 配置中第一个宿区的第一项；只有该位置允许 web_console 保持 0 顶距（原设备页默认外观）
                renderEntry(zoneId, zone, def, firstZone && renderedIndex == 0);
                renderedIndex++;
            }
            maybeAddPlaceholder(zoneId);
        }
        if (hasState) {
            dispatchToControllers(lastPayload, lastError, lastBaseUrl);
        }
    }

    private void logLoadResult(LayoutConfigStore.LoadResult result) {
        StringBuilder sb = new StringBuilder("布局配置[").append(pageId).append("]：来源=")
                .append(result.source.name());
        if (result.migrated) {
            sb.append("，已按版本迁移");
        }
        if (result.futureVersion) {
            sb.append("，未来版本只读不回写");
        }
        if (!result.corrections.isEmpty()) {
            sb.append("，corrections=").append(result.corrections.size()).append("(")
                    .append(summarizeCorrections(result.corrections)).append(")");
        }
        log(sb.toString());
        if (result.source == LayoutConfigStore.Source.DEFAULT) {
            log(context.getString(R.string.layout_restored_default));
        }
        if (result.source != LayoutConfigStore.Source.MAIN) {
            Log.w(TAG, "配置回退 page=" + pageId + " source=" + result.source
                    + " corrections=" + result.corrections);
        }
        if (result.futureVersion) {
            Log.w(TAG, "配置来自更新版本 page=" + pageId + " v=" + result.cfg.version());
        }
    }

    private static String summarizeCorrections(List<String> corrections) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (String c : corrections) {
            int i = c == null ? -1 : c.indexOf(':');
            String code = i > 0 ? c.substring(0, i) : String.valueOf(c);
            Integer n = counts.get(code);
            counts.put(code, n == null ? 1 : n + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('×').append(e.getValue());
        }
        return sb.toString();
    }

    private int layoutResFor(ComponentRegistry.Def def) {
        Integer cached = layoutCache.get(def.key);
        if (cached != null) {
            return cached;
        }
        Resources res = context.getResources();
        int id = res.getIdentifier(def.layoutName, "layout", context.getPackageName());
        layoutCache.put(def.key, id);
        return id;
    }

    String displayName(String key) {
        ComponentRegistry.Def def = ComponentRegistry.def(key);
        if (def == null) {
            return key == null ? "" : key;
        }
        Resources res = context.getResources();
        int id = res.getIdentifier(def.displayNameRes, "string", context.getPackageName());
        return id != 0 ? res.getString(id) : def.key;
    }

    private void renderEntry(String zoneId, ViewGroup zone, ComponentRegistry.Def def, boolean pageTopSlot) {
        String key = def.key;
        EditFrame wrapper = new EditFrame(this, key);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        Integer margin = TOP_MARGIN_DP.get(key);
        int marginDp = margin == null ? 12 : margin;
        // web_console 原为设备页首项（附表 A.2 顶距 0）：仅当它仍位于页面首个槽位时保持 0；
        // 被加到首页其他组件之后 / 设备页 lower 等非首槽位时与其他组件一致留 12dp 顶距，避免上下紧贴。
        if (ComponentRegistry.KEY_WEB_CONSOLE.equals(key) && !pageTopSlot) {
            marginDp = 12;
        }
        lp.topMargin = dp(marginDp);
        wrapper.setLayoutParams(lp);
        Entry entry = new Entry(key, zoneId, wrapper);
        zone.addView(wrapper);

        try {
            int layoutRes = layoutResFor(def);
            if (layoutRes == 0) {
                throw new IllegalStateException("缺少组件片段布局：" + def.layoutName);
            }
            View root = LayoutInflater.from(context).inflate(layoutRes, wrapper, false);
            wrapper.addView(root, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            entry.contentRoot = root;
            if (failAttachOnceKey != null && failAttachOnceKey.equals(key)) {
                failAttachOnceKey = null;
                throw new RuntimeException("测试钩子：强制组件 attach 异常（" + key + "）");
            }
            ComponentController controller = createController(key);
            if (controller == null) {
                throw new IllegalStateException("未注册控制器：" + key);
            }
            entry.controller = controller;
            controller.onAttach(env, root);
            entry.attached = true;
        } catch (Exception e) {
            failEntry(entry, wrapper, def, e);
        }
        if (editMode) {
            attachOverlay(entry);
            wrapper.applyChrome(true, upEnabled(key), downEnabled(key));
        }
        entries.add(entry);
    }

    private void failEntry(Entry entry, EditFrame wrapper, ComponentRegistry.Def def, Exception e) {
        Log.w(TAG, "组件装配失败 key=" + def.key, e);
        log("组件装配失败 key=" + def.key + " " + e.getClass().getSimpleName());
        if (entry.controller != null) {
            try {
                entry.controller.onDetach();
            } catch (Exception ignored) {
            }
        }
        entry.controller = null;
        entry.attached = false;
        entry.failed = true;
        if (wrapper.getChildCount() > 0) {
            wrapper.removeAllViews();
        }
        TextView placeholder = new TextView(context);
        placeholder.setText(context.getString(R.string.layout_component_failed, displayName(def.key)));
        placeholder.setTextColor(ThemeKit.color(context, R.attr.yu_text_secondary));
        placeholder.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        placeholder.setPadding(dp(12), dp(12), dp(12), dp(12));
        placeholder.setBackgroundResource(R.drawable.bg_card);
        wrapper.addView(placeholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        entry.contentRoot = placeholder;
    }

    private static ComponentController createController(String key) {
        if (ComponentRegistry.KEY_LOG.equals(key)) {
            return new LogComponent();
        }
        if (ComponentRegistry.KEY_WEB_CONSOLE.equals(key)) {
            return new WebConsoleComponent();
        }
        if (ComponentRegistry.KEY_MODEL_STORE.equals(key)) {
            return new ModelStoreComponent();
        }
        if (ComponentRegistry.KEY_DEVICE_ADMIN.equals(key)) {
            return new DeviceAdminComponent();
        }
        if (ComponentRegistry.KEY_RUN_DETAILS.equals(key)) {
            return new RunDetailsComponent();
        }
        if (ComponentRegistry.KEY_DEVICE_STATUS.equals(key)) {
            return new DeviceStatusComponent();
        }
        return null;
    }

    private boolean upEnabled(String key) {
        return LayoutConfigRules.nextDirection(store.current(pageId), pageId, key, -1) != null;
    }

    private boolean downEnabled(String key) {
        return LayoutConfigRules.nextDirection(store.current(pageId), pageId, key, 1) != null;
    }

    private void maybeAddPlaceholder(String zoneId) {
        ViewGroup zone = zones.get(zoneId);
        if (zone == null) {
            return;
        }
        if (zone.getChildCount() > 0) {
            placeholders.remove(zoneId);
            return;
        }
        TextView tv = new TextView(context);
        tv.setText(editMode ? R.string.layout_zone_empty_edit : R.string.layout_zone_empty_normal);
        tv.setTextColor(ThemeKit.color(context, R.attr.yu_text_secondary));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(14), dp(8), dp(14));
        zone.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        placeholders.put(zoneId, tv);
    }

    private void refreshPlaceholders() {
        for (Map.Entry<String, TextView> e : placeholders.entrySet()) {
            e.getValue().setText(editMode ? R.string.layout_zone_empty_edit
                    : R.string.layout_zone_empty_normal);
        }
    }

    // ------------------------------------------------------------ 编辑态浮层

    private void attachOverlay(final Entry entry) {
        EditFrame frame = entry.wrapper;
        if (frame.overlay != null) {
            return;
        }
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setClipChildren(false);
        bar.setClickable(true); // 浮层条空白区域不透传到组件

        TextView remove = makeOverlayButton(context.getString(R.string.layout_edit_remove), true);
        TextView up = makeOverlayButton(context.getString(R.string.glyph_up), false);
        up.setContentDescription(context.getString(R.string.layout_edit_move_up));
        TextView down = makeOverlayButton(context.getString(R.string.glyph_down), false);
        down.setContentDescription(context.getString(R.string.layout_edit_move_down));

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        bar.addView(remove, p);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        arrowLp.setMarginStart(dp(4));
        bar.addView(up, arrowLp);
        LinearLayout.LayoutParams arrowLp2 = new LinearLayout.LayoutParams(dp(40), dp(40));
        arrowLp2.setMarginStart(dp(4));
        bar.addView(down, arrowLp2);

        remove.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editCallback != null) {
                    editCallback.onRemove(entry.key);
                }
            }
        });
        up.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editCallback != null) {
                    editCallback.onMoveDirection(entry.key, -1);
                }
            }
        });
        down.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editCallback != null) {
                    editCallback.onMoveDirection(entry.key, 1);
                }
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.topMargin = dp(2);
        lp.rightMargin = dp(2);
        frame.addView(bar, lp);
        frame.overlay = bar;
        frame.removeButton = remove;
        frame.upButton = up;
        frame.downButton = down;
        bar.setVisibility(editMode ? View.VISIBLE : View.GONE);
    }

    private TextView makeOverlayButton(String text, boolean wrap) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(ThemeKit.color(context, R.attr.yu_accent));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_button_ghost);
        tv.setClickable(true);
        tv.setFocusable(true);
        if (wrap) {
            tv.setMinWidth(dp(40));
            tv.setPadding(dp(8), 0, dp(8), 0);
        }
        return tv;
    }

    void setEditMode(boolean editable) {
        if (editMode == editable) {
            return;
        }
        editMode = editable;
        for (Entry entry : entries) {
            if (editable) {
                attachOverlay(entry);
                entry.wrapper.applyChrome(true, upEnabled(entry.key), downEnabled(entry.key));
            } else {
                entry.wrapper.applyChrome(false, false, false);
            }
        }
        refreshPlaceholders();
    }

    // ------------------------------------------------------------ 状态 / 生命周期 / 重装

    void dispatchState(JSONObject payload, String error, String baseUrl) {
        if (payload == null && error == null) {
            return;
        }
        hasState = true;
        lastPayload = payload;
        lastError = error;
        lastBaseUrl = baseUrl;
        dispatchToControllers(payload, error, baseUrl);
    }

    private void dispatchToControllers(JSONObject payload, String error, String baseUrl) {
        List<Entry> snapshot = new ArrayList<Entry>(entries);
        for (Entry entry : snapshot) {
            if (entry.controller == null || !entry.attached || entry.failed) {
                continue;
            }
            try {
                entry.controller.onState(payload, error, baseUrl);
            } catch (Exception e) {
                Log.w(TAG, "onState 异常 key=" + entry.key, e);
                log("组件状态刷新失败 key=" + entry.key + " " + e.getClass().getSimpleName());
            }
        }
    }

    void dispatchResume() {
        List<Entry> snapshot = new ArrayList<Entry>(entries);
        for (Entry entry : snapshot) {
            if (entry.controller == null || !entry.attached || entry.failed) {
                continue;
            }
            try {
                entry.controller.onResume();
            } catch (Exception e) {
                Log.w(TAG, "onResume 异常 key=" + entry.key, e);
            }
        }
    }

    void dispatchPause() {
        List<Entry> snapshot = new ArrayList<Entry>(entries);
        for (Entry entry : snapshot) {
            if (entry.controller == null || !entry.attached || entry.failed) {
                continue;
            }
            try {
                entry.controller.onPause();
            } catch (Exception e) {
                Log.w(TAG, "onPause 异常 key=" + entry.key, e);
            }
        }
    }

    private void detachAllControllers() {
        for (Entry entry : entries) {
            if (entry.controller != null) {
                try {
                    entry.controller.onDetach();
                } catch (Exception e) {
                    Log.w(TAG, "onDetach 异常 key=" + entry.key, e);
                }
            }
            entry.controller = null;
            entry.attached = false;
        }
    }

    /** 重装：旧条目 onDetach → 清空各宿区 → 重新 install（并在末尾回放最近 state）；不保留组件 View。 */
    void reload() {
        if (disposed) {
            return;
        }
        detachAllControllers();
        entries.clear();
        placeholders.clear();
        for (ViewGroup zone : zones.values()) {
            zone.removeAllViews();
        }
        install();
    }

    /** 页面销毁：解绑全部控制器并清引用。 */
    void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        detachAllControllers();
        entries.clear();
        placeholders.clear();
        for (ViewGroup zone : zones.values()) {
            zone.removeAllViews();
        }
        editCallback = null;
    }

    // ------------------------------------------------------------ 工具

    int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    void log(String line) {
        if (env != null) {
            env.log(line);
        }
    }
}
