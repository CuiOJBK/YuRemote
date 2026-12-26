package com.yu.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 页面布局配置纯规则（方案 B §4.2/§5.3/§5.4）：不依赖 Android，可 JVM 直接测试，无副作用、无 IO。
 * - 校验归一化 normalize（C1–C9）；
 * - 配置操作 add / remove / move / resetDefaults / nextDirection；
 * - 版本迁移 migrate（C8）。
 */
final class LayoutConfigRules {

    static final String CORR_INVALID = "C1";
    static final String CORR_UNKNOWN_ZONE = "C2";
    static final String CORR_DUPLICATE = "C3";
    static final String CORR_NOT_ALLOWED = "C5";
    static final String CORR_MIGRATED = "C8";

    static final String UNKNOWN_KEY = "UNKNOWN_KEY";
    static final String PAGE_NOT_ALLOWED = "PAGE_NOT_ALLOWED";
    static final String DUPLICATE_ON_PAGE = "DUPLICATE_ON_PAGE";
    static final String BAD_ZONE = "BAD_ZONE";
    static final String BAD_INDEX = "BAD_INDEX";
    static final String NOT_ON_PAGE = "NOT_ON_PAGE";
    static final String UNKNOWN_PAGE = "UNKNOWN_PAGE";

    private LayoutConfigRules() {
    }

    // ------------------------------------------------------------ 结果对象

    static final class NormalizeResult {
        final LayoutConfig config;
        final List<String> corrections;
        /** 整份配置结构非法（C1），需回退备份/默认。 */
        final boolean invalid;
        /** 配置来自更新版本（C9）：只读渲染、禁止自动写回。 */
        final boolean futureVersion;
        /** 发生过 C8 版本迁移插入。 */
        final boolean migrated;

        NormalizeResult(LayoutConfig config, List<String> corrections, boolean invalid,
                        boolean futureVersion, boolean migrated) {
            this.config = config;
            this.corrections = Collections.unmodifiableList(new ArrayList<String>(corrections));
            this.invalid = invalid;
            this.futureVersion = futureVersion;
            this.migrated = migrated;
        }
    }

    static final class OpResult {
        final boolean ok;
        final String reasonCode;
        final LayoutConfig config;

        OpResult(boolean ok, String reasonCode, LayoutConfig config) {
            this.ok = ok;
            this.reasonCode = reasonCode;
            this.config = config;
        }

        static OpResult ok(LayoutConfig config) {
            return new OpResult(true, null, config);
        }

        static OpResult fail(String reasonCode) {
            return new OpResult(false, reasonCode, null);
        }
    }

    /** nextDirection 目标位置（与 move 的 toZoneId/toIndex 语义一致）。 */
    static final class Target {
        final String zoneId;
        final int index;

        Target(String zoneId, int index) {
            this.zoneId = zoneId;
            this.index = index;
        }
    }

    // ------------------------------------------------------------ 默认配置

    static LayoutConfig defaults(String page) {
        return new LayoutConfig(ComponentRegistry.SCHEMA_VERSION, ComponentRegistry.defaultZones(page));
    }

    /** resetDefaults(page)：仅该页回默认（纯函数版本）；非法页返回失败。 */
    static OpResult resetDefaults(String page) {
        if (!ComponentRegistry.isKnownPage(page)) {
            return OpResult.fail(UNKNOWN_PAGE);
        }
        return OpResult.ok(defaults(page));
    }

    // ------------------------------------------------------------ 校验归一化（C1–C9）

