# YUv2 遥控台

安卓手机端遥控 YU v2 推理控制台。局域网直连，无云、无账号；接口行为与设备自带网页控制台一致。

| 项 | 内容 |
|---|---|
| 包名 | `com.yu.remote` |
| 当前版本 | `2.1.10`（versionCode 220） |
| 系统要求 | Android 5.0+（minSdk 21），targetSdk 34 |
| 默认后台地址 | `http://aiassistance-v2.local:8080`（mDNS 主机名） |
| 产物 | `build/YuRemote.apk`（约 95 MB，内置 GeckoView 内核） |

## 为什么需要它

YU v2 的网页控制台需要 Chromium 90+，而部分设备（如 NX629J / Android 11）系统 WebView 只有 83，且 provider 被平台签名与白名单锁死，无法升级。APP 的做法是**把现代内核随包内置**（GeckoView 162），同一份控制台原样运行，功能与网页端零漂移，无需双份维护。WebView 本身足够新的设备（如小米 14 / WebView 157）继续走原 WebView 路径。

## 核心功能

### 设备控制

- **启动 / 停止**：单按钮切换，下发 `POST /api/control/start` 或 `/stop`，立即回读状态
- **重启 / 关机**：二次确认后调用 `POST /api/system/reboot` / `/poweroff`；重启期间显示等待并自动恢复（最长 120 秒），关机后需手动上电
- **切换模型**：按游戏分组列出模型，当前项高亮，点选即 `POST /api/models/select`
- **模型商店**：数据源为魔搭 ModelScope 公开仓库（`C995411602/yu_models_yolo_onnx`），按分类目录展示可导入模型；进入前校验 YU 系统后台连接，下载严格串行并校验 SHA-256，下载完成后点「导入」走 `POST /api/models/import`（multipart，含类别文件），导入成功后自动删除已下载文件
- **状态轮询**：每 1500 ms 读取 `GET /api/state`，展示运行状态、当前模型、推理/采集帧率、端到端延迟、授权、最后错误
- **局域网黑名单**：查看 / 扫描设备 / 拉黑 / 清除，与设备端 iptables 状态同步；入口在「Wi-Fi 配置 → 局域网黑名单」

### 网页控制中心

- 承载设备自带控制台（`#/control/hotkeys`），保留全部菜单与交互
- **双内核**：UA 解析 Chromium < 90 且 API ≥ 26 时启用内置 GeckoView；否则用系统 WebView
- 同源校验：仅放行同源 http(s)，禁用文件访问与 JS 桥；GeckoView 下 JS 对话框转为原生弹窗
- 顶栏浏览器选择：可指定系统默认或任一已安装浏览器并记住；`.local` 先经 mDNS 解析成 IP 再交出
- 授权激活监听：控制台跳转激活页（`activation=1` 或标题「设备激活」）时拉起激活向导（无常规入口）

### 网络自愈

- **网段识别**：枚举全部 IPv4 接口（Wi-Fi / USB 共享 / 有线 / 热点），无需定位权限；网络变化回调即时重检
- **设备扫描**：按真实掩码扫整个子网，TCP 探测 + `/api/state` 指纹确认；64 并发（大网段升到 256）
- **自动适配**：失效 / 清空 / 切网时按「界面地址 → 上次可用 → 内置默认 → 扫本机全部网段」恢复，端口失败兜底 8080 / 80
- **mDNS 解析**：安卓系统 resolver 不解析 `.local`，内置 RFC 6762 A 记录查询（组播锁依赖 `CHANGE_WIFI_MULTICAST_STATE`）

### 其它

- **设备管理页**：网页控制中心入口、资产包导入导出、运行详情、操作日志
- **实时预览**：MJPEG 低帧预览，断流自动重连（3 秒退避）；仅打包 arm64-v8a
- **授权激活**：设备码复制、激活码输入与回填，由激活门触发
- **明暗主题**：`?attr/yu_*` 统一色值，偏好持久化；`python scripts/theme_check.py` 校验
- **仅用 IPv4**：全局 `preferIPv4Stack=true`，拒绝 IPv6 字面量与 AAAA 结果

## 技术约束

- **同源校验**：`Origin` / `Referer` 必须跟随实际连接地址（IP），不能写主机名，否则设备返回 `403 请从设备控制台页面执行此操作`
- **GeckoView 集成**：默认构建依赖仓库外 `../geckoview/` 产物（AAR、classes.jar、omni.ja、15 个 arm64 so、r8-9.6.3.jar、androidx-deps）；缺失时用 `NO_GECKO=1` 出瘦包
- **构建环境**：`scripts/build_apk.sh` 用 `cygpath` 转 Windows 路径，仅支持 Windows + Git Bash；依赖 `../toolchain` 下的便携 JDK 17 与 Android SDK 34
- **签名**：使用自动生成的 `debug.keystore`（`CN=Android Debug`），正式分发请换正式证书
- **网络**：手机与设备必须在同一局域网；仅支持 IPv4

## 安装与使用

```bash
adb install -r YuRemote-v1.apk
```

1. 手机连到与设备同一局域网；
2. 打开 APP，顶部显示本机 IP / 网段；
3. 地址不对时点「自动适配地址」，或进扫描页点结果行一键接入；
4. 点「启动」开始推理（**真机真推理，会立刻采集与鼠标输出**）。

## 二次开发

- **Android Studio**：打开 `YuRemote/`，Gradle 8.5.2 + AGP 8.5.2
- **命令行**：`bash scripts/build_apk.sh`，产物在 `build/YuRemote.apk`（脚本会清空 `build/`）
- 接口集中在 `ApiClient.request()`；扫描行为在 `NetworkScanner`（`MAX_HOSTS` / `threadCount` / `fingerprint()`）；新增 Activity 必须在根目录 `proguard-rules.pro` 里 keep，否则 R8 混淆后无法启动

## 常见问题

| 现象 | 处理 |
|---|---|
| `INSTALL_CANCELED_BY_USER` | 国产 ROM 息屏时会静默拒绝，先亮屏解锁；必要时临时关闭 USB 安装校验 |
| 扫描结果全超时 | 确认网段与端口（默认 8080，不是 80）；可把超时从 300 ms 调到 500 ms |
| 只扫到一台但设备在线 | 取消勾选「仅显示开放」看全部状态 |
| 网关显示「未知」 | 部分 ROM 不返回默认路由，已知限制，不影响扫描 |
| 地址栏清空后无提示 | 预期行为；失焦或保存后静默自动识别并回填 |
| 控制台首次加载慢 | GeckoView 冷启动约 3–5 秒，期间显示加载遮罩 |

## 文档

- `DELIVERY.md`：完整交付说明与版本变更记录
- `docs/api-analysis.md`：接口抓包与同源校验分析
- `docs/network-scan.md`：网段识别、扫描、自动适配实现
- `docs/ipv6-fix.md`：IPv6 报错定位与修复
- `docs/img/`：真机截图
