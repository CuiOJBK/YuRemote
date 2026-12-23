#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""cleanup_releases.py 单元测试（无需真实 GitHub）。运行：python scripts/test_cleanup_releases.py"""
import io
import os
import re
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)
import cleanup_releases as cr  # noqa: E402


def rel(rid, tag, name="", prerelease=False, draft=False):
    return {"id": rid, "tag_name": tag, "name": name, "prerelease": prerelease, "draft": draft,
            "html_url": "https://github.com/x/y/releases/tag/" + tag}


def cfg(**ov):
    base = {"name_re": None, "tag_re": None, "prerelease": "any", "keep_re": None, "keep_name_re": None,
            "official_re": re.compile(cr.DEFAULT_OFFICIAL_PATTERN), "keep_tags": set(), "include_stable": False}
    base.update(ov)
    return base


class ClassifyTest(unittest.TestCase):

    def setUp(self):
        self.releases = [
            rel(1, "v3.0.12", "v3.0.12"),           # 最新稳定
            rel(2, "v3.0.10", "v3.0.10"),           # 正式 semver（此前发布的旧版）
            rel(3, "v3.0.8", "v3.0.8"),             # 正式 semver
            rel(4, "debug-apk-1", "debug test build", prerelease=True),
            rel(5, "test-2", "测试版 2"),
            rel(6, "nightly-1", "nightly", prerelease=True),
            rel(7, "v3.1.0-rc1", "v3.1.0-rc1", prerelease=True),
        ]
        self.latest = 1

    def tags(self, items, key="release"):
        return [i[key]["tag_name"] for i in items]

    def test_unmatched_all_kept(self):
        t, k = cr.classify(self.releases, cfg(), self.latest)
        self.assertEqual(t, [])
        reasons = {x["release"]["id"]: x["reason"] for x in k}
        self.assertEqual(len(k), 7)
        self.assertIn("最新稳定版本", reasons[1])  # latest 无论是否匹配都显式标注保护原因
        for rid in (2, 3, 4, 5, 6, 7):
            self.assertEqual(reasons[rid], "未匹配清理规则")

    def test_tag_pattern_matches_only(self):
        c = cfg(tag_re=re.compile(r"^v3\.0\.(8|10)$"))
        t, k = cr.classify(self.releases, c, self.latest)
        # 默认保护正式稳定版：两个都是 semver 非预发布 → 都保留
        self.assertEqual(t, [])
        self.assertTrue(all("正式发布版本" in x["reason"] for x in k if x["release"]["id"] in (2, 3)))

    def test_official_protected_unless_include_stable(self):
        c = cfg(tag_re=re.compile(r"^v3\.0\.(8|10|12)$"), include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertEqual(self.tags(t), ["v3.0.10", "v3.0.8"])
        # v3.0.12 命中规则但保护为 latest
        kept12 = [x for x in k if x["release"]["id"] == 1]
        self.assertEqual(len(kept12), 1)
        self.assertIn("最新稳定版本", kept12[0]["reason"])

    def test_latest_protected_even_with_include_stable_and_broad_pattern(self):
        c = cfg(tag_re=re.compile(r"^v3"), include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertNotIn("v3.0.12", self.tags(t))
        self.assertIn("v3.0.10", self.tags(t))
        self.assertIn("v3.1.0-rc1", self.tags(t))

    def test_name_pattern(self):
        c = cfg(name_re=re.compile(r"debug", re.I), include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertEqual(self.tags(t), ["debug-apk-1"])
        self.assertIn("名称匹配", t[0]["matched"][0])

    def test_prerelease_yes(self):
        c = cfg(prerelease="yes", include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertEqual(sorted(self.tags(t)), ["debug-apk-1", "nightly-1", "v3.1.0-rc1"])
        self.assertTrue(all("预发布=是" in x["matched"] for x in t))

    def test_prerelease_no_respects_official(self):
        c = cfg(prerelease="no", tag_re=re.compile(r"^(test|v3\.0\.8)"))
        t, k = cr.classify(self.releases, c, self.latest)
        # test-2 非正式语义化 → 删；v3.0.8 是正式 semver → 默认保护
        self.assertEqual(self.tags(t), ["test-2"])
        self.assertTrue(any(x["release"]["id"] == 3 and "正式发布版本" in x["reason"] for x in k))

    def test_keep_tags_protects_matched(self):
        c = cfg(tag_re=re.compile(r"^v3\.0"), keep_tags={"v3.0.10"}, include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertNotIn("v3.0.10", self.tags(t))
        self.assertTrue(any(x["release"]["id"] == 2 and "keep-tags" in x["reason"] for x in k))

    def test_keep_patterns(self):
        c = cfg(name_re=re.compile(r"nightly|debug|测试"), keep_name_re=re.compile(r"nightly"),
                keep_re=re.compile(r"^debug-"), include_stable=True)
        t, k = cr.classify(self.releases, c, self.latest)
        self.assertEqual(self.tags(t), ["test-2"])
        reasons = {x["release"]["id"]: x["reason"] for x in k}
        self.assertIn("keep-name-pattern", reasons[6])
        self.assertIn("keep-tag-pattern", reasons[4])

    def test_multi_selector_or_records_all_hits(self):
        c = cfg(name_re=re.compile(r"debug"), tag_re=re.compile(r"^debug-"), prerelease="yes")
        t, k = cr.classify(self.releases, c, self.latest)
        hit = [x for x in t if x["release"]["id"] == 4][0]
        self.assertEqual(len(hit["matched"]), 3)

    def test_draft_semver_not_treated_as_official(self):
        d = self.releases + [rel(8, "v3.0.9", "v3.0.9", prerelease=False, draft=True)]
        c = cfg(tag_re=re.compile(r"^v3\.0\.9$"))
        t, k = cr.classify(d, c, self.latest)
        self.assertEqual(self.tags(t), ["v3.0.9"])

    def test_no_latest_stable_none(self):
        c = cfg(tag_re=re.compile(r"^v3\.0\.12$"), include_stable=True)
        t, k = cr.classify(self.releases, c, None)
        self.assertEqual(self.tags(t), ["v3.0.12"])


class FlowTest(unittest.TestCase):
    """验证 dry-run / 取消 / 确认删除 三条路径（桩替换 GitHub 调用）。"""

    def setUp(self):
        self.releases = [
            rel(1, "v3.0.12", "v3.0.12"),
            rel(2, "v3.0.10", "v3.0.10"),
            rel(3, "v3.0.8", "v3.0.8"),
            rel(4, "test-1", "测试版", prerelease=True),
        ]
        self.deleted = []
        self._orig = (cr.fetch_releases, cr.fetch_latest_id, cr.delete_release, cr.resolve_token)
        cr.fetch_releases = lambda repo, token: self.releases
        cr.fetch_latest_id = lambda repo, token: 1
        cr.delete_release = lambda repo, token, rid: (self.deleted.append(rid) or True)
        cr.resolve_token = lambda explicit: "dummy-token"

    def tearDown(self):
        cr.fetch_releases, cr.fetch_latest_id, cr.delete_release, cr.resolve_token = self._orig

    def _args(self, **kw):
        a = cr.build_parser().parse_args([])
        for k, v in kw.items():
            setattr(a, k, v)
        return a

    def _run(self, args, stdin=None):
        out = io.StringIO()
        old = sys.stdout
        sys.stdout = out
        try:
            rc = cr.run(args, stdin=stdin)
        finally:
            sys.stdout = old
        return rc, out.getvalue()

    def test_dry_run_lists_but_never_deletes(self):
        args = self._args(tag_pattern=r"^v3\.0\.(8|10)$", include_stable=True, dry_run=True)
        rc, out = self._run(args)
        self.assertEqual(rc, 0)
        self.assertEqual(self.deleted, [])
        self.assertIn("待删除版本（2 个）", out)
        self.assertIn("保留版本（2 个）", out)
        self.assertIn("v3.0.12", out)
        self.assertIn("最新稳定版本", out)
        self.assertIn("--dry-run", out)

    def test_non_tty_without_yes_aborts(self):
        args = self._args(prerelease="yes")
        rc, out = self._run(args, stdin=io.StringIO(""))
        self.assertEqual(rc, 0)
        self.assertEqual(self.deleted, [])
        self.assertIn("未执行任何删除", out)

    def test_confirm_wrong_word_aborts(self):
        class Tty(io.StringIO):
            def isatty(self):
                return True

        args = self._args(prerelease="yes")
        rc, out = self._run(args, stdin=Tty("no\n"))
        self.assertEqual(self.deleted, [])
        self.assertIn("已取消", out)

    def test_confirm_yes_deletes_and_prints_result(self):
        class Tty(io.StringIO):
            def isatty(self):
                return True

        args = self._args(prerelease="yes")
        rc, out = self._run(args, stdin=Tty("yes\n"))
        self.assertEqual(rc, 0)
        self.assertEqual(self.deleted, [4])
        self.assertIn("已删除版本（1 个）", out)
        self.assertIn("test-1", out)
        self.assertIn("保留版本（3 个）", out)
        self.assertIn("合计：已删除 1，失败 0，保留 3", out)

    def test_yes_flag_skips_prompt(self):
        args = self._args(tag_pattern=r"^v3\.0\.8$", include_stable=True, yes=True)
        rc, out = self._run(args)
        self.assertEqual(rc, 0)
        self.assertEqual(self.deleted, [3])
        self.assertIn("跳过交互确认", out)

    def test_delete_failure_reported(self):
        cr.delete_release = lambda repo, token, rid: (_ for _ in ()).throw(RuntimeError("HTTP 500"))
        args = self._args(prerelease="yes", yes=True)
        rc, out = self._run(args)
        self.assertEqual(rc, 1)
        self.assertIn("删除失败（1 个）", out)
        self.assertIn("HTTP 500", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
