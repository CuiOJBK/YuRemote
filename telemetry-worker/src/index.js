// YuRemote 安装/更新匿名计数 Worker（Cloudflare Workers + KV）
//
// 路由：
//   POST /hit     body: {"id":"<32位小写hex>","vc":316,"vn":"3.0.16"}
//                 每台设备每个版本上报一次；KV 以 "d:<id>" 存设备记录（first/last/vc/vn/vs/hits），按设备 id 去重。
//                 返回 {"ok":true}（不返回任何统计数字，避免公开泄漏）。
//   GET  /stats   聚合统计；若环境变量 ADMIN_TOKEN 已配置，需带 ?token=<ADMIN_TOKEN>（否则 401）。
//   GET  /        服务信息。
//
// 统计口径：
//   totalDevices     去重设备总数（KV 中 d:* 记录数）
//   upgradedDevices  上报过 >=2 个不同 versionCode 的设备数（发生过版本升级）
//   devicesByVersion 每台设备“最近一次上报”的版本分布（vc|vn -> 设备数）
//   upgradedTo       upgradedDevices 中按“当前版本”分组（vc|vn -> 设备数），即“更新到该版本的设备数”
//
// 隐私：只存随机安装 ID 与版本号/时间戳，不存 IP、机型、账号、手机号等任何可识别个人的信息。

const ID_RE = /^[0-9a-f]{32}$/;
const MAX_BODY = 2048;

const CORS = {
  'access-control-allow-origin': '*',
  'access-control-allow-headers': 'content-type',
  'access-control-allow-methods': 'GET, POST, OPTIONS'
};

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      ...CORS
    }
  });
}

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function bars(map) {
  const entries = Object.entries(map || {}).sort((a, b) => b[1] - a[1]);
  if (!entries.length) {
    return '<div class="empty">暂无数据</div>';
  }
  const max = Math.max(...entries.map((e) => e[1]), 1);
  return entries.map(([k, v]) => {
    const name = k.replace('|', ' · ');
    const pct = Math.round((v / max) * 100);
    return `<div class="row"><div class="rowhead"><span>${esc(name)}</span><b>${v}</b></div><div class="bar"><i style="width:${pct}%"></i></div></div>`;
  }).join('');
}

