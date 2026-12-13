# YU Hub（包名 com.yu.remote）

安卓手机端遥控 YU v2 控制台的「启动 / 停止实时推理」，接口行为与网页控制台完全一致；内置**网段自动识别与设备扫描**，后台地址变了能自己找回来。

- 图标：成品图（YU + v2）拆分而来；自适应 = 纯色背景 + 前景位图（按内容包围盒居中，避免遮罩切掉 v2），API 21–25 用 5 档 PNG 兜底；生成脚本 `scripts/IconPackImporter.java`
- 桌面名称：`YUv2 Hub`（首页顶部只放图标：62×44dp 无边框标识 + 右侧「YUv2 Hub」文字（21sp，间距 12dp），脚本 `scripts/HeaderLogo.java`）（`res/values/strings.xml` 的 `app_name`）
- 包名：`com.yu.remote`
- 版本：v1（versionCode 29，含 B1–B14 修复）
- 最低系统：Android 5.0（minSdk 21），targetSdk 34
- 默认后台地址：`http://aiassistance-v2.local:8080`（支持 mDNS 主机名）
- 体积：约 58 KB，**零第三方依赖**（仅平台 SDK + `HttpURLConnection` + `org.json`）

## 功能

### 控制

- **启动 / 停止（单按钮切换）**：未运行时绿色「启动」，运行中红色「停止」，点击按当前状态发 `POST /api/control/start` 或 `/stop`，下发后立即回读状态（`starting` → `running`）
- **重启 / 关机（真实）**：标题右侧两个胶囊按钮，二次确认后调用 `POST /api/system/reboot` / `/api/system/poweroff`；重启期间显示「等待设备重新连接」（最长 120 秒）并自动恢复；关机后设备断电，需手动重新上电
- **网页控制中心**：主界面「控制中心」入口，用 WebView 直接承载设备自带控制台（`#/control/hotkeys`），保留其菜单与全部交互；仅放行同源地址、禁用文件访问与 JS 桥；带加载进度、错误重试与系统浏览器兜底。**注意**：控制台 v2.410 需要 Chromium 90+，本机 WebView 为 83，App 会提示并建议用系统浏览器打开
- **浏览器选择**：网页控制中心顶栏「浏览器：xxx」可选系统默认或任一已安装浏览器并记住；指定浏览器被卸载/无法打开时自动回退系统默认并提示；`.local` 地址会先解析成 IP 再交给外部浏览器
- **切换模型**：状态卡「当前模型」右侧的「切换模型」按钮，弹窗沿用首页卡片样式（18dp 圆角 + 描边 + 强调色），按游戏分组列出模型、只显示模型名，当前项用强调色底 + 对勾标识，点选即 `POST /api/models/select`
- **状态反馈**：每 1500 ms 轮询 `GET /api/state`，显示运行状态、当前模型、推理/采集帧率、端到端延迟、授权、最后错误
- **提示与日志**：Toast + 状态条 + 底部时间戳日志（含 HTTP 状态码）
- **异常处理**：连接超时 4 s / 读超时 8 s；区分「无法连接」「地址解析失败」「超时」「业务错误 `ok:false`」「非 JSON 响应」；请求期间按钮置灰防连点

### 明暗主题

- **切换入口**：标题栏右侧的太阳 / 月亮按钮，点一下在深色与浅色之间切换，偏好存在 `yu_remote` 的 `ui_theme` 里，杀进程重开仍然保留；默认深色，与网页版控制台一致
- **实现方式**：布局和 drawable 不直接引用具体颜色，统一写 `?attr/yu_*`；实际色值由 `Theme.Yu.Dark` / `Theme.Yu.Light` 注入（`values/attrs.xml`、`values/themes.xml`），两套色值分别在 `values/colors.xml`、`values/colors_light.xml`
- **新增控件时**：颜色只能用 `?attr/yu_*`；Java 里取色用 `ThemeKit.color(this, R.attr.yu_xxx)`，不要写 `R.color.*` 或 `0xFFxxxxxx`，否则浅色主题下会留深色残块
- **系统栏**：`ThemeKit.applyWindow()` 负责状态栏 / 导航栏底色与图标明暗；API 23 以下没有深色状态栏图标，浅色主题自动改用深色条兜底
- **内嵌控制台**：APP 为浅色时，网页控制中心会同步切到它自己的浅色主题（只改当前文档，不写 localStorage，不覆盖用户在该设备上的选择）
- **改完自查**：`python scripts/theme_check.py` 校验所有 `?attr/yu_*` 都已声明、两套主题都覆盖、且没有残留硬编码色值

