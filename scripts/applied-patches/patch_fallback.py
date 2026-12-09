import io
import sys

p = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(p, encoding='utf-8').read()
orig = s

# 1) 常量
if 'KEY_LAST_GOOD' not in s:
    s = s.replace(
        '    private static final String PREFS = "yu_remote";',
        '    private static final String PREFS = "yu_remote";\n'
        '    /** 上次确认可用的后台地址，用于自动适配时的配置回退。 */\n'
        '    private static final String KEY_LAST_GOOD = "last_good_base";', 1)

# 2) 字段
if 'private String lastGoodBase' not in s:
    s = s.replace(
        '    /** 上次自动适配尝试的时间戳，用于冷却，避免反复扫描。 */',
        '    /** 上次确认可用的后台地址。 */\n'
        '    private String lastGoodBase = "";\n\n'
        '    /** 上次自动适配尝试的时间戳，用于冷却，避免反复扫描。 */', 1)

# 3) onCreate 读取
if 'lastGoodBase = prefs.getString(KEY_LAST_GOOD' not in s:
    s = s.replace(
        '        client = new ApiClient(savedBase);',
        '        lastGoodBase = prefs.getString(KEY_LAST_GOOD, "");\n'
        '        client = new ApiClient(savedBase);', 1)

# 4) 成功时记录
if 'rememberGoodBase(activeClient.baseUrl());' not in s:
    s = s.replace(
        '                            consecutiveFailures = 0;\n'
        '                            renderStatus(stateData);',
        '                            consecutiveFailures = 0;\n'
        '                            rememberGoodBase(activeClient.baseUrl());\n'
        '                            renderStatus(stateData);', 1)

# 5) 回退链
old_step1 = '''                // 1) 配置里的地址先验一次，能用就不折腾
                if (!typed.isEmpty()) {
                    ApiClient probe = typed.equals(client.baseUrl()) ? client : new ApiClient(typed);
                    try {
                        probe.state();
                        completeAdapt(typed, "地址可用，保持 " + typed, interactive);
                        return;
                    } catch (ApiClient.ApiException ignored) {
                        // 不可用，进入自动发现
                    }
                }'''
new_step1 = '''                // 1) 配置回退链：界面地址 → 上次可用地址 → 内置默认地址
                List<String> candidates = new ArrayList<String>();
                addCandidate(candidates, typed);
                addCandidate(candidates, lastGoodBase);
                addCandidate(candidates, DEFAULT_BASE);
                for (int i = 0; i < candidates.size(); i++) {
                    String candidate = candidates.get(i);
                    try {
                        ApiClient probe = candidate.equals(client.baseUrl()) ? client : new ApiClient(candidate);
                        probe.state();
                        String message = (candidate.equals(typed) && !typed.isEmpty())
                                ? "地址可用，保持 " + candidate
                                : "配置回退成功：" + candidate;
                        completeAdapt(candidate, message, interactive);
                        return;
                    } catch (ApiClient.ApiException ignored) {
                        // 该候选不可用，试下一个
                    }
                }'''
if old_step1 in s:
    s = s.replace(old_step1, new_step1, 1)

# 6) 命中优选
old_pick = '''                // 4) 选中目标：优先原主机，其次排序第一
                NetworkScanner.HostResult chosen;
                String previousHost = hostOf(base);
                synchronized (hits) {
                    chosen = hits.get(0);
                    for (NetworkScanner.HostResult candidate : hits) {
                        if (candidate.ip.equals(previousHost)) {
                            chosen = candidate;
                            break;
                        }
                    }
                }
                String host = chosen.ip;
                if (!previousHost.isEmpty() && !ApiClient.isIpLiteral(previousHost)) {
                    // 主机名仍指向这台设备就保留主机名，界面更稳定
                    java.net.InetAddress resolved = MdnsResolver.resolve(previousHost, 900);
                    if (resolved != null && chosen.ip.equals(resolved.getHostAddress())) {
                        host = previousHost;
                    }
                }'''
new_pick = '''                // 4) 选中目标：上次可用主机 > 当前配置主机 > 排序第一
                String previousHost = hostOf(base);
                String preferredHost = hostOf(lastGoodBase);
                if (preferredHost.isEmpty()) {
                    preferredHost = previousHost;
                }
                String preferredIp = preferredHost;
                if (!preferredHost.isEmpty() && !ApiClient.isIpLiteral(preferredHost)) {
                    java.net.InetAddress resolved = MdnsResolver.resolve(preferredHost, 900);
                    if (resolved != null) {
                        preferredIp = resolved.getHostAddress();
                    }
                }
                NetworkScanner.HostResult chosen;
                synchronized (hits) {
                    chosen = hits.get(0);
                    for (NetworkScanner.HostResult candidate : hits) {
                        if (!preferredIp.isEmpty() && candidate.ip.equals(preferredIp)) {
                            chosen = candidate;
                            break;
                        }
                    }
                }
                String host = chosen.ip;
                if (!preferredHost.isEmpty() && !ApiClient.isIpLiteral(preferredHost)
                        && chosen.ip.equals(preferredIp)) {
                    // 主机名仍指向这台设备就保留主机名，界面更稳定
                    host = preferredHost;
                }'''
if old_pick in s:
    s = s.replace(old_pick, new_pick, 1)

# 7) 辅助方法
if 'private void rememberGoodBase(' not in s:
    helper = '''    /** 记录最近一次确认可用的地址，供自动适配回退用。 */
    private void rememberGoodBase(String base) {
        if (base == null || base.isEmpty() || base.equals(lastGoodBase)) {
            return;
        }
        lastGoodBase = base;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_GOOD, base).apply();
    }

    private static void addCandidate(List<String> list, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).equals(value)) {
                return;
            }
        }
        list.add(value);
    }

'''
    s = s.replace('    /** 候选端口：配置端口优先，再补 8080 与 80（去重）。 */',
                  helper + '    /** 候选端口：配置端口优先，再补 8080 与 80（去重）。 */', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('changed:', s != orig)
print('KEY_LAST_GOOD:', 'KEY_LAST_GOOD' in s)
print('addCandidate:', 'addCandidate(candidates' in s)
print('preferredHost count:', s.count('preferredHost'))
