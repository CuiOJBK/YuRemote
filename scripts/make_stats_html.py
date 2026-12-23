#!/usr/bin/env python
"""生成单文件“统计面板”HTML（双击即可在任意电脑浏览器打开查看 YUv2 Hub 安装/更新数量）。

用法：
  python scripts/make_stats_html.py                 # 输出到 桌面 + 工作区根 + keys/
  python scripts/make_stats_html.py --out <path>    # 指定输出文件
说明：HTML 内嵌 Worker 地址与只读查询 token（取自仓库外 ../keys/），仅用于 /stats 查询。
     不要把生成出来的 HTML 提交进仓库；token 可在 Cloudflare 或 ../keys/telemetry-admin-token.txt 更换后重新生成。
"""
import argparse, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEYS = os.path.join(ROOT, '..', 'keys')

def key(name, env=''):
    v = os.environ.get(env, '').strip() if env else ''
    if v:
        return v
    p = os.path.join(KEYS, name)
    return open(p, encoding='utf-8').read().strip() if os.path.isfile(p) else ''

TEMPLATE = r'''<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>YUv2 Hub 安装/更新统计</title>
<style>
:root{--bg:#f5f6f8;--card:#fff;--line:#e5e8ee;--fg:#1f2329;--sub:#8a8f99;--accent:#2f6bff;--track:#eef0f4}
@media (prefers-color-scheme:dark){:root{--bg:#12151b;--card:#1b2029;--line:#2a3140;--fg:#e6e8ee;--sub:#8a93a3;--accent:#6b9bff;--track:#2a3140}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.5 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
.wrap{max-width:760px;margin:0 auto;padding:24px 16px 40px}
h1{font-size:20px;margin:0 0 4px}
.sub{color:var(--sub);font-size:12px;margin-bottom:16px}
.bar-top{display:flex;gap:10px;align-items:center;margin-bottom:14px}
button{background:var(--accent);color:#fff;border:0;border-radius:10px;padding:8px 16px;font-size:13px;cursor:pointer}
button:disabled{opacity:.6;cursor:default}
.status{font-size:12px;color:var(--sub)}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-bottom:16px}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px}
.card .k{color:var(--sub);font-size:12px}
.card .v{font-size:30px;font-weight:700;margin-top:4px}
.card .n{color:var(--sub);font-size:11px;margin-top:2px}
.box{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px 16px;margin-bottom:14px}
.box h2{font-size:14px;margin:0 0 10px}
.row{margin-bottom:10px}
.rowhead{display:flex;justify-content:space-between;font-size:13px}
.track{height:8px;border-radius:4px;background:var(--track);margin-top:4px;overflow:hidden}
.track i{display:block;height:100%;background:var(--accent);border-radius:4px}
.empty{color:var(--sub);font-size:12px}
.err{background:#fdecea;color:#b3261e;border:1px solid #f5c2c0;border-radius:12px;padding:10px 14px;font-size:13px;margin-bottom:14px;display:none}
@media (prefers-color-scheme:dark){.err{background:#3a1d1d;border-color:#6b2a2a;color:#ffb4ab}}
.note{color:var(--sub);font-size:12px;line-height:1.8}
</style>
</head>
<body>
<div class="wrap">
  <h1>YUv2 Hub 安装/更新统计</h1>
  <div class="sub">数据来源：Cloudflare Worker（telemetry.cjy007.de5.net）· 仅匿名安装 ID + 版本号，无 IP/机型/账号</div>
  <div class="bar-top">
    <button id="btn">刷新</button>
    <span class="status" id="status">正在加载…</span>
  </div>
  <div class="err" id="err"></div>
  <div class="cards">
    <div class="card"><div class="k">设备总数</div><div class="v" id="cTotal">–</div><div class="n">去重随机安装 ID</div></div>
    <div class="card"><div class="k">上报总次数</div><div class="v" id="cReports">–</div><div class="n">每设备每版本一次</div></div>
    <div class="card"><div class="k">升级过版本的设备</div><div class="v" id="cUpgraded">–</div><div class="n">上报过 ≥2 个版本号</div></div>
  </div>
  <div class="box"><h2>各版本设备分布（最近一次上报版本）</h2><div id="byVer" class="empty">–</div></div>
  <div class="box"><h2>升级到各版本的设备数（≥2 个版本记录）</h2><div id="upTo" class="empty">–</div></div>
  <div class="note">
    口径：APP 自 3.0.16 起，每台设备每个 versionCode 上报一次（随机 32 位安装 ID + versionCode/versionName）。3.0.15 及更早版本不上报；
    “升级过版本的设备”要等设备从旧版本升到新版本后才会有数字。<br>
    本页面每 30 秒自动刷新；内嵌的只是只读统计查询 token，请勿把本文件发到公开场合（泄露后可重新生成 token 并重新生成本文件）。
  </div>
</div>
<script>
const WORKER = "__WORKER__";
const TOKEN = "__TOKEN__";
const $ = (id) => document.getElementById(id);
function fmt(label) { return String(label || '').replace('|', ' · '); }
function bars(map) {
  const entries = Object.entries(map || {}).sort((a, b) => b[1] - a[1]);
  if (!entries.length) return '<div class="empty">暂无数据</div>';
  const max = Math.max(...entries.map(e => e[1]), 1);
  return entries.map(([k, v]) => {
    const pct = Math.round(v / max * 100);
    return '<div class="row"><div class="rowhead"><span>' + fmt(k) + '</span><b>' + v + '</b></div>' +
           '<div class="track"><i style="width:' + pct + '%"></i></div></div>';
  }).join('');
}
async function load() {
  const btn = $('btn');
  btn.disabled = true;
  $('status').textContent = '正在加载…';
  $('err').style.display = 'none';
  try {
    const res = await fetch(WORKER + '/stats?token=' + encodeURIComponent(TOKEN) + '&_=' + Date.now(), { cache: 'no-store' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const d = await res.json();
    if (!d || d.ok !== true) throw new Error((d && d.error) || '返回异常');
    $('cTotal').textContent = d.totalDevices;
    $('cReports').textContent = d.totalReports;
    $('cUpgraded').textContent = d.upgradedDevices;
    $('byVer').innerHTML = bars(d.devicesByVersion);
    $('upTo').innerHTML = bars(d.upgradedToVersion);
    $('status').textContent = '更新于 ' + new Date(d.generatedAt).toLocaleString('zh-CN');
  } catch (e) {
    $('err').style.display = 'block';
    $('err').textContent = '加载失败：' + (e && e.message ? e.message : e) + '。请检查本机网络能否访问 ' + WORKER + '（或稍后重试）。';
    $('status').textContent = '加载失败';
  } finally {
    btn.disabled = false;
  }
}
$('btn').addEventListener('click', load);
load();
setInterval(load, 30000);
</script>
</body>
</html>
'''

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--out', default='')
    args = ap.parse_args()
    url = key('telemetry-worker-url.txt', 'TELEMETRY_WORKER_URL')
    token = key('telemetry-admin-token.txt', 'TELEMETRY_ADMIN_TOKEN')
    if not url or not token:
        print('缺少 Worker 地址或查询 token（../keys/telemetry-worker-url.txt / telemetry-admin-token.txt）'); sys.exit(1)
    html = TEMPLATE.replace('__WORKER__', url.rstrip('/')).replace('__TOKEN__', token)
    outs = []
    if args.out:
        outs = [args.out]
    else:
        base = os.path.dirname(ROOT)  # 工作区根
        home = os.path.expanduser('~')
        candidates = [os.path.join(home, 'Desktop', 'YUv2-统计面板.html'),
                      os.path.join(base, 'YUv2-统计面板.html'),
                      os.path.join(KEYS, 'YUv2-统计面板.html')]
        outs = candidates
    for p in outs:
        d = os.path.dirname(p)
        if d and not os.path.isdir(d):
            os.makedirs(d, exist_ok=True)
        open(p, 'w', encoding='utf-8', newline='\n').write(html)
        print('written:', p, os.path.getsize(p), 'bytes')

if __name__ == '__main__':
    main()