### 仅使用局域网 IPv4

应用只在局域网使用 IPv4：启动时全局设置 `java.net.preferIPv4Stack=true`，主机名解析结果只接受 `Inet4Address`，IPv6 字面量直接提示不支持。这样路由器给设备名发布 AAAA（`fe80::` 等）时，不会把 IPv6 拼进 URL 导致 `MalformedURLException`。详见 `docs/ipv6-fix.md`。

### 地址解析

默认地址用设备主机名 `http://aiassistance-v2.local:8080`（多台 YU 设备时比 IP 稳定）。

安卓的系统 resolver **不解析 `.local`**（实测 `ping aiassistance-v2.local` 返回 unknown host），因此 App 内置了 mDNS（RFC 6762）A 记录查询：先走系统解析，失败再向 `224.0.0.251:5353` 查询，解析到 IP 后连接，主机名仍作为界面显示值。需要 `CHANGE_WIFI_MULTICAST_STATE` 权限持有 MulticastLock，否则收不到组播回包。

> 注意：`Origin` / `Referer` 会跟着实际连接地址（IP）走，不能写主机名——设备端校验同源，混用会返回 `403 请从设备控制台页面执行此操作`（详见 `docs/api-analysis.md` 第九节）。

### 网络与扫描（v1.1 新增）

- **自动识别本机网段**：`NetworkInterface` 枚举**所有** IPv4 接口与前缀（多网卡：Wi-Fi / USB 共享 / 有线 / 热点），算出 `IP / 掩码 / CIDR / 网关 / 接口名`；注册网络变化回调，切网或 IP 变化立即重检，无需定位权限
- **网段设备扫描**：按网卡真实掩码扫描整个子网（/24、/23、/22、/16 等），TCP 探测后追加 `/api/state` 指纹确认；64 并发（大网段自动升到 256）、单机超时默认 300 ms，/24 约 2–3 秒出结果
- **设备指纹**：端口开放后追加 `GET /api/state`，识别出「YU 控制台 v2.385 · 模型名 · 运行状态」，非 YU 服务单独标注
- **结果展示**：IP、端口、状态（开放/关闭/超时/不可达）、响应时间（ms）、详情；支持「仅显示开放」过滤
- **一键接入**：点结果行直接把该设备设为主界面后台地址
- **自动适配与回退**：地址失效 / 被清空 / 网络变化时自动恢复，回退顺序为「界面地址 → 上次可用地址 → 内置默认地址 → 扫本机全部网段」；地址框留空即自动发现模式
- **可配置**：端口、超时、网段均可改，非法输入即时拦截

## 目录结构

```
YuRemote/
├─ app/src/main/
│  ├─ java/com/yu/remote/
│  │  ├─ MainActivity.java       # 主界面：轮询、启停、切换模型、重启/关机、自动适配
│  │  ├─ ScanActivity.java       # 网段扫描页
│  │  ├─ ApiClient.java          # HTTP 封装（HTTP + JSON POST + 主机名→IPv4 解析）
│  │  ├─ MdnsResolver.java       # .local 主机名的 mDNS（RFC 6762）A 记录解析
│  │  └─ NetworkScanner.java     # 网段识别 / 展开 / TCP 探测 / 设备指纹
│  ├─ res/
│  │  ├─ layout/                 # activity_main / activity_scan / item_scan_host
│  │  │                          # dialog_model_picker / dialog_confirm / dialog_simulate
│  │  ├─ drawable/               # 全部手写 shape / vector，无位图
│  │  └─ values/                 # colors / strings / themes
│  └─ AndroidManifest.xml
├─ scripts/
│  ├─ build_apk.sh               # 免 Gradle 构建（aapt2→javac→d8→zipalign→apksigner）
│  └─ applied-patches/           # 历史一次性改动脚本（勿重跑，仅存档）
├─ verify/                       # JVM 侧逻辑验证工程（ApiClient 可在桌面跑）
├─ docs/
│  ├─ api-analysis.md            # 接口抓包与逐项分析（含 403 / 电源接口）
│  ├─ network-scan.md            # 网段识别、扫描、自动适配实现说明
│  ├─ ipv6-fix.md                # 首次启动 IPv6 报错的定位与修复
│  └─ img/                       # 真机截图
├─ YuRemote-v1.apk               # 已签名成品（交付用）
├─ DELIVERY.md                   # 交付说明（本文件的上位文档）
└─ (settings.gradle / build.gradle / app/build.gradle / gradle.properties)
```

