# -*- coding: utf-8 -*-
"""把 GeckoView AAR manifest 里的服务/Provider/权限/属性合并进 APP manifest（幂等）。"""
import io, re, os, zipfile, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
APP_MANIFEST = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
AAR = os.path.join(os.path.dirname(ROOT), "geckoview", "geckoview-162.0.20261214154921.aar")

s = io.open(APP_MANIFEST, encoding="utf-8").read()
if "org.mozilla.gecko.process.GeckoChildProcessServices" in s:
    print("already merged")
    sys.exit(0)

gv = zipfile.ZipFile(AAR).read("AndroidManifest.xml").decode("utf-8")
inner = gv[gv.index("<application") + len("<application"):gv.index("</application>")]
# 去掉 application 自己的属性，只保留子元素
inner = inner[inner.index(">") + 1:]
inner = inner.replace("${applicationId}", "com.yu.remote")
# 缩进整理
lines = [ln.rstrip() for ln in inner.splitlines() if ln.strip()]
merged_block = "\n        <!-- ===== GeckoView 内核声明（由 merge_geckoview_manifest.py 生成，勿手改） ===== -->\n"
for ln in lines:
    merged_block += "        " + ln.strip() + "\n"

# 1) 权限 / feature
extra_perm = """
    <!-- GeckoView 内核所需权限 -->
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
    <uses-feature
        android:glEsVersion="0x00020000"
        android:required="true" />
"""
anchor = '    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />'
assert anchor in s
s = s.replace(anchor, anchor + "\n" + extra_perm, 1)

# 2) application 属性：zygotePreloadName
old_app = '        android:usesCleartextTraffic="true">'
assert old_app in s
s = s.replace(old_app, '        android:usesCleartextTraffic="true"\n        android:zygotePreloadName="org.mozilla.gecko.process.ZygotePreload">', 1)

# 3) 服务 / Provider
assert s.count("    </application>") == 1
s = s.replace("    </application>", merged_block + "    </application>", 1)

io.open(APP_MANIFEST, "w", encoding="utf-8", newline="").write(s)
print("merged services:", merged_block.count("<service"))
print("merged provider:", merged_block.count("<provider"))
