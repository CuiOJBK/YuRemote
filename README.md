# NORI

NORI 是安卓手机端遥控 YU v2 推理控制台的 APP。局域网直连，无云、无账号；接口行为与设备自带网页控制台一致。

手机与设备处于同一局域网时，可以完成设备发现、启动 / 停止推理、切换模型、模型仓库下载与导入、Wi-Fi 与有线网络状态查看、网页控制中心、资产包导入导出与授权激活等操作。

| 项 | 内容 |
|---|---|
| 应用名 | `NORI` |
| 包名 | `com.yu.remote` |
| 当前版本 | `3.0.25`（versionCode 325） |
| 系统要求 | Android 5.0+（minSdk 21），targetSdk 34；内置 GeckoView 分支需 Android 8.0+（API 26） |
| 默认后台地址 | `http://aiassistance-v2.local:8080`（mDNS 主机名） |
| 产物 | `build/NORI.apk`（约 95 MB，内置 GeckoView 内核，仅 arm64-v8a）；成品 APK 随版本发布在 GitHub Releases（附件，`NORI-vX.Y.Z.apk`，无空格） |

## 为什么需要它

YU v2 的网页控制台需要 Chromium 90+，而部分设备（如 NX629J / Android 11）系统 WebView 只有 83，且 provider 被平台签名与白名单锁死，无法升级。APP 的做法是**把现代内核随包内置**（GeckoView 162），同一份控制台原样运行，功能与网页端零漂移，无需双份维护。WebView 本身足够新的设备（如小米 14 / WebView 157）继续走原 WebView 路径。

## 核心功能

### 设备控制

