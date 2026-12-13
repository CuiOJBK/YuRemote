import os, re, sys, collections

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")

def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()

# 1) 收集布局/drawable 里用到的 ?attr/yu_*
used = collections.Counter()
for sub in ("layout", "drawable"):
    d = os.path.join(RES, sub)
    for name in sorted(os.listdir(d)):
        if name.endswith(".xml"):
            for m in re.finditer(r"\?attr/(yu_[a-z0-9_]+)", read(os.path.join(d, name))):
                used[m.group(1)] += 1

# 2) attrs.xml 声明
declared = set(re.findall(r'<attr name="(yu_[a-z0-9_]+)"', read(os.path.join(RES, "values", "attrs.xml"))))

# 3) 两套主题的定义
themes = read(os.path.join(RES, "values", "themes.xml"))
dark_block = themes.split('name="Theme.Yu.Dark"')[1].split('name="Theme.Yu.Light"')[0]
light_block = themes.split('name="Theme.Yu.Light"')[1].split('name="AppTheme"')[0]
dark_set = set(re.findall(r'<item name="(yu_[a-z0-9_]+)">', dark_block))
light_set = set(re.findall(r'<item name="(yu_[a-z0-9_]+)">', light_block))

# 4) 颜色资源
dark_colors = set(re.findall(r'<color name="(yu_[a-z0-9_]+_dark)"', read(os.path.join(RES, "values", "colors.xml"))))
light_colors = set(re.findall(r'<color name="(yu_[a-z0-9_]+_light)"', read(os.path.join(RES, "values", "colors_light.xml"))))

# 5) 主题里引用的颜色是否都存在
dark_refs = set(re.findall(r'@color/(yu_[a-z0-9_]+)', dark_block))
light_refs = set(re.findall(r'@color/(yu_[a-z0-9_]+)', light_block))

problems = 0
def bad(msg):
    global problems
    problems += 1
    print("  " + msg)

print("使用中的主题属性: %d 个" % len(used))
missing_decl = sorted(set(used) - declared)
if missing_decl:
    bad("attrs.xml 未声明: " + ", ".join(missing_decl))
missing_dark = sorted(set(used) - dark_set)
if missing_dark:
    bad("深色主题未定义: " + ", ".join(missing_dark))
missing_light = sorted(set(used) - light_set)
if missing_light:
    bad("浅色主题未定义: " + ", ".join(missing_light))
unused = sorted(declared - set(used))
if unused:
    print("  已声明但未被布局引用（可能只给代码用）: " + ", ".join(unused))

for r in sorted(dark_refs - dark_colors):
    bad("深色主题引用了不存在的颜色: " + r)
for r in sorted(light_refs - light_colors):
    bad("浅色主题引用了不存在的颜色: " + r)

# 6) 布局里不允许再出现具体颜色资源
for sub in ("layout", "drawable"):
    d = os.path.join(RES, sub)
    for name in sorted(os.listdir(d)):
        if not name.endswith(".xml"):
            continue
        for i, line in enumerate(read(os.path.join(d, name)).splitlines(), 1):
            if "@color/" in line:
                bad("%s/%s:%d 仍直接引用颜色资源" % (sub, name, i))

# 7) Java 里不允许再出现具体颜色资源或色值
JAVA = os.path.join(os.path.dirname(RES), "java", "com", "yu", "remote")
for name in sorted(os.listdir(JAVA)):
    if not name.endswith(".java") or name == "ThemeKit.java":
        continue
    for i, line in enumerate(read(os.path.join(JAVA, name)).splitlines(), 1):
        if "R.color." in line:
            bad("%s:%d 仍引用 R.color" % (name, i))
        if re.search(r"0x[0-9A-Fa-f]{8}", line) and "0x00000000" not in line and "0xFFFFFFFF" not in line:
            bad("%s:%d 仍存在硬编码色值" % (name, i))

print("\n主题属性覆盖率: 深色 %d/%d, 浅色 %d/%d" % (
    len(dark_set & set(used)), len(used), len(light_set & set(used)), len(used)))
print("问题数: %d" % problems)
sys.exit(1 if problems else 0)