    /**
     * 归一化某页原始 JSON：校验结构、去未知区、去重、去未授权 key、版本迁移；
     * 结构非法返回 invalid=true（调用方走备份/默认回退）。
     */
    static NormalizeResult normalize(String page, String rawJson, int schemaVersion) {
        List<String> corrections = new ArrayList<String>();
        if (!ComponentRegistry.isKnownPage(page) || rawJson == null || rawJson.trim().isEmpty()) {
            corrections.add(CORR_INVALID + ":empty");
            return new NormalizeResult(null, corrections, true, false, false);
        }
        JSONObject root;
        try {
            root = new JSONObject(rawJson);
        } catch (Exception e) {
            corrections.add(CORR_INVALID + ":parse");
            return new NormalizeResult(null, corrections, true, false, false);
        }
        Object vRaw = root.opt("v");
        if (!(vRaw instanceof Number)) {
            corrections.add(CORR_INVALID + ":version");
            return new NormalizeResult(null, corrections, true, false, false);
        }
        int version = ((Number) vRaw).intValue();
        Object zonesRaw = root.opt("zones");
        if (!(zonesRaw instanceof JSONObject)) {
            corrections.add(CORR_INVALID + ":zones");
            return new NormalizeResult(null, corrections, true, false, false);
        }
        JSONObject rawZones = (JSONObject) zonesRaw;

        // C1：任一 zone 值不是数组 → 整份无效；未知 zone 非数组也按结构非法处理。
        Iterator<String> rawKeys = rawZones.keys();
        while (rawKeys.hasNext()) {
            String z = rawKeys.next();
            Object val = rawZones.opt(z);
            if (!(val instanceof JSONArray)) {
                corrections.add(CORR_INVALID + ":zone_value:" + z);
                return new NormalizeResult(null, corrections, true, false, false);
            }
        }

        List<String> zoneOrder = ComponentRegistry.zoneOrder(page);
        // C2：页面未定义的 zoneId → 丢弃该区内容
        Iterator<String> zoneKeys = rawZones.keys();
        while (zoneKeys.hasNext()) {
            String z = zoneKeys.next();
            if (!zoneOrder.contains(z)) {
                corrections.add(CORR_UNKNOWN_ZONE + ":" + z);
            }
        }

        LinkedHashMap<String, List<String>> zones = new LinkedHashMap<String, List<String>>();
        for (String zone : zoneOrder) {
            zones.put(zone, new ArrayList<String>());
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (String zone : zoneOrder) {
            JSONArray arr = rawZones.optJSONArray(zone);
            List<String> list = zones.get(zone);
            if (arr == null) {
                continue;
            }
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (!(item instanceof String)) {
                    corrections.add(CORR_INVALID + ":key_type:" + zone);
                    return new NormalizeResult(null, corrections, true, false, false);
                }
                String key = (String) item;
                // C3：同 zone / 跨 zone 重复 → 保留先出现者
                if (!seen.add(key)) {
                    corrections.add(CORR_DUPLICATE + ":" + key + "@" + zone);
                    continue;
                }
                ComponentRegistry.Def def = ComponentRegistry.def(key);
                // C4：未知 key 保留原位不渲染；C5：已知但不在本页白名单 → 丢弃
                if (def != null && !def.allowedOn(page)) {
                    corrections.add(CORR_NOT_ALLOWED + ":" + key + "@" + zone);
                    continue;
                }
                list.add(key);
            }
        }

        boolean future = version > schemaVersion;
        boolean migrated = false;
        LayoutConfig config = new LayoutConfig(version, zones);
        if (version < schemaVersion) {
            // C8：版本升级时把新增默认组件按「默认清单相邻已存在组件之后」插回
            List<String> migrateCorrections = new ArrayList<String>();
            config = migrate(page, config, version, schemaVersion, migrateCorrections);
            corrections.addAll(migrateCorrections);
            migrated = !migrateCorrections.isEmpty();
        }
        return new NormalizeResult(config, corrections, false, future, migrated);
    }

    // ------------------------------------------------------------ 版本迁移（C8）

    /**
     * 版本迁移：fromV &lt; toV 时，把该页默认清单中缺失的组件按「默认相邻已存在组件之后」插回，
     * 无相邻则追加到默认区末尾；同版本/降级不插入。返回新配置（版本置为 toV）。
     */
    static LayoutConfig migrate(String page, LayoutConfig config, int fromV, int toV) {
        return migrate(page, config, fromV, toV, new ArrayList<String>());
    }