- **启动 / 停止**：底栏单按钮切换，下发 `POST /api/control/start` 或 `/stop`，立即回读状态
- **重启 / 关机**：顶栏右侧按钮，二次确认后调用 `POST /api/system/reboot` / `/poweroff`；重启期间显示等待并自动恢复（最长 120 秒），关机后需手动上电
- **切换模型**：按游戏分组列出模型，当前项高亮，点选即 `POST /api/models/select`
- **快捷槽 A / B**：首页两张快捷卡片一键切换预设模型；长按卡片进入配置模式，选定模型后写入对应槽位；卡片底行右侧可填写备注（仅汉字，最多 4 个，红色文字，按槽位保存），结束输入后光标自动消失并收起键盘
- **状态轮询**：每 1500 ms 读取 `GET /api/state`，展示运行状态、当前模型、推理 / 采集帧率、端到端延迟、授权、最后错误
- **实时预览**：低帧 MJPEG 预览（`/api/preview.mjpg`），断流自动重连（3 秒退避）；点击预览画面可放大
- **模型仓库**：首页入口；数据源为公开模型仓库 [C995411602/yu_models_yolo_onnx](https://www.modelscope.cn/models/C995411602/yu_models_yolo_onnx)，按仓库目录层级浏览：根层级只显示文件夹入口（含模型数），逐级进入后展示当前目录的文件夹与模型，带「返回上一级」与路径显示；进入前校验 YU 系统后台连接；支持按「格式」下拉筛选（全部 / ONNX / RKNN / HEF / ENGINE，作用于当前目录及子目录入口）；点「下载」立即弹出模型详情弹窗（含下载进度条与导入按钮，下载中导入按钮灰色禁用、完成后变绿可点）；下载严格串行并校验 Size + SHA-256，文件保存到 `Download/YUv2模型/<仓库内目录>/<文件名>`（与 `Download/YUv2资产包/` 同级），下载完成后保留；点弹窗内「导入」走 `POST /api/models/import`（multipart，含类别文件），仅导入成功后删除本次导入的模型文件（含配对的类别文件），失败保留可重试；打开 APP 只清理旧版本私有缓存 `cache/store` 的遗留文件，不影响已下载模型与资产包
- **局域网黑名单**：手动输入 / 扫描设备选择 IPv4，拉黑与清除（二次确认），与设备端 iptables 状态同步；入口在「Wi-Fi 配置 → 局域网黑名单」

### 页面布局与组件复用（方案 B）

- **绿组件双向复用（6 个）**：操作日志 `log`、网页控制中心 `web_console`、模型仓库 `model_store`、设备管理 `device_admin`（仅首页）、运行详情 `run_details`、设备状态卡 `device_status`；可在首页与设备管理页之间添加/移除/排序（添加=复制，源页保留；移除只影响当前页）
- **编辑入口**：滚动区顶部固定工具行「编辑布局」（常态右侧小字按钮）；或常态长按任一绿组件 ≥600ms（位移即取消，不误触点击）进入编辑
- **编辑态**：条目显示虚线框与右上角浮层「移除 / ▲ / ▼」；工具行变为「＋ 添加组件 / 恢复默认 / 完成」；点组件内部不触发原有交互（含 Switch/入口跳转）；按系统返回键退出编辑不退出页面；切页 / `onPause` / 主题 `recreate` / 配置变化自动退出编辑（已保存操作保留）
- **排序**：▲/▼ 同区相邻交换；宿区首项上移→前序宿区末尾、末项下移→后序宿区首部（设备页绿组件可跨过锁定的资产包区在 upper/lower 间移动，边界按钮禁用）；P2 长按拖拽：跟手位移、邻项让位动画、上下 80dp 边缘 150ms 后自动滚动（6~18dp/tick 线性）、跨区落位线；拖拽与 ▲/▼ 共用 `LayoutConfigRules.move`
- **添加选择器**：只列白名单内允许当前页的组件（已在本页置灰「已在当前页」）；显示来源（来自首页/来自设备管理页/默认在本页）与备注（设备状态卡→与首页连接状态条信息部分重叠；模型仓库在非设备页→非设备页「从仓库下载资产包」）
- **恢复默认**：确认弹窗后仅重置当前页（不影响另一页），toast「已恢复默认布局」；空区/空页显示空态占位（常态「暂无组件 · 点击上方「编辑布局」添加」/ 编辑态「暂无组件 · 点击「添加组件」添加」）
- **持久化与容错**：独立 `SharedPreferences("yu_layout")` 主备双槽（`home_config`/`device_config` + `_bak`），每次操作校验通过后同步 `commit` 落盘；读取校验归一化（C1~C9：未知 key 保留不渲染、重复/越权丢弃、未知区丢弃、v>当前版本只读不回写、版本升级 C8 插回新增默认组件、同版本不插回）；主槽坏回退备份槽，再坏回默认并回写；保存失败回滚不重装
- **共享状态**：日志 `LogPanel` 改多视图订阅（attach 幂等渲染全部历史、detach 移除、add 广播，弱引用）；状态/详情经 `ComponentHost.dispatchState` 逐组件独立 try/catch 分发，重装回放最近状态；单组件装配/回调异常只显示「组件加载失败：<显示名>」占位并记日志，不影响其它组件与锁定区
- **锁定区不动**：顶栏、连接区、预览与指标、模型控制组、资产包区（含上传/下载进度框）、固定底栏、蒙层保持原样；黄/红组件不参与排序与跨页
- **测试钩子**：`adb shell am start -n com.yu.remote/.MainActivity --es yu_layout_test_fail_attach model_store` 可让指定组件下一次装配抛异常一次（默认关闭，正常启动无影响）
- **回归测试**：`verify/src/com/yu/remote/LayoutConfigRulesTest.java`（L-01~L-24，72 项断言，编译运行命令见文件头注释）

### 网页控制中心

- 承载设备自带控制台（`#/control/hotkeys`），保留全部菜单与交互
- **双内核**：UA 解析 Chromium < 90 且 API ≥ 26 时启用内置 GeckoView；否则用系统 WebView
- 同源校验：仅放行同源 http(s)，禁用文件访问与 JS 桥；GeckoView 下 JS 对话框（alert / confirm / prompt / 下拉选择）转为原生弹窗
- 顶栏浏览器选择：可指定系统默认或任一已安装浏览器并记住；`.local` 先经 mDNS 解析成 IP 再交出
- 授权激活监听：控制台跳转激活页（`activation=1` 或标题「设备激活」）时拉起激活向导（无常规入口）

### 网络自愈

- **网段识别**：枚举全部 IPv4 接口（Wi-Fi / USB 共享 / 有线 / 热点），无需定位权限；网络变化回调即时重检
- **设备扫描**：按真实掩码扫整个子网，TCP 探测 + `/api/state` 指纹确认；64 并发（大网段升到 256）
- **自动适配**：失效 / 清空 / 切网时按「界面地址 → 上次可用 → 内置默认 → 扫本机全部网段」恢复，端口失败兜底 8080 / 80
- **mDNS 解析**：安卓系统 resolver 不解析 `.local`，内置 RFC 6762 A 记录查询（组播锁依赖 `CHANGE_WIFI_MULTICAST_STATE`）

### Wi-Fi 配置与设备管理

- **Wi-Fi 配置页**：设备端网络状态（模式 / 已连接 SSID / 信号 / 外网）、扫描网络、连接（已保存网络免密）、AP 热点、恢复默认、客户端模式
- **有线网络状态**：Wi-Fi 页内内联显示「有线网络」已连接 / 未连接与 IP
- **手机热点引导**：提示热点名称与密码，支持复制、跳转系统热点设置，返回时自动检测
- **设备 IP 一键使用**：Wi-Fi 状态卡「使用」按钮把设备 `IP:8080` 回填首页后台地址
- **设备管理页**：网页控制中心入口、资产包导入 / 导出 / **上传本机资产包** / **从仓库下载资产包**、运行详情（性能 / 授权 / 最后错误）、操作日志
- **资产包**：导出流式写入下载目录；导入通过系统文件选择器选 `.assets` / `.yuai-assets` / `.zip`，分块上传后导入；资产操作前要求设备已停止运行；**上传到魔搭仓库**：需先填魔搭私有仓库 ID 与访问令牌（`魔搭上传设置`，可一键创建私有仓库），上传前校验 `.assets` 后缀 / 非空 / ≤ 1 GiB + 2 MiB + 128 KiB、设备停机、隐私提示（3 秒倒计时）、仓库必须私有、同名弹窗重命名；选好文件后**直接上传到仓库根目录**（使用原文件名，不再获取设备码、不建设备码目录）；后台线程流式上传（> 64 KiB 走 LFS），进度实时显示、可取消且不留服务端残留；成功后自动删除本地导出文件（用户自选的其他文件保留）；**从仓库下载资产包**：复用「魔搭上传设置」的仓库与令牌（未配置时跳配置页），弹窗（与应用内确认 / 模型选择弹窗同一套卡片风格）列出仓库中全部 `.assets`（文件名 + 路径 · 大小），点击即开始下载；保存位置与「导出资产包」相同——`Download/YUv2资产包/`（不另设目录；同名时由系统自动改名为 `名称 (1).assets`，不覆盖已有文件）；后台线程流式下载（令牌只发给魔搭域名，重定向到 CDN 不携带、拒绝降级 http），进度实时显示、可取消，边下边算 SHA-256 并与仓库记录的大小 / SHA-256 校验；成功显示仓库 / 资产包 / 大小 / 保存位置，失败 / 取消显示原因并删除半成品文件
- **授权激活**：由授权门触发（无常规入口），支持设备码复制、激活码输入（大小写不敏感、自动去空格）、上次输入回填

### 其它

- **明暗主题**：标题栏太阳 / 月亮按钮切换，偏好持久化；`?attr/yu_*` 统一色值，`python scripts/theme_check.py` 校验
- **仅用 IPv4**：全局 `preferIPv4Stack=true`，拒绝 IPv6 字面量与 AAAA 结果

## 技术约束

- **同源校验**：`Origin` / `Referer` 必须跟随实际连接地址（IP），不能写主机名，否则设备返回 `403 请从设备控制台页面执行此操作`
- **GeckoView 集成**：默认构建依赖仓库外 `../geckoview/` 产物（AAR 解包产物、classes.jar、omni.ja、15 个 arm64 so、r8-9.6.3.jar、androidx-deps）；缺失时用 `NO_GECKO=1` 出瘦包
- **构建环境**：`scripts/build_apk.sh` 用 `cygpath` 转 Windows 路径，仅支持 Windows + Git Bash；依赖 `../toolchain` 下的便携 JDK 17 与 Android SDK 34，不需要 Gradle
- **签名**：正式发布用仓库外密钥库（默认 `../keys/yuremote-release.p12`，配置 `../keys/yuremote-release.properties`，可用环境变量 `YUREMOTE_SIGN_PROP` 覆盖）；证书 `CN=YuRemote`，SHA-256 `ceb2bd34fdff5812b03778b4cfa3e6b07d6f221fc1232e6954c085b767255745`。仓库内不放任何签名密钥，缺签名配置时构建直接失败；密钥丢失将导致存量用户无法升级，务必备份
- **网络**：手机与设备必须在同一局域网；仅支持 IPv4
- **体积**：GeckoView 内核使 APK 约 95 MB，且仅打包 arm64-v8a

## 安装与使用

### 安装 / 运行

```bash
# 构建 APK（Windows + Git Bash，仓库根目录执行；脚本会清空 build/）
bash scripts/build_apk.sh
# 产物：build/NORI.apk

# 安装到手机
adb install -r "build/NORI.apk"
```

- 查看安装/更新数量（匿名统计，Cloudflare Worker）：双击 `scripts\query_stats.bat`，或 `python scripts/telemetry_stats.py`（脚本读仓库外 `../keys/` 的地址与查询 token；口径见 DELIVERY §21）
- 成品 APK 以 GitHub Releases 附件形式发布：`https://github.com/CuiOJBK/YuRemote/releases`（当前版本 v3.0.25：`https://github.com/CuiOJBK/YuRemote/releases/download/v3.0.25/NORI-v3.0.25.apk`；魔搭国内镜像 `https://modelscope.cn/models/C995411602/YuRemote-update`；仓库已开启 immutable releases，tag 与附件发布后不可改）
- 发布：`bash scripts/release.sh --write-update` 生成 `update.json` → 提交推送 → `bash scripts/release.sh`（draft → 上传 → 校验 digest → publish，仓库已开启 immutable releases）
- 清理调试/测试版本：`python scripts/cleanup_releases.py --prerelease yes --dry-run`（先列待删清单与数量并确认；保护 latest、正式版与不匹配版本，详见 DELIVERY §16）
- 需要不含 GeckoView 的瘦包时：`NO_GECKO=1 bash scripts/build_apk.sh`
- 编译产物文件名固定为 `NORI.apk`（仓库 `build/NORI.apk`）；使用仓库外已签名成品时把上面路径换成对应 APK 即可

### 基本使用

1. 手机连到与设备同一局域网；
2. 打开 APP：底栏是「启动 / 停止」；顶部为连接状态条，显示当前后台地址与状态，点它展开「连接配置」（后台地址、保存、自动适配地址、扫描设备、Wi-Fi 配置）；
3. 地址不对时点「自动适配地址」，或点「扫描设备」进扫描页，点结果行一键接入；
4. 点底栏「启动」开始推理（**真机真推理，会立刻开始采集与鼠标输出**）；顶栏右侧「重启 / 关机」二次确认后执行；
5. 「当前模型」右侧「切换模型」按游戏分组选择模型；首页快捷槽 A / B 可点按一键切换，长按配置槽位；
6. 首页「模型仓库」：下载模型后点「导入」写入设备；「设备管理」进入网页控制中心、资产包导入导出、运行详情与日志；
7. 标题栏太阳 / 月亮按钮切换深浅主题。

## 配置说明

- **后台地址**：默认 `http://aiassistance-v2.local:8080`。在「连接配置 → 后台地址」修改后点「保存」；未写协议自动补 `http://`，未写端口自动补 `:8080`（https 补 443）；主机名支持 `.local`（走内置 mDNS）。地址清空即自动发现模式：失焦或点保存后在后台静默识别设备并回填可用地址。配置持久化在 `SharedPreferences` 的 `yu_remote / base_url`。
- **自动适配地址**：弹窗确认目标端口（默认 8080）后开始适配，顺序为「界面地址 → 上次可用地址 → 内置默认地址 → 扫本机全部网段」；扫描兜底 8080 / 80；过程中可取消。
- **扫描页**：显示本机 IP / 网段 / 网关，可设端口（默认 8080）、超时（默认 300 ms）、CIDR（「识别网段」自动生成），支持「仅显示开放」过滤。
- **Wi-Fi 配置**：操作设备端网络（扫描 / 连接 / AP 热点 / 恢复默认 / 客户端模式）；手机热点引导中提示的热点名与密码是默认值 `YUAI / 12345678`。
- **局域网黑名单**：仅支持单个 IPv4（不能填网段）；拉黑 / 清除均需确认；设备端缺少 iptables 时规则会被保存但不会实际拦截，界面会提示。
- **模型仓库**：进入前先 `GET /api/state` 校验后台连接；页面右上角「搜索」可按文件 / 文件夹名称检索整个仓库（实时出结果：匹配的文件夹可点进、匹配的模型可点开看详情并下载/导入，受当前格式筛选约束；支持清除、取消、返回键退出与无结果提示）；目录按仓库实际文件夹层级浏览（根层级仅文件夹入口，进入文件夹后再展示其中模型，标题栏返回键 / 系统返回键 / 页内「‹ 返回上一级」均可退回上级）；格式筛选为「全部 / ONNX / RKNN / HEF / ENGINE」，未知格式仅在「全部」中兜底展示；同一时间只允许一个下载；点「下载」弹出模型详情弹窗显示进度与「导入」按钮（未完成灰色禁用，完成变绿可点）；下载文件保存到 `Download/YUv2模型/<仓库内目录>/`，未导入时持续保留；导入成功后仅删除本次导入的模型文件与配对类别文件（失败保留可重试），不影响资产包和其它已下载模型。
- **魔搭上传设置**：仓库 ID 与访问令牌保存在 `Download/YUv2资产包/yu_asset_upload_config.json`（明文、不加密）；关闭「记住」时令牌只保留在本次进程内、不写文件；上传只允许私有仓库，目标路径为仓库根目录下的 `<文件名>.assets`（不获取设备码、不创建设备码目录），只新增不改动仓库其他文件。该配置同时用于「从仓库下载资产包」（列出 / 下载私有仓库中的 `.assets`，仓库需为本人账号下有权访问的仓库）。设置页还提供「查看上传配置教程（图文步骤）」入口：按实际操作顺序讲解「魔搭仓库 ID」与「访问令牌」在魔搭网页的获取入口、复制与填写方法、所需权限与注意事项，并附 3 张带标注的网页截图（令牌区域已打码）。
- **主题**：标题栏切换后写入 `yu_remote / ui_theme`，默认深色。

## 二次开发

- **Android Studio**：打开 `YuRemote/`，AGP 8.5.2（Gradle 8.5.2，`android.useAndroidX=false`）；仓库未包含 gradle wrapper
- **命令行**：`bash scripts/build_apk.sh`，产物在 `build/NORI.apk`（脚本会清空 `build/`）
- 接口集中在 `ApiClient.request()` 与 `ApiClient.importModel()`；扫描行为在 `NetworkScanner`（`MAX_HOSTS` / `threadCount` / `fingerprint()`）；主题校验 `python scripts/theme_check.py`；授权链路联调可用 `scripts/mock_license_server.py`
- 新增 Activity 必须在根目录 `proguard-rules.pro` 里 keep，否则 R8 混淆后无法启动
- 回归测试：`verify/src/com/yu/remote/StoreNamingTest.java`（JVM 直接运行）校验模型仓库导入文件名只取 basename、不带父目录/路径；`verify/src/com/yu/remote/StoreCleanupTest.java` 校验遗留下载文件（含 `.part` / 旧命名）清理与幂等；`verify/src/com/yu/remote/BundleUploadRulesTest.java` 校验资产包上传纯规则（文件校验 / 仓库 ID / 停机判断 / LFS 阈值 / 根目录目标路径与提交信息 / 配置编解码，41 项）；`verify/src/com/yu/remote/ModelScopeWriteClientTest.java` 校验手写 Base64 与可见性常量（8 项）；`verify/src/com/yu/remote/BundleDownloadRulesTest.java` 校验资产包下载纯规则（`.assets` 识别 / 下载直链编码 / 重定向解析 / 鉴权主机判断 / 建议文件名 / 保存位置描述，36 项）；`verify/src/com/yu/remote/LayoutConfigRulesTest.java` 校验页面布局配置规则（L-01~L-24，72 项）；其余 `StoreFileRulesTest`、`StoreSearchRulesTest`、`UpdateRulesTest`、`UpdateDownloaderTest` 的编译运行命令见各文件头注释

## 常见问题

| 现象 | 处理 |
|---|---|
| `INSTALL_CANCELED_BY_USER` | 国产 ROM 息屏时会静默拒绝，先亮屏解锁；必要时临时关闭 USB 安装校验 |
| 扫描结果全超时 | 确认网段与端口（默认 8080，不是 80）；可把超时从 300 ms 调到 500 ms |
| 只扫到一台但设备在线 | 取消勾选「仅显示开放」看全部状态 |
| 网关显示「未知」 | 部分 ROM 不返回默认路由，已知限制，不影响扫描 |
| 地址栏清空后无提示 | 预期行为；失焦或保存后静默自动识别并回填 |
| 控制台首次加载慢 | GeckoView 冷启动约 3–5 秒，期间显示加载遮罩 |
| 点「模型仓库」提示无法打开 | 未连接 YU 系统后台：先在「连接配置」确认地址可用，再进仓库 |

## 注意事项

- **真机真推理**：点「启动」会立刻开始采集与鼠标输出；「重启 / 关机」为对设备的真实操作，执行前会二次确认。
- **仅局域网 IPv4**：不支持公网访问与 IPv6；同源请求头必须跟随实际连接地址，否则设备返回 403。
- **GeckoView 分支**：仅 arm64-v8a，需 Android 8.0+（API 26）；首次进入控制中心冷启动约 3–5 秒。低版本或未打包内核时退回系统 WebView。
- **模型仓库**：模型来源于互联网，是否能用需自测（仓库页有红字备注）；导入 ONNX 时设备会现场转换为 RKNN，耗时可达数分钟，转换期间推理暂停；导入是否成功取决于设备端对该格式的支持，失败会在界面显示设备端错误信息；下载文件保存到 `Download/YUv2模型/`（与 `Download/YUv2资产包/` 同级），未导入时保留在本地；仅导入成功后删除本次导入的文件。
- **资产操作**：导入 / 导出资产包前设备需处于停止运行状态。
- **签名**：正式证书 `CN=YuRemote`（密钥在仓库外）；3.0.6 及之前为 `debug.keystore` 签名，存量用户需卸载重装一次才能升级到新证书版本。

## 文档

- [`DELIVERY.md`](DELIVERY.md)：完整交付说明与版本变更记录
- [`docs/功能说明文档.md`](docs/功能说明文档.md)：按模块的功能说明（作用、场景、流程、输入输出、依赖、异常处理）
- [`docs/api-analysis.md`](docs/api-analysis.md)：接口抓包与同源校验分析
- [`docs/network-scan.md`](docs/network-scan.md)：网段识别、扫描、自动适配实现
- [`docs/ipv6-fix.md`](docs/ipv6-fix.md)：IPv6 报错定位与修复
- [`docs/img/`](docs/img/)：真机截图
