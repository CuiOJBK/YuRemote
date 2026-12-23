# yuremote-telemetry（Cloudflare Worker 匿名计数）

统计“多少台设备安装/更新到哪个版本”。APP 端每台设备每个 versionCode 上报一次：随机安装 ID + versionCode + versionName。

- `POST /hit` body `{"id":"<32位hex>","vc":316,"vn":"3.0.16"}` → KV `d:<id>` 记录 `{first,last,vc,vn,vs[],hits}`
- `GET /stats?token=<ADMIN_TOKEN>` → `{totalDevices,totalReports,upgradedDevices,devicesByVersion,upgradedToVersion}`
- `GET /` 服务信息

部署/查看（凭据在仓库外 `../keys/`）：
```
bash scripts/deploy_telemetry_worker.sh     # 一键部署（KV + secret + custom domain）
python scripts/telemetry_stats.py           # 查看统计
node telemetry-worker/test/worker.test.mjs  # 本地逻辑测试（20 项）
```

线上地址：`https://telemetry.cjy007.de5.net`（自定义域；`workers.dev` 域名在部分网络被阻断，仅作为备用）。
