package com.yu.remote;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 页面布局配置值对象（不可变，方案 B §4.2）：
 * {@code version}（schema 版本）+ {@code zones}（宿区 id → 有序 key 列表，可为空，可含未知 key 原样保留）。
 * 纯 Java（仅 org.json），供规则与存储复用。
 */
final class LayoutConfig {

    private final int version;
    private final LinkedHashMap<String, List<String>> zones;

    LayoutConfig(int version, Map<String, List<String>> zones) {
        this.version = version;
        LinkedHashMap<String, List<String>> copy = new LinkedHashMap<String, List<String>>();
        if (zones != null) {
            for (Map.Entry<String, List<String>> e : zones.entrySet()) {
                List<String> list = e.getValue();
                copy.put(e.getKey(), Collections.unmodifiableList(
                        new ArrayList<String>(list == null ? new ArrayList<String>() : list)));
            }
        }
        this.zones = copy;
    }

    int version() {
        return version;
    }

    boolean hasZone(String zoneId) {
        return zoneId != null && zones.containsKey(zoneId);
    }

    /** 只读视图：zoneId → key 序列（保持插入顺序）。 */
    Map<String, List<String>> zones() {
        return Collections.unmodifiableMap(zones);
    }

    /** 某宿区的 key 序列（不存在返回空列表）。 */
    List<String> zone(String zoneId) {
        List<String> list = zoneId == null ? null : zones.get(zoneId);
        return list == null ? new ArrayList<String>() : new ArrayList<String>(list);
    }

    /** 某 key 所在宿区（不存在返回 null）。 */
    String zoneOf(String key) {
        if (key == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> e : zones.entrySet()) {
            if (e.getValue().contains(key)) {
                return e.getKey();
            }
        }
        return null;
    }

    boolean containsKeyOnPage(String key) {
        return zoneOf(key) != null;
    }

    LayoutConfig copy() {
        return new LayoutConfig(version, zones);
    }

    /** 同版本同内容判定（顺序敏感）。 */
    boolean sameAs(LayoutConfig other) {
        if (other == null || version != other.version) {
            return false;
        }
        if (zones.size() != other.zones.size()) {
            return false;
        }
        for (Map.Entry<String, List<String>> e : zones.entrySet()) {
            if (!e.getValue().equals(other.zones.get(e.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /** 确定性序列化：{"v":<int>,"zones":{<zoneId>:[<key>,...]}}（§5.2）。 */
    String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"v\":").append(version).append(",\"zones\":{");
        boolean firstZone = true;
        for (Map.Entry<String, List<String>> e : zones.entrySet()) {
            if (!firstZone) {
                sb.append(',');
            }
            firstZone = false;
            sb.append(JSONObject.quote(e.getKey())).append(":[");
            boolean firstKey = true;
            for (String key : e.getValue()) {
                if (!firstKey) {
                    sb.append(',');
                }
                firstKey = false;
                sb.append(JSONObject.quote(key));
            }
            sb.append(']');
        }
        sb.append("}}");
        return sb.toString();
    }

    @Override
    public String toString() {
        return toJson();
    }
}