## 安装

```bash
adb install -r YuRemote-v1.apk
```

> 注意版本号：本版 `versionCode = 7`、`versionName = v1`。versionName 固定为 v1 是产品要求，versionCode 每次出包 +1，保证能覆盖安装。

签名使用自动生成的 `debug.keystore`（`CN=Android Debug`），装到手机即可用；正式分发请换正式证书。


## 使用

1. 手机连到与设备同一 Wi-Fi；
2. 打开 App，顶部自动显示 `本机 IP · 网段 · 网关`；
3. 地址不对时点「自动适配地址」，或点「扫描设备」进扫描页看谁在线，点结果行一键接入；
4. 点「启动」开始推理，「停止」结束。

## 二次开发

**方式一：Android Studio**（推荐改 UI）
打开 `YuRemote/` 目录，Gradle 8.5.2 + AGP 8.5.2，无 AndroidX 依赖，不联网也能编。

**方式二：命令行秒出包**（已验证）
```bash
bash scripts/build_apk.sh
```
依赖 `../toolchain` 下的便携 JDK 17 与 Android SDK（platforms/android-34 + build-tools 34.0.0），不需要 Gradle。注意脚本会清空 `build/`，产物在 `build/YuRemote.apk`。

脚本用 `cygpath` 转换 Windows 路径，**只能在 Windows + Git Bash 下跑**；Linux/macOS 请用 Gradle 构建。

改接口在 `ApiClient`：所有请求走 `request(method, path)`，将来加鉴权头只改这一处。
改扫描行为在 `NetworkScanner`：`MAX_HOSTS` 控上限、`scan()` 的 `threadCount` 控并发、`fingerprint()` 控识别规则。

## 常见问题

**安装报 `INSTALL_CANCELED_BY_USER`**
国产 ROM（努比亚/红魔等）的 USB 安装校验会静默拒绝，且**屏幕熄灭时也会失败**。先亮屏解锁，再：

```bash
adb shell settings put global verifier_verify_adb_installs 0
adb shell settings put global package_verifier_enable 0
adb install -r YuRemote-v1.apk
adb shell settings put global verifier_verify_adb_installs 1
adb shell settings put global package_verifier_enable 1
```

**扫描结果全是超时**
先确认网段对不对（点「识别网段」）；端口填错会全超时——YU 控制台默认 8080，不是 80。也可把超时从 300 ms 调到 500 ms 再试。

**扫描只显示一台，但设备明明在线**
「仅显示开放」勾着时只列端口开放的机器；取消勾选看全部状态。

**网关显示「未知」**
部分 ROM 不返回默认路由，属已知限制，不影响扫描。

**地址栏清空后没有任何文字**
这是预期行为：地址框已去掉占位提示，清空后保持空白（占位符、「地址为空」提示、日志说明都不出现）。失焦或点保存后会在后台静默自动识别设备并回填可用地址。

**点了按钮没反应**
请求进行中按钮会置灰（0.2–1 s），底部日志有 `POST /api/control/start 发送中`。日志没新行说明点击未命中。

**注意**：启动后是**真机真推理**，会立刻开始采集与鼠标输出，注意使用场景。
