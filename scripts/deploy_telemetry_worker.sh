#!/usr/bin/env bash
# 部署 YuRemote 匿名计数 Worker（Cloudflare Workers + KV）:
#   前置：Cloudflare API Token 写入 ../keys/cloudflare-api-token.txt（或环境变量 CLOUDFLARE_API_TOKEN）
#        Token 权限：Account → Workers Scripts: Edit、Workers KV Storage: Edit（Account Settings: Read 可选）
#   脚本会自动：查 Account ID → 创建/复用 KV 命名空间 KV_TELEMETRY → 写 wrangler.local.toml →
#                设置 ADMIN_TOKEN secret → wrangler deploy → 冒烟测试 /hit 与 /stats → 写 ../keys/telemetry-*
# 用法：bash scripts/deploy_telemetry_worker.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WROOT="$ROOT/telemetry-worker"
KEYS="$ROOT/../keys"
API="https://api.cloudflare.com/client/v4"
NODE_BIN="/c/Users/99541/.workbuddy/binaries/node/versions/22.23.4-6"
export PATH="$NODE_BIN:$PATH"
export NODE_OPTIONS="${NODE_OPTIONS:-}"

TOKEN="${CLOUDFLARE_API_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -f "$KEYS/cloudflare-api-token.txt" ]; then
  TOKEN=$(tr -d ' \r\n' < "$KEYS/cloudflare-api-token.txt")
fi
[ -n "$TOKEN" ] || { echo "缺少 Cloudflare API Token：写入 ../keys/cloudflare-api-token.txt 或设置 CLOUDFLARE_API_TOKEN"; exit 1; }
export CLOUDFLARE_API_TOKEN="$TOKEN"
mkdir -p "$KEYS"

cf() { curl -sS -m 60 -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" "$@"; }

# 1) Account ID
ACCOUNT="${CLOUDFLARE_ACCOUNT_ID:-}"
if [ -z "$ACCOUNT" ] && [ -f "$KEYS/cloudflare-account-id.txt" ]; then
  ACCOUNT=$(tr -d ' \r\n' < "$KEYS/cloudflare-account-id.txt")
fi
if [ -z "$ACCOUNT" ]; then
  ACCOUNT=$(cf "$API/accounts" | python -c "import sys,json;d=json.load(sys.stdin);a=d.get('result') or [];print(a[0]['id'] if a and d.get('success') else '')" 2>/dev/null || true)
fi
[ -n "$ACCOUNT" ] || { echo "无法获取 Account ID（Token 权限或账号问题）"; exit 1; }
export CLOUDFLARE_ACCOUNT_ID="$ACCOUNT"
echo "$ACCOUNT" > "$KEYS/cloudflare-account-id.txt"
echo "Account ID: $ACCOUNT"

# 1.5) workers.dev 子域名（未注册则注册 yuremote；已存在会报 already has，忽略）
cf -X PUT "$API/accounts/$ACCOUNT/workers/subdomain" --data '{"subdomain":"yuremote"}' >/dev/null 2>&1 || true

# 自定义域（workers.dev 在部分网络被阻断，APP 使用的是自定义域；需小写字母数字与 . -）
TELEMETRY_HOST="${YUREMOTE_TELEMETRY_HOST:-telemetry.cjy007.de5.net}"
TELEMETRY_ZONE_ID="${YUREMOTE_TELEMETRY_ZONE_ID:-8189c9906686ab443fb8a0f1b6893a39}"

# 2) KV namespace（查找已有的 KV_TELEMETRY，否则新建）
NS_ID=$(cf "$API/accounts/$ACCOUNT/storage/kv/namespaces?per_page=100" | python -c "
import sys,json
d=json.load(sys.stdin)
for n in (d.get('result') or []):
    if n.get('title')=='KV_TELEMETRY': print(n['id']); break
" 2>/dev/null || true)
if [ -z "$NS_ID" ]; then
  NS_ID=$(cf -X POST "$API/accounts/$ACCOUNT/storage/kv/namespaces" --data '{"title":"KV_TELEMETRY"}' | python -c "import sys,json;d=json.load(sys.stdin);print(d['result']['id'] if d.get('success') else '')" 2>/dev/null || true)
fi
[ -n "$NS_ID" ] || { echo "无法创建/找到 KV 命名空间（Token 需 Workers KV Storage: Edit）"; exit 1; }
echo "KV namespace KV_TELEMETRY id: $NS_ID"

# 3) wrangler.local.toml（不入库）
cat > "$WROOT/wrangler.local.toml" <<TOML
name = "yuremote-telemetry"
main = "src/index.js"
compatibility_date = "2026-12-01"
workers_dev = true
account_id = "$ACCOUNT"

[[kv_namespaces]]
binding = "KV"
id = "$NS_ID"

[[routes]]
pattern = "$TELEMETRY_HOST"
custom_domain = true
TOML

# 4) ADMIN_TOKEN（stats 查询口令，仓库外保存）
ADMIN_TOKEN=""
if [ -f "$KEYS/telemetry-admin-token.txt" ]; then
  ADMIN_TOKEN=$(tr -d ' \r\n' < "$KEYS/telemetry-admin-token.txt")
fi
if [ -z "$ADMIN_TOKEN" ]; then
  ADMIN_TOKEN=$(python -c "import secrets;print(secrets.token_hex(16))")
  printf '%s' "$ADMIN_TOKEN" > "$KEYS/telemetry-admin-token.txt"
fi

# 5) 部署（先用 wrangler secret put，再 deploy）
cd "$WROOT"
echo "$ADMIN_TOKEN" | npx --yes wrangler@4 secret put ADMIN_TOKEN -c wrangler.local.toml >/dev/null
DEPLOY_OUT=$(npx --yes wrangler@4 deploy -c wrangler.local.toml 2>&1)
echo "$DEPLOY_OUT" | tail -6
WORKER_URL="https://$TELEMETRY_HOST"
echo "$DEPLOY_OUT" | grep -E "$TELEMETRY_HOST" || true
echo "$WORKER_URL" > "$KEYS/telemetry-worker-url.txt"
echo "Worker URL: $WORKER_URL"

# 6) 冒烟测试
TID=$(python -c "import uuid;print(uuid.uuid4().hex)")
echo "hit: $(curl -sS -m 20 -X POST "$WORKER_URL/hit" -H 'Content-Type: application/json' -d "{\"id\":\"$TID\",\"vc\":1,\"vn\":\"smoke-test\"}")"
echo "stats(无 token): HTTP $(curl -s -o /dev/null -w '%{http_code}' "$WORKER_URL/stats")"
curl -sS -m 20 "$WORKER_URL/stats?token=$ADMIN_TOKEN" | python -c "import sys,json;d=json.load(sys.stdin);print('stats(带 token): totalDevices=%s upgradedDevices=%s' % (d.get('totalDevices'), d.get('upgradedDevices')))"
echo "完成：把 Worker URL 回填到 UpdateRules.TELEMETRY_URL（+ /hit）后重新构建发布"
