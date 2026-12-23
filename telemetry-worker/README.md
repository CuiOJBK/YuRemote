# yuremote-telemetry（Cloudflare Worker 匿名计数）

统计“多少台设备安装/更新到哪个版本”。APP 端每台设备每个 versionCode 上报一次：随机安装 ID + versionCode + versionName。

- `POST /hit` body `{"id":"<32位hex>","vc":316,"vn":"3.0.16"}` → KV `d:<id>` 记录 `{first,last,vc,vn,vs[],hits}`
- `GET /stats?token=<ADMIN_TOKEN>` → `{totalDevices,totalReports,upgradedDevices,devicesByVersion,upgradedToVersion}`
- `GET /dashboard?token=<ADMIN_TOKEN>` → 服务端渲染的统计网页（大数字卡片 + 版本分布条形图，60 秒自动刷新）
- 所有 JSON 响应带 `Access-Control-Allow-Origin: *`（供本地单文件 HTML 面板 `scripts/make_stats_html.py` 生成的 `YUv2-统计面板.html` 跨域取数）
- `GET /` 服务信息

部署/查看（凭据在仓库外 `../keys/`）：
```
bash scripts/deploy_telemetry_worker.sh     # 一键部署（KV + secret + custom domain）
python scripts/telemetry_stats.py           # 查看统计
python scripts/make_stats_html.py        # 生成可在任意电脑双击打开的单文件统计面板 HTML（桌面/工作区/keys 各一份）
node telemetry-worker/test/worker.test.mjs  # 本地逻辑测试（25 项）
```

线上地址：`https://telemetry.cjy007.de5.net`（自定义域；`workers.dev` 域名在部分网络被阻断，仅作为备用）。
