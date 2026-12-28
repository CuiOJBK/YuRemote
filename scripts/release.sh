#!/usr/bin/env bash
# 发布 APK 到 GitHub Release（immutable-safe 流程）：
#   生成 update.json -> 建 draft release -> 上传 APK -> 校验资产 digest -> publish（锁定 tag 与附件）-> 回读 immutable/digest/可下载
# 用法:
#   bash scripts/build_apk.sh                 # 先构建
#   bash scripts/release.sh --write-update    # 只生成/刷新仓库根 update.json（不发布）
#   bash scripts/release.sh                   # 完整发布（会真正 publish，不可撤回附件）
# 凭据: 从 `git credential fill` 读取，不入库、不打印。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="${YUREMOTE_REPO:-CuiOJBK/YuRemote}"
BRANCH="${YUREMOTE_BRANCH:-main}"
MODE="publish"
if [ "${1:-}" = "--write-update" ]; then MODE="update-only"; shift; fi
APK="${1:-$ROOT/build/NORI.apk}"
API="https://api.github.com"
TMP="$ROOT/build/release-tmp"; mkdir -p "$TMP"
MS_REPO="${YUREMOTE_MS_REPO:-C995411602/YuRemote-update}"
UPLOAD="https://uploads.github.com"
CERT_SHA256="ceb2bd34fdff5812b03778b4cfa3e6b07d6f221fc1232e6954c085b767255745"

# 版本：与 build_apk.sh 同一套推导规则
GRADLE="$ROOT/app/build.gradle"
VERSION_NAME=$(sed -n 's/^[[:space:]]*versionName[[:space:]]*"\([^"]*\)".*/\1/p' "$GRADLE" | head -1)
V_MAJOR=$(echo "$VERSION_NAME" | cut -d. -f1)
V_MINOR=$(echo "$VERSION_NAME" | cut -d. -f2)
V_PATCH=$(echo "$VERSION_NAME" | cut -d. -f3)
VERSION_CODE=$((V_MAJOR * 100 + V_MINOR * 10 + V_PATCH))
TAG="v$VERSION_NAME"
ASSET="NORI-$TAG.apk"  # NORI 命名：NORI-vX.Y.Z.apk（2026-12-28 起；旧版本 YUv2Hub-* 附件保留不变）

[ -f "$APK" ] || { echo "找不到 APK：$APK（先跑 bash scripts/build_apk.sh）"; exit 1; }
SIZE=$(stat -c %s "$APK")
SHA=$(sha256sum "$APK" | awk '{print $1}')
echo "版本: $VERSION_NAME ($VERSION_CODE)  tag: $TAG"
echo "APK : $APK"
echo "大小: $SIZE 字节  sha256: $SHA"

# ---- 1. update.json ----
export YR_VC="$VERSION_CODE" YR_VN="$VERSION_NAME" YR_TAG="$TAG" YR_ASSET="$ASSET" YR_SHA="$SHA" YR_SIZE="$SIZE" YR_REPO="$REPO" YR_CERT="$CERT_SHA256" YR_MS_REPO="$MS_REPO"
export YR_CHANGELOG="${YUREMOTE_CHANGELOG:-发布签名切换为正式证书 CN=YuRemote（3.0.6 及更早版本由旧调试证书签名，需先卸载旧版再安装本版）|Release 启用不可变发布：tag 与附件发布后锁定，资产带 SHA-256 digest|魔搭镜像仓库 C995411602/YuRemote-update 同步 update.json 与 APK，国内网络更新首选该源}"
python - "$ROOT/update.json" <<'PY'
import datetime, json, os, sys
path = sys.argv[1]
vc = int(os.environ["YR_VC"]); sha = os.environ["YR_SHA"]; size = int(os.environ["YR_SIZE"])
prev = None
if os.path.exists(path):
    try: prev = json.load(open(path, encoding="utf-8"))
    except Exception: prev = None
same = bool(prev and prev.get("versionCode") == vc and (prev.get("apk") or {}).get("sha256") == sha and (prev.get("apk") or {}).get("size") == size)
if same:
    print("update.json 未变化（复用已发布时间）")
    sys.exit(0)