    private static LayoutConfig migrate(String page, LayoutConfig config, int fromV, int toV,
                                        List<String> corrections) {
        if (config == null || fromV >= toV) {
            return config;
        }
        LinkedHashMap<String, List<String>> zones = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, List<String>> e : config.zones().entrySet()) {
            zones.put(e.getKey(), new ArrayList<String>(e.getValue()));
        }
        for (String zone : ComponentRegistry.zoneOrder(page)) {
            if (!zones.containsKey(zone)) {
                zones.put(zone, new ArrayList<String>());
            }
            List<String> defKeys = ComponentRegistry.defaultKeys(page, zone);
            List<String> cur = zones.get(zone);
            for (int i = 0; i < defKeys.size(); i++) {
                String key = defKeys.get(i);
                if (containsKeyAcrossZones(zones, key)) {
                    continue;
                }
                int insertAt = cur.size(); // 无相邻 → 默认区末尾
                for (int j = i - 1; j >= 0; j--) {
                    int idx = cur.indexOf(defKeys.get(j));
                    if (idx >= 0) {
                        insertAt = idx + 1;
                        break;
                    }
                }
                cur.add(insertAt, key);
                corrections.add(CORR_MIGRATED + ":" + key + "@" + zone);
            }
        }
        return new LayoutConfig(toV, zones);
    }

    private static boolean containsKeyAcrossZones(Map<String, List<String>> zones, String key) {
        for (List<String> list : zones.values()) {
            if (list.contains(key)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 操作（§5.4）

    static OpResult add(LayoutConfig current, String page, String key, String zoneId) {
        return add(current, page, key, zoneId, -1);
    }

    /**
     * 添加组件到指定宿区（index &lt; 0 或缺省 = 末尾）。
     * 拒绝原因码：UNKNOWN_KEY / PAGE_NOT_ALLOWED / DUPLICATE_ON_PAGE / BAD_ZONE / BAD_INDEX。
     */
    static OpResult add(LayoutConfig current, String page, String key, String zoneId, int index) {
        ComponentRegistry.Def def = ComponentRegistry.def(key);
        if (def == null) {
            return OpResult.fail(UNKNOWN_KEY);
        }
        if (!def.allowedOn(page)) {
            return OpResult.fail(PAGE_NOT_ALLOWED);
        }
        LayoutConfig cfg = current == null ? defaults(page) : current;
        if (cfg.containsKeyOnPage(key)) {
            return OpResult.fail(DUPLICATE_ON_PAGE);
        }
        if (zoneId == null || !ComponentRegistry.zoneOrder(page).contains(zoneId)) {
            return OpResult.fail(BAD_ZONE);
        }
        LinkedHashMap<String, List<String>> zones = copyZones(cfg, page);
        List<String> list = zones.get(zoneId);
        int at;
        if (index == -1) {
            at = list.size();
        } else if (index < 0 || index > list.size()) {
            return OpResult.fail(BAD_INDEX);
        } else {
            at = index;
        }
        list.add(at, key);
        return OpResult.ok(new LayoutConfig(ComponentRegistry.SCHEMA_VERSION, zones));
    }

    /** 移除组件（只作用于当前页）；不存在 → NOT_ON_PAGE。 */
    static OpResult remove(LayoutConfig current, String page, String key) {
        if (current == null || key == null || !current.containsKeyOnPage(key)) {
            return OpResult.fail(NOT_ON_PAGE);
        }
        LinkedHashMap<String, List<String>> zones = copyZones(current, page);
        boolean removed = false;
        for (List<String> list : zones.values()) {
            if (list.remove(key)) {
                removed = true;
                break;
            }
        }
        if (!removed) {
            return OpResult.fail(NOT_ON_PAGE);
        }
        return OpResult.ok(new LayoutConfig(ComponentRegistry.SCHEMA_VERSION, zones));
    }

    /**
     * 移动组件到目标位置：toIndex 以「移除源后目标列表」为基准 ∈ [0, len]。
     * P1 的 ▲/▼ 与 P2 拖拽共用本方法。
     */
    static OpResult move(LayoutConfig current, String page, String key, String toZoneId, int toIndex) {
        if (current == null || key == null || !current.containsKeyOnPage(key)) {
            return OpResult.fail(NOT_ON_PAGE);
        }
        if (toZoneId == null || !ComponentRegistry.zoneOrder(page).contains(toZoneId)) {
            return OpResult.fail(BAD_ZONE);
        }
        LinkedHashMap<String, List<String>> zones = copyZones(current, page);
        for (List<String> list : zones.values()) {
            if (list.remove(key)) {
                break;
            }
        }
        List<String> target = zones.get(toZoneId);
        if (toIndex < 0 || toIndex > target.size()) {
            return OpResult.fail(BAD_INDEX);
        }
        target.add(toIndex, key);
        return OpResult.ok(new LayoutConfig(ComponentRegistry.SCHEMA_VERSION, zones));
    }

    /**
     * ▲/▼ 方向辅助：同区相邻交换；宿区首项上移 → 前序宿区末尾；宿区末项下移 → 后序宿区首部；
     * 本页无前/后序宿区时返回 null（按钮禁用）。dir：-1=上移，+1=下移。
     */
    static Target nextDirection(LayoutConfig current, String page, String key, int dir) {
        if (current == null || key == null || (dir != -1 && dir != 1)) {
            return null;
        }
        List<String> order = ComponentRegistry.zoneOrder(page);
        String zone = current.zoneOf(key);
        if (zone == null || !order.contains(zone)) {
            return null;
        }
        int zi = order.indexOf(zone);
        List<String> list = current.zone(zone);
        int idx = list.indexOf(key);
        if (idx < 0) {
            return null;
        }
        if (dir < 0) {
            if (idx > 0) {
                return new Target(zone, idx - 1);
            }
            if (zi == 0) {
                return null;
            }
            String prev = order.get(zi - 1);
            // 源移除后前序区不变，append 到末尾 = size
            return new Target(prev, current.zone(prev).size());
        }
        if (idx < list.size() - 1) {
            return new Target(zone, idx + 1);
        }
        if (zi >= order.size() - 1) {
            return null;
        }
        return new Target(order.get(zi + 1), 0);
    }

    private static LinkedHashMap<String, List<String>> copyZones(LayoutConfig cfg, String page) {
        LinkedHashMap<String, List<String>> zones = new LinkedHashMap<String, List<String>>();
        for (String zone : ComponentRegistry.zoneOrder(page)) {
            zones.put(zone, new ArrayList<String>(cfg.zone(zone)));
        }
        return zones;
    }
}
