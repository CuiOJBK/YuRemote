// 本地可跑的 Worker 逻辑测试（不需要 Cloudflare 账号）：
//   node telemetry-worker/test/worker.test.mjs
import assert from 'node:assert/strict';
import { handler } from '../src/index.js';

function makeKV() {
  const map = new Map();
  return {
    map,
    async get(key) { return map.has(key) ? map.get(key) : null; },
    async put(key, value) { map.set(key, value); },
    async delete(key) { map.delete(key); },
    async list({ prefix = '', cursor } = {}) {
      const keys = [...map.keys()].filter((k) => k.startsWith(prefix)).sort().map((name) => ({ name }));
      const start = cursor ? Number(cursor) : 0;
      const page = keys.slice(start, start + 2); // 小页，故意触发分页逻辑
      const done = start + page.length >= keys.length;
      return { keys: page, list_complete: done, cursor: done ? undefined : String(start + page.length) };
    }
  };
}

const env = { KV: makeKV(), ADMIN_TOKEN: 'secret-test-token' };
let passed = 0;
function ok(name, cond) { assert.ok(cond, name); passed++; console.log('PASS', name); }

const hit = (body) => handler(new Request('https://x.workers.dev/hit', {
  method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body)
}), env);

const stats = async (token) => {
  const r = await handler(new Request('https://x.workers.dev/stats' + (token ? '?token=' + token : '')), env);
  return { status: r.status, body: await r.json() };
};

// 1) 参数校验
let r = await hit({ id: 'xyz', vc: 316, vn: '3.0.16' });
ok('非法 id → 400', r.status === 400);
r = await hit({ id: 'a'.repeat(32), vc: 0, vn: 'x' });
ok('非法 vc → 400', r.status === 400);
r = await handler(new Request('https://x.workers.dev/hit', { method: 'POST', body: 'not-json' }), env);
ok('坏 JSON → 400', r.status === 400);

// 2) 首次上报 + 去重
const idA = 'a'.repeat(32);
const idB = 'b'.repeat(32);
r = await hit({ id: idA, vc: 316, vn: '3.0.16' });
ok('首次 hit 200 ok', r.status === 200 && (await r.json()).ok === true);
r = await hit({ id: idA, vc: 316, vn: '3.0.16' });
ok('同版本重复 hit 仍 200', r.status === 200);
let rec = JSON.parse(env.KV.map.get('d:' + idA));
ok('同版本重复不增加 vs', rec.vs.length === 1 && rec.vs[0] === 316 && rec.hits === 2);

// 3) 设备 B 首报旧版本，随后升级到新版本
await hit({ id: idB, vc: 315, vn: '3.0.15' });
await hit({ id: idB, vc: 316, vn: '3.0.16' });
rec = JSON.parse(env.KV.map.get('d:' + idB));
ok('升级后 vs 记录两个版本', rec.vs.length === 2 && rec.vs.includes(315) && rec.vs.includes(316));

// 4) 版本名清洗（只保留安全字符）
const idC = 'c'.repeat(32);
await hit({ id: idC, vc: 317, vn: '3.0.<script>17 ' });
rec = JSON.parse(env.KV.map.get('d:' + idC));
ok('vn 清洗非法字符', rec.vn === '3.0.script17');

// 5) 统计接口鉴权
let s = await stats('');
ok('无 token → 401', s.status === 401);
s = await stats('wrong');
ok('错 token → 401', s.status === 401);
s = await stats('secret-test-token');
ok('正确 token → 200', s.status === 200 && s.body.ok === true);
ok('去重设备数 = 3', s.body.totalDevices === 3);
ok('上报总次数（含同版本重复）= 5', s.body.totalReports === 5);
ok('升级过的设备数 = 1', s.body.upgradedDevices === 1);
ok('当前版本分布合计 = 3', Object.values(s.body.devicesByVersion).reduce((a, b) => a + b, 0) === 3);
ok('设备 B 当前在 316', s.body.devicesByVersion['316|3.0.16'] === 2);
ok('升级到 316 的设备 = 1', s.body.upgradedToVersion['316|3.0.16'] === 1);

// 6) 未知路由 404 / 根路径信息
r = await handler(new Request('https://x.workers.dev/nope'), env);
ok('未知路由 404', r.status === 404);
r = await handler(new Request('https://x.workers.dev/'), env);
ok('根路径服务信息', r.status === 200 && (await r.json()).service === 'yuremote-telemetry');

// 7) 未配置 ADMIN_TOKEN 时 /stats 可匿名读（本地自测/临时状态）
const env2 = { KV: makeKV() };
r = await handler(new Request('https://x.workers.dev/stats'), env2);
ok('未配 ADMIN_TOKEN 时 /stats 200', r.status === 200);

// 8) CORS 头 + /dashboard 页面
let r2 = await handler(new Request('https://x.workers.dev/stats?token=secret-test-token'), env);
ok('stats 带 CORS 头', r2.headers.get('access-control-allow-origin') === '*');
r2 = await handler(new Request('https://x.workers.dev/dashboard'), env);
ok('dashboard 无 token → 401', r2.status === 401);
r2 = await handler(new Request('https://x.workers.dev/dashboard?token=secret-test-token'), env);
const page = await r2.text();
ok('dashboard 带 token → 200 html', r2.status === 200 && (r2.headers.get('content-type') || '').includes('text/html'));
ok('dashboard 含设备数/版本分布', page.includes('设备总数') && page.includes('316 · 3.0.16') && page.includes('YUv2 Hub 安装/更新统计'));
r2 = await handler(new Request('https://x.workers.dev/stats?token=x', { method: 'OPTIONS' }), env);
ok('OPTIONS 预检 204 + CORS', r2.status === 204 && r2.headers.get('access-control-allow-origin') === '*');

console.log('RESULT passed=' + passed);