ms = "https://modelscope.cn/models/%s/resolve/master/apk/%s" % (os.environ.get("YR_MS_REPO", "C995411602/YuRemote-update"), os.environ["YR_ASSET"])
gh = "https://github.com/%s/releases/download/%s/%s" % (os.environ["YR_REPO"], os.environ["YR_TAG"], os.environ["YR_ASSET"])
doc = {
    "schema": 1,
    "versionCode": vc,
    "versionName": os.environ["YR_VN"],
    "tag": os.environ["YR_TAG"],
    "minSupportedVersionCode": 0,
    "mandatory": False,
    "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "changelog": [c for c in os.environ["YR_CHANGELOG"].split("|") if c],
    "apk": {
        "name": os.environ["YR_ASSET"],
        "size": size,
        "sha256": sha,
        "urls": [ms, gh],
    },
}
open(path, "w", encoding="utf-8", newline="\n").write(json.dumps(doc, ensure_ascii=False, indent=2) + "\n")
print("已写入 update.json")
PY
[ "$MODE" = "update-only" ] && { echo "仅生成 update.json，结束"; exit 0; }

# ---- 2. 凭据 ----
# 凭据来源：环境变量 GITHUB_TOKEN → ~/.git-credentials（store helper 落盘）→ git credential fill（8s 超时）
TOKEN="${GITHUB_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -f "$HOME/.git-credentials" ]; then
  TOKEN=$(python "$ROOT/scripts/read_gh_token.py" 2>/dev/null || true)
fi
if [ -z "$TOKEN" ]; then
  TOKEN=$(timeout 8 git -c credential.helper= credential fill <<'CEOF' | sed -n 's/^password=//p'
protocol=https
host=github.com
path=CuiOJBK/YuRemote.git

CEOF
  ) || true
fi
[ -n "$TOKEN" ] || { echo "无法取得 GitHub 凭据（可设置 GITHUB_TOKEN 或写入 ~/.git-credentials）"; exit 1; }
api() { curl -sS -m 60 -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" "$@"; }

# 已存在同名 tag/release 则拒绝（immutable：绝不覆盖或重建）
if api "$API/repos/$REPO/releases/tags/$TAG" | grep -q '"tag_name"'; then
  echo "Release $TAG 已存在，拒绝覆盖（若确需重发请提升版本号）"; exit 1
fi

# ---- 3. 建 draft release ----
BODY=$(python - <<'PY'
import json, os
sha = os.environ["YR_SHA"]
lines = [
    "## v%s" % os.environ["YR_VN"], "",
]
for c in os.environ["YR_CHANGELOG"].split("|"):
    if c: lines.append("- " + c)
lines += [
    "",
    "```",
    "sha256  %s" % sha,
    "大小    %s 字节" % os.environ["YR_SIZE"],
    "签名    CN=YuRemote, OU=Release, O=YuRemote, L=Local, C=CN（RSA 4096）",
    "指纹    %s" % os.environ["YR_CERT"],
    "```", "",
    "> 3.0.6 及之前为旧调试证书签名，与本包签名不一致，Android 不允许覆盖安装：请先卸载旧版再安装本版。",
]
print(json.dumps({
    "tag_name": os.environ["YR_TAG"],
    "target_commitish": "main",
    "name": "v%s" % os.environ["YR_VN"],
    "draft": True,
    "prerelease": False,
    "body": "\n".join(lines),
}, ensure_ascii=False))
PY
)
echo "$BODY" | api -X POST "$API/repos/$REPO/releases" -d @- > "$TMP/created.json"
ID=$(python -c "import json,sys;print(json.load(open(sys.argv[1],encoding='utf-8')).get('id',''))" "$TMP/created.json")
if [ -z "$ID" ]; then echo "创建 draft 失败："; head -c 600 "$TMP/created.json"; echo; exit 1; fi
echo "draft release 已创建: id=$ID"

cleanup_draft() {
  if [ "${PUBLISHED:-0}" != "1" ]; then
    echo "失败，清理 draft release id=$ID …"
    api -X DELETE "$API/repos/$REPO/releases/$ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_draft EXIT

# ---- 4. 上传资产 ----
echo "上传 $ASSET（约 95 MB，通常 1~2 分钟）…"
UP=$(curl -sS -m 900 -X POST -H "Authorization: Bearer $TOKEN" -H "Accept: application/vnd.github+json" \
  -H "Content-Type: application/octet-stream" --data-binary @"$APK" \
  "$UPLOAD/repos/$REPO/releases/$ID/assets?name=$ASSET")
UP_STATE=$(echo "$UP" | python -c "import sys,json;d=json.load(sys.stdin);print(d.get('state',''), d.get('size',''), d.get('digest',''))" 2>/dev/null || true)
echo "上传结果: $UP_STATE"
case "$UP_STATE" in
  uploaded\ "$SIZE"\ sha256:$SHA) ;;
  *) echo "上传校验失败（期望 uploaded $SIZE sha256:$SHA）:"; echo "$UP" | head -c 600; echo; exit 1 ;;
esac

