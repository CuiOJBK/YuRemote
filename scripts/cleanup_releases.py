#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
GitHub Releases 清理工具：删除指定仓库中调试/测试阶段发布的 Release。

识别目标（可组合，任一命中即候选，规则之间为“或”）：
  --name-pattern REGEX      Release 名称匹配（大小写不敏感）
  --tag-pattern  REGEX      标签名匹配（大小写不敏感）
  --prerelease {any,yes,no} 预发布标记：yes=只选预发布，no=只选非预发布，any=不按此筛选（默认）

保护规则（硬性，优先级高于匹配；命中任一即保留，绝不删除）：
  1. GitHub “latest” 发布（/releases/latest 返回的最新稳定版）永远保留；
  2. --keep-tags 指定标签、--keep-tag-pattern / --keep-name-pattern 命中的版本保留；
  3. “正式发布版本”：非草稿、非预发布、标签符合 --official-pattern（默认 ^v?\\d+\\.\\d+\\.\\d+$）的稳定版本，
     默认受保护，必须显式加 --include-stable 才允许删除（仍不会删 latest）；
  4. 不匹配任何识别规则的版本自动保留。

安全流程：
  先拉全量 Release → 分类（待删除 / 保留+原因）→ 打印待删除清单与数量 →
  交互确认（必须输入 yes）→ 逐个 DELETE → 打印“已删除”与“保留”清单。
  --dry-run 只打印计划不删除；--yes 跳过交互确认（自动化用，慎用）。

凭据：--token > 环境变量 GITHUB_TOKEN > ~/.git-credentials（不落日志、不打印）。
退出码：0 成功 / 无需删除 / 用户取消；1 参数或接口错误。

示例：
  python scripts/cleanup_releases.py --repo CuiOJBK/YuRemote \\
      --tag-pattern '^v3\\.0\\.(8|10)$' --include-stable --dry-run
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

API = "https://api.github.com"
DEFAULT_REPO = "CuiOJBK/YuRemote"
DEFAULT_OFFICIAL_PATTERN = r"^v?\d+\.\d+\.\d+$"
DRAFT_MARK = "（草稿）"


# --------------------------------------------------------------------------- 凭据

