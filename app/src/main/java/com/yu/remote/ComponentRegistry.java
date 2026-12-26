package com.yu.remote;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 页面组件注册表（方案 B 唯一权威来源，纯 Java 常量表，不 import android.*，可被 JVM 规则单测直接编译）：
 * 6 个绿组件的 key / 显示名资源名 / 允许宿主页面 / 默认归属区 / 选择器备注 / 片段布局名，
 * 以及两页的宿区顺序与默认配置清单（§5.1）。
 *
 * 资源 id 与控制器实例由 Android 侧 {@link ComponentHost} 按资源名与内部工厂解析。
 * key 命名规则：小写英文 + 下划线，一经发布永不复用、永不更名；显示名可改（文案资源）。
 */
final class ComponentRegistry {

    static final int SCHEMA_VERSION = 1;

    static final String PAGE_HOME = "home";
    static final String PAGE_DEVICE = "device";

    static final String ZONE_MAIN = "main";
    static final String ZONE_UPPER = "upper";
    static final String ZONE_LOWER = "lower";

    static final String KEY_LOG = "log";
    static final String KEY_WEB_CONSOLE = "web_console";
    static final String KEY_MODEL_STORE = "model_store";
    static final String KEY_DEVICE_ADMIN = "device_admin";
    static final String KEY_RUN_DETAILS = "run_details";
    static final String KEY_DEVICE_STATUS = "device_status";

    /** 选择器备注的显示时机（§5.1）。 */
    static final int NOTE_NEVER = 0;
    static final int NOTE_WHEN_NOT_DEVICE = 1; // 非设备页显示（模型仓库）
    static final int NOTE_WHEN_HOME = 2;       // 放首页时显示（设备状态卡）

    /** 单个组件定义（不可变）。 */
    static final class Def {
        final String key;
        /** 显示名文案资源名（strings 资源）。 */
        final String displayNameRes;
        final List<String> allowedPages;
        final String defaultPage;
        final String defaultZone;
        /** 选择器备注文案资源名，可为 null。 */
        final String pickerNoteRes;
        final int pickerNoteMode;
        /** 片段布局资源名（layout 资源）。 */
        final String layoutName;

        Def(String key, String displayNameRes, List<String> allowedPages, String defaultPage,
            String defaultZone, String pickerNoteRes, int pickerNoteMode, String layoutName) {
            this.key = key;
            this.displayNameRes = displayNameRes;
            this.allowedPages = allowedPages;
            this.defaultPage = defaultPage;
            this.defaultZone = defaultZone;
            this.pickerNoteRes = pickerNoteRes;
            this.pickerNoteMode = pickerNoteMode;
            this.layoutName = layoutName;
        }

        boolean allowedOn(String page) {
            return page != null && allowedPages.contains(page);
        }
    }

    private static final Map<String, Def> DEFS;
    /** pageId → (zoneId → 默认 key 序列)，顺序即页面自上而下宿区顺序。 */
    private static final Map<String, Map<String, List<String>>> DEFAULTS;

    private static List<String> pages(String... values) {
        return Collections.unmodifiableList(new ArrayList<String>(Arrays.asList(values)));
    }

    private static List<String> keys(String... values) {
        return Collections.unmodifiableList(new ArrayList<String>(Arrays.asList(values)));
    }