export function renderDashboard(s, token) {
  const t = encodeURIComponent(token || '');
  const when = new Date(s.generatedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' });
  return `<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="refresh" content="60"><title>YUv2 Hub 安装/更新统计</title>
<style>
body{margin:0;background:#f5f6f8;color:#1f2329;font:14px/1.5 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
.wrap{max-width:760px;margin:0 auto;padding:24px 16px 40px}
h1{font-size:20px;margin:0 0 4px}
.sub{color:#8a8f99;font-size:12px;margin-bottom:18px}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-bottom:16px}
.card{background:#fff;border:1px solid #e5e8ee;border-radius:14px;padding:14px}
.card .k{color:#8a8f99;font-size:12px}
.card .v{font-size:30px;font-weight:700;margin-top:4px}
.card .n{color:#8a8f99;font-size:11px;margin-top:2px}
.box{background:#fff;border:1px solid #e5e8ee;border-radius:14px;padding:14px 16px;margin-bottom:14px}
.box h2{font-size:14px;margin:0 0 10px}
.row{margin-bottom:10px}
.rowhead{display:flex;justify-content:space-between;font-size:13px}
.bar{height:8px;border-radius:4px;background:#eef0f4;margin-top:4px;overflow:hidden}
.bar i{display:block;height:100%;background:#2f6bff;border-radius:4px}
.empty{color:#8a8f99;font-size:12px}
.ref{margin-top:6px;font-size:12px;color:#2f6bff;text-decoration:none}
.note{color:#8a8f99;font-size:12px;line-height:1.8}
@media (prefers-color-scheme:dark){body{background:#12151b;color:#e6e8ee}.card,.box{background:#1b2029;border-color:#2a3140}.bar{background:#2a3140}.card .k,.card .n,.sub,.note,.empty{color:#8a93a3}}
</style></head><body><div class="wrap">
<h1>YUv2 Hub 安装/更新统计</h1>
<div class="sub">统计时间：${esc(when)}（页面每 60 秒自动刷新）· <a class="ref" href="?token=${t}">立即刷新</a></div>
<div class="cards">
  <div class="card"><div class="k">设备总数</div><div class="v">${s.totalDevices}</div><div class="n">去重随机安装 ID</div></div>
  <div class="card"><div class="k">上报总次数</div><div class="v">${s.totalReports}</div><div class="n">每设备每版本一次</div></div>
  <div class="card"><div class="k">升级过版本的设备</div><div class="v">${s.upgradedDevices}</div><div class="n">上报过 ≥2 个版本号</div></div>
</div>
<div class="box"><h2>各版本设备分布（最近一次上报版本）</h2>${bars(s.devicesByVersion)}</div>
<div class="box"><h2>升级到各版本的设备数（≥2 个版本记录）</h2>${bars(s.upgradedToVersion)}</div>
<div class="note">口径：APP 自 3.0.16 起，每台设备每个 versionCode 上报一次随机安装 ID + 版本号（不采集 IP/机型/账号）。3.0.15 及更早版本不上报。<br>数据来源：Cloudflare Worker + KV（telemetry.cjy007.de5.net）。</div>
</div></body></html>`;
}

export async function handleDashboard(request, env) {
  const url = new URL(request.url);
  const token = url.searchParams.get('token') || '';
  if (env.ADMIN_TOKEN && token !== env.ADMIN_TOKEN) {
    return new Response('unauthorized：缺少或错误的 token（/dashboard?token=...）', { status: 401, headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' } });
  }
  const s = await computeStats(env);
  return new Response(renderDashboard(s, token), { status: 200, headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', ...CORS } });
}

async function readJson(request) {
  const len = Number(request.headers.get('content-length') || 0);
  if (len > MAX_BODY) {
    throw new Error('too large');
  }
  const text = await request.text();
  if (text.length > MAX_BODY) {
    throw new Error('too large');
  }
  return JSON.parse(text);
}

function sanitizeVersionName(raw) {
  return String(raw == null ? '' : raw).slice(0, 24).replace(/[^0-9A-Za-z._+-]/g, '');
}

export async function handleHit(request, env) {
  let body;
  try {
    body = await readJson(request);
  } catch (e) {
    return json({ ok: false, error: 'bad json' }, 400);
  }
  if (!body || typeof body !== 'object') {
    return json({ ok: false, error: 'bad json' }, 400);
  }
  const id = String(body.id || '').toLowerCase();
  const vc = Number(body.vc);
  const vn = sanitizeVersionName(body.vn);
  if (!ID_RE.test(id) || !Number.isInteger(vc) || vc <= 0 || vc > 1000000) {
    return json({ ok: false, error: 'bad params' }, 400);
  }
  const key = 'd:' + id;
  const now = Date.now();
  let rec = null;
  try {
    const raw = await env.KV.get(key);
    if (raw) {
      rec = JSON.parse(raw);
    }
  } catch (e) {
    rec = null;
  }
  if (!rec || typeof rec !== 'object' || !Array.isArray(rec.vs)) {
    rec = { first: now, last: now, vc: vc, vn: vn, vs: [vc], hits: 1 };
  } else {
    rec.last = now;
    rec.vc = vc;
    rec.vn = vn;
    rec.hits = (Number(rec.hits) || 0) + 1;
    if (!rec.vs.includes(vc)) {
      rec.vs.push(vc);
      if (rec.vs.length > 16) {
        rec.vs = rec.vs.slice(-16);
      }
    }
  }
  await env.KV.put(key, JSON.stringify(rec));
  return json({ ok: true });
}

export async function computeStats(env) {
  const devices = [];
  let cursor;
  do {
    const res = await env.KV.list({ prefix: 'd:', cursor: cursor });
    for (const k of (res.keys || [])) {
      const raw = await env.KV.get(k.name);
      if (!raw) {
        continue;
      }
      try {
        const r = JSON.parse(raw);
        if (r && typeof r === 'object') {
          devices.push(r);
        }
      } catch (e) {
        // 跳过损坏记录
      }
    }
    cursor = res.list_complete ? null : res.cursor;
  } while (cursor);

  const devicesByVersion = {};
  const upgradedTo = {};
  let upgraded = 0;
  let totalReports = 0;
  for (const d of devices) {
    totalReports += Number(d.hits) || 0;
    const label = String(d.vc) + '|' + String(d.vn || '');
    devicesByVersion[label] = (devicesByVersion[label] || 0) + 1;
    if (Array.isArray(d.vs) && d.vs.length >= 2) {
      upgraded++;
      upgradedTo[label] = (upgradedTo[label] || 0) + 1;
    }
  }
  return {
    ok: true,
    generatedAt: new Date().toISOString(),
    totalDevices: devices.length,
    totalReports: totalReports,
    upgradedDevices: upgraded,
    devicesByVersion: devicesByVersion,
    upgradedToVersion: upgradedTo
  };
}

export async function handleStats(request, env) {
  const url = new URL(request.url);
  if (env.ADMIN_TOKEN && url.searchParams.get('token') !== env.ADMIN_TOKEN) {
    return json({ ok: false, error: 'unauthorized' }, 401);
  }
  return json(await computeStats(env));
}

export async function handler(request, env) {
  const url = new URL(request.url);
  if (request.method === 'POST' && url.pathname === '/hit') {
    return handleHit(request, env);
  }
  if (request.method === 'GET' && url.pathname === '/stats') {
    return handleStats(request, env);
  }
  if (request.method === 'GET' && url.pathname === '/dashboard') {
    return handleDashboard(request, env);
  }
  if (request.method === 'OPTIONS') {
    return new Response(null, { status: 204, headers: CORS });
  }
  if (request.method === 'GET' && url.pathname === '/') {
    return json({ ok: true, service: 'yuremote-telemetry', routes: ['POST /hit', 'GET /stats'] });
  }
  return json({ ok: false, error: 'not found' }, 404);
}

export default {
  fetch: handler
};