def read_token_from_store():
    """从 ~/.git-credentials 读取 github.com 的令牌（不打印）。"""
    p = os.path.expanduser("~/.git-credentials")
    try:
        with open(p, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if "github.com" in line and line.startswith("http"):
                    u = urllib.parse.urlparse(line)
                    if u.password:
                        return urllib.parse.unquote(u.password)
    except OSError:
        pass
    return ""


def resolve_token(explicit):
    if explicit:
        return explicit.strip()
    env = os.environ.get("GITHUB_TOKEN", "").strip()
    if env:
        return env
    return read_token_from_store()


# --------------------------------------------------------------------------- HTTP

def api_request(method, path, token, body=None, timeout=30):
    """调用 GitHub REST API；返回 (status, parsed_json_or_None)。错误抛 RuntimeError。"""
    url = API + path
    data = None
    headers = {
        "Authorization": "Bearer " + token,
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "YuRemote-release-cleaner",
    }
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            parsed = json.loads(raw.decode("utf-8")) if raw.strip() else None
            return resp.status, parsed
    except urllib.error.HTTPError as e:
        detail = ""
        try:
            detail = e.read().decode("utf-8", "replace")[:300]
        except Exception:
            pass
        raise RuntimeError("GitHub API %s %s -> HTTP %s %s" % (method, path, e.code, detail))
    except urllib.error.URLError as e:
        raise RuntimeError("网络错误 %s %s -> %s" % (method, path, e))


def fetch_releases(repo, token):
    """分页拉取仓库全部 Release（含草稿、预发布）。"""
    out = []
    page = 1
    while True:
        path = "/repos/%s/releases?per_page=100&page=%d" % (repo, page)
        status, data = api_request("GET", path, token)
        if status != 200 or not isinstance(data, list):
            raise RuntimeError("拉取 releases 失败：HTTP %s" % status)
        out.extend(data)
        if len(data) < 100:
            break
        page += 1
        if page > 50:  # 防御：最多 5000 条
            break
    return out


def fetch_latest_id(repo, token):
    """GitHub 认定的最新稳定 Release 的 id；没有则返回 None。"""
    try:
        status, data = api_request("GET", "/repos/%s/releases/latest" % repo, token)
        if status == 200 and isinstance(data, dict):
            return data.get("id")
    except RuntimeError as e:
        # 404 = 仓库没有任何已发布正式版（全是预发布/草稿），不算错误
        if "HTTP 404" in str(e):
            return None
        raise
    return None


def delete_release(repo, token, release_id):
    """DELETE Release（immutable release 也允许删除；删除后 tag 锁随之解除）。"""
    status, _ = api_request("DELETE", "/repos/%s/releases/%d" % (repo, release_id), token)
    return status == 204


def delete_tag_ref(repo, token, tag):
    """删除 git tag 引用（可选）；返回结果描述。"""
    path = "/repos/%s/git/refs/tags/%s" % (repo, urllib.parse.quote(tag, safe=""))
    try:
        status, _ = api_request("DELETE", path, token)
        return "已删除" if status == 204 else ("HTTP %s" % status)
    except RuntimeError as e:
        msg = str(e)
        if "HTTP 422" in msg or "HTTP 404" in msg:
            return "不存在或已被保护（%s）" % ("422" if "422" in msg else "404")
        return "失败：%s" % msg


# --------------------------------------------------------------------------- 规则与分类（纯函数，便于单测）

def compile_optional(pattern, label):
    if not pattern:
        return None
    try:
        return re.compile(pattern, re.IGNORECASE)
    except re.error as e:
        raise ValueError("%s 不是合法正则：%s（%s）" % (label, pattern, e))


def build_config(args):
    return {
        "name_re": compile_optional(args.name_pattern, "--name-pattern"),
        "tag_re": compile_optional(args.tag_pattern, "--tag-pattern"),
        "prerelease": args.prerelease,
        "keep_re": compile_optional(args.keep_tag_pattern, "--keep-tag-pattern"),
        "keep_name_re": compile_optional(args.keep_name_pattern, "--keep-name-pattern"),
        "official_re": compile_optional(args.official_pattern, "--official-pattern"),
        "keep_tags": set(t.strip() for t in (args.keep_tags or "").split(",") if t.strip()),
        "include_stable": bool(args.include_stable),
    }


def match_rules(rel, cfg):
    """返回命中的识别规则列表（空表示不匹配，不删除）。多规则为“或”。"""
    hits = []
    name = rel.get("name") or ""
    tag = rel.get("tag_name") or ""
    if cfg["name_re"] is not None and cfg["name_re"].search(name):
        hits.append("名称匹配/%s/" % cfg["name_re"].pattern)
    if cfg["tag_re"] is not None and cfg["tag_re"].search(tag):
        hits.append("标签匹配/%s/" % cfg["tag_re"].pattern)
    if cfg["prerelease"] == "yes" and rel.get("prerelease"):
        hits.append("预发布=是")
    if cfg["prerelease"] == "no" and not rel.get("prerelease"):
        hits.append("预发布=否")
    return hits


def hard_keep_reason(rel, cfg, latest_id):
    """无条件保护（与是否匹配清理规则无关）：latest、--keep-tags、保护正则。"""
    rid = rel.get("id")
    tag = rel.get("tag_name") or ""
    name = rel.get("name") or ""
    if latest_id is not None and rid == latest_id:
        return "最新稳定版本（latest）"
    if tag in cfg["keep_tags"]:
        return "在保护标签清单（--keep-tags）"
    if cfg["keep_re"] is not None and cfg["keep_re"].search(tag):
        return "命中保护标签规则（--keep-tag-pattern）"
    if cfg["keep_name_re"] is not None and cfg["keep_name_re"].search(name):
        return "命中保护名称规则（--keep-name-pattern）"
    return None


def official_protect_reason(rel, cfg):
    """正式发布版本保护：非草稿、非预发布且标签符合 --official-pattern；需 --include-stable 才放开。"""
    tag = rel.get("tag_name") or ""
    is_draft = bool(rel.get("draft"))
    is_pre = bool(rel.get("prerelease"))
    if (not is_draft) and (not is_pre) and cfg["official_re"] is not None and cfg["official_re"].search(tag):
        if not cfg["include_stable"]:
            return "正式发布版本（稳定语义化标签；需 --include-stable 才允许删除）"
    return None


def protection_reason(rel, cfg, latest_id):
    """兼容旧接口：先看无条件保护，再看正式版保护；都未命中返回 None。"""
    return hard_keep_reason(rel, cfg, latest_id) or official_protect_reason(rel, cfg)


def classify(releases, cfg, latest_id):
    """
    分类全部 Release：
      targets: [{"release": rel, "matched": [规则...]}]
      kept:    [{"release": rel, "reason": 原因}]
    """
    targets = []
    kept = []
    for rel in releases:
        # 1) 无条件保护优先（latest / 保护清单 / 保护正则），不论是否命中清理规则都先标保护原因
        hard = hard_keep_reason(rel, cfg, latest_id)
        if hard:
            kept.append({"release": rel, "reason": hard})
            continue
        # 2) 不匹配任何识别规则 → 保留
        hits = match_rules(rel, cfg)
        if not hits:
            kept.append({"release": rel, "reason": "未匹配清理规则"})
            continue
        # 3) 正式稳定版默认保护（--include-stable 放开，但 latest 已在第 1 步保护）
        official = official_protect_reason(rel, cfg)
        if official:
            kept.append({"release": rel, "reason": official})
            continue
        targets.append({"release": rel, "matched": hits})
    return targets, kept


# --------------------------------------------------------------------------- 输出

def fmt_bool(v):
    return "是" if v else "否"


def print_plan(targets, kept, repo):
    print("=" * 78)
    print("GitHub Releases 清理计划  仓库：%s" % repo)
    print("=" * 78)
    print("待删除版本（%d 个）：" % len(targets))
    if targets:
        print("  %-4s %-22s %-26s %-8s %s" % ("#", "标签", "名称", "预发布", "命中规则"))
        for i, t in enumerate(targets, 1):
            r = t["release"]
            print("  %-4d %-22s %-26s %-8s %s" % (
                i, r.get("tag_name") or "-", (r.get("name") or "-") + (DRAFT_MARK if r.get("draft") else ""),
                fmt_bool(r.get("prerelease")), "；".join(t["matched"])))
    else:
        print("  （无）")
    print("")
    print("保留版本（%d 个）：" % len(kept))
    if kept:
        print("  %-22s %-26s %-8s %s" % ("标签", "名称", "预发布", "保留原因"))
        for k in kept:
            r = k["release"]
            print("  %-22s %-26s %-8s %s" % (
                r.get("tag_name") or "-", (r.get("name") or "-") + (DRAFT_MARK if r.get("draft") else ""),
                fmt_bool(r.get("prerelease")), k["reason"]))
    else:
        print("  （无）")
    print("")
    print("合计：待删除 %d 个，保留 %d 个。" % (len(targets), len(kept)))


def confirm_or_abort(count, assume_yes, stdin=None):
    """要求人工确认：必须输入 yes。--yes 时跳过交互。"""
    if count <= 0:
        return False
    if assume_yes:
        print("--yes 已指定，跳过交互确认。")
        return True
    stream = stdin or sys.stdin
    if not getattr(stream, "isatty", lambda: False)():
        print("当前不是交互终端，无法确认；未执行任何删除。请人工在终端运行，或显式加 --yes。")
        return False
    print("确认删除以上 %d 个 Release？此操作不可恢复，输入 yes 确认：" % count, end="", flush=True)
    try:
        ans = stream.readline()
    except (EOFError, OSError):
        ans = ""
    if ans is None:
        ans = ""
    if ans.strip().lower() == "yes":
        return True
    print("未输入 yes，已取消，未删除任何版本。")
    return False


# --------------------------------------------------------------------------- 主流程

def run(args, stdin=None):
    cfg = build_config(args)
    token = resolve_token(args.token)
    if not token:
        print("错误：缺少 GitHub 凭据（--token / GITHUB_TOKEN / ~/.git-credentials）", file=sys.stderr)
        return 1
    releases = fetch_releases(args.repo, token)
    latest_id = fetch_latest_id(args.repo, token)
    if not releases:
        print("仓库 %s 没有任何 Release，无需清理。" % args.repo)
        return 0
    targets, kept = classify(releases, cfg, latest_id)
    print_plan(targets, kept, args.repo)

    result = {"repo": args.repo, "deleted": [], "failed": [], "kept": []}
    if not targets:
        print("没有匹配的可删除版本，未执行删除。")
        result["kept"] = [{"tag": k["release"].get("tag_name"), "reason": k["reason"]} for k in kept]
        _write_json(args, result)
        return 0
    if args.dry_run:
        print("--dry-run：仅展示计划，未删除任何版本。")
        result["kept"] = [{"tag": k["release"].get("tag_name"), "reason": k["reason"]} for k in kept]
        _write_json(args, result)
        return 0
    if not confirm_or_abort(len(targets), args.yes, stdin=stdin):
        print("已取消。")
        return 0

    # 执行删除
    for t in targets:
        r = t["release"]
        tag = r.get("tag_name") or ""
        try:
            ok = delete_release(args.repo, token, r["id"])
        except RuntimeError as e:
            ok = False
            print("删除失败  %s（id=%s）：%s" % (tag, r.get("id"), e))
            result["failed"].append({"tag": tag, "id": r.get("id"), "error": str(e)})
            continue
        if not ok:
            result["failed"].append({"tag": tag, "id": r.get("id"), "error": "DELETE 未返回 204"})
            continue
        item = {"tag": tag, "name": r.get("name") or "", "id": r.get("id"), "matched": t["matched"]}
        if args.delete_tags:
            item["tag_ref"] = delete_tag_ref(args.repo, token, tag)
        result["deleted"].append(item)
    result["kept"] = [{"tag": k["release"].get("tag_name"), "name": k["release"].get("name") or "",
                       "reason": k["reason"]} for k in kept]

    # 完成后输出
    print("")
    print("=" * 78)
    print("清理结果")
    print("=" * 78)
    print("已删除版本（%d 个）：" % len(result["deleted"]))
    for d in result["deleted"]:
        extra = ("；tag 引用：" + d["tag_ref"]) if "tag_ref" in d else ""
        print("  - %s（%s，id=%s）%s" % (d["tag"], d["name"], d["id"], extra))
    if not result["deleted"]:
        print("  （无）")
    if result["failed"]:
        print("删除失败（%d 个）：" % len(result["failed"]))
        for f in result["failed"]:
            print("  - %s（id=%s）：%s" % (f["tag"], f["id"], f["error"]))
    print("保留版本（%d 个）：" % len(result["kept"]))
    for k in result["kept"]:
        print("  - %s（%s）：%s" % (k["tag"], k["name"] or "-", k["reason"]))
    print("合计：已删除 %d，失败 %d，保留 %d。" % (len(result["deleted"]), len(result["failed"]), len(result["kept"])))
    _write_json(args, result)
    return 0 if not result["failed"] else 1


def _write_json(args, result):
    if getattr(args, "json_out", None):
        try:
            with open(args.json_out, "w", encoding="utf-8", newline="\n") as f:
                json.dump(result, f, ensure_ascii=False, indent=2)
            print("结果已写入：%s" % args.json_out)
        except OSError as e:
            print("写 JSON 失败：%s" % e, file=sys.stderr)


def build_parser():
    p = argparse.ArgumentParser(
        description="清理 GitHub 仓库中的测试/调试 Release（先列清单+确认，保护正式版与最新稳定版）",
        formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--repo", default=DEFAULT_REPO, help="目标仓库 owner/name（默认 %s）" % DEFAULT_REPO)
    p.add_argument("--token", default="", help="GitHub 令牌（默认读 GITHUB_TOKEN 或 ~/.git-credentials）")
    p.add_argument("--name-pattern", default="", help="Release 名称正则（大小写不敏感）")
    p.add_argument("--tag-pattern", default="", help="标签名正则（大小写不敏感）")
    p.add_argument("--prerelease", choices=["any", "yes", "no"], default="any",
                   help="按预发布标记筛选：yes=仅预发布；no=仅非预发布；any=不按此筛选")
    p.add_argument("--keep-tags", default="", help="保护标签清单（逗号分隔），永不删除")
    p.add_argument("--keep-tag-pattern", default="", help="保护标签正则，命中的永不删除")
    p.add_argument("--keep-name-pattern", default="", help="保护名称正则，命中的永不删除")
    p.add_argument("--official-pattern", default=DEFAULT_OFFICIAL_PATTERN,
                   help="正式稳定版标签正则（默认 %s），默认受保护" % DEFAULT_OFFICIAL_PATTERN)
    p.add_argument("--include-stable", action="store_true",
                   help="允许删除命中的正式稳定版（latest 仍受保护）")
    p.add_argument("--delete-tags", action="store_true", help="删除 Release 后同时删除对应 git tag 引用")
    p.add_argument("--dry-run", action="store_true", help="只列计划与数量，不删除")
    p.add_argument("--yes", action="store_true", help="跳过交互确认（自动化用，慎用）")
    p.add_argument("--json-out", default="", help="把已删除/保留清单写入 JSON 文件")
    return p


def main(argv=None):
    args = build_parser().parse_args(argv)
    try:
        return run(args)
    except ValueError as e:
        print("参数错误：%s" % e, file=sys.stderr)
        return 1
    except RuntimeError as e:
        print("失败：%s" % e, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
