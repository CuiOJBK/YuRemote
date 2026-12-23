#!/usr/bin/env python
"""查看 YuRemote 安装/更新匿名统计（Cloudflare Worker /stats）。
用法：
  python scripts/telemetry_stats.py            # 默认读 ../keys/telemetry-* 文件
  python scripts/telemetry_stats.py --json     # 输出原始 JSON
环境变量：TELEMETRY_WORKER_URL / TELEMETRY_ADMIN_TOKEN 可覆盖文件。
"""
import json, os, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEYS = os.path.join(ROOT, '..', 'keys')

def read_key(name, env):
    v = os.environ.get(env, '').strip()
    if v:
        return v
    p = os.path.join(KEYS, name)
    if os.path.isfile(p):
        return open(p, encoding='utf-8').read().strip()
    return ''

def main():
    url = read_key('telemetry-worker-url.txt', 'TELEMETRY_WORKER_URL')
    token = read_key('telemetry-admin-token.txt', 'TELEMETRY_ADMIN_TOKEN')
    if not url:
        print('缺少 Worker URL：先运行 scripts/deploy_telemetry_worker.sh'); sys.exit(1)
    req = urllib.request.Request(url.rstrip('/') + '/stats?token=' + token, headers={'User-Agent': 'YuRemote-stats'})
    with urllib.request.urlopen(req, timeout=30) as r:
        data = json.loads(r.read().decode('utf-8'))
    if '--json' in sys.argv:
        print(json.dumps(data, ensure_ascii=False, indent=2)); return
    print('统计时间:', data.get('generatedAt'))
    print('设备总数（去重随机安装 ID）:', data.get('totalDevices'))
    print('上报总次数（含同版本重复启动）:', data.get('totalReports'))
    print('发生过版本升级的设备数:', data.get('upgradedDevices'))
    print('各版本设备分布（最近一次上报版本）:')
    for k, v in sorted((data.get('devicesByVersion') or {}).items(), key=lambda x: -x[1]):
        print('  %-18s %d' % (k.replace('|', ' / '), v))
    print('升级到各版本的设备数（≥2 个版本记录）:')
    for k, v in sorted((data.get('upgradedToVersion') or {}).items(), key=lambda x: -x[1]):
        print('  %-18s %d' % (k.replace('|', ' / '), v))

if __name__ == '__main__':
    main()
