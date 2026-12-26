package com.yu.remote;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 回归测试：页面组件布局配置纯规则与存储（方案 B §7.2 L-01~L-24）。
 * 覆盖 LayoutConfigRules（C1–C9、add/remove/move/reset/nextDirection/migrate）与 LayoutConfigStore（主备双槽读写序/回退/回滚）。
 *
 * 运行（仓库根目录，JDK 17）：
 *   javac -encoding UTF-8 -d build/verify-out -cp verify/json.jar \
 *       app/src/main/java/com/yu/remote/ComponentRegistry.java \
 *       app/src/main/java/com/yu/remote/LayoutConfig.java \
 *       app/src/main/java/com/yu/remote/LayoutConfigRules.java \
 *       app/src/main/java/com/yu/remote/LayoutConfigStore.java \
 *       verify/src/com/yu/remote/LayoutConfigRulesTest.java
 *   java -cp "build/verify-out;verify/json.jar" com.yu.remote.LayoutConfigRulesTest
 */
public class LayoutConfigRulesTest {

    private static int passed;
    private static int failed;

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("PASS  " + name);
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }

    private static final String HOME_DEFAULT =
            "{\"v\":1,\"zones\":{\"main\":[\"model_store\",\"device_admin\"]}}";
    private static final String DEVICE_DEFAULT =
            "{\"v\":1,\"zones\":{\"upper\":[\"web_console\",\"device_status\"],\"lower\":[\"run_details\",\"log\"]}}";

    private static final String HOME = ComponentRegistry.PAGE_HOME;
    private static final String DEVICE = ComponentRegistry.PAGE_DEVICE;
    private static final String MAIN = ComponentRegistry.ZONE_MAIN;
    private static final String UPPER = ComponentRegistry.ZONE_UPPER;
    private static final String LOWER = ComponentRegistry.ZONE_LOWER;

    static final class FakePrefs implements LayoutConfigStore.Prefs {
        final Map<String, String> data = new LinkedHashMap<String, String>();
        final List<String> writeLog = new ArrayList<String>();
        String failKey;

        @Override
        public String read(String key) {
            return data.get(key);
        }

        @Override
        public boolean write(String key, String value) {
            writeLog.add(key);
            if (failKey != null && failKey.equals(key)) {
                failKey = null;
                return false; // 模拟 commit 失败，不落值
            }
            data.put(key, value);
            return true;
        }
    }

    private static LayoutConfigRules.NormalizeResult norm(String page, String raw) {
        return LayoutConfigRules.normalize(page, raw, ComponentRegistry.SCHEMA_VERSION);
    }

    private static int countCorrections(List<String> corr, String prefix) {
        int n = 0;
        for (String c : corr) {
            if (c != null && c.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }

    private static boolean sameZones(LayoutConfig cfg, String zone, String... keys) {
        List<String> list = cfg.zone(zone);
        if (list.size() != keys.length) {
            return false;
        }
        for (int i = 0; i < keys.length; i++) {
            if (!list.get(i).equals(keys[i])) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        // ---------- L-01 默认 home 配置
        {
            LayoutConfigRules.NormalizeResult r = norm(HOME, HOME_DEFAULT);
            check("L-01 home 默认解析合法", !r.invalid && !r.futureVersion && r.corrections.isEmpty());
            check("L-01 home main=[model_store, device_admin]",
                    sameZones(r.config, MAIN, "model_store", "device_admin"));
            FakePrefs p = new FakePrefs();
            p.data.put("home_config", HOME_DEFAULT);
            LayoutConfigStore.LoadResult lr = new LayoutConfigStore(p).load(HOME);
            check("L-01 load source=MAIN 且配置一致",
                    lr.source == LayoutConfigStore.Source.MAIN && lr.corrections.isEmpty()
                            && lr.cfg.sameAs(r.config));
        }

        // ---------- L-02 默认 device 配置
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            check("L-02 device 默认解析合法", !r.invalid && r.corrections.isEmpty());
            check("L-02 device upper=[web_console, device_status]",
                    sameZones(r.config, UPPER, "web_console", "device_status"));
            check("L-02 device lower=[run_details, log]",
                    sameZones(r.config, LOWER, "run_details", "log"));
            FakePrefs p = new FakePrefs();
            p.data.put("device_config", DEVICE_DEFAULT);
            LayoutConfigStore.LoadResult lr = new LayoutConfigStore(p).load(DEVICE);
            check("L-02 load(device) source=MAIN", lr.source == LayoutConfigStore.Source.MAIN);
        }

        // ---------- L-03 主槽坏、备份合法
        {
            FakePrefs p = new FakePrefs();
            p.data.put("home_config", "{broken-json");
            p.data.put("home_config_bak",
                    "{\"v\":1,\"zones\":{\"main\":[\"device_admin\",\"model_store\"]}}");
            LayoutConfigStore store = new LayoutConfigStore(p);
            LayoutConfigStore.LoadResult lr = store.load(HOME);
            check("L-03 回退备份槽 source=BAK", lr.source == LayoutConfigStore.Source.BACKUP);
            check("L-03 采用备份内容", sameZones(lr.cfg, MAIN, "device_admin", "model_store"));
            check("L-03 回写主槽为归一化备份",
                    lr.cfg.toJson().equals(p.data.get("home_config")));
            check("L-03 备份槽不变",
                    p.data.get("home_config_bak").contains("\"device_admin\",\"model_store\""));
        }

        // ---------- L-04 主备均坏 / 空 → 默认，回写主备
        {
            FakePrefs p = new FakePrefs();
            p.data.put("device_config", "not-a-json");
            p.data.put("device_config_bak", "");
            LayoutConfigStore store = new LayoutConfigStore(p);
            LayoutConfigStore.LoadResult lr = store.load(DEVICE);
            check("L-04 回退默认 source=DEFAULT", lr.source == LayoutConfigStore.Source.DEFAULT);
            check("L-04 默认配置", sameZones(lr.cfg, UPPER, "web_console", "device_status")
                    && sameZones(lr.cfg, LOWER, "run_details", "log"));
            check("L-04 主备槽均写回默认",
                    lr.cfg.toJson().equals(p.data.get("device_config"))
                            && lr.cfg.toJson().equals(p.data.get("device_config_bak")));
        }

        // ---------- L-05 顶层结构缺失 → C1 无效
        {
            String[] bad = {
                    "",
                    "{}",
                    "{\"v\":1}",
                    "{\"v\":1,\"zones\":[]}",
                    "{\"v\":1,\"zones\":{\"main\":\"x\"}}",
                    "{\"zones\":{\"main\":[]}}",
                    "{\"v\":\"1\",\"zones\":{\"main\":[]}}"
            };
            boolean allInvalid = true;
            for (String raw : bad) {
                LayoutConfigRules.NormalizeResult r = norm(HOME, raw);
                if (!r.invalid || countCorrections(r.corrections, "C1") == 0) {
                    allInvalid = false;
                    System.out.println("  bad case not invalid: " + raw);
                }
            }
            check("L-05 顶层结构缺失/非法 → C1 整份无效", allInvalid);
        }

        // ---------- L-06 未知 key 保留原位不渲染、写回仍在
        {
            String raw = "{\"v\":1,\"zones\":{\"main\":[\"future_widget\",\"model_store\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(HOME, raw);
            check("L-06 未知 key 合法且不记 correction", !r.invalid && r.corrections.isEmpty());
            check("L-06 未知 key 原位保留", sameZones(r.config, MAIN, "future_widget", "model_store"));
            LayoutConfigRules.NormalizeResult again = norm(HOME, r.config.toJson());
            check("L-06 写回后未知 key 仍在原位",
                    again.corrections.isEmpty() && sameZones(again.config, MAIN, "future_widget", "model_store"));
        }

        // ---------- L-07 同 zone 重复
        {
            String raw = "{\"v\":1,\"zones\":{\"main\":[\"model_store\",\"model_store\",\"device_admin\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(HOME, raw);
            check("L-07 同区重复保留首个", sameZones(r.config, MAIN, "model_store", "device_admin"));
            check("L-07 记录 1 条 C3", countCorrections(r.corrections, "C3") == 1);
        }

        // ---------- L-08 跨 zone 重复（保留先出现 zone 的那份）
        {
            String raw = "{\"v\":1,\"zones\":{\"upper\":[\"web_console\",\"log\"],\"lower\":[\"run_details\",\"log\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, raw);
            check("L-08 跨区重复保留 upper 的 log", sameZones(r.config, UPPER, "web_console", "log"));
            check("L-08 lower 重复项丢弃", sameZones(r.config, LOWER, "run_details"));
            check("L-08 记录 1 条 C3", countCorrections(r.corrections, "C3") == 1);
        }

        // ---------- L-09 白名单外组件（device_admin on device）
        {
            String raw = "{\"v\":1,\"zones\":{\"upper\":[\"web_console\",\"device_admin\"],\"lower\":[\"run_details\",\"log\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, raw);
            check("L-09 device_admin 被丢弃", sameZones(r.config, UPPER, "web_console")
                    && sameZones(r.config, LOWER, "run_details", "log"));
            check("L-09 记录 C5 correction", countCorrections(r.corrections, "C5") == 1);
        }

        // ---------- L-10 合法空数组保留、不回填
        {
            String raw = "{\"v\":1,\"zones\":{\"main\":[]}}";
            LayoutConfigRules.NormalizeResult r = norm(HOME, raw);
            check("L-10 合法空数组通过且不回填默认", !r.invalid
                    && r.corrections.isEmpty() && r.config.zone(MAIN).isEmpty());
        }

        // ---------- L-11 未知 zoneId
        {
            String raw = "{\"v\":1,\"zones\":{\"main\":[\"model_store\"],\"right\":[\"log\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(HOME, raw);
            check("L-11 未知区内容丢弃、其余保留",
                    !r.invalid && sameZones(r.config, MAIN, "model_store")
                            && !r.config.hasZone("right"));
            check("L-11 记录 C2 correction", countCorrections(r.corrections, "C2") == 1);
        }

        // ---------- L-12 add 已在本页（无论所在 zone）
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.OpResult res = LayoutConfigRules.add(r.config, DEVICE, "device_status", LOWER);
            check("L-12 已在本页拒绝 DUPLICATE_ON_PAGE",
                    !res.ok && "DUPLICATE_ON_PAGE".equals(res.reasonCode) && res.config == null);
            LayoutConfigRules.OpResult res2 = LayoutConfigRules.add(r.config, DEVICE, "device_status", UPPER, 0);
            check("L-12 指定同区位置也拒绝重复", !res2.ok && "DUPLICATE_ON_PAGE".equals(res2.reasonCode));
        }

        // ---------- L-13 add 白名单外
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.OpResult res = LayoutConfigRules.add(r.config, DEVICE, "device_admin", UPPER);
            check("L-13 白名单外拒绝 PAGE_NOT_ALLOWED",
                    !res.ok && "PAGE_NOT_ALLOWED".equals(res.reasonCode));
        }

        // ---------- L-14 add 未知 key
        {
            LayoutConfigRules.NormalizeResult r = norm(HOME, HOME_DEFAULT);
            LayoutConfigRules.OpResult res = LayoutConfigRules.add(r.config, HOME, "no_such_key", MAIN);
            check("L-14 未知 key 拒绝 UNKNOWN_KEY",
                    !res.ok && "UNKNOWN_KEY".equals(res.reasonCode));
        }

        // ---------- L-15 add 合法（指定 index / 缺省末尾）
        {
            LayoutConfigRules.NormalizeResult r = norm(HOME, HOME_DEFAULT);
            LayoutConfigRules.OpResult res = LayoutConfigRules.add(r.config, HOME, "log", MAIN, 0);
            check("L-15 指定 index=0 插入到头部",
                    res.ok && sameZones(res.config, MAIN, "log", "model_store", "device_admin"));
            LayoutConfigRules.OpResult res2 = LayoutConfigRules.add(r.config, HOME, "web_console", MAIN);
            check("L-15 缺省 index 追加末尾",
                    res2.ok && sameZones(res2.config, MAIN, "model_store", "device_admin", "web_console"));
            LayoutConfigRules.OpResult res3 = LayoutConfigRules.add(r.config, HOME, "run_details", MAIN, 2);
            check("L-15 index=len 允许",
                    res3.ok && sameZones(res3.config, MAIN, "model_store", "device_admin", "run_details"));
            LayoutConfigRules.OpResult bad = LayoutConfigRules.add(r.config, HOME, "run_details", MAIN, 5);
            check("L-15 index 越界拒绝 BAD_INDEX", !bad.ok && "BAD_INDEX".equals(bad.reasonCode));
            LayoutConfigRules.OpResult badZone = LayoutConfigRules.add(r.config, HOME, "run_details", "lower");
            check("L-15 非法 zone 拒绝 BAD_ZONE", !badZone.ok && "BAD_ZONE".equals(badZone.reasonCode));
        }

        // ---------- L-16 remove 存在 / 不存在
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.OpResult res = LayoutConfigRules.remove(r.config, DEVICE, "log");
            check("L-16 remove 存在：仅删该 key",
                    res.ok && sameZones(res.config, LOWER, "run_details")
                            && sameZones(res.config, UPPER, "web_console", "device_status"));
            LayoutConfigRules.OpResult res2 = LayoutConfigRules.remove(r.config, DEVICE, "device_admin");
            check("L-16 remove 不存在拒绝 NOT_ON_PAGE",
                    !res2.ok && "NOT_ON_PAGE".equals(res2.reasonCode) && res2.config == null);
        }

        // ---------- L-17 move 相邻交换 / 跨区 / 边界禁用（nextDirection）
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.OpResult up2 = LayoutConfigRules.move(r.config, DEVICE, "device_status", UPPER, 0);
            check("L-17 同区相邻上移交换",
                    up2.ok && sameZones(up2.config, UPPER, "device_status", "web_console"));
            LayoutConfigRules.OpResult down1 = LayoutConfigRules.move(r.config, DEVICE, "web_console", UPPER, 1);
            check("L-17 同区相邻下移交换",
                    down1.ok && sameZones(down1.config, UPPER, "device_status", "web_console"));
            LayoutConfigRules.Target t = LayoutConfigRules.nextDirection(r.config, DEVICE, "run_details", -1);
            check("L-17 lower 首项上移 → 前序区 upper 末尾 (upper, 2)",
                    t != null && UPPER.equals(t.zoneId) && t.index == 2);
            LayoutConfigRules.OpResult cross = LayoutConfigRules.move(r.config, DEVICE, "run_details", t.zoneId, t.index);
            check("L-17 跨区上移到前区末尾",
                    cross.ok && sameZones(cross.config, UPPER, "web_console", "device_status", "run_details")
                            && sameZones(cross.config, LOWER, "log"));
            LayoutConfigRules.Target tDown = LayoutConfigRules.nextDirection(r.config, DEVICE, "device_status", 1);
            check("L-17 upper 末项下移 → 后序区 lower 首部 (lower, 0)",
                    tDown != null && LOWER.equals(tDown.zoneId) && tDown.index == 0);
            LayoutConfigRules.OpResult crossDown = LayoutConfigRules.move(r.config, DEVICE, "device_status", tDown.zoneId, tDown.index);
            check("L-17 跨区下移到后区首部",
                    crossDown.ok && sameZones(crossDown.config, UPPER, "web_console")
                            && sameZones(crossDown.config, LOWER, "device_status", "run_details", "log"));
            check("L-17 末区末项下移禁用（log）",
                    LayoutConfigRules.nextDirection(r.config, DEVICE, "log", 1) == null);
            check("L-17 首区首项上移禁用（web_console）",
                    LayoutConfigRules.nextDirection(r.config, DEVICE, "web_console", -1) == null);
            check("L-17 单区首页首项上移/末项下移禁用",
                    LayoutConfigRules.nextDirection(norm(HOME, HOME_DEFAULT).config, HOME, "model_store", -1) == null
                            && LayoutConfigRules.nextDirection(norm(HOME, HOME_DEFAULT).config, HOME, "device_admin", 1) == null);
            check("L-17 首页两项相邻上移可用",
                    LayoutConfigRules.nextDirection(norm(HOME, HOME_DEFAULT).config, HOME, "device_admin", -1) != null);
        }

        // ---------- L-18 move 非法目标
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.OpResult badIdx = LayoutConfigRules.move(r.config, DEVICE, "log", LOWER, 5);
            check("L-18 目标 index 越界 BAD_INDEX（移除源后 len=1）",
                    !badIdx.ok && "BAD_INDEX".equals(badIdx.reasonCode));
            LayoutConfigRules.OpResult badZone = LayoutConfigRules.move(r.config, DEVICE, "log", "right", 0);
            check("L-18 目标 zone 非法 BAD_ZONE",
                    !badZone.ok && "BAD_ZONE".equals(badZone.reasonCode));
            LayoutConfigRules.OpResult notOn = LayoutConfigRules.move(r.config, DEVICE, "device_admin", LOWER, 0);
            check("L-18 key 不在本页 NOT_ON_PAGE",
                    !notOn.ok && "NOT_ON_PAGE".equals(notOn.reasonCode));
        }

        // ---------- L-19 resetDefaults(device) 仅 device
        {
            LayoutConfigRules.NormalizeResult homeCustom = norm(HOME,
                    "{\"v\":1,\"zones\":{\"main\":[\"log\",\"model_store\"]}}");
            LayoutConfig configBefore = homeCustom.config;
            LayoutConfigRules.OpResult res = LayoutConfigRules.resetDefaults(DEVICE);
            check("L-19 resetDefaults(device) 返回 device 默认",
                    res.ok && res.config.sameAs(LayoutConfigRules.defaults(DEVICE)));
            check("L-19 home 配置不受影响",
                    sameZones(configBefore, MAIN, "log", "model_store"));
        }

        // ---------- L-20 v0 → v1 迁移：缺失默认组件按相邻插回；无相邻 → 默认区末尾
        {
            String v0 = "{\"v\":0,\"zones\":{\"upper\":[\"web_console\"],\"lower\":[\"run_details\",\"log\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, v0);
            check("L-20 迁移后 device_status 插回 web_console 后",
                    !r.invalid && sameZones(r.config, UPPER, "web_console", "device_status"));
            check("L-20 迁移后版本为 1 且记 C8",
                    r.config.version() == 1 && r.migrated && countCorrections(r.corrections, "C8") == 1);

            String v0NoNeighbor = "{\"v\":0,\"zones\":{\"upper\":[\"web_console\",\"device_status\"],\"lower\":[\"log\"]}}";
            LayoutConfigRules.NormalizeResult r2 = norm(DEVICE, v0NoNeighbor);
            check("L-20 缺失且无前序相邻 → 默认区末尾（lower=[log, run_details]）",
                    !r2.invalid && sameZones(r2.config, LOWER, "log", "run_details"));
        }

        // ---------- L-21 同版本用户主动移除的组件不自动插回
        {
            String v1 = "{\"v\":1,\"zones\":{\"upper\":[\"web_console\",\"device_status\"],\"lower\":[\"run_details\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, v1);
            check("L-21 同版本缺失 log 不插回",
                    !r.invalid && sameZones(r.config, LOWER, "run_details")
                            && r.corrections.isEmpty() && !r.migrated);
        }

        // ---------- L-22 写入序：备份成功、主槽 commit 失败 → 内存回滚、返回失败、不再复写备份
        {
            FakePrefs p = new FakePrefs();
            p.data.put("device_config", DEVICE_DEFAULT);
            p.data.put("device_config_bak", "old-backup");
            LayoutConfigStore store = new LayoutConfigStore(p);
            LayoutConfig old = store.load(DEVICE).cfg;
            LayoutConfigRules.OpResult rm = LayoutConfigRules.remove(old, DEVICE, "log");
            check("L-22 准备：remove 成功", rm.ok);
            p.writeLog.clear();
            p.failKey = "device_config";
            boolean ok = store.save(DEVICE, rm.config);
            check("L-22 主槽 commit 失败 → save=false", !ok);
            check("L-22 写入序：先备份后主槽", p.writeLog.size() == 2
                    && "device_config_bak".equals(p.writeLog.get(0))
                    && "device_config".equals(p.writeLog.get(1)));
            check("L-22 内存回滚为旧配置", store.current(DEVICE).sameAs(old));
            check("L-22 主槽保持旧值", DEVICE_DEFAULT.equals(p.data.get("device_config")));
            check("L-22 备份槽为旧主槽值（未被再次覆盖）", DEVICE_DEFAULT.equals(p.data.get("device_config_bak")));
        }

        // ---------- L-23 v > SCHEMA_VERSION：只读渲染不回写；用户主动操作后按当前版本号写回
        {
            String future = "{\"v\":2,\"zones\":{\"upper\":[\"web_console\",\"device_status\",\"future_widget\"],\"lower\":[\"run_details\",\"log\"]}}";
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, future);
            check("L-23 v2 归一化只读结果（未知 key 保留）",
                    !r.invalid && r.futureVersion && r.corrections.isEmpty()
                            && sameZones(r.config, UPPER, "web_console", "device_status", "future_widget"));
            FakePrefs p = new FakePrefs();
            p.data.put("device_config", future);
            LayoutConfigStore store = new LayoutConfigStore(p);
            LayoutConfigStore.LoadResult lr = store.load(DEVICE);
            check("L-23 load 识别未来版本且不写回主槽",
                    lr.futureVersion && future.equals(p.data.get("device_config"))
                            && p.writeLog.isEmpty());
            check("L-23 主动操作：future_widget 未知项仍按原 config 保留？操作基于归一化结果",
                    lr.cfg.containsKeyOnPage("future_widget"));
            LayoutConfigRules.OpResult rm = LayoutConfigRules.remove(lr.cfg, DEVICE, "log");
            check("L-23 主动 remove 成功且结果版本=当前 schema",
                    rm.ok && rm.config.version() == ComponentRegistry.SCHEMA_VERSION);
            boolean saved = store.save(DEVICE, rm.config);
            check("L-23 主动操作后按当前版本号写回",
                    saved && p.data.get("device_config").contains("\"v\":1")
                            && p.data.get("device_config").contains("future_widget"));
        }

        // ---------- L-24 move 后序列化再解析往返一致
        {
            LayoutConfigRules.NormalizeResult r = norm(DEVICE, DEVICE_DEFAULT);
            LayoutConfigRules.Target t = LayoutConfigRules.nextDirection(r.config, DEVICE, "log", -1);
            LayoutConfigRules.OpResult moved = LayoutConfigRules.move(r.config, DEVICE, "log", LOWER, 0);
            LayoutConfigRules.NormalizeResult again = norm(DEVICE, moved.config.toJson());
            check("L-24 move 序列化往返等价",
                    moved.ok && !again.invalid && again.corrections.isEmpty()
                            && moved.config.sameAs(again.config));
            check("L-24 往返顺序保持（lower=[log, run_details]）",
                    sameZones(again.config, LOWER, "log", "run_details"));
            check("L-24 nextDirection 供 UI 使用不为空", t != null);
        }

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
