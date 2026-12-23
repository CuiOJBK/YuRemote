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

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store'
    }
  });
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
  if (request.method === 'GET' && url.pathname === '/') {
    return json({ ok: true, service: 'yuremote-telemetry', routes: ['POST /hit', 'GET /stats'] });
  }
  return json({ ok: false, error: 'not found' }, 404);
}

export default {
  fetch: handler
};
