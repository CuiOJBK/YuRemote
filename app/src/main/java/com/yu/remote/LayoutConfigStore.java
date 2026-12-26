package com.yu.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 页面布局配置存储（方案 B §5.2，纯 Java：prefs 交互经最薄 {@link Prefs} 接口隔离，便于 JVM 测试读写序/回退）：
 * 独立 SharedPreferences("yu_layout") 主/备双槽；落位即保存（同步 commit）；主槽损坏回退备份/默认并回写；
 * 保存失败内存回滚、不复写备份槽；v &gt; 当前版本只读不回写（C9）。
 * 全部方法约定在主线程调用。
 */
final class LayoutConfigStore {

    static final String PREFS_NAME = "yu_layout";
    private static final String KEY_HOME = "home_config";
    private static final String KEY_HOME_BAK = "home_config_bak";
    private static final String KEY_DEVICE = "device_config";
    private static final String KEY_DEVICE_BAK = "device_config_bak";

    /** 最薄持久化接口（Android 侧由 SharedPreferences 同步 commit 实现）。 */
    interface Prefs {
        String read(String key);

        boolean write(String key, String value);
    }

    enum Source {
        MAIN, BACKUP, DEFAULT
    }

    static final class LoadResult {
        final LayoutConfig cfg;
        final Source source;
        final List<String> corrections;
        final boolean futureVersion;
        final boolean migrated;

        LoadResult(LayoutConfig cfg, Source source, List<String> corrections,
                   boolean futureVersion, boolean migrated) {
            this.cfg = cfg;
            this.source = source;
            this.corrections = Collections.unmodifiableList(new ArrayList<String>(corrections));
            this.futureVersion = futureVersion;
            this.migrated = migrated;
        }
    }

    private final Prefs prefs;
    private final Map<String, LayoutConfig> memory = new HashMap<String, LayoutConfig>();

    LayoutConfigStore(Prefs prefs) {
        this.prefs = prefs;
    }

    private static String mainKey(String page) {
        return ComponentRegistry.PAGE_HOME.equals(page) ? KEY_HOME : KEY_DEVICE;
    }

    private static String bakKey(String page) {
        return ComponentRegistry.PAGE_HOME.equals(page) ? KEY_HOME_BAK : KEY_DEVICE_BAK;
    }

    /**
     * 读取某页配置：主槽 → 归一化；失败回退备份槽（回写主槽）；再失败回默认（回写主备槽）。
     * 非未来版本出现 corrections / 迁移时回写主槽修正；不动备份槽。未来版本（C9）只读不回写。
     */
    LoadResult load(String page) {
        if (!ComponentRegistry.isKnownPage(page)) {
            List<String> corr = new ArrayList<String>();
            corr.add("UNKNOWN_PAGE:" + page);
            return new LoadResult(LayoutConfigRules.defaults(ComponentRegistry.PAGE_HOME),
                    Source.DEFAULT, corr, false, false);
        }
        List<String> corrections = new ArrayList<String>();
        String rawMain = prefs.read(mainKey(page));
        LayoutConfigRules.NormalizeResult main = LayoutConfigRules.normalize(
                page, rawMain, ComponentRegistry.SCHEMA_VERSION);
        if (!main.invalid) {
            LayoutConfig cfg = main.config;
            corrections.addAll(main.corrections);
            if (!main.futureVersion && (!main.corrections.isEmpty() || main.migrated)) {
                // 读取校验纠错后回写主槽修正（不动备份槽）
                prefs.write(mainKey(page), cfg.toJson());
            }
            memory.put(page, cfg);
            return new LoadResult(cfg, Source.MAIN, corrections, main.futureVersion, main.migrated);
        }
        corrections.addAll(main.corrections);

        String rawBak = prefs.read(bakKey(page));
        LayoutConfigRules.NormalizeResult bak = LayoutConfigRules.normalize(
                page, rawBak, ComponentRegistry.SCHEMA_VERSION);
        if (!bak.invalid) {
            LayoutConfig cfg = bak.config;
            corrections.addAll(bak.corrections);
            if (!bak.futureVersion) {
                // 采用备份槽并回写主槽；不动备份槽
                prefs.write(mainKey(page), cfg.toJson());
            }
            memory.put(page, cfg);
            return new LoadResult(cfg, Source.BACKUP, corrections, bak.futureVersion, bak.migrated);
        }
        corrections.addAll(bak.corrections);

        LayoutConfig def = LayoutConfigRules.defaults(page);
        prefs.write(mainKey(page), def.toJson());
        prefs.write(bakKey(page), def.toJson());
        memory.put(page, def);
        corrections.add("FALLBACK:default");
        return new LoadResult(def, Source.DEFAULT, corrections, false, false);
    }

    /**
     * 保存某页新配置（同步 commit）：备份槽 ← 旧主槽（旧值合法非空时）→ 主槽 ← 新值。
     * 主槽 commit 失败：内存保持旧配置、返回 false、不再复写备份槽。
     */
    boolean save(String page, LayoutConfig next) {
        if (next == null || !ComponentRegistry.isKnownPage(page)) {
            return false;
        }
        // 防御性二次校验：只落盘合法配置（并归一到当前 schema 版本）
        String nextRaw = next.toJson();
        LayoutConfigRules.NormalizeResult valid = LayoutConfigRules.normalize(
                page, nextRaw, ComponentRegistry.SCHEMA_VERSION);
        if (valid.invalid) {
            return false;
        }
        LayoutConfig newCfg = valid.config;

        String oldRaw = prefs.read(mainKey(page));
        LayoutConfigRules.NormalizeResult oldNormalized = LayoutConfigRules.normalize(
                page, oldRaw, ComponentRegistry.SCHEMA_VERSION);
        boolean oldValid = !oldNormalized.invalid;

        // ① 备份槽 ← 旧值（合法非空才写）
        if (oldValid && oldRaw != null && !oldRaw.trim().isEmpty()) {
            boolean bakOk = prefs.write(bakKey(page), oldRaw);
            if (!bakOk) {
                // 备份都写不进去时不改主槽，保持内存旧配置
                return false;
            }
        }
        // ② 主槽 ← 新值（同步 commit）
        boolean mainOk = prefs.write(mainKey(page), newCfg.toJson());
        if (!mainOk) {
            // 内存回滚为旧配置，不复写备份槽覆盖旧值
            if (oldValid && !oldNormalized.futureVersion) {
                memory.put(page, oldNormalized.config);
            }
            return false;
        }
        // ③ 成功：更新内存
        memory.put(page, newCfg);
        return true;
    }

    /** 恢复默认（仅当前页）：默认配置经 save 落盘；失败返回 null。 */
    LayoutConfig resetToDefault(String page) {
        LayoutConfigRules.OpResult def = LayoutConfigRules.resetDefaults(page);
        if (!def.ok) {
            return null;
        }
        return save(page, def.config) ? def.config : null;
    }

    /** 内存当前配置快照（未加载则先加载）。 */
    LayoutConfig current(String page) {
        LayoutConfig cfg = memory.get(page);
        if (cfg == null) {
            return load(page).cfg;
        }
        return cfg;
    }
}
