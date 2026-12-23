# 从 ~/.git-credentials 读取 github.com 的令牌并输出到 stdout（供 release.sh 使用，不写日志、不打印到终端）
import os
import urllib.parse

p = os.path.expanduser("~/.git-credentials")
try:
    for line in open(p, encoding="utf-8"):
        line = line.strip()
        if "github.com" in line and line.startswith("http"):
            u = urllib.parse.urlparse(line)
            if u.password:
                print(urllib.parse.unquote(u.password))
                break
except OSError:
    pass