# ---- 5. publish ----
api -X PATCH "$API/repos/$REPO/releases/$ID" -d '{"draft":false}' > "$TMP/pub.json"
PUBLISHED=1
python - "$TMP/pub.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1], encoding='utf-8'))
if d.get('draft') is not False:
    print('publish 失败:', d); sys.exit(1)
print('已发布: tag=%s immutable=%s' % (d.get('tag_name'), d.get('immutable')))
PY

# ---- 6. 回读校验 ----
sleep 2
api "$API/repos/$REPO/releases/tags/$TAG" > "$TMP/get.json"
python - "$TMP/get.json" <<'PY'
import json, os, sys
d = json.load(open(sys.argv[1], encoding='utf-8'))
sha, size, asset = os.environ['YR_SHA'], int(os.environ['YR_SIZE']), os.environ['YR_ASSET']
ok = True
def check(name, cond, detail=''):
    global ok
    print(('PASS ' if cond else 'FAIL ') + name + (('  ' + str(detail)) if detail != '' else ''))
    ok = ok and cond
check('tag', d.get('tag_name') == os.environ['YR_TAG'], d.get('tag_name'))
check('published', d.get('draft') is False, 'draft=%s' % d.get('draft'))
check('immutable', d.get('immutable') is True, 'immutable=%s' % d.get('immutable'))
assets = [a for a in d.get('assets', []) if a.get('name') == asset]
check('asset present', len(assets) == 1, [a.get('name') for a in d.get('assets', [])])
if assets:
    a = assets[0]
    check('asset state', a.get('state') == 'uploaded', a.get('state'))
    check('asset size', a.get('size') == size, a.get('size'))
    check('asset digest', a.get('digest') == 'sha256:' + sha, a.get('digest'))
    check('download url', a.get('browser_download_url', '').endswith('/releases/download/%s/%s' % (os.environ['YR_TAG'], asset)), a.get('browser_download_url'))
sys.exit(0 if ok else 1)
PY
URL="https://github.com/$REPO/releases/download/$TAG/$ASSET"
CODE=$(curl -s -o /dev/null -w "%{http_code}" -L -r 0-0 -H "Range: bytes=0-0" "$URL")
echo "下载直链 Range 探测: HTTP $CODE  $URL"
[ "$CODE" = "206" ] || [ "$CODE" = "200" ] || { echo "直链不可用"; exit 1; }
# ---- 7. 同步魔搭国内镜像（国内网络 raw/jsDelivr/GitHub 不可达，镜像为真机可用源） ----
echo "=== 7. 同步魔搭镜像仓库 $MS_REPO ==="
python -m modelscope.cli.cli upload "$MS_REPO" "$APK" "apk/$ASSET" > "$TMP/ms_apk.log" 2>&1 || { echo "魔搭 APK 上传失败："; tail -5 "$TMP/ms_apk.log"; exit 1; }
echo "魔搭 APK 已上传: apk/$ASSET"
python -m modelscope.cli.cli upload "$MS_REPO" "$ROOT/update.json" "update.json" > "$TMP/ms_json.log" 2>&1 || { echo "魔搭 update.json 上传失败："; tail -5 "$TMP/ms_json.log"; exit 1; }
echo "魔搭 update.json 已上传"
# 匿名回读校验：清单版本/sha 与实际一致、APK 镜像地址可下载且首字节 Range 206
MS_MANIFEST="https://modelscope.cn/models/$MS_REPO/resolve/master/update.json"
MS_APK_URL=$(python -c "import json,sys;d=json.load(open(sys.argv[1],encoding='utf-8'));print(d['apk']['urls'][0])" "$ROOT/update.json")
MS_SHA=$(curl -s -m 20 "$MS_MANIFEST" | python -c "import sys,json;d=json.load(sys.stdin);print(d['apk']['sha256'], d['versionCode'])" 2>/dev/null || true)
echo "魔搭清单回读: $MS_SHA  期望: $SHA $VERSION_CODE"
[ "$MS_SHA" = "$SHA $VERSION_CODE" ] || { echo "魔搭 update.json 回读不一致"; exit 1; }
MS_CODE=$(curl -s -o /dev/null -w "%{http_code}" -L -r 0-0 -m 30 "$MS_APK_URL")
echo "魔搭 APK 直链 Range 探测: HTTP $MS_CODE  $MS_APK_URL"
[ "$MS_CODE" = "206" ] || [ "$MS_CODE" = "200" ] || { echo "魔搭 APK 直链不可用"; exit 1; }
echo "DONE: $TAG 已按 immutable release 发布，并同步魔搭镜像"