    static {
        LinkedHashMap<String, Def> defs = new LinkedHashMap<String, Def>();
        defs.put(KEY_LOG, new Def(KEY_LOG, "label_operation_log", pages(PAGE_HOME, PAGE_DEVICE),
                PAGE_DEVICE, ZONE_LOWER, null, NOTE_NEVER, "comp_log"));
        defs.put(KEY_WEB_CONSOLE, new Def(KEY_WEB_CONSOLE, "layout_comp_web_console", pages(PAGE_HOME, PAGE_DEVICE),
                PAGE_DEVICE, ZONE_UPPER, null, NOTE_NEVER, "comp_web_console"));
        defs.put(KEY_MODEL_STORE, new Def(KEY_MODEL_STORE, "title_model_store", pages(PAGE_HOME, PAGE_DEVICE),
                PAGE_HOME, ZONE_MAIN, "layout_picker_note_store", NOTE_WHEN_NOT_DEVICE, "comp_model_store"));
        defs.put(KEY_DEVICE_ADMIN, new Def(KEY_DEVICE_ADMIN, "action_device_admin", pages(PAGE_HOME),
                PAGE_HOME, ZONE_MAIN, null, NOTE_NEVER, "comp_device_admin"));
        defs.put(KEY_RUN_DETAILS, new Def(KEY_RUN_DETAILS, "layout_comp_run_details", pages(PAGE_HOME, PAGE_DEVICE),
                PAGE_DEVICE, ZONE_LOWER, null, NOTE_NEVER, "comp_run_details"));
        defs.put(KEY_DEVICE_STATUS, new Def(KEY_DEVICE_STATUS, "layout_comp_device_status", pages(PAGE_HOME, PAGE_DEVICE),
                PAGE_DEVICE, ZONE_UPPER, "layout_picker_note_status_overlap", NOTE_WHEN_HOME, "comp_device_status"));
        DEFS = Collections.unmodifiableMap(defs);

        LinkedHashMap<String, Map<String, List<String>>> defaults = new LinkedHashMap<String, Map<String, List<String>>>();
        LinkedHashMap<String, List<String>> home = new LinkedHashMap<String, List<String>>();
        home.put(ZONE_MAIN, keys(KEY_MODEL_STORE, KEY_DEVICE_ADMIN));
        defaults.put(PAGE_HOME, Collections.unmodifiableMap(home));
        LinkedHashMap<String, List<String>> device = new LinkedHashMap<String, List<String>>();
        device.put(ZONE_UPPER, keys(KEY_WEB_CONSOLE, KEY_DEVICE_STATUS));
        device.put(ZONE_LOWER, keys(KEY_RUN_DETAILS, KEY_LOG));
        defaults.put(PAGE_DEVICE, Collections.unmodifiableMap(device));
        DEFAULTS = Collections.unmodifiableMap(defaults);
    }

    private ComponentRegistry() {
    }

    static boolean isKnownPage(String page) {
        return page != null && DEFAULTS.containsKey(page);
    }

    static boolean isKnownKey(String key) {
        return key != null && DEFS.containsKey(key);
    }

    /** 全部组件定义（注册表登记顺序）。 */
    static List<Def> all() {
        return new ArrayList<Def>(DEFS.values());
    }

    static Def def(String key) {
        return key == null ? null : DEFS.get(key);
    }

    /** 白名单过滤：允许出现在某页的全部组件（注册表顺序）。 */
    static List<Def> allowedOn(String page) {
        List<Def> out = new ArrayList<Def>();
        for (Def d : DEFS.values()) {
            if (d.allowedOn(page)) {
                out.add(d);
            }
        }
        return out;
    }

    /** 某页的宿区顺序（自上而下）。 */
    static List<String> zoneOrder(String page) {
        Map<String, List<String>> zones = DEFAULTS.get(page);
        return zones == null ? new ArrayList<String>() : new ArrayList<String>(zones.keySet());
    }

    /** 某页的默认配置（默认 zone 序列，拷贝）。 */
    static Map<String, List<String>> defaultZones(String page) {
        LinkedHashMap<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        Map<String, List<String>> zones = DEFAULTS.get(page);
        if (zones != null) {
            for (Map.Entry<String, List<String>> e : zones.entrySet()) {
                out.put(e.getKey(), new ArrayList<String>(e.getValue()));
            }
        }
        return out;
    }

    /** 某页各宿区的默认 key 序列（只读）。 */
    static List<String> defaultKeys(String page, String zoneId) {
        Map<String, List<String>> zones = DEFAULTS.get(page);
        List<String> list = zones == null ? null : zones.get(zoneId);
        return list == null ? new ArrayList<String>() : new ArrayList<String>(list);
    }

    /**
     * 添加组件时落位的「默认区」：组件默认归属区若存在于当前页则用它；
     * 否则（如首页的模型仓库加到设备页）落到当前页的首个宿区（文档未定义时的兜底，见交付说明）。
     */
    static String targetZoneFor(String page, String key) {
        Def def = def(key);
        String zone = def == null ? null : def.defaultZone;
        List<String> zones = zoneOrder(page);
        if (zone != null && zones.contains(zone)) {
            return zone;
        }
        return zones.isEmpty() ? null : zones.get(0);
    }
}
