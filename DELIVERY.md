# YUv2遥控台 · 交付说明

| 项 | 内容 |
|---|---|
| 应用名 | YUv2遥控台 |
| 包名 | `com.yu.remote` |
| 版本 | `versionName = 3.0.25`，`versionCode = 325` |
| 交付日期 | 2026-12-23 |
| 定位 | 安卓手机端遥控 YU v2 推理控制台（局域网直连，无云、无账号） |

---

## 1. 交付物清单

| 文件 | 大小 | 说明 |
|---|---|---|
| `YuRemote-v1.apk` | 95,344,112 B（约 95.3 MB） | 已签名成品，内置 GeckoView 162 内核 |
| `app/` | — | 完整源码（Java + 资源），22 个 Java 类、15 个布局文件 |
| `scripts/build_apk.sh` | — | 免 Gradle 一键构建（含 GeckoView 内核打包） |
| `verify/` | — | 桌面端 JVM 验证工程（无需手机即可跑 `ApiClient` 逻辑） |
| `docs/api-analysis.md` | 10 KB | 接口抓包分析：启停、模型切换、电源、403 同源校验 |
| `docs/network-scan.md` | 9 KB | 网段识别、扫描、自动适配与回退实现 |
| `docs/ipv6-fix.md` | 5.5 KB | 首启 IPv6 报错的定位与修复 |
| `docs/img/` | — | 真机截图 27 张（启动/停止/切换模型/扫描/网页控制中心等） |
| `README.md` | 8 KB | 项目说明与常见问题 |

**APK 校验值**

```
sha256   c429d2c2d17d4e3bf1c1bc30401f5f5f293eacbad3926fc119d698a00e40c2fb
大小     95,344,112 字节
签名     CN=Android Debug, O=Android, C=US（debug.keystore，口令 android）
证书指纹 ad95042d6dfbdd05d8abe7128a352d57176724ccb3ec56041288521055932790
```

> 该 APK 由 `scripts/build_apk.sh` 从当前源码重新构建验证，构建可复现（同源码同产物大小）。

---

## 1.6 P2 工程债清理（v42）

| 项 | 处理 | 结果 |
|---|---|---|
| 常量重复 | 新增 `AppConfig`，`DEFAULT_BASE` / `CONSOLE_ROUTE` / `DEFAULT_ADAPT_PORT` 单点定义 | 两个 Activity 不再各存一份 |
| 单类过大 | 抽出 `AddressUtils`（主机解析、换端口、端口拼接）、`LogPanel`（日志环形缓冲与渲染）、`AppConfig` | **MainActivity 实测 1664 行**：抽出约 90 行，同期新增的适配取消功能又加回约 90 行，规模未实质下降。电源、轮询、适配都与 UI 字段强耦合，继续拆分属独立重构 |
| 文案硬编码 | 61 条文案入 `values/strings_text.xml`，8 个布局文件改为 `@string/…` | 布局中已无中文硬编码 |
| 未开压缩 | 构建脚本第 4 步由 d8 换成 R8，配 `proguard-rules.pro`（保留三个 Activity 与生命周期回调，`-assumenosideeffects` 裁掉 Log.d/i/v） | dex 104,592 → 88,700 B（−15%）；`NO_SHRINK=1` 可退回 d8 |

R8 后真机复验：首页状态回读、控制中心加载、扫描页打开、适配弹窗均正常。

---

## 1.7 资产包导入 / 导出（v45）

按钮位于「切换模型」下方，左右并排：导出资产包 / 导入资产包。

| 项 | 实现 |
|---|---|
| 导出 | GET `/api/models/assets/export` 流式写入 Download/YUv2资产包/，文件名 `资产包-yyyyMMdd-HHmmss.assets`（与网页端一致）。Android 10+ 走 MediaStore，低版本走公共下载目录 |
| 导入 | 系统文件选择器 → 校验后缀（`.assets` / `.yuai-assets`）与大小（1GB+2MB+128KB 上限）→ 建上传会话 → 按 chunk_size 分块 PUT 并逐块校验 `received_bytes` → POST `/api/models/import`，失败自动清理临时上传 |
| 互斥 | 与电源动作、自动适配、启动/停止共用一个忙状态，避免同时打设备 |
| 进度 | 复用系统进度弹窗，导出显示百分比与 MB，导入显示上传百分比 |

**已知限制（设备端，不是 App 的锅）**

- 设备 v2.423 没有导出端点，`/api/models/assets/export` 返回 404，导出会提示「设备端不支持导出资产包，请升级设备控制台」。
- 设备 v2.423 的导入只认旧版 V1 包：用新版网页导出的 68MB `.assets` 包上传成功后，服务端返回「资产包版本不受支持」。上传链路本身已验证通过（分块、进度、错误透传、失败清理均正常）。

## 1.8 资产包功能修正：按设备真实契约重写（v47）

**问题根因**：第一版抄的是本地 `recon` 快照（v2.410）的旧接口 `/api/models/assets/uploads` + `/api/models/import`；设备实际运行的是 `/static/asset-backup.js` 定义的 `/api/models/backup/*`。所以旧版导入报「资产包版本不受支持」，导出端点 404。

| 流程 | 真实协议 |
|---|---|
| 导出 | POST `/api/models/backup/export` → job id → 轮询 GET `/api/models/backup/jobs/{id}`（800ms）→ GET `/api/models/backup/download/{id}` 流式落盘。文件名由 Content-Disposition 的 `filename*` 指定，解析中文名后写入 Download/YUv2资产包/ |
| 导入 | 校验后缀（.assets/.yuai-assets/.zip）→ POST `/api/models/backup/uploads` → 分块 PUT `?offset=N` → POST `/api/models/backup/import` → 轮询 job → 显示模型/预设/绑定数量与跳过项；失败 DELETE 上传会话 |

其他对齐点：操作前检查设备 `state.core.status`，运行中拒绝；网页端不校验分块返回的 received_bytes，App 也不再强校验；轮询阶段文案与网页一致。

- 导出：`/Download/YUv2资产包/资产包-20261205-011158.assets`，68,059,338 B，文件头 `PK\x03\x04`，文件名从 filename* 正确解码。
- 导入：把刚导出的包导回同一设备，日志「已导入 12 个模型、11 个预设、11 个绑定」。因网页端规定同名资产自动改名，设备模型数 12 → 24（新增 `_2` 后缀副本），属预期行为。

## 1.9 方案 A：固定底栏布局（v48）

根布局从单一 ScrollView 改为「垂直 LinearLayout + ScrollView(weight=1) + 固定底栏」。启动/停止按钮移出滚动区，固定在屏幕底部，滚动内容时位置不变。

App 原本就是单按钮按状态切换（启动↔停止），底栏保留这个交互，没有拆成两个按钮，避免引入新的状态逻辑。

## 1.10 导出完成强制确认弹窗（v49）

导出成功后不再只弹 toast，而是弹出不可绕过的确认弹窗：

- 展示完整绝对路径 `/storage/emulated/0/Download/YUv2资产包/<设备返回的文件名>`，文本可选中复制。
- `setCancelable(false)` + `setCanceledOnTouchOutside(false)`，点遮罩、按返回键都关不掉；没有定时 dismiss。
- 只有点「确认」才 dismiss，并清空 `pendingExportPath`。
- 状态管理：`onSaveInstanceState` 保存待确认路径，`onCreate` 检查并重建弹窗，旋转屏幕不会丢失；退出时清理引用避免泄漏。

## 1.11 发布版本基线（1.0.0 / 100）

只维护 `app/build.gradle` 的 `versionName`，构建脚本自动推导 `versionCode` 并回写 gradle，同时给 aapt2 传 `--version-code` / `--version-name`：

- `1.0.0` → 100
- `1.0.1` → 101
- `1.1.0` → 110
- `2.0.0` → 200

公式 `MAJOR*100 + MINOR*10 + PATCH`。versionName 格式不合法时构建直接报错，不会生成错误版本号。

验证：临时改为 1.0.1 构建得到 101，改回 1.0.0 得到 100；APK manifest 为 `versionCode=100 versionName=1.0.0`；真机从 49 覆盖安装到 100 成功。

签名仍为 debug.keystore，正式发布前必须换正式密钥，否则以后无法升级。

## 1.12 导入/导出二次确认（1.1.0 / 110）

按钮点击后先弹确认框，只有点「确认」才进入原有流程：

| 弹窗内容 | 导出 | 导入 |
|---|---|---|
| 操作类型 | 导出资产包 | 导入资产包 |
| 影响范围 | 板端模型、预设、绑定关系打包；云端/远端仅存引用；原资产不删除 | 模型、预设、绑定合并到当前设备；同名自动改名不覆盖 |
| 潜在风险 | 加密模型换设备/密钥可能无法恢复；导出期间勿断网 | 跨设备加密模型跳过；不可撤销；先停止运行并备份 |

实现：两个原入口改名为 `performExportAssets` / `performPickAssetBundle`，按钮调用的 wrapper 先显示 `dialog_asset_confirm.xml`。`setCancelable(true)`，取消、返回键、点遮罩都只 dismiss，不执行 `onConfirm`；确认按钮 dismiss 后再执行。原有的忙状态检查、进度、完成弹窗、错误清理全部保留。

## 1.13 Wi-Fi 配置原生页（1.2.0 / 120）

主页新增「Wi-Fi 配置」入口，进入 `WifiActivity`：状态卡（模式/已连 SSID/IP/信号/外网）、扫描网络、连接、AP 热点、恢复默认、客户端模式。

接口与网页端一致：`GET /api/network/wifi`、`POST /scan`、`POST /connect {ssid,password}`、`POST /saved/{uuid}/connect`、`POST /ap/apply {ssid,password}`、`POST /client/activate`、`POST /fallback`、`GET /operation`。

关键实现：
- 网络操作是异步任务，提交后每 1.2 秒轮询 `/operation`（最长 210 秒），网络切换期间容忍 3 次查询失败，与网页端 `wifi-operation.js` 一致。
- `/api/network/wifi` 不返回 saved 列表，必须单独请求 `/api/network/wifi/saved` 才能识别已保存网络，否则会误弹密码框（已修）。
- 已保存网络直接连接，未保存网络才输密码（≥8 位）；AP 切换、恢复默认、客户端模式都有二次确认。
- **R8 必须 keep `WifiActivity`**，否则 Manifest 里的类名和混淆后的类名不一致，点击入口直接 `ActivityNotFoundException`（已修 `proguard-rules.pro`）。

## 1.14 本机热点引导（1.3.0 / 130）

**系统限制**：Android 8+ 普通 App 无法通过反射开启系统热点，测试机为 Android 11（API 30），所以不能做真正的"一键自动开启"。实现为：说明弹窗 → 复制名称和密码 / 打开系统设置（android.settings.TETHER_SETTINGS，失败回退 WIRELESS_SETTINGS）→ 用户手动开启 → 返回 App 时 onResume 自动检测热点状态并提示。

状态检测用 WifiManager 隐藏 API 反射（getWifiApState / getWifiApConfiguration），读不到时返回 unknown，不误判为未开启。加 ACCESS_WIFI_STATE 权限。

失败处理：反射调用失败 → 提示允许范围并跳转设置；跳转失败 → toast 提示手动进入；返回后未开启 → "热点尚未开启"；已开启但名称不符 → 提示改名；状态未知 → 提示到系统设置确认。

## 1.15 热点弹窗统一 UI（1.3.3 / 133）

把"开启手机热点"从系统 AlertDialog 换成自定义 Dialog（`dialog_phone_hotspot.xml`），与 `dialog_asset_confirm.xml` / `dialog_export_done.xml` 同一套视觉：

- 卡片 `bg_card` + 18dp padding + 圆角；图标用 `bg_power_icon` + `ic_power_dark`，与主页启动按钮一致。
- 标题 16sp bold `text_primary`；正文 12sp `text_secondary`；信息框可选中复制、等宽字体。
- 按钮统一 `bg_button_ghost` + 42dp：取消/复制横排各占一半，主操作「打开系统设置」全宽、`accent` 文字。
- 全部使用语义色（text_primary/text_secondary/accent/bg_card），不写死颜色，跟随 APP 深色主题。
- 内容外包 ScrollView，横屏高度不足时可滚动看到全部按钮；无自定义动画，与 APP 其他弹窗一致。
- 取消 / 遮罩 / 返回键只关闭弹窗，不产生操作；复制与跳转逻辑不变。

## 1.16 热点弹窗文案与复制项调整（1.3.4 / 134）

- 删除 `phone_hotspot_dialog_msg` 首句「Android 11 不允许 App 直接开启系统热点。」，剩余文字改用 `@color/danger` 红色高亮。
- 底部「取消」改为全宽，删掉原「复制名称和密码」合并按钮；其余布局、配色、圆角、按钮样式与交互保持不变。

## 1.17 移除设备端 AP 热点功能（1.3.5 / 135）

彻底删除 Wi-Fi 配置页的「AP 热点」区块（设备端热点配置）及相关内容：

| 位置 | 删除内容 |
|---|---|
| `activity_wifi.xml` | AP 热点标题、SSID/密码输入框、「应用热点」按钮；「客户端模式」按钮；扫描按钮改为全宽 |
| `WifiActivity.java` | `wifiClientButton` / `wifiApApplyButton` 监听器、`applyAp()`、`apSsid` / `apPassword` 字段及相关赋值 |
| `ApiClient.java` | `wifiApApply()`、`wifiClientActivate()` 及 `/api/network/wifi/ap/apply`、`/api/network/wifi/client/activate` 调用 |
| `strings_text.xml` | `wifi_client_mode`、`wifi_ap_section`、`wifi_ap_hint_ssid`、`wifi_ap_hint_password`、`wifi_apply_ap`、`wifi_confirm_ap_*`，以及遗留未用的 `phone_hotspot_dialog_info` / `phone_hotspot_copy_info` / `phone_hotspot_copied` |

全局检索无残留引用。权限与 Gradle 依赖没有专属于 AP 热点的声明：`ACCESS_WIFI_STATE` 供「手机热点」状态检测使用，`CHANGE_WIFI_MULTICAST_STATE` 供 mDNS 使用，均保留。

**保留**：「手机热点」引导（本机开热点）、Wi-Fi 状态/扫描/连接、恢复默认、异步轮询。

回归验证：构建通过；Wi-Fi 页无 AP 区块、无客户端模式，扫描按钮全宽；主页资产导入/导出按钮与固定底栏完好；启动→运行中（240 帧）→停止→ready；WiFi 扫描正常。设备最终状态 ready。

## 1.18 设备 IP 一键使用（1.3.6 / 136）

Wi-Fi 配置页状态卡里把「设备 IP」拆成独立一行，右侧加「使用」按钮（无 IP 时隐藏）。点击后通过 `setResult` 把 `IP:8080` 回传给 MainActivity，`onActivityResult` 调用 `adoptBase()` 填入后台地址输入框、持久化到 SharedPreferences、重建 ApiClient 并 `fetchState()`，最后回到首页。

`ApiClient.normalize()` 会自动给裸 `IP:8080` 补 `http://`，所以按用户要求只传 `IP:8080`，不额外拼协议头。

## 1.19 控制台深链入口回滚（1.4.1 / 141）

1.4.0 加入的深链入口已彻底移除：

- 删除 `DeepLink.java` 整个文件。
- `AndroidManifest.xml` 移除 `yuremote://console` intent-filter，`WebConsoleActivity` 的 `exported` 从 true 恢复为 false。
- `WebConsoleActivity.java` 恢复原始初始化（`base + "/#/control/hotkeys"`）与 `applyRouteFix()`；移除 `deepLink` 字段、深链 notice、参数注入 JS、license 门禁 JS、`postDelayed` 回读。

全局检索无残留（`DeepLink` / `deepLink` / `yuremote` / `__yuDeepLink` / `__yuPresetDone` / `LICENSE_ROUTE` 等）。版本号用 1.4.1/141 而非降回 1.3.6，因为系统禁止降级安装。

验证：构建通过；`yuremote://console/...` 已无法解析（Activity not started, unable to resolve Intent）；主页四项功能完好；手动点「控制中心」正常打开并停在默认「热键与类别」页。

## 1.20 一键切换模型（1.5.0 / 150）

范围：主页「当前模型」行下方新增全宽「⇄ A ⇄ B」按钮；模型选择弹窗顶部新增「一键切换预设」配置区（存为 A / 存为 B）。两个模型 ID 持久化在 SharedPreferences（`quick_model_a` / `quick_model_b`）。

配置方式：逐级选择目标模型 → 打开「切换模型」弹窗 → 点「存为 A」或「存为 B」，把当前模型保存为对应预设；两个预设不能相同（相同则 toast 拒绝）。按钮文案实时显示两个预设名。

切换流程：点击一键切换 → 取非当前的预设 → 调 `POST /api/models/select {model_id}` → 成功后更新 `currentModelId`、模型名、toast、日志、`fetchState()`；切换中禁用按钮 2 秒防重复点击。未配置两个预设时 toast 提示并打开配置弹窗；预设模型已不存在时提示重新配置；网络异常复用 `switchModel()` 的 catch（toast + 日志，状态不变）。切换完成后主页模型名与设备实际配置一致。

## 1.21 一键切换 UI 改为 B 版双卡片（1.6.0 / 160）

按 UI 设计稿把原单行按钮替换为双槽位卡片：

- 短名规则：`display_name` 去 `.rknn` → 按 `_`/`-` 切分取前两段，若结果 ≤5 字符且还有第三段则取前三段，最长 12 字符。`HY_CF_V8N_1015_320.rknn` → `HY_CF_V8N`，`7-cfv26s-256x.rknn` → `7-cfv26s`。
- 卡片 72dp 高、8dp 间距、8dp 圆角；新增 4 个 drawable 对应当前/空闲/未配置/失效态。
- 五态：当前（accent 1dp 边+淡底+「当前」标签，不可点）、可切换（「点击切换」）、切换中（双卡 alpha .55 + 「切换中」）、未配置（虚线边 + 常驻配置按钮）、失效（danger 边 + 「模型已移除」）。
- 交互：点非当前卡即切换；当前卡点击无动作；长按任一卡进配置弹窗；未配置/失效时浮出配置按钮。

## 1.22 长按配置保存修复（1.6.1 / 161）

修复：长按预设卡片进入模型弹窗后，选模型只切换当前模型、不写回预设槽位。

新增 `quickConfigSlot` 状态记录长按目标槽位（A/B，null = 普通模式）：长按 A/B 分别置 "A"/"B"，「切换模型」和「配置」按钮置 null，弹窗关闭/早退时清空。弹窗副标题在配置模式显示「配置预设 X · 选中后保存并切换」。模型行点击时若处于配置模式，先调 `saveQuickPresetForSlot(slot, id)` 写回槽位（槽位冲突则 toast 拒绝并中止），再 `switchModel()`；普通模式保持原行为只切换。顺带清理了重复注册两次的 `setOnDismissListener`。

## 1.23 修复重启后首页误判预设未配置（1.6.2 / 162）

根因：首页 `renderQuickCard()` 用 `modelAvailable(id)` 判断槽位有效性，而该函数在 `lastPayload == null`（启动/升级后状态包未到，或设备暂时不可达）时返回 false，被当成"模型已移除/未配置"。弹窗则用 `modelName(id)` 在 lastPayload 为空时兜底返回 id，所以弹窗照常显示上次选的模型。两处对"状态未知"的语义不一致；且 `fetchState()` 成功后没有调用 `refreshQuickSwitchButton()`，误判状态会一直挂着。

修复：
1. `modelAvailable()` 改为三态语义——`lastPayload == null` 或模型列表为空时返回 true（未知不判失效），只有拿到列表且找不到该 id 才返回 false。
2. 新增 `KEY_QUICK_A_NAME` / `KEY_QUICK_B_NAME`，保存预设时一并缓存 display_name；`modelName()` 优先实时列表、其次缓存名、最后 id，重启后不依赖网络也能显示正确短名。
3. `fetchState()` 成功渲染后调用 `refreshQuickSwitchButton()`，状态到齐后刷新卡片。

## 1.24 连接后自动获取当前模型信息（1.6.3 / 163）

| 维度 | 实现 |
|---|---|
| 获取时机 | 启动 `onCreate` 与 `adoptBase()` 连接成功后立即 `fetchState()`；后续 1.5s 轮询持续同步 |
| 获取方式 | `GET /api/state`，从 `config.model_id` 定位当前模型，在 `models[]` 里按 id 匹配 `display_name` 与 `game_profile`；匹配不到时用 `state.detection.model_name` 兜底 |
| 展示位置 | 主页「当前模型」行：左侧模型名（14sp text_primary），右侧模型类型（11sp text_hint，如 CF / 通用）；预设卡片与切换逻辑不变 |
| 内容范围 | 当前模型 display_name + 游戏类型；不展示模型 id、路径、参数等内部字段 |
| 失败处理 | 拿不到模型时保留上次显示值，右侧显示红色「模型信息获取失败」；首次失败时状态栏 + toast + 日志各提示一次，`modelInfoFailedNotified` 标记防轮询刷屏；恢复成功后自动重置标记 |

启动初期右侧显示「正在获取模型信息…」，避免空占位。顺带清理 `renderStatus()` 中重复调了三次的 `refreshQuickSwitchButton()`。

## 1.25 一键切换功能排查与副作用修复（1.6.4 / 164）

对自研的一键切换模型功能做完整排查，确认不干扰原版网页功能。发现并修复 5 个隐患：

| 隐患 | 修复 |
|---|---|
| `modelName()` 缓存二元判断：非 A 的 id 全读 B 的缓存名，保存新预设时可能串名 | 严格匹配槽位，两个 `if/else if`，都不匹配返回 id |
| `saveQuickPreset()` 在写入前查名字，新 id 查不到自己缓存 | 改为显式传 `displayName`；新增 `itemName()` 只查实时列表不走缓存 |
| 切换失败时 `quickSwitching` 不清除，卡片卡在「切换中」2 秒 | 失败回调同步清除并刷新 |
| `postDelayed` 2 秒回调无生命周期保护 | 加 `isFinishing()` 检查 |
| `switchModel()` 成功回调无条件清 `quickSwitching`，侵入原版流程 | 仅在 `quickSwitching` 为真时清除 |

排查结论：一键切换只用新增的 SharedPreferences 键（`quick_*`），与原有 `base_url`/`last_good_base`/`adapt_port` 无冲突；只调原版 `POST /api/models/select`，不改设备端网页代码，WebView 无深链残留注入；原版逐级选择、原版切换模型、网页控制台入口均未改动。

## 1.26 预设备注功能（1.7.0 / 170）

按 B 方案为预设 A/B 增加备注，显示在模型短名左侧，格式「（备注）短名」。

| 模块 | 实现 |
|---|---|
| 存储 | `quick_note_a` / `quick_note_b`，与模型 ID 同存 SharedPreferences，互不影响 |
| A 入口 | A 为当前态禁切，备注文字本身可点（空时显示「添加备注」），不与卡片切换冲突 |
| B 入口 | B 整卡可切，右端独立「备注」按钮作编辑入口，子 View 消费点击不冒泡触发切换；备注文字只显示不响应点击 |
| 弹窗 | `AlertDialog` + `EditText` + 取消/确认，复用现有确认弹窗样式；输入框 singleLine，上限 40 字 |
| 校验 | 确认时 trim；留空即清除备注；`isFinishing()` 保护避免销毁后弹窗 |
| 显示 | `truncateNote()` 将备注压到 8 字加省略号；整串由 `ellipsize=end` 兜底，短名优先；A 空时保留入口文字，B 空时彻底隐藏不占位 |

备注不参与「两个预设不能相同」校验——该校验只针对模型 ID。

## 1.27 移除预设备注功能（1.7.2 / 172）

按用户要求彻底删除 1.7.0/1.7.1 加入的预设备注功能：

- Java：删 `KEY_QUICK_NOTE_*` 常量、`quickNoteA/B` 字段与绑定、点击监听、`quickNote()` / `saveQuickNote()` / `clearNotesForOldModel()` / `truncateNote()` / `showNoteDialog()` / `renderQuickNote()` 方法、两处 `renderQuickNote()` 调用、模型变化检测与切换回调中的清空备注逻辑。
- 布局：A/B 卡第二行从「备注文字 + 短名」恢复成单个 `quickNameA/B`；删除 `dialog_note_input.xml`。
- 资源：删 `quick_note_*` 全部字符串。
- 清理 `AlertDialog` 导入（已无使用）。

全局检索 `quick_note` / `quickNote` / `NoteDialog` / `truncateNote` / `clearNotesForOldModel` / `renderQuickNote` / `dialog_note_input`：零残留。

## 1.28 热键全部禁用警示（1.8.0 / 180）

| 维度 | 实现 |
|---|---|
| 判定条件 | 与网页端一致：`/api/state` 的 `state.aim.hotkeys_suspended === true` |
| 触发时机 | 每次 `fetchState()` 回读成功、`applyRuntime()` 渲染时立即判定；启动连接成功与 1.5s 轮询都覆盖 |
| 红色蒙层 | `#33D9536A`（accent 红 #D9536A + 20% 不透明度），铺满整个首页根容器，覆盖全部区域及所有层 |
| 水印文案 | 「热键已全部禁用」 |
| 水印样式 | 24sp 粗体、红色半透明 `#26D9536A`（15%）；斜向 -25° 平铺，每 320x240dp 一个；运行时生成 Bitmap 用 `Shader.TileMode.REPEAT` 平铺 |
| 水印层级 | 蒙层与水印层置于 FrameLayout 最上层，`clickable=false` / `focusable=false`，不拦截触摸 |
| 恢复逻辑 | `hotkeys_suspended` 为 false 或缺省时两层设 `GONE`，恢复默认 `@color/bg` 背景且不显示水印 |

布局根节点由 `LinearLayout` 改为 `FrameLayout`，原内容包进 `mainContentLayer`，末尾叠两层。

## 1.29 自动适配端口兜底（1.8.1 / 181）

修复代码与注释不一致：`autoAdapt()` 第三步注释写「配置端口优先，再兜底 8080 / 80」，但 `ports` 数组实际只有配置端口一个值，端口填错就扫不到设备。

- `ports` 改为 `LinkedHashSet` 去重构造：`adaptPort` → 8080 → 80，配置端口本身是 8080/80 时不重复扫。
- 进度计算 `combos` 按 `ports.length` 自动适配，失败提示 `joinPorts(ports)` 自动列出全部候选端口，无需改动。
- 弹窗文案 `dialog_adapt_message` 同步更新为「扫描优先探测下面的端口，并兜底 8080 和 80」。

识别条件仍是「端口开放且详情以 YU 开头」，不会因兜底端口误认其他服务。候选地址探活路径未改动。

## 1.30 局域网黑名单（1.9.0 / 190）

复刻网页端「局域网黑名单」功能到 APP。

**网页端规则（已核对 JS 与接口）**：
- 校验：`validateLanBlockIp` 用正则 + 每段 0-255 + 拒绝首段 0/127/≥224。
- 接口：`GET /api/system/lan-blocklist` 读、`POST /scan` 扫、`POST {ip}` 加、`DELETE` 清。
- 返回信封 `{ok, data}`；data 含 `blocked_ips`、`devices`、`supported`、`firewall_supported`、`message`、`chain`。
- `firewall_supported=false` 时表示规则已保存但 iptables 不可用，网页提示"Web 前端会拦截该 IP"。
- 状态徽标：无响应"未读取"、!supported"不可用"、有拦截"已启用"、空"未启用"。

**APP 实现**：
- `ApiClient` 加 4 个接口方法；`LanBlockActivity` + `activity_lan_block.xml` 照 WifiActivity 风格。
- 下拉设备选中自动带入输入框；手动 IP 输入即时校验、非法禁用按钮；拉黑/清除均二次确认。
- 最近一次结果缓存 SharedPreferences，读取失败时展示缓存并标注"网络不可用"。
- 日志上限 30 行，避免长时间使用累积。

**踩坑**：R8 混淆把新 Activity 变成 `j`，导致 `ActivityNotFoundException`。根因是构建脚本读项目根的 `proguard-rules.pro`（不是 app/ 下那份），补 `-keep class com.yu.remote.LanBlockActivity { *; }` 解决。App 内 `ApiClient.request()` 已拆信封，Activity 里不能再按 `{ok,data}` 解析。

## 3.6 全局 UI 视觉风格审查与统一（3.0.6 / 306）

以「模型仓库 / 魔搭上传设置 / 上传配置教程 / Wi-Fi / 局域网黑名单」页与 `dialog_confirm` 系列弹窗为基准，修正以下不一致：

1. **二级页面头部不统一** → 统一为「44dp 幽灵返回键（`bg_button_ghost` + `‹` 26sp `yu_accent`）+ 12dp 间距 + 18sp 粗体标题 + 顶栏 18dp 边距」：
   - 设备管理页：32dp「‹ 返回」胶囊 + 19sp 标题 + top 16dp → 标准头部（`deviceBackButton` 改单个 TextView，id 不变）；
   - 网络扫描页：右侧 36dp「返回」+ 左侧 22sp 标题 + padding 16/14 → 左置 44dp 返回键 + 18sp 标题 + padding 18（`closeButton` id 不变）；输入框 40→42dp、`redetectButton` 40dp/12sp → 42dp/13sp、开始/停止按钮 46dp/15sp → 42dp/14sp；
   - 授权激活页：19sp 标题 → 18sp；32dp「关闭」→ 40dp、最小宽 56dp、文字 15→13sp；
   - 网页控制中心：30dp 无背景粗体箭头（primary 色）+ 20sp 标题 + padding 14/12 → 44dp 幽灵返回键（accent 色）+ 18sp 标题 + padding 18/18/18/10。
2. **按钮高度 / 字号混用** → 主操作按钮统一 42dp/14sp：设备管理页导出/导入/上传/设置/下载（38dp/13sp → 42dp/14sp）、上传/下载进度卡片「取消」按钮（36dp/13sp → 42dp/14sp）、魔搭上传设置页 4 个按钮（42dp/13sp → 42dp/14sp）、模型详情弹窗关闭/导入（40dp → 42dp）。
3. **弹窗规格** → `dialog_simulate`（进度弹窗）外框 8→6dp、elevation 16→18dp、标题 15→16sp、说明 11→12sp；`dialog_asset_confirm` / `dialog_export_done` 外框 8→6dp（与其余弹窗一致）。
4. **系统 AlertDialog 与自绘弹窗风格割裂** → `YuDialog.Dark/Light` 增加 `windowBackground=@drawable/bg_dialog`（`yu_surface` + 18dp 圆角 + 1dp `yu_stroke`）与 `textColorPrimary/Secondary` 主题色，全部默认 AlertDialog（隐私提示、同名/重命名、清除配置确认、错误提示等）变为与卡片一致的圆角风格。
5. **硬编码颜色** → `GeckoConsole` 背景 `0xFF000000` → `ThemeKit.color(activity, R.attr.yu_bg)`，`scripts/theme_check.py` 问题数 1 → 0。
6. 其余：`app/build.gradle` `versionName 3.0.6`（306）、`app_version = v3.0.6`。

**未改动**：首页 `activity_main`（仪表盘式大号字号为该页基准）、模型选择弹窗的 30dp 小胶囊（次要 chip）、所有交互逻辑 / 接口 / 文案。

**验证**：真机（NX629J，3.0.6/306）设备管理（新头部 + 42dp/14sp 按钮）、魔搭上传设置（14sp 按钮 + 「清除配置」AlertDialog 呈圆角卡片风格）、网页控制中心（新头部）、网络扫描（新头部 + 42dp/14sp 按钮与 42dp 输入框）渲染正常；`theme_check.py` 0 问题；JVM 回归 109 项全 PASS；无崩溃。授权激活页无法从常规入口打开，仅编译通过、未真机目检（改动仅为标题字号与关闭按钮尺寸）。

## 3.5 魔搭上传设置新增「上传配置教程」（图文）（3.0.5 / 305）

- 入口：`BundleUploadConfigActivity`（魔搭上传设置）安全提示下方新增 `uploadGuideButton`「查看上传配置教程（图文步骤）」（42dp 幽灵按钮样式，`yu_accent`），点击打开 `UploadGuideActivity`。
- 新增 `UploadGuideActivity` + `activity_upload_guide.xml`（ScrollView + 卡片式步骤，沿用 `bg_card` / `yu_*` 主题色）：简介 + 5 步 + 「所需权限与注意事项」共 7 张卡片：
  1. 登录魔搭社区（www.modelscope.cn，右上角头像昵称确认登录）；
  2. 打开访问令牌页（头像 → 个人中心 → 设置 → 访问令牌，或直达 https://www.modelscope.cn/my/settings/token），点「新建访问令牌」展开 4 种令牌类型（仅读 / 写权限 / 细粒度 / 管理员）；
  3. 选「写权限令牌」→ 弹窗填写令牌名称（如 yu-upload）→ 有效期「长期使用 / 短期使用」→「新建令牌」→ 立即复制 ms- 开头令牌（只完整显示一次；最多 10 个有效令牌）；
  4. 获取「魔搭仓库 ID」= 用户名/仓库名（仓库页标题下方的「用户名 / 仓库名」+ 复制图标，或地址栏 /models/ 后两段），仓库标题旁须显示「非公开」；没有仓库可用「一键创建仓库（私有）」；
  5. 填写到 APP：设备管理 → 魔搭上传设置 → 粘贴仓库 ID 与令牌 → 「记住访问令牌」开关说明（开=明文落盘 Download/YUv2资产包/yu_asset_upload_config.json，关=仅进程内有效）→ 保存配置 → 回设备管理页「上传本机资产包」；
  6. 注意事项：写权限令牌、仓库须为本人私有、令牌等同密码不要分享/截图、令牌脱敏 `***`、上传到仓库根目录且同名弹窗重命名、常见错误对照（令牌无效/非私有仓库/仓库不存在/限流）。
- 截图：用本机 Edge（已登录魔搭的真实页面）抓取并标注——`drawable-nodpi/guide_tokens.jpg`（访问令牌页 + 新建菜单展开，标 ①②③）、`guide_token_create.jpg`（写权限令牌弹窗，标 ①②③④）、`guide_repo_id.jpg`（私有仓库页，标地址栏 / 仓库 ID 复制 / 「非公开」标签）；三张图均对令牌值区域二次遮盖（「令牌值已打码」），不含真实访问令牌。
- 其他改动：`AndroidManifest.xml` 注册 `UploadGuideActivity`（exported=false）；`proguard-rules.pro` 加 `-keep class com.yu.remote.UploadGuideActivity { *; }`；`strings_text.xml` 新增教程文案并 `app_version = v3.0.5`；`app/build.gradle` `versionName 3.0.5`（305）。未改动上传/下载的既有流程与接口。
- 真机验证（NX629J，3.0.5/305）：魔搭上传设置页显示「查看上传配置教程（图文步骤）」→ 点击进入「上传配置教程」页；滚动查看 5 步 + 注意事项，3 张标注截图正常渲染（①②③④ 编号与图注一致），无崩溃；JVM 回归 109 项全 PASS。

## 3.4 资产包上传去除设备码目录，直接上传到仓库根目录（3.0.4 / 304）

- 上传不再调用 `GET /api/models/device-code`，不创建以设备码命名的文件夹，文件直接保存到仓库根目录：目标路径 = 原文件名 `<文件名>.assets`；用户选好资产包后直接进入 可见性检查 → 同名检查 → 上传。
- `BundleUploadRules`：删除 `validateDeviceCode`；`targetPath(fileName)` 返回原文件名（不再拼 `<设备码>/`）；`commitMessage(fileName)` = `add: <文件名>`；`isValidTargetPath` 改为单段文件名校验（不含 `/`、`\`、`..`，并以 `.assets` 结尾）。
- `ModelScopeWriteClient`：`uploadFile` / `deleteFile` 去掉 `deviceCode` 参数，提交信息改为 `add: <文件名>` / `remove: <文件名>`（取消后的清理同样作用于根目录文件）。
- `BundleUploadManager`：`Result` 去掉 `deviceCode`；`start(..., fileName, size, deleteLocalOnSuccess)`；`targetPath = BundleUploadRules.targetPath(fileName)`。
- `DeviceActivity`：`startRepoPrecheck` 移除设备码获取与校验，只保留仓库私有校验 → 同名检查（按根目录目标路径比对）→ 上传；同名弹窗 / 重命名弹窗 / `beginUpload` 去掉设备码参数，同名提示只显示文件名。其余流程（文件校验、设备停机检查、隐私 3 秒倒计时、公开仓库拦截、令牌/网络错误提示、成功/失败/取消文案、成功删除本地导出文件）不变。
- `strings_text.xml`：删除 `upload_device_code_failed`；隐私提示第 5 条改为「文件直接上传到仓库根目录，使用原文件名，文件名与文件内容不作任何修改」；`app_version = v3.0.4`。`app/build.gradle` `versionName 3.0.4`（304）。
- 测试：`BundleUploadRulesTest` 更新为根目录路径 / 提交信息断言（41 项）；合计 JVM 回归 109 项全 PASS。
- 真机验证（NX629J，3.0.4/304）：选 1 KB 测试资产包 → 隐私弹窗第 5 条为新文案 → 继续上传 → 上传成功且「目标路径：资产包-20261223-141500.assets」（仓库根目录出现该文件，sha256 `579b5f1b…`，无新设备码目录，原有设备码目录旧文件未动，本地导出文件已删除）；再次上传同名文件 → 同名弹窗「目标位置已存在同名文件：资产包-20261223-141500.assets 请重命名后上传，或取消」→ 重命名为 `renamed-root-test.assets` → 上传成功（根目录新增该文件，sha256 `958dc27e…`）；配置指向公开仓库 → 仍拦截「仅支持上传到私有仓库，请先将仓库设为私有后再上传」。

## 3.3 下载弹窗风格统一、保存位置改为导出目录（3.0.3 / 303）

- **弹窗风格**：`选择要下载的资产包` 由系统 `AlertDialog.setItems` 改为自定义弹窗 `dialog_bundle_download_picker.xml`（与 `dialog_model_picker` / `dialog_asset_confirm` / `dialog_export_done` 同一套：`bg_card` 圆角卡片 + 18dp 阴影、6dp 外框、18/16dp 内边距、16sp 粗体标题、11sp 次要说明「仓库：… · 共 N 个资产包」、列表行 15sp 主色文件名 + 11sp 次要「路径 · 大小」（`bg_model_row` 按压态、行高 ≥ 52dp、0.92 屏宽、列表超过 400dp 内部滚动）、底部 42dp `bg_button_ghost` 全宽「取消」按钮；行点击即关闭弹窗并开始下载。
- **保存位置**：先核对「导出资产包」已指定的保存位置为 `ExportTarget` → Android 10+ MediaStore `Download/YUv2资产包/`（低版本公共下载目录 `Downloads/YUv2资产包/`）。下载改为直接复用 `ExportTarget.create/open/commit/delete` 保存到同一文件夹，**移除系统「另存为」（`ACTION_CREATE_DOCUMENT` / `REQUEST_DOWNLOAD_SAVE`）选择流程**，不另设目录、不改动 `ExportTarget.FOLDER` 与导出流程；同名文件由 MediaStore 自动改名为 `名称 (1).assets`（不覆盖），保存位置文案显示实际落盘文件名（回读 MediaProvider 的 `DISPLAY_NAME`）。
- 涉及文件：`DeviceActivity.java`（弹窗与下载入口）、`activity` 资源新增 `dialog_bundle_download_picker.xml`、`strings_text.xml`（新增 `download_picker_subtitle`，删除不再使用的 `download_pick_none`，`app_version = v3.0.3`）、`BundleDownloadManager.java`（改用 `ExportTarget`，新增 `start(..., fileName)` 重载参数，去除 URI 保存流程）、`ExportTarget.java`（仅新增包内 `uri()` 访问器用于回读文件名，导出逻辑未改）、`app/build.gradle`（3.0.3 / 303）、`README.md`/`DELIVERY.md`。下载客户端、校验、取消 / 失败清理与错误文案不变。
- 真机验证（NX629J，3.0.3/303）：新弹窗渲染为卡片风格（标题 / 仓库副标题 / 8 个资产包行 / 取消按钮 / 第 8 行起可滚动）；点 `my_asset_test.assets` 立即下载（无需另存为）→ 成功卡片显示「保存位置：/storage/emulated/0/Download/YUv2资产包/my_asset_test.assets」，文件 1,024 字节，sha256 `047ed1ef…8fed` 与仓库一致；再次下载同名文件 → 自动保存为 `my_asset_test (1).assets`（原文件保留，成功卡片显示 `(1)` 文件名）；配置指向不存在仓库 → 仍弹「读取仓库资产包失败：仓库不存在或当前令牌无权访问」。JVM 回归 109 项全 PASS（未改规则类）。

## 3.2 从仓库下载资产包到本地（3.0.2 / 302）

检查结论：此前项目只有「导入资产包」（选本机文件上传到 YU 设备）与「上传本机资产包」（上传到魔搭仓库），**没有**从仓库下载资产包到本地的功能，本次新增。未改动模型仓库（`StoreActivity` / `ModelScopeStore`）与上传链路（`BundleUploadManager` / `BundleUploadConfig` / `BundleUploadConfigActivity` 逻辑）。

**新增文件**
- `BundleDownloadRules`：纯规则（可 JVM 测）——`.assets` 资产包识别（排除目录）、basename / 建议保存文件名（替换非法字符）、下载直链构造（逐段 URL 编码）、重定向 `Location` 解析（绝对 / 协议相对 / 站内绝对 / 相对）、鉴权主机判断（`modelscope.cn` / `modelscope.com` 及其子域才带令牌，仿冒后缀不算）、HTTPS 限制、保存位置 URI → 可读路径（`primary:Download/…` → `/storage/emulated/0/Download/…`，`raw:`、SD 卡卷、未知回退文件名）。
- `BundleDownloadClient`：下载客户端——`GET /models/{repo}/resolve/master/{path}`，Bearer + `m_session_id` Cookie 仅发给魔搭域名；手动跟随最多 5 次重定向并拒绝降级 http（CDN 跳转不携带令牌）；流式写入并实时计算 SHA-256，完成后校验大小与 SHA-256（`KIND_VERIFY`）；401/403/404/429/5xx/网络异常 / 取消与 `ModelScopeWriteClient` 同一套分类与文案。
- `BundleDownloadManager`：进程级下载会话单例（与 `BundleUploadManager` 同构）——后台线程下载、运行中拒绝重复发起、进度 / 消息快照、取消、监听回调；成功前关闭输出流并回读保存文件名；失败 / 取消自动删除已创建的目标文档（不留半成品）；异常文案对令牌脱敏。
- `verify/src/com/yu/remote/BundleDownloadRulesTest.java`：36 项断言全 PASS。

**修改文件**
- `ModelScopeWriteClient`：新增 `AssetFile` 与 `listAssetFiles(repoId, token)`（复用同一鉴权与错误分类，过滤 `.assets`、排除目录、按路径排序）。
- `DeviceActivity` + `activity_device.xml` + `strings_text.xml`：资产卡新增「从仓库下载资产包」按钮；新增下载进度 / 结果卡片（进度条 + 取消下载）；流程：未配置 → toast 并跳魔搭上传设置（不发请求）→ 读取仓库 `.assets` 列表（失败弹窗「读取仓库资产包失败：原因」并记日志，空则提示「仓库中没有可下载的资产包（.assets）」）→ 选择资产包弹窗（路径 · 大小）→ 系统「另存为」`ACTION_CREATE_DOCUMENT` 指定本地保存位置与文件名（取消返回不启动下载）→ 后台下载 → 进度「正在下载 x% · 已下 / 总量」→ 成功显示仓库 / 资产包 / 大小 / 保存位置；失败显示「下载失败：原因」；取消显示「已取消下载」；操作日志去重。
- `app/build.gradle` `versionName 3.0.2`（302）；`strings_text.xml` `app_version = v3.0.2`。

**真机验证（NX629J，3.0.2/302，临时私有仓库 `C995411602/yu_asset_upload_test_tmp`）**
- 入口：设备管理页资产卡出现「从仓库下载资产包」。
- 列表：点入口 → 「选择要下载的资产包」列出仓库 8 个 `.assets`（路径 + 大小）。
- 指定位置 + 成功：选 `renamed-033000.assets` → 系统另存为进入 `Download/YUv2资产包` → 保存 → 「下载成功 仓库：… 资产包：AIMK1…/renamed-033000.assets 大小：80.0 KB 保存位置：/storage/emulated/0/Download/YUv2资产包/renamed-033000.assets」；下载文件 81,920 字节，sha256 `69a6f8…b00b` 与仓库记录一致。
- 大文件：选 200 MB `资产包-20261223-040500.assets` → 进度 35% → 下载成功、大小 209,715,200 一致。
- 取消：下载 100 MB 时在 9% 点「取消下载」→ 显示「已取消下载」、日志「已取消下载资产包」、本地无残留文件，按钮恢复可用。
- 失败：配置指向不存在仓库 → 弹窗「读取仓库资产包失败：仓库不存在或当前令牌无权访问」并记日志。
- 未配置 / 取消另存为：临时移走配置文件后点入口 → 跳转魔搭上传设置页；另存为界面按返回 → 回到设备管理页，不启动下载、无残留状态。
- 未在真机覆盖：下载中途断网（与取消同路径的异常清理；下载速度太快未能在中途断网）、选定位置无写入权限（`RuntimeException` 分支）。

## 3.1 资产包上传到魔搭仓库（方案 A）（3.0.1 / 301）

设备管理页新增「上传本机资产包 → 魔搭（ModelScope）私有仓库」全链路，模型仓库模块（`StoreActivity` / `ModelScopeStore`）零改动。

**新增文件**
- `BundleUploadRules`：纯规则（可 JVM 测）——本地文件校验（`.assets` 后缀 / 非空 / ≤ `1 GiB + 2 MiB + 128 KiB`）、仓库 ID 解析（`owner/repo`，仅字母数字 `._-`）、目标文件名校验、设备码校验（拒绝空/首尾空白/`/`\`/`..`）、停机判断（`state.running` / `state.status` / `core.status`）、LFS 阈值（> 64 KiB 走 LFS，否则 inline base64）、提交信息 `add: <文件名> [<设备码>]`、目标路径 `<设备码>/<文件名>`、配置 JSON 编解码（`remember=false` 不写令牌）。
- `BundleUploadConfig`：配置存 `Download/YUv2资产包/yu_asset_upload_config.json`（明文、不加密）；「记住」关闭时令牌仅存进程内 `sessionToken`，不落盘。
- `ModelScopeWriteClient`：按 Q1 实测协议手写写链路——`GET /api/v1/users/info` 校验令牌；`GET /api/v1/models/{repo}` 取 `Data.Visibility`（1=私有）；`POST /api/v1/models` 建仓（`Visibility:1`、`Apache-2.0`）；`GET .../repo/files?Revision=master&Recursive=true` 列文件；LFS `objects/batch` → `PUT`（Bearer + `m_session_id` Cookie、`X-Request-ID`、流式、每 64 KiB 检查取消）→ `commit` lfs action；小文件 inline base64 commit；取消后若已提交则 `commit delete` 清理；错误分类 `TOKEN_INVALID / NO_PERMISSION / REPO_NOT_FOUND / PUBLIC_REPO / NAME_EXISTS / RATE_LIMIT / SERVER / NETWORK / CANCELLED / OTHER`，文案中的令牌替换为 `***`；手写 Base64（minSdk 21 无 `java.util.Base64`）。
- `BundleUploadManager`：进程级上传单例（后台线程、运行中拒绝重复发起、切后台/换页面继续、`snapshot()` 供 `onResume` 恢复进度与结果）；成功删除本地导出文件（依次尝试 `file://` 直删、`DocumentsContract.deleteDocument`、`ContentResolver.delete`、MediaStore Downloads 同目录同名条目、公共下载目录兜底；用户手工放入、非本应用导出的文件删不掉时提示手动清理）。
- `BundleUploadConfigActivity` + `activity_bundle_upload_config.xml`：仓库 ID（初始为空不预填）、访问令牌（密码输入框）、记住开关、保存、清除（二次确认）、「一键创建仓库（私有）」、安全提示与当前配置状态（`v3.0.1` 起首页展示版本号同步）。
- `verify/src/com/yu/remote/BundleUploadRulesTest.java`（41 项）、`ModelScopeWriteClientTest.java`（8 项），与既有 `StoreNamingTest`（14 项）、`StoreCleanupTest`（10 项）合计 73 项全 PASS。

**修改文件**
- `DeviceActivity` + `activity_device.xml`：资产卡新增「上传本机资产包」「魔搭上传设置」按钮；上传进度/结果卡片（进度条 + 取消上传）；流程：未配置→toast 并跳配置页（不发网络请求）→ 系统文件选择器 → 文件校验 → `client.state()` 停机检查（失败中止）→ 隐私弹窗（确认按钮强制 3 秒倒计时）→ 实时 `client.deviceCode()` 校验 → 仓库必须私有（`Visibility != 1` 拦截「仅支持上传到私有仓库，请先将仓库设为私有后再上传」）→ 同名检查弹窗（取消 / 重命名，不静默覆盖；重命名只改仓库目标文件名、不改本地文件）→ `BundleUploadManager.start` → 进度/成功摘要（仓库 / 目标路径 / 大小 / 本地删除状态）/取消/失败；`onResume` 恢复状态；结果日志去重。
- `AndroidManifest.xml` 注册 `BundleUploadConfigActivity`；`proguard-rules.pro` 加 `-keep`；`strings_text.xml` 新增约 40 条上传文案并把 `app_version` 改为 `v3.0.1`；`app/build.gradle` `versionName 3.0.1`。

**真机验证（NX629J，3.0.1/301，临时私有仓库 `C995411602/yu_asset_upload_test_tmp`）**
- 未配置点击上传 → 跳配置页、仓库与令牌输入框为空；保存后写入 `Download/YUv2资产包/yu_asset_upload_config.json`（含 `repo_id/access_token/remember`）。
- 正常上传：81.92 KB `.assets` → 仓库出现 `<设备码>/原文件名.assets`，下载后 sha256 与本地一致（`69a6f8…b00b`）；106 MB 与 200 MB 走 LFS 逐块进度；1 KB 走 inline；成功后本地导出文件自动删除（`DocumentsContract.deleteDocument` 或 MediaStore 删除），界面显示「已删除本地导出文件」。
- 切后台/换页继续：上传 200 MB 途中进入控制中心再返回，进度从 3% 继续到 100% 并成功。
- 取消：200 MB 上传至 82% 取消 → 界面「已取消上传」、本地文件保留、仓库无该文件残留。
- 断网：上传 3% 时关闭 Wi-Fi → 「上传失败：上传中断：网络异常，请检查网络后重试」，本地文件保留，恢复网络后可重试。
- 同名：再次上传已存在同名文件 → 弹「存在同名文件」→「重命名上传文件」改为 `renamed-033000.assets` → 上传成功（原文件保留，新文件新增）。
- 公开仓库：配置指向公开仓库 → 弹「仅支持上传到私有仓库，请先将仓库设为私有后再上传」；无效令牌 → 「访问令牌无效或已过期，请重新填写」；不存在的仓库 → 「仓库不存在，请检查仓库 ID 是否填写正确」。
- 用户自选其他文件（`Download/my_asset_test.assets`）上传成功 → 文案「本地原文件已保留」、本地文件未删。
- 未在真机覆盖：设备运行中拦截（单测覆盖 `isDeviceRunning`）、模型仓库回归（未改该模块代码）。

**已知限制**
- 魔搭 API 不支持用令牌删除仓库（`DELETE /api/v1/models/...` 返回 401「the current token no longer supports deletion operations…请到网站删除」）；测试用临时仓库 `C995411602/yu_asset_upload_test_tmp` 与其中测试文件需在魔搭网站手动删除。
- 用户手工放入导出目录之外的 `.assets` 文件，APP 无删除权限时保留并提示手动清理。

## 3.0 更名「模型仓库」、版本 3.0.0 与「最终版」APK 命名（3.0.0 / 300）

- 文案统一：应用内所有「模型商店」相关文案 / 标题 / 入口名称改为「模型仓库」——`title_model_store` =「模型仓库」（首页入口与页面标题共用）、`store_not_connected` =「未连接 YU 系统后台，无法打开模型仓库：%1$s」、`MainActivity` 连接校验失败弹窗标题「无法打开模型仓库」；`app/src/main` 下中文「商店」字样已全部替换为「仓库」（无残留）。
- 版本号：`app/build.gradle` `versionName = 3.0.0`，`versionCode` 由脚本自动推导为 `300`；首页顶栏品牌标题下新增版本展示 `appVersionText`（`app_version` 字符串 =「v3.0.0」）。
- 编译产物命名：`scripts/build_apk.sh` 签名后把 `build/YuRemote.apk` 重命名为 `build/YuRemote-最终版.apk`（先 ASCII 名签名再 mv，避免 bat 处理中文路径）；交付副本同步为 `YuRemote-v1-最终版.apk`、桌面 `YUv2 Hub-最终版.apk`（README/交付包相关引用同步更新）。
- 真机验证（NX629J，3.0.0/300）：首页显示 `YUv2 Hub` / `v3.0.0` 与入口「模型仓库 / 下载并导入模型」，无「模型商店」；进入页面标题「模型仓库」、目录层级浏览正常；无崩溃。aapt2 确认 APK `versionName=3.0.0` `versionCode=300`、资源 `title_model_store=模型仓库` `store_not_connected` 含「无法打开模型仓库」`app_version=v3.0.0`。

## 2.14 模型仓库改为目录层级浏览（2.1.14 / 224）

- 展示逻辑：由「平铺全部模型 + 分类筛选」改为按仓库真实目录树逐级浏览：`DirNode` 目录树（`buildTree` / `ensureDir`）按模型 `Path` 建树；`render()` 只渲染当前目录内容：先「文件夹」入口行（`buildFolderRow`：文件夹名 + 模型数 + ›），再「模型」卡片（`buildItemView`，沿用下载弹窗/进度/导入逻辑）；根层级不再展开全部模型。
- 导航：进入文件夹 → `currentDir=dir; render(); scrollTo(0,0)`；新增页内路径栏 `storePathBar`（「‹ 返回上一级」按钮 `storeUpButton` + 「当前：相对路径」`storePathText`，非根层级显示）；`goUp()` 返回上级；标题栏 `storeBack` 与系统返回键 `onBackPressed()` 在目录内先返回上一级、根层级才退出商店。
- 筛选：移除「分类」下拉框（目录导航承担分类浏览）；保留「格式」下拉框（全部 / ONNX / RKNN / HEF / ENGINE，未知格式仍只在「全部」兜底）；筛选作用于当前目录：文件按格式过滤，文件夹按「任意层级子目录内是否存在匹配模型」保留，模型数按当前筛选统计；摘要改为「`路径 · N 个文件夹 · M 个模型`」（根层级显示「根目录」）。
- 真机验证（NX629J，2.1.14/224）：根层级显示「根目录 · 50 个文件夹 · 0 个模型」+ 文件夹列表（Air6s 模型 7 个模型、Apex 英雄 103 个模型、三角洲行动 8 个模型…）；进「三角洲行动」→「三角洲行动 · 2 个文件夹 · 0 个模型」，路径栏「当前：三角洲行动」；进「单板大碗rk3588,rknn模型」→ 3 个 rknn 模型卡片；「‹ 返回上一级」→ 回三角洲行动；系统返回键 → 回根目录；根层级选格式 RKNN → 仅剩 3 个含 RKNN 的文件夹（3/3/2 个模型），逐级进入仍只显示匹配的 rknn 模型；无崩溃。

## 2.13 模型商店下载详情弹窗与遗留下载文件自动清理（2.1.13 / 223）

- 下载交互：点击列表「下载」后**立即弹出模型详情弹窗** `dialog_store_download.xml`（模型详情 / 文件名 / 分类·格式·大小 / 类别文件信息 / 下载进度条 / 进度文案 / 导入按钮 / 关闭按钮）；下载进度实时更新到同一弹窗；下载未完成时「导入」按钮灰色禁用（`bg_button_ghost` + `yu_text_hint`，不可点），下载完成后变**蓝色**可点击（`bg_store_import_ready` + `yu_stop_text`，新增主题属性 `yu_action_blue` 深/浅两套）；「导入」按钮位于该弹窗内，点击后走确认框 → 原导入流程，导入成功仍自动删除已下载模型文件（失败保留可重试）；下载中弹窗不可关闭，完成后出现「关闭」按钮；已下载条目再次点击行按钮会打开同一弹窗（导入按钮已为蓝色可点）。
- 遗留清理：新增 `ModelScopeStore.cleanupLocalFiles(cacheStoreDir)` 递归删除 `cache/store`（含按哈希子目录、`.part` 半成品、旧命名遗留文件）；`MainActivity.onCreate`（每次打开 APP）与 `StoreActivity.onCreate`（每次进入模型商店）都会调用；异常退出残留文件下次启动/进店自动清掉，已下载未导入文件在重进商店后需重新下载。
- 回归测试：新增 `verify/src/com/yu/remote/StoreCleanupTest.java`（10 项断言全 PASS：递归清理已下载 / .part / 标签 / 旧命名 / 空目录、幂等、空路径安全、清理后可重建同路径）；原 `StoreNamingTest` 14 项仍 PASS；`scripts/theme_check.py` 新属性深/浅覆盖 45/45（唯一残留为 GeckoConsole 原有硬编码色值）。
- 真机验证（NX629J，2.1.13/223）：商店 RKNN 筛选 → 点 `dawan1202.rknn`「下载」→ 立即弹出模型详情弹窗（截到下载中：进度「下载中 0% · 6.8 KB / 11.1 MB」、导入按钮灰色禁用、无关闭按钮）→ 完成后进度条满、「已下载，可点击「导入」」、导入按钮蓝色可点、出现「关闭」→ 点导入 → 确认 → 导入成功（设备新增 `id=dawan1202`、`display_name=dawan1202.rknn`、`game_profile=三角洲行动`），弹窗关闭、列表回到「下载」（本地文件已删）；随后再次下载后强杀 APP → 重启进入商店 → 该条目显示「下载」（遗留文件已清理）；无崩溃；测试导入的 `dawan1202` 已从设备删除（设备 13 个模型）。

## 2.12 修复模型商店导入模型名被拼接文件夹路径（2.1.12 / 222）

- 根因：`StoreActivity.localFileFor()` 以 `repoPath.replace('/', '_')` 作为本地缓存文件名（如 `三角洲行动_单板大碗rk3588,rknn模型_dawan1202.rknn`），`ApiClient.importModel()` 用 `modelFile.getName()` 作为 multipart `filename` 上传，设备端直接把该名用作模型显示名。
- 修复：新增 `ModelScopeStore.localFileName()`（只取路径最后一段 basename）与 `ModelScopeStore.localFileFor(cacheStoreDir, repoPath)`（`store/<path hash 8 位>/<basename>`，哈希子目录避免不同分类同名模型冲突，文件名保持原始模型文件名）；`StoreActivity.localFileFor()` 改为调用它。上传 multipart 的 `file` / `labels_file` 文件名随之变为纯文件名。已核对另一导入路径 `AssetBackup.displayName()` 本身只取 DISPLAY_NAME / lastPathSegment，无同类问题。
- 回归测试：新增 `verify/src/com/yu/remote/StoreNamingTest.java`（14 项断言全 PASS）：basename 提取、不含父目录/下划线拼接、本地文件 getName()==模型文件名、跨分类同名不冲突、labels 文件名、`.engine` 等。
- 真机验证（NX629J，2.1.12/222）：商店筛选格式 RKNN → 下载 `dawan1202.rknn`（11.1 MB，含 `dawan1202类别.txt`）→ 确认框显示「确认导入「dawan1202.rknn」到设备？」→ 导入成功，设备 `/api/state` 新增 `id=dawan1202`、`display_name=dawan1202.rknn`、`file_name=dawan1202.rknn`、`game_profile=三角洲行动`；导入成功后本地文件已删（列表恢复「下载」），无崩溃。测试模型 `dawan1202` 已从设备删除（设备保留用户此前导入的旧错名模型 `rk3588_rknn_______dawan1202`，未动）。

## 2.11 首页与商店文案调整（2.1.11 / 221）

- `strings_text.xml`：`subtitle_model_store` 由「魔搭 ModelScope · 下载并导入模型」改为「下载并导入模型」（首页模型商店入口下不再显示魔搭 ModelScope）；`store_loading` 由「正在读取 ModelScope 模型列表…」改为「正在拉取模型」。
- 验证：APK 资源确认两条字符串新值；真机首页模型商店入口仅显示「模型商店 / 下载并导入模型」，页面无「魔搭 / ModelScope」字样；无崩溃。

## 2.10 模型商店新增 .engine 分支与未知格式兜底（2.1.10 / 220）

- 格式筛选新增 `.engine` 分支（下拉选项 `ENGINE`，无论当前是否有 .engine 文件都展示）。
- `isModelFile()` 取代原 `.rknn/.onnx/.hef` 白名单：排除标签 txt / 说明 md / json/yaml / 图片 / 脚本 / 隐藏文件（`.gitattributes`）后，任何格式文件（含 `.engine` 与未知格式）都进入列表。
- `formatOf()`：`.rknn→RKNN`、`.onnx→ONNX`、`.hef→HEF`、`.engine→ENGINE`；未知格式返回 null，不归属任何格式分支。
- 筛选：`filterFormat == null`（「全部」）展示全部模型（未知格式在此兜底展示，不被隐藏）；选中某格式分支时只显示该分支模型，未知格式自然不匹配。其余分类筛选、默认「全部」、复位逻辑、Spinner 交互不变。
- 验证：真机（NX629J，2.1.10/220）商店显示 184 个模型 14 分类 → 格式下拉 = 全部/ONNX/RKNN/ENGINE；选 ENGINE → 筛选结果 0 / 184 +「没有符合筛选条件的模型」；复位「全部」→ 共 184 个可导入模型；无崩溃。另用 JDK 对 `isModelFile`/`formatOf`/筛选逻辑做 16 项断言全 PASS（.engine 判为模型、.tflite 未知格式保留、txt/md/.gitattributes 排除、ENGINE 分支只含 engine、全部含未知兜底、切回复位一致）。

## 2.9 模型商店筛选改为下拉选择框（2.1.9 / 219）

按用户要求把筛选控件由 chip 横排改为原生 `Spinner` 下拉框：

- 布局：`activity_store.xml` 的 `storeFilterBox` 内改为两行「分类」「格式」标签 + `storeCategorySpinner` / `storeFormatSpinner`（`spinnerMode="dropdown"`、`bg_input` 背景、可聚焦），新增 `item_store_spinner.xml` / `item_store_spinner_dropdown.xml` 保持主题色一致。
- 选项与规则不变：分类 = 「全部」+ 各分类（由 items 动态生成去重）；格式 = 「全部」+ 各格式（ONNX/RKNN/HEF 等）；默认选中「全部」（filter 为 null）；两维度组合筛选规则不变；选「全部」即清空该维度（重置）。
- StoreActivity：`buildFilters()` / `setupSpinner()` 填充适配器，`AdapterView.OnItemSelectedListener` 在选中项变化时更新 `filterCategory` / `filterFormat` 并 `render()`；筛选值失效时回到「全部」；选中项由 Spinner 自身同步显示。
- 兼容键盘：原生 Spinner 可 Tab 聚焦（storeBack → storeCategorySpinner → storeFormatSpinner），DPAD_CENTER 展开下拉、DPAD_UP/DOWN + DPAD_CENTER 选择。
- 真机验证（NX629J）：商店显示 19 个模型 6 个分类（仓库实时数据）；分类下拉选项 = 全部/Air6s 模型/Apex 英雄/GTA5 多人联机平台/七日世界/三角洲行动/失控进化；选「Apex 英雄」→ 列表 1 条、摘要「筛选结果 1 / 19 个模型」、下拉框显示「Apex 英雄」；格式下拉选项 = 全部/ONNX/RKNN，选 ONNX 组合筛选仍为 1 条；两项恢复「全部」→ 摘要回到「共 19 个可导入模型 · 6 个分类」；键盘 Tab 聚焦→DPAD 打开→选择 ONNX（16/19）→DPAD 复位到全部成功；无崩溃。

## 2.8 移除模型商店来源信息（2.1.8 / 218）

按用户要求删除模型商店页顶部「来源：魔搭 ModelScope · C995411602/yu_models_yolo_onnx」字幕（`activity_store.xml` 的 subtitle TextView 与 `strings_text.xml` 的 `store_subtitle` 字符串）。红色备注「模型来源于互联网是否能用需自测」、筛选、列表与转换动画均保留。真机验证：商店页不再显示来源行，备注与筛选正常，无崩溃。

## 2.7 模型商店界面与交互优化（2.1.7 / 217）

- 入口迁移：删除「切换模型」弹窗内的模型商店按钮（`pickerStoreButton`）及空模型分支的商店入口；首页新增「模型商店」入口（`modelStoreEntryButton`，位于设备管理入口上方），点击仍走 `openModelStore()`：先 `GET /api/state` 校验 YU 系统后台连接，失败提示且不进入。
- 红色备注：商店页标题下新增醒目红字备注「模型来源于互联网是否能用需自测」（`store_source_warning`，`yu_danger` 红色 + `bg_badge_fail` 背景）。
- 列表筛选：商店页新增筛选区（`storeFilterBox`），按现有属性动态生成「分类」（全部 + 各分类）与「格式」（全部 + ONNX/RKNN/HEF）两组筛选 chip，选中态使用 `bg_quick_slot_current` 高亮与现有风格一致；筛选即时重绘列表，摘要显示「筛选结果 x / N 个模型」，无结果显示「没有符合筛选条件的模型」。
- 转换动画：仅当导入 ONNX（需要设备 ONNX → RKNN 转换）时，上传到 100% 后弹出 `dialog_model_conversion`：旋转 ProgressBar、模型转换、正在转换模型、文件名、当前阶段、已用 mm:ss、横向条、提示；每秒轮询 `GET /api/models/conversion` 更新阶段/文件名/已用时间；转换完成（导入成功/失败）自动关闭弹窗并恢复列表状态；RKNN/HEF 不展示。
- 真机验证（NX629J）：首页可见模型商店入口、切换模型弹窗无模型商店按钮；商店页红色备注与筛选 chip 显示正常；点「Apex 英雄」筛选得 1/2 个模型、复位全部恢复 2 个；导入 Capoo ONNX 时转换动画正常弹出并计时（约 5 分 20 秒转换完成），完成后弹窗自动关闭、条目显示「导入成功，已删除已下载的模型文件」且按钮回到「下载」，设备模型 13→14（新增 `失控进化_Capoo-rust-v26s-640(1).rknn`，分组「失控进化」）；无崩溃。

## 2.6 模型商店（2.1.6 / 216）

按方案 4（魔搭 ModelScope）实现模型商店，数据源为公开仓库 `C995411602/yu_models_yolo_onnx`（分类目录：`Apex 英雄/`、`失控进化/`）。

- 入口：「切换模型」弹窗底部新增「模型商店」按钮；设备无可用模型时也弹出可进入模型商店的提示。
- 连接校验：`MainActivity.openModelStore()` 先 `GET /api/state` 校验 YU 系统后台，失败弹窗「无法打开模型商店 / 未连接 YU 系统后台：…」不进入；`StoreActivity` 自身 `onCreate` 也会先校验（失败只显示错误 + 重试，不展示商店内容）。
- 目录：新增 `ModelScopeStore`（`GET /api/v1/models/{repo}/repo/files?Revision=master&Recursive=true`，公开无登录态），按 `Path` 首段分类，筛 `.rknn/.onnx/.hef`，自动配对同目录 `<同名>类别.txt` 作为 `labels_file`。
- 下载：`ModelScopeStore.download` 流式写 `.part` → 校验 Size + SHA-256 → 改名；失败/取消清理 `.part`。严格串行：同一时间只允许一个下载，下载中所有按钮禁用并显示进度。
- 导入：`ApiClient.importModel()` 手写 multipart/form-data（`model_type`/`game_profile`/`file`/`labels_file`）POST `/api/models/import`；设备运行推理时先 `stop()` 等停止；ONNX 读超时 10 分钟。
- 导入成功自动删除已下载的模型文件（含配对类别文件），按钮回到「下载」；失败保留文件可重试并提示错误。
- 真机验证（NX629J）：从「切换模型 → 模型商店」进入，显示 2 个分类 2 个模型；两个 ONNX 均下载成功并通过 SHA-256 校验，按钮变「导入」；导入 `APEX_YOLOV8_S_256_FP32.onnx` 成功（设备 ONNX→RKNN 转换成功，模型列表 12→13，新增 `Apex 英雄_APEX_YOLOV8_S_256_FP32.rknn`，分组「Apex 英雄」），导入成功后本地下载文件已删除（重进商店该条目恢复为「下载」）；关闭 Wi-Fi 后点「模型商店」弹出「无法打开模型商店 / 未连接 YU 系统后台：无法连接后台，请检查地址与端口」，不进入商店；恢复 Wi-Fi 后首页正常。

## 2.5 有线网络改内联展示（2.1.5 / 215）

按用户要求调整 2.1.4 的实现：去掉独立详情页与入口，仅保留有线网络信息，直接集成到 Wi-Fi 配置页。

- 删除 `EthernetActivity.java`、`activity_ethernet.xml`、Manifest 注册、proguard keep 与入口监听。
- `activity_wifi.xml`：原「有线网络详情」入口按钮位置替换为内联卡片（小标签「有线网络」+ 状态徽标 + 大号 IP + 说明），样式沿用 APP 卡片主题。
- `WifiActivity.renderState()` 直接渲染 `ethernet_connected` / `ethernet_ip4`：已连接时绿色徽标 + IP +「有线网络已连接」；未连接时灰色徽标 + `--` +「Wi-Fi 与有线可同时使用」。
- 清理不再使用的字符串（当前 Wi-Fi、设备地址、互联网映射、详情页标题等 16 条），保留 6 条有线相关文案。

真机验证：Wi-Fi 配置页直接显示「有线网络 / 已连接 / 192.168.3.240 / 有线网络已连接」，无独立入口；dex 中已无 EthernetActivity；无崩溃。

## 2.4 有线网络详情页（2.1.4 / 214）

在 Wi-Fi 配置模块新增「有线网络详情」入口（`activity_wifi.xml` 扫描按钮上方），点击进入 `EthernetActivity`，布局与字段对齐网页端「网络连接」卡片：

- 标题「网络连接」，副标题「查看连接状态，管理盒子记住的 Wi-Fi。」
- 当前 Wi-Fi：`connected.ssid`；说明「连接正常 · 重启后自动连接已保存网络」（未连接显示「尚未连接」/ 有线在线时「以太网已连接」）
- 设备地址：`connected.ip4`，空则回退 `ethernet_ip4`；说明按 `internet` 映射（full→互联网可用、limited→已连接 · 暂无互联网、portal→网络需要登录认证、none→互联网未连接）
- 有线网络：`ethernet_connected` 决定「已连接/未连接」徽标（绿色/灰色）与主值 `ethernet_ip4`；无 IP 时提示「Wi-Fi 与有线可同时使用」
- 刷新按钮重新拉取 `GET /api/network/wifi`；返回键与左上角返回都回到 `WifiActivity`

数据源复用 `ApiClient.wifiState()`，未新增接口。Manifest 注册 `EthernetActivity`（parentActivityName=WifiActivity），根 `proguard-rules.pro` 补 `-keep class com.yu.remote.EthernetActivity { *; }`（否则 R8 混淆类名，启动报 ActivityNotFound）。

真机验证：Wi-Fi 页显示「有线网络详情」；进入后 7 个字段全部正确（Redmi_0E7B中继 / 192.168.3.144 / 互联网可用 / 已连接 / 192.168.3.240）；返回键回到 WifiActivity；无崩溃。

## 2.3 黑名单展示对齐网页端（2.1.3 / 213）

按用户提供的网页端截图，完善 APP 局域网黑名单展示：

- 把原来挤在一个 TextView 里的纯文本拆成结构化卡片：小标签「当前拉黑 IP」+ 大号粗体 IP（20sp）+ 灰色说明 message，与网页端截图一致。
- 无数据状态：IP 显示 `--`，说明显示「未设置局域网黑名单」，状态徽标「未启用」。
- 有数据时直接沿用设备端 message（如「系统缺少 iptables，已保存黑名单；Web 前端会拦截该 IP」），不再额外拼重复提示。
- 状态变化后刷新：拉黑 / 清除成功后除渲染返回数据外，主动调用 `refresh()` 重新读取，确保列表与设备端一致。
- 注意：入口折叠在首页「连接配置」模块内（点击连接状态条展开 → Wi-Fi 配置 → 局域网黑名单），2.0.0 重构后不在首页直接显示。

真机验证：有数据（192.168.176.50）→ 状态「已启用」+ 大号 IP + 单行 message；清除后 → `--` /「未设置局域网黑名单」/「未启用」，设备端空列表一致；拉黑后 → 自动刷新为「已启用」+ 新 IP，设备端一致。

## 2.2 修复控制中心下拉列表无法选择（2.1.2 / 212）

**问题**：通过 APP 进入控制中心后，网页里的 `<select>` 下拉列表（热键页主/副按键、辅助功能开火配置等）点不开或选不了。

**根因**：GeckoView 对网页 `<select>` 弹选项时调用 `PromptDelegate.onChoicePrompt()`，而 `GeckoConsole.java` 只实现了 alert / button / text 三种对话框，没有实现 onChoicePrompt——GeckoView 默认实现直接取消选择，表现为列表无法交互。

**修复**：`GeckoConsole` 实现 `onChoicePrompt()`，用原生 `AlertDialog` 承载选项：
- 单选（`ChoicePrompt.Type.SINGLE=2`）用 `setSingleChoiceItems` + `prompt.confirm(choice)`；
- 多选（`MULTIPLE=3`）用 `setMultiChoiceItems` + `prompt.confirm(Choice[])`；
- 菜单（`MENU=1`）按单选处理；跳过 disabled 项；Activity 结束时 dismiss 兜底。
- 关键坑：常量值是 MENU=1 / SINGLE=2 / MULTIPLE=3（官方文档确认），最初误把 2 当多选导致显示 checkbox，已修正。

**验证**：NX629J（Android 11，系统 WebView 83 → 走 GeckoView 分支），控制中心热键页点「主按键」→ 弹出原生单选列表（6 项，当前项 radio 选中）→ 点「中键」→ 对话框关闭，页面 select 由「左键」变为「中键」，值成功写回网页。

## 2.1 小版本修正（2.1.1 / 211）

- 删除 `AndroidManifest.xml` 中 `LicenseActivity` 的重复声明（原有两段完全相同的 activity 标签，保留其一）。属性一致，实际行为无差异，属冗余清理。
- 版本：2.1.0 → 2.1.1。注意 `ffc5637`（GeckoView 集成）实际未提交 `app/build.gradle` 的版本号改动，2.1.0/210 只存在于未提交工作区；本次提交才把 2.1.1/211 真正入库并推送。

## 2.0 P0-P1 原生化大版本（2.0.0 / 200）

用户明确通知提升主版本。本版合入工作区已有的 P0-P1 原生化实现（约 5000 行新增代码），并同步把 versionName 设为 2.0.0：

- `ActivationGate` + `LicenseActivity`：授权激活向导，常规 UI 无入口，仅当设备 `license.valid == false`（网页端弹授权门）时同步拉起；防重复、防连环弹，保留上次输入一键回填。
- `DeviceActivity`：设备管理页，从首页下沉网页控制中心、资产包导入导出、运行详情（性能/授权/最后错误）、操作日志；重启/关机保留首页顶栏原位。
- `MjpegView`：低帧预览，后台线程读 `/api/preview.mjpg`，按 JPEG SOI/EOI 切帧，断流自动重连（3 秒退避）。
- `PowerGuard`：电源动作跨页标记，重启期间首页抑制自动适配与失败态渲染，避免盲扫 254 台主机。
- 首页 `MainActivity` 大幅重构（约 3500 行变更），配套脚本 `patch_main.py` / `patch_preview.py` 与 mock 授权服务 `mock_license_server.py`。

## 1.31 黑名单入口迁移至 Wi-Fi 页（1.9.1 / 191）

按用户要求，仅调整入口位置与页面布局，不改点击行为、跳转、黑名单管理逻辑及既有功能。

- 主页：删除 `lanBlockEntryButton` 视图与点击监听。
- Wi-Fi 页：`activity_wifi.xml` 在「扫描」按钮下方加入同名按钮；`WifiActivity` 用 `startActivity(new Intent(this, LanBlockActivity.class))` 跳转，与迁移前完全一致（不取返回结果，不影响 Wi-Fi 页 `REQUEST_WIFI` 流程）。
- `LanBlockActivity` 及其 `parentActivityName=".MainActivity"` 未改，返回键行为保持原样。

**版本号规则（用户明确要求）**：以后小版本更新递增 0.0.1（1.9.1 → 1.9.2）；大版本更新必须先得到用户明确通知，不自行提升主版本。

## 2. 目录结构

```
YuRemote/
├─ app/src/main/
│  ├─ java/com/yu/remote/
│  │  ├─ MainActivity.java      # 主界面：轮询、启停、切换模型、重启/关机、自动适配、网络回调
│  │  ├─ ScanActivity.java      # 网段扫描页（端口/超时/过滤/一键接入）
│  │  ├─ ApiClient.java         # HTTP 封装：GET/POST/JSON POST、主机名→IPv4、mDNS 兜底、同源头
│  │  ├─ MdnsResolver.java      # 手写 mDNS（RFC 6762）A 记录查询 + 60s 缓存
│  │  └─ NetworkScanner.java    # 多网卡识别 / CIDR 展开 / TCP 探测 / YU 设备指纹
│  ├─ res/
│  │  ├─ layout/                # activity_main, activity_scan, item_scan_host,
│  │  │                         # dialog_model_picker, dialog_confirm, dialog_simulate
│  │  ├─ drawable/              # 18 个手写 shape/vector，全矢量无位图
│  │  └─ values/                # colors.xml, strings.xml, themes.xml
│  └─ AndroidManifest.xml
├─ scripts/
│  ├─ build_apk.sh              # aapt2 → javac → d8 → zipalign → apksigner
│  └─ applied-patches/          # 历史一次性改动脚本（存档，勿重跑）
├─ verify/                      # JVM 验证：shim + GuardTest，桌面跑 ApiClient
├─ docs/                        # 三份实现文档 + 真机截图
├─ YuRemote-v1.apk              # 成品
├─ README.md / DELIVERY.md
├─ debug.keystore               # 签名证书（口令 android）
└─ settings.gradle / build.gradle / app/build.gradle / gradle.properties
```

---

## 3. 运行环境与依赖

### 3.1 手机端（运行 APK）

| 项 | 要求 |
|---|---|
| 系统 | Android 5.0（API 21）及以上 |
| 网络 | 与 YU 设备处于**同一局域网**（同一 Wi-Fi / 同网段） |
| 权限 | 仅 `INTERNET`、`ACCESS_NETWORK_STATE`、`CHANGE_WIFI_MULTICAST_STATE`（mDNS 组播锁需要） |
| 第三方库 | **零依赖**，只用平台 SDK + `HttpURLConnection` + `org.json` |

无账号、无云端、无埋点，全部请求直连局域网设备。

### 3.2 目标设备端

| 项 | 要求/实测 |
|---|---|
| 设备 | YU v2 推理控制台 |
| 端口 | HTTP 8080（可改，扫描页支持自定义端口） |
| 必需接口 | `/api/state`、`/api/control/start|stop`、`/api/models/select`、`/api/system/reboot|poweroff` |
| 主机名 | 默认用 `aiassistance-v2.local`（也可直接填 IP） |
| 同源校验 | 设备端校验 `Origin`/`Referer` 与 `Host` 一致，否则 403 |

### 3.3 构建环境（二选一）

**方式 A：命令行（已验证）**

| 依赖 | 版本/位置 |
|---|---|
| 操作系统 | Windows 10/11 + Git Bash（脚本用 `cygpath` 转路径，Linux/macOS 不适用） |
| JDK | 17（`../toolchain/jdk/jdk-17.0.21.1+2`） |
| Android SDK | platforms/android-34 + build-tools 34.0.0（`../toolchain/android-sdk`） |
| Python | 3.x（仅打包步骤追加 dex 用） |
| Gradle | 不需要 |

**方式 B：Android Studio**

AGP 8.5.2 / Gradle 8.5.2 / compileSdk 34 / minSdk 21 / targetSdk 34，`android.useAndroidX=false`（纯平台组件）。

---

## 4. 构建与安装

```bash
# 命令行出包（会清空 build/）
cd YuRemote
bash scripts/build_apk.sh
# 产物：build/YuRemote.apk

# 安装
adb install -r YuRemote-v1.apk
```

国产 ROM（努比亚/红魔、MIUI 等）若报 `INSTALL_FAILED_USER_RESTRICTED` / `INSTALL_CANCELED_BY_USER`：

1. 先亮屏解锁（熄屏状态必失败）；
2. 开发者选项里打开「USB 安装」；
3. 临时关闭安装校验后重试：

```bash
adb shell settings put global verifier_verify_adb_installs 0
adb shell settings put global package_verifier_enable 0
adb install -r YuRemote-v1.apk
adb shell settings put global verifier_verify_adb_installs 1
adb shell settings put global package_verifier_enable 1
```

---

## 5. 功能清单

| # | 功能 | 入口 | 接口 | 状态 |
|---|---|---|---|---|
| 1 | 启动 / 停止（单按钮切换，绿↔红） | 主界面中部大按钮 | `POST /api/control/start`、`/stop` | 已验证 |
| 2 | 真实重启设备 | 标题右侧「重启」 | `POST /api/system/reboot` | 已验证（掉线 20–25s，自动重连） |
| 3 | 真实关机 | 标题右侧「关机」 | `POST /api/system/poweroff` | 已验证（设备断电，需手动上电） |
| 4 | 切换模型（按游戏分组，仅显示模型名） | 状态卡「切换模型」 | `POST /api/models/select` | 已验证（切换后启动实测出帧） |
| 5 | 状态轮询（1.5 s） | 自动 | `GET /api/state` | 已验证 |
| 6 | 运行指标展示（帧率/延迟/授权/错误） | 状态卡 | 同上 | 已验证 |
| 7 | 后台地址配置 | 顶部地址栏 + 保存 | — | 已验证 |
| 8 | 地址自动适配与回退 | 失败 3 次 / 切网 / 地址清空 | — | 已验证四类场景 |
| 9 | 多网卡识别（Wi-Fi/USB 共享/有线/热点） | 自动 | — | 已验证枚举逻辑 |
| 10 | 网段扫描 + 设备指纹 + 一键接入 | 「扫描设备」 | `GET /api/state`（指纹） | 已验证 |
| 11 | mDNS 主机名解析（`.local`） | 自动 | — | 已验证 |
| 12 | 仅 IPv4（拒 IPv6、防 MalformedURL） | 自动 | — | 已验证 |
| 13 | 操作日志（时间戳 + HTTP 状态码） | 底部 | — | 已验证 |
| 14 | 请求期间置灰防连点 / 电源动作互斥 | 自动 | — | 已验证 |
| 15 | 网页控制中心（WebView 承载设备控制台） | 主界面「控制中心」入口 | 控制台自身接口 | 已实现；本机受内核限制（见限制 13） |
| 16 | 自适应图标（前景矢量 + 背景层 + 旧版位图） | 桌面启动器 | — | 已实现（矢量 + 5 档 PNG） |
| 17 | 浏览器选择与回退 | 控制中心顶栏「浏览器」 | 系统 PackageManager | 已验证（列表/记忆/回退） |

---

## 6. 接口清单（App 实际调用）

| 方法 | 路径 | 请求体 | 用途 |
|---|---|---|---|
| GET | `/api/state` | — | 状态 + 模型清单 + 配置（1.5 s 轮询） |
| POST | `/api/control/start` | 空 | 启动推理 |
| POST | `/api/control/stop` | 空 | 停止推理 |
| POST | `/api/models/select` | `{"model_id":"..."}` | 切换模型 |
| POST | `/api/system/reboot` | 空 | 重启设备 |
| POST | `/api/system/poweroff` | 空 | 关机 |

统一约定：响应 `{"ok":true,"data":{...}}` 或 `{"ok":false,"error":"..."}`；`Origin`/`Referer` 必须与被连接的 Host 一致（否则 403）。

---

## 7. 可配置项

| 位置 | 键/文件 | 默认值 | 说明 |
|---|---|---|---|
| SharedPreferences `yu_remote` | `base_url` | `http://aiassistance-v2.local:8080` | 后台地址 |
| 同上 | `last_good_base` | 空 | 上次可用地址，自动适配回退用 |
| 同上 | `scan_port` | 8080 | 扫描端口 |
| 同上 | `scan_timeout` | 300 ms | 单机探测超时 |
| `res/values/colors.xml` | `accent`/`bg`/`surface`/`danger` 等 | 见文件 | 全局配色 |
| `ApiClient.java` | `CONNECT_TIMEOUT_MS` / `READ_TIMEOUT_MS` | 4000 / 8000 | 超时 |
| `MainActivity.java` | 轮询间隔 | 1500 ms | `fetchState` 调度 |
| `NetworkScanner.java` | `MAX_HOSTS` / 并发数 | 254 / 48～64 | 扫描规模 |

---

## 8. 已知限制

1. **关机后无法远程开机**。`poweroff` 是真实断电，只能手动按电源键恢复；重启可以自动重连（最长等 120 秒）。
2. **`.local` 依赖路由器**。若路由器不广播 mDNS 名字，`aiassistance-v2.local` 解析失败——此时用 IP，或点「扫描设备」自动发现。
3. **设备端强同源校验**。App 连接的是解析后的 IP 时，`Origin`/`Referer` 也必须写该 IP；写成主机名会被拒（403「请从设备控制台页面执行此操作」）。已按此实现，二次开发时不要改动这三个头的配合关系。
4. **仅支持 IPv4**。`java.net.preferIPv4Stack=true` + 解析结果强制 `Inet4Address`，IPv6-only 网络不可用（产品定位就是局域网 IPv4）。
5. **无鉴权**。设备接口本身不带认证，App 也未加；任何能访问该端口的人都能控制设备，务必只在可信局域网使用。
6. **明文 HTTP**。Manifest 开启 `usesCleartextTraffic`，用于局域网 IP 直连；不要在公网暴露该端口。
7. **扫描按真实掩码**。/23、/22、/16 等按网卡真实前缀全扫；仅 /15 及更小掩码截到 /16（`MAX_HOSTS` 65534）。大网段自动提高并发到 256 线程，自动适配在主机数 >2048 时把单机超时降到 200ms。跨网段（手机路由不可达的网段）仍需手动填地址。
8. **多设备时靠启发式选择**。同网段有多台 YU 设备时，优先「上次可用主机 → 当前配置主机 → 扫描结果第一台」，不是绝对准确。
9. **构建脚本绑定 Windows**。`build_apk.sh` 用 `cygpath`，Linux/macOS 需走 Gradle。
10. **versionName 固定 v1**。按产品要求不改；版本迭代靠 `versionCode`（当前 7，每次出包 +1）区分，否则无法覆盖安装。
11. **重启期间的自动适配被抑制**。避免对着已关机设备狂扫；若设备重启后换了 IP，需等轮询恢复或手动点「自动适配地址」。
12. **界面为固定竖屏尺寸适配**。实测机型 1080×2340；极端小屏/平板未做专门适配。
13. **网页控制中心依赖系统 WebView 内核 ≥ Chromium 90**。控制台 v2.410 使用 ES2021 语法（`??=` 等），实测机 WebView 为 83.0.4103.120，`app.js` 直接解析失败，页面无法操作。App 已检测内核并给出提示 + 「用系统浏览器打开」兜底；要真正在 App 内使用，需先升级 Android System WebView（本机无 Play 商店，需系统更新或侧载）。
14. **图标内容不是居中裁切的**：提供的成品图中 YU 偏左、v2 靠右，直接塞进自适应画布会被圆形遮罩切掉 v2；已按内容包围盒重新居中缩放（内容宽占画布 56%）。
15. **外部浏览器只认系统 DNS**：`.local` 地址在交给外部浏览器前会先用 mDNS 换成 IP，mDNS 失败时退回主界面记录的 `last_good_base`；两者都拿不到时仍会传主机名，浏览器可能打不开。
16. **浏览器列表依赖包可见性声明**：Manifest 的 `<queries>` 只声明了 http/https，其他协议的应用不会出现在选择器里。
17. **网页控制中心的登录态**：控制台没有账号体系，状态由设备端维护；App 侧仅持久化 Cookie 与 DOM Storage，不做凭据注入。

---

---

## 10. 二次开发索引

| 想改什么 | 改哪里 |
|---|---|
| 接口路径 / 加请求头 / 加鉴权 | `ApiClient.java`（所有请求走 `request()`，单点） |
| 轮询频率、状态渲染 | `MainActivity.fetchState()` / `applyRuntime()` / `renderToggle()` |
| 电源动作流程 | `MainActivity.confirmPowerAction()` / `runPowerAction()` / `waitDeviceBack()` |
| 模型弹窗分组规则 | `MainActivity.normalizeGame()` / `gameRank()` |
| 扫描行为 | `NetworkScanner.MAX_HOSTS`、`scan()` 并发、`fingerprint()` |
| 配色与圆角 | `res/values/colors.xml` + `res/drawable/bg_*.xml` |
| 默认后台地址 | `MainActivity.DEFAULT_BASE` |

---

## 11. 正式发布签名（2026-12-23 起）

- 发布包改用仓库外密钥库签名，**不再使用 `debug.keystore`**（已从 git 跟踪移除，历史提交里仍可查到，已废弃）。
- 密钥库：`../keys/yuremote-release.p12`（PKCS12，别名 `yuremote`，RSA 4096，有效期 10000 天）
- 签名配置：`../keys/yuremote-release.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`，可选 `storeType`）；可用环境变量 `YUREMOTE_SIGN_PROP` 指向其他路径。两者都在仓库之外、`chmod 600`。
- 证书：`CN=YuRemote, OU=Release, O=YuRemote, L=Local, C=CN`
- 证书 SHA-256：`ceb2bd34fdff5812b03778b4cfa3e6b07d6f221fc1232e6954c085b767255745`
- 构建行为：`scripts/build_apk.sh` 找不到签名配置或密钥库时直接 `exit 1`，并校验产物证书不含 `CN=Android Debug`，杜绝回退 debug 签名。
- **升级影响**：3.0.6 及之前的包由公开的 debug 密钥签名，Android 不允许换签名覆盖安装 → 存量用户升级到新证书版本必须先卸载重装一次。
- **务必离线备份 `../keys/yuremote-release.p12` 与 `.properties`**：密钥丢失后所有已安装用户都无法原地升级。
- 验证（2026-12-23）：`bash scripts/build_apk.sh` 全流程通过，`apksigner verify --print-certs` 输出 `Signer #1 certificate DN: CN=YuRemote, OU=Release, O=YuRemote, L=Local, C=CN`；缺配置负例 `exit 1`。


---

## 12. v3.0.7 / 307：不可变发布（immutable releases）与版本清单

- 仓库已开启 **immutable releases**（`GET /repos/CuiOJBK/YuRemote/immutable-releases` → `enabled: true`）。开启后发布的 release 永久锁定：tag 不可移动/删除、附件不可改删、`immutable=true`、标签名永久占用。v3.0.6 及更早是在开启前发布的，仍是可变旧发布。
- 发布流程改为 **draft → 上传 APK → 校验资产 digest → publish**，脚本 `scripts/release.sh`：
  - `bash scripts/release.sh --write-update`：只按 `app/build.gradle` 版本与构建产物重算 `update.json`；
  - `bash scripts/release.sh`：生成 `update.json` → 建 draft（`target_commitish: main`）→ 上传 `YuRemote-vX.Y.Z.apk` → 校验返回的 `state=uploaded / size / digest=sha256:…` 与本地一致 → `PATCH draft:false` 发布 → 回读 `immutable==true`、资产 digest/size/URL → 直链 Range 探测；同名 tag/release 已存在时拒绝覆盖；发布前任何一步失败自动删除 draft。
- `update.json`（仓库根）：`schema=1`、`versionCode`、`versionName`、`tag`、`minSupportedVersionCode`、`mandatory`、`publishedAt`、`changelog[]`、`apk{name,size,sha256,urls[]}`。内容随依赖版本/产物不变时不重写（保留 `publishedAt`）。
- 本次发布（2026-12-23）：tag `v3.0.7` → commit `11ca1ad`；APK 95,705,645 B；sha256 `f51981ce6cf07cfaacd1d225037c1e1f22984bad3d75188cd216a9af2fd00a13`（GitHub 资产 digest 一致）；直链 `https://github.com/CuiOJBK/YuRemote/releases/download/v3.0.7/YuRemote-v3.0.7.apk`（Range 探测 HTTP 206）。
- 该包为首次正式证书（`CN=YuRemote`）签名；3.0.6 及之前旧证书签名包无法覆盖安装，需先卸载。
- 踩坑记录：Git Bash 下 `/tmp` 路径传给 Windows 原生 python 不可见，脚本临时 JSON 统一放 `build/release-tmp/`；上传中脚本失败会在 GitHub 留下 draft（不带资产），重跑前需 `DELETE /repos/{repo}/releases/{id}` 清掉。


---

## 13. APP 端接入 update.json（第一步：拉清单，2026-12-23）

- 新增 `UpdateRules.java`（纯规则，无 Android 依赖）：清单地址 `manifestUrls(ts)` = `https://raw.githubusercontent.com/CuiOJBK/YuRemote/main/update.json?ts=<ms>` 主源 → `https://cdn.jsdelivr.net/gh/CuiOJBK/YuRemote@main/update.json` 镜像；主机白名单仅 `raw.githubusercontent.com` / `cdn.jsdelivr.net`（只认 HTTPS）；`parse()` 校验 schema=1、versionCode>0、versionName 非空、apk.size>0、apk.sha256 为 64 位小写 hex、urls 非空且为 HTTPS + APK 主机白名单（github.com / objects.githubusercontent.com / release-assets.githubusercontent.com / jsDelivr / modelscope.cn / cdn-lfs-cn-1.modelscope.cn）；`isUpdateAvailable` 只比整数 versionCode（不回退），`isBelowMinSupported` 判强制更新，`formatSize`/`hostOf` 供界面文案。
- 新增 `UpdateChecker.java`：`fetch()` 后台线程（"yu-update-check"）依次试各源，连接 6s / 读 12s 超时，`Cache-Control: no-cache`，响应上限 256 KiB，非 200 或字段非法换下一源，全部失败把所有源错误原因拼给界面；成功回调 post 主线程；`currentVersionCode/currentVersionName` 走 PackageManager（API 28+ 用 longVersionCode）。
- 入口 `MainActivity`：顶栏 `appVersionText` 改为按安装版本动态显示「v3.0.7 · 点按检查更新」，点按 `checkForUpdates()`（防连点）→ 弹窗展示：有新版本时显示 当前/最新 versionCode、更新内容列表、安装包名与大小、发布时间、数据源，并注明「下载与安装功能将在后续版本接入」；否则显示「已是最新版本」；失败弹「检查更新失败」+ 各源原因。
- 文案：`strings_text.xml` `app_version` 由 v3.0.6 更新为 v3.0.7。
- 回归测试：`verify/src/com/yu/remote/UpdateRulesTest.java`，56 项断言全 PASS（地址/白名单/合法与 14 种非法清单/版本比较/强制更新/格式化/主机提取），含一次真实联网回读（raw 源带 ts，解析出版本 307 / sha256 / 下载地址通过白名单）。
- 构建验证：`scripts/build_apk.sh` 全流程通过，产物仍是 3.0.7（307），正式证书签名；dex 中存在「点按检查更新」「发现新版本 v」「update.json」等字符串，R8 未裁掉更新代码。发布新版本前需先把 build.gradle 升到 3.0.8（308）再走 `scripts/release.sh`。


---

## 14. APP 端自动更新：下载 + 校验 + 安装链路（2026-12-23）

- 新增 `UpdateDownloader.java`（纯 Java，无 Android 依赖，可 JVM 测）：`download(destDir, manifest, progressListener, cancelFlag[, urlGate])`
  - 目标目录 `filesDir/update/`，文件名经 `UpdateRules.safeApkFileName()` 消毒；残留 `*.apk.part` + `Range: bytes=<n>-` 续传（206 校验 `Content-Range` 起点；服务端返回 200 忽略 Range 时从头重下；416 丢弃分片）；`Accept-Encoding: identity`；不自动跟随重定向，逐跳校验主机白名单（301/302/303/307/308，最多 5 跳）；连接 8s / 读 20s；
  - 边下边写盘，完成后校验 size + SHA-256，通过才改名为正式文件；哈希不符删除 `.part` 并换下一源；网络中断/取消保留 `.part`；已存在且 size+SHA-256 都对的成品直接复用；
  - 生产入口用 `STRICT_GATE`（只允许 `UpdateRules.APK_HOSTS` 的 HTTPS），失败汇总各源原因。
- `UpdateRules` 新增纯规则：`rangeHeader`、`contentRangeStart`、`resolveUrl`、`digestEquals`、`safeApkFileName`。
- 新增 `UpdateInstaller.java`：`verifyApkFile()` 安装前复核（包名 == `com.yu.remote`、APK `versionCode == 清单 versionCode` 且高于当前、APK 签名证书 SHA-256 == 当前应用证书；API 28+ 用 `GET_SIGNING_CERTIFICATES`/`signingInfo`，以下用 `GET_SIGNATURES`）；`canInstall()`/`installPermissionIntent()` 处理 Android 8.0+「安装未知应用」；`install()` 用 `PackageInstaller` 会话（`MODE_FULL_INSTALL`，`openWrite("base.apk")` → `fsync` → `commit(PendingIntent)`，失败 `abandon`）。
- 新增 `UpdateInstallReceiver`（Manifest 注册、`exported=false`、`proguard` keep）：`STATUS_PENDING_USER_ACTION` 拉起系统安装确认界面；`STATUS_SUCCESS` / 各 `STATUS_FAILURE_*` 交 `UpdateManager`。
- 新增 `UpdateManager.java` 状态机：`IDLE→DOWNLOADING→VERIFYING→[NEED_PERMISSION]→INSTALLING→WAITING_USER→SUCCESS/FAILED/CANCELLED`；后台线程 `yu-update-dl` / `yu-update-install`；进度按 0~1000 单调上报；下载阶段可取消（保留 .part）；授权后 `resumeAfterPermission()` 继续；`retry()` 已校验包直接重装、否则续传下载；安装失败原因映射（BLOCKED/ABORTED/INVALID/CONFLICT/STORAGE/INCOMPATIBLE/TIMEOUT）；成功后删除已用安装包。
- `AndroidManifest.xml`：新增 `REQUEST_INSTALL_PACKAGES` 权限与 `.UpdateInstallReceiver`；`proguard-rules.pro` keep 接收器。
- `MainActivity`：发现新版本对话框按钮改为「下载并安装 / 稍后」；新增进度弹窗 `dialog_update_progress.xml`（标题/版本/进度条/状态/取消更新；非下载阶段隐藏取消）；`NEED_PERMISSION` 自动跳系统设置（`REQUEST_INSTALL_PERMISSION=1004`），返回已授权则继续、未授权提示失败；成功/失败/取消各自弹结果或 toast（失败带「重试」）；`onResume` 与后台状态对齐，`onDestroy` 解绑监听。
- 回归测试：
  - `UpdateRulesTest`：68 项全 PASS（新增 12 项续传/文件名规则）。
  - `UpdateDownloaderTest`（本地 `HttpServer`）：24 项全 PASS——完整下载+SHA-256、成品复用（0 请求）、Range 续传（发 `bytes=100000-`、206 后 SHA 一致）、服务端忽略 Range 重下、哈希不符换源、全源失败无残留、`STRICT_GATE` 拒绝 http、重定向允许/越界拒绝、取消保留 `.part`、超大残留分片丢弃、短读报错保留 `.part`、HTTP 404、损坏旧成品替换。
  - 实网自检（生产 `STRICT_GATE`，真实 `update.json` → GitHub Release 资产）：重定向到 `release-assets.githubusercontent.com`（在白名单内），95,705,645 B / 70 s 完成，SHA-256 与清单一致；jsDelivr 镜像清单亦返回 versionCode 307。
- 构建验证：`scripts/build_apk.sh` 通过（rc=0），3.0.7（307）正式证书签名，产物 95,722,112 B；`aapt2 dump badging` 含 `REQUEST_INSTALL_PACKAGES`，`xmltree` 含 `.UpdateInstallReceiver exported=false`；dex 含 `UpdateInstallReceiver`、`INSTALL_RESULT`、安装文案。
- 未执行：真机安装/覆盖升级冒烟（本机无 adb 设备）——需在手机验证：点版本号看到 3.0.8 清单 → 下载进度 → 校验 → 首次跳「安装未知应用」授权 → 返回继续 → 系统确认弹窗 → 覆盖安装成功重启；以及签名不一致（3.0.6 旧证书）应被 `verifyApkFile` 拦下并提示卸载重装。


---

## 15. 自动更新真机验证记录（2026-12-23，nubia NX629J / Android 11 / SDK 30）

设备：`ba8e166a`（NX629J，nubia，Android 11 / API 30，1080x2340@480dpi，Wi-Fi 192.168.3.170）。

关键发现与修复：
1. **国内网络可达性（真机 curl 实测）**：设备所在 Wi-Fi 下 `raw.githubusercontent.com` / `cdn.jsdelivr.net` / `github.com`（Release 下载）全部连接重置（HTTP 000），仅 `modelscope.cn` 可达（200）。→ 清单源改为 **魔搭镜像优先**（`C995411602/YuRemote-update`，国内首选）+ raw + jsDelivr 回退；`update.json` 的 `apk.urls` = [魔搭, GitHub]；魔搭 APK 直链 302 → `cdn-lfs-cn-1.modelscope.cn`（已在 `APK_HOSTS` 白名单）。
2. **首次授权误报未授权（v3.0.8/3.0.9 踩坑，3.0.10/3.0.12 修复）**：
   - 现象：点「下载并安装」→ 跳「安装未知应用」设置页 → 开启开关返回后弹「更新未完成：未开启「安装未知应用」权限」，必须点「重试」才能拉起系统安装弹窗。
   - 根因：`UpdateInstaller.installPermissionIntent()` 带了 `FLAG_ACTIVITY_NEW_TASK`，`startActivityForResult` 拉起后系统立即以 `RESULT_CANCELED` 回调 → 返回瞬间 `canRequestPackageInstalls()` 仍为 false → 误判。
   - 修复：去掉 `FLAG_ACTIVITY_NEW_TASK`；`onActivityResult` 轮询确认（10×300ms）；`syncUpdateUi` 回前台兜底（发现已授权直接 `resumeAfterPermission`）。
3. **终态重复弹窗**：`UpdateManager.consumeTerminalState()` 把已展示的 SUCCESS/FAILED/CANCELLED 消费回 IDLE，Activity 重建不再重复弹「安装完成」。

最终通过链路（3.0.11 基线包 → 3.0.12）：安装 3.0.11（正式证书）→ 点版本号 → 「发现新版本 v3.0.12」（数据源 modelscope.cn）→「下载并安装」→ 魔搭 CDN 下载 95.7 MB（<4s）→ SHA-256/签名校验 → 首次跳「安装未知应用」→ 开开关返回 → **自动**进入系统安装确认（版本 3.0.12 / 95.72 MB）→ 点「安装」→ 安装成功（`versionCode=312 versionName=3.0.12`，签名 `ee9947ec` 与旧版一致，`lastUpdateTime=2026-12-23 18:59:43`）→ 启动显示 `v3.0.12 · 点按检查更新` → 再次检查显示「已是最新版本（312 / 清单 312，数据源 modelscope.cn）」。全程 logcat 无 FATAL。

未覆盖：3.0.6 旧 debug 证书包覆盖安装被 `signature mismatch` 拦截的路径（设备初始未装旧版，未实测）；下载暂停/断点续传真机只做了 JVM 本地 HttpServer 覆盖未在设备弱网复现。


---

## 16. GitHub Releases 清理工具（`scripts/cleanup_releases.py`，2026-12-23）

用途：删除调试/测试阶段发布的 Release（亦可清掉已发布的旧迭代版本），**先列清单+数量并要求确认，绝不误删正式版 / 最新稳定版 / 不匹配版本**。

- 识别目标（可任意组合，规则间为“或”，命中即候选）：
  - `--name-pattern REGEX`：Release 名称匹配（大小写不敏感）
  - `--tag-pattern REGEX`：标签名匹配
  - `--prerelease {any,yes,no}`：按预发布标记筛选（yes=仅预发布 / no=仅非预发布）
- 保护规则（硬性，优先于匹配）：
  1. GitHub `/releases/latest` 返回的最新稳定版永远保留（即使命中规则、即使 `--include-stable`）；
  2. `--keep-tags a,b`、`--keep-tag-pattern`、`--keep-name-pattern` 命中的版本永远保留；
  3. 正式发布版本（非草稿、非预发布、标签符合 `--official-pattern`，默认 `^v?\d+\.\d+\.\d+$`）默认受保护，必须显式加 `--include-stable` 才允许删除（仍不删 latest）；
  4. 不匹配任何识别规则的版本自动保留（原因“未匹配清理规则”）。
- 流程：分页拉全量 Release（含草稿/预发布）→ 分类 → 打印待删除清单与数量 + 保留清单与原因 → 交互确认（必须输入 `yes`；非交互环境未加 `--yes` 一律中止）→ 逐个 `DELETE /repos/{repo}/releases/{id}` → 输出“已删除版本 / 删除失败 / 保留版本”清单与合计；`--dry-run` 只列计划不删；`--delete-tags` 可同时删 git tag 引用（默认不删）；`--json-out` 导出结果；`--repo` 默认 `CuiOJBK/YuRemote`；凭据顺序 `--token` > `GITHUB_TOKEN` > `~/.git-credentials`。
- 测试：`scripts/test_cleanup_releases.py` 18 项全 PASS（未匹配保留、latest 保护、正式版默认保护、`--include-stable` 仍保护 latest、名称/标签/预发布匹配、多规则记录、keep-tags/keep-pattern、草稿不算正式版、dry-run 不删、非交互/输错词取消、输 yes 删除并输出清单、--yes 跳过、删除失败上报）。
- 实网 dry-run（仓库现有 5 个 Release：v3.0.12 latest、v3.0.10、v3.0.8、v3.0.7、v3.0.6）：
  - `--tag-pattern '^v3\.0\.(8|10)$'`（不带 `--include-stable`）→ 待删除 0，v3.0.8/v3.0.10 标注“正式发布版本…需 --include-stable”；v3.0.12 标注“最新稳定版本（latest）”；v3.0.7/v3.0.6“未匹配清理规则”。
  - 加 `--include-stable` → 待删除 2（v3.0.10、v3.0.8），保留 3（v3.0.12 latest / v3.0.7 / v3.0.6）。
  - `--prerelease yes` → 待删除 0（当前仓库无预发布版本）。
  - 非交互且无 `--yes` → 打印计划后中止，未删除任何版本（已实测）。
- 典型用法：
  - 清理带预发布标记的测试版：`python scripts/cleanup_releases.py --prerelease yes --dry-run`
  - 按名称清理：`python scripts/cleanup_releases.py --name-pattern 'debug|测试' --keep-tags v3.0.0 --dry-run`
  - 清理旧迭代正式版：`python scripts/cleanup_releases.py --tag-pattern '^v3\.0\.(8|10)$' --include-stable --dry-run`
  - 确认无误后去掉 `--dry-run` 在终端运行并输入 `yes`（自动化才用 `--yes`）。

## 17. v3.0.13 / 313：模型仓库过滤安装包 / 资产包类文件（2026-12-23）

- 问题：`StoreActivity.isModelFile()` 只排除 txt/md/json/yaml/图片/脚本等后缀，`.apk`、`.assets`、`.yuai-assets`、`.zip` 会被当成「未知格式模型」在「全部」里兜底列出，可能被误点「导入」走 `/api/models/import`（仓库更新清单 `update.json` 的 json 已被排除，但更新 APK / 资产包同属非模型文件）。
- 修复：新增纯规则类 `StoreFileRules`（`verify/src/com/yu/remote/StoreFileRulesTest.java`，26 项断言）——非模型后缀新增 `.apk / .assets / .yuai-assets / .zip`（大小写不敏感，按最后一段文件名判定；`.apk_model.rknn` 这类名字仍按模型处理）；`StoreActivity.isModelFile()` 改为委托 `StoreFileRules.isModelFile()`，其它逻辑（格式分支 ONNX/RKNN/HEF/ENGINE、未知格式仅在「全部」兜底、目录层级、下载/导入流程）不变。
- 版本：`app/build.gradle` 3.0.13 / 313，`strings_text.xml` `app_version = v3.0.13`，README/DELIVERY 版本号同步；`update.json` 由 `scripts/release.sh --write-update` 重新生成，发布走 `scripts/release.sh`（immutable release + 魔搭镜像同步）。
- 验证：`StoreFileRulesTest` 全 PASS；其余 JVM 回归测试全 PASS；`scripts/build_apk.sh` 通过；发布后 GitHub Release `v3.0.13` immutable 且资产 digest 一致、魔搭镜像 `update.json` + `apk/YuRemote-v3.0.13.apk` 同步并匿名回读校验。

## 18. 编译产物命名固定为 `YUv2 Hub.apk`（2026-12-23 起）

- 用户明确要求：以后编译完成后的 APK 文件名依旧命名为「YUv2 Hub」。
- `scripts/build_apk.sh`：签名仍按 ASCII 中间名 `build/YuRemote.apk` 输出（避免 bat 处理空格路径），结束后重命名为 **`build/YUv2 Hub.apk`**，日志与 `DONE:` 输出同步。
- `scripts/release.sh` 默认 APK 路径改为 `build/YUv2 Hub.apk`（仍可用参数覆盖）；GitHub Release 附件名自 v3.0.14 起改为 `YUv2Hub-vX.Y.Z.apk`（无空格，见 §19）。
- 桌面交付副本：以后发版复制为 `YUv2 Hub.apk`（同名覆盖）。
- README 产物路径/安装命令/二次开发章节同步。

## 19. v3.0.14 / 314：发布附件名改为 `YUv2Hub-vX.Y.Z.apk`（无空格，2026-12-23）

- 用户明确要求：Release 附件名取消空格，改为 `YUv2Hub-vX.Y.Z.apk`（如 `YUv2Hub-v3.0.14.apk`），避免 URL 中 `%20` 编码问题。
- `scripts/release.sh`：`ASSET="YUv2Hub-$TAG.apk"`；`update.json` 的 `apk.name`、`apk.urls`（魔搭 `apk/YUv2Hub-vX.Y.Z.apk`、GitHub `releases/download/vX.Y.Z/YUv2Hub-vX.Y.Z.apk`）与魔搭镜像路径自动跟随。
- `UpdateRules.java`：清单缺 `apk.name` 时的默认回退名改为 `YUv2Hub-vX.Y.Z.apk`；`UpdateRulesTest` 对应断言更新。
- 旧 Release（≤v3.0.13）附件名仍为 `YuRemote-vX.Y.Z.apk`（immutable 不可改）；魔搭镜像里旧 `apk/YuRemote-v3.0.13.apk` 保留，新包为 `apk/YUv2Hub-v3.0.14.apk`。
- 版本：`app/build.gradle` 3.0.14 / 314，`strings_text.xml` `app_version = v3.0.14`；`update.json` 由 `release.sh --write-update` 重新生成后随 commit 推送再发布。

## 20. v3.0.15 / 315：修复魔搭上传配置保存后读不回来（2026-12-23）

- 现象：在「魔搭上传设置」填好仓库 ID 与访问令牌点保存，退出再进入仍为空、要求重新输入。
- 根因（真机取证）：`Download/YUv2资产包/` 里已存在**非本应用创建的** `yu_asset_upload_config.json`（owner=NULL，来自早先 adb 推送的旧配置）。Android 10+ 分应用存储下，MediaProvider 会在本应用新建同名条目时**自动改名**为 `yu_asset_upload_config (1).json`「(2)…（4）」；而旧 `BundleUploadConfig.findConfigUri()` 只按 `DISPLAY_NAME = 'yu_asset_upload_config.json'` 精确查询，应用既看不到也写不了非本应用的文件 → 查询永远为 null → 每次保存都 `insert` 出新的 `(n)` 副本（设备上已累积 (1)~(4)），读取也永远查不到刚保存的那条 → 表现为“保存不了、再进仍要求重新输入”。
- 修复（`BundleUploadConfig.java` + `BundleUploadRules.isConfigFileName()`）：
  1. 候选查询改为 `RELATIVE_PATH LIKE ? AND DISPLAY_NAME LIKE 'yu_asset_upload_config%.json'`，再用纯规则 `isConfigFileName()` 严格校验（固定名或 ` (数字).json` 副本），按 `DATE_MODIFIED` 倒序（同时间按 id 倒序）取最新一条；
  2. 读取：按“最新优先”逐个尝试 `openInputStream`，跳过不可读/空条目；
  3. 保存：优先写入最新可写的已有条目（`openOutputStream(uri,"wt")`），成功后删除其余旧副本（只删得动的本应用条目）；全部不可写才新建（新建若被改名也能被前缀匹配找到）；
  4. 清除配置：删除全部匹配候选 + 兼容旧系统公共目录文件。
- 测试：`BundleUploadRulesTest` 新增 8 项 `isConfigFileName` 断言，共 49 项全 PASS；`build_apk.sh` 产出 `build/YUv2 Hub.apk`。
- 真机验证（NX629J / Android 11 / 3.0.15-315，平板已连接 adb）：
  - 升级覆盖安装后打开「魔搭上传设置」：仓库 ID 回填 `C995411602/yu_asset_bundles`、令牌回填（密码框 39 位）、状态「当前配置：C995411602/yu_asset_bundles」（修复前此处为空）；
  - 保存 → MediaStore 中 `(1)~(3)` 旧副本被自动清理，仅剩 1 条本应用配置条目；状态正常；
  - 返回设备管理页再进入：无需重填（仍显示仓库 ID 与 39 位令牌）；
  - `am force-stop` 强杀进程重启 APP 再进入：仍无需重填；
  - 把仓库 ID 改成 `C995411602/persist_check_repo` 保存 → 重进读到的是新值；再改回 `C995411602/yu_asset_bundles` 原值保存 → 重进读到原值（保存/读取往返成立）；
  - 顺手清理了早先残留的非本应用同名文件（owner=NULL），应用配置条目改回干净文件名 `yu_asset_upload_config.json`（owner=com.yu.remote），再走一遍 进入→保存→重进 通过；logcat 无 FATAL。
- 版本：`app/build.gradle` 3.0.15 / 315、`strings_text.xml` `app_version = v3.0.15`、README/DELIVERY 同步；`update.json` 与魔搭镜像随发布刷新。

## 21. v3.0.16 / 316：安装/更新匿名统计（Cloudflare Worker + KV，2026-12-23）

- 目的：回答“多少台设备安装/更新过 APP、更新到了哪个版本”；此前只能看 GitHub Releases 附件下载次数（不含走魔搭镜像的用户、且非去重人数）。
- 服务端 `telemetry-worker/`（Cloudflare Workers + KV，已部署）：
  - `POST /hit`：`{"id":"<32位hex>","vc":316,"vn":"3.0.16"}`；KV 键 `d:<id>` 存 `{first,last,vc,vn,vs[],hits}`——同设备同版本重复上报只累加 hits，不增加设备数；`vs` 记录出现过的版本（升级后 ≥2 个）。
  - `GET /stats?token=<ADMIN_TOKEN>`：`totalDevices`（去重设备）、`totalReports`（上报总次数）、`upgradedDevices`（发生过升级的设备）、`devicesByVersion`、`upgradedToVersion`（按当前版本分组的升级设备数）；无/错 token 返回 401；`GET /` 服务信息。
  - 部署：Cloudflare 账号 3917b1c61113a964a9eb77f300022c33，Worker 名 `yuremote-telemetry`，KV 命名空间 `KV_TELEMETRY`（id 411fecf1b86a47af8f167a1de9313cd8），`ADMIN_TOKEN` 存为 Worker secret；**workers.dev 域名 `yuremote-telemetry.yuremote.workers.dev` 在本机网络 TLS 握手被阻断，故绑定自定义域 `telemetry.cjy007.de5.net`**（zone `cjy007.de5.net`，wrangler `[[routes]] custom_domain`；自测 HTTP 200、直连可用）。
  - 脚本：`scripts/deploy_telemetry_worker.sh`（读 `../keys/cloudflare-api-token.txt` → Account ID → KV → wrangler.local.toml → secret → deploy → 冒烟）、`scripts/telemetry_stats.py`（读 `../keys/telemetry-worker-url.txt` + `../keys/telemetry-admin-token.txt` 打印统计）；`telemetry-worker/test/worker.test.mjs` 本地 Node 测试 20 项 PASS。
- APP 端（纯 Java，无新依赖）：
  - `UpdateRules.TELEMETRY_URL = https://telemetry.cjy007.de5.net/hit`；`isTelemetryId/newTelemetryId/buildTelemetryPayload`（只含 id/vc/vn，版本名清洗；UpdateRulesTest 共 83 项 PASS）。
  - `UpdateTelemetry.java`：每个 versionCode 每设备只上报一次（首次启动生成随机 32 位 hex 安装 ID 存 `yu_remote/telemetry_id`，成功后记 `telemetry_reported_vc`）；后台守护线程、6s 超时、失败静默下次启动重试；不采集 IP/机型/账号等个人信息（服务端只存随机 ID+版本+时间戳）。
  - `MainActivity.onCreate` 调 `UpdateTelemetry.reportOnce(this)`。
- 验证：部署后 `/hit` 200、坏参数 400、无 token `/stats` 401、带 token 聚合正确（冒烟记录已从 KV 删除，`totalDevices=0`）；真机安装 3.0.16 启动后 `/stats` 出现 1 台设备 `316|3.0.16`（详见发布记录/日志）。

## 22. 统计面板：Worker `/dashboard` 与单文件 HTML 工具（2026-12-23）

- Worker（`telemetry-worker/`）新增：所有 JSON 响应带 `Access-Control-Allow-Origin: *`（`OPTIONS` 预检 204）；`GET /dashboard?token=<ADMIN_TOKEN>` 服务端渲染统计页面（设备总数/上报总次数/升级设备数三卡片 + 各版本分布与升级分布条形图，60 秒自动刷新，缺 token 返回 401 文本）；`worker.test.mjs` 扩到 25 项（CORS、dashboard 401/200、页面内容、OPTIONS）。
- 单文件工具：`scripts/make_stats_html.py` 从 `../keys/telemetry-worker-url.txt` + `telemetry-admin-token.txt` 生成 `YUv2-统计面板.html`（内嵌 Worker 地址与只读查询 token，JS `fetch /stats` 渲染同样的卡片/条形图，30 秒自动刷新、刷新按钮、错误提示，明暗主题自适应）→ 输出到桌面、工作区根、`keys/` 各一份（不带进仓库）。“任意电脑”拷贝这一个 HTML 双击即可（需能访问 telemetry.cjy007.de5.net）。
- 验证：无头 Edge 以 `file://` 打开桌面 HTML 截图通过（读出 设备总数 2 / 上报总次数 2 / 316·3.0.16×2）；在本机 Edge 打开给用户演示（标题「YUv2 Hub 安装/更新统计」）。
- 注意：HTML 内嵌只读查询 token，勿公开分享；泄露后可用 `wrangler secret put ADMIN_TOKEN` 换新 token 并重新运行 make_stats_html.py。

## 23. v3.0.17 / 317：模型仓库新增搜索（按文件 / 文件夹名称检索，2026-12-23）

- 入口与搜索框：`activity_store.xml` 头部标题行右侧新增 `storeSearchButton`「搜索」；点击展开 `storeSearchBar`（`storeSearchInput` 输入框 + `storeSearchClear`「清除」+ `storeSearchCancel`「取消」，42dp 幽灵按钮、`bg_input`、与全站控件规格一致）；输入框 `imeOptions=actionSearch`。
- 交互与状态：
  - 输入实时检索（`TextWatcher`）：`searching && isActiveQuery(query)` 时 `render()` 走 `renderSearch()`；查询为空（含清空）时保持目录浏览视图；当前查询下无匹配 → 列表区显示「未找到与「x」匹配的文件或文件夹」，状态栏显示「搜索「x」：0 个文件夹 · 0 个模型」。
  - 结果分两段：**匹配的文件夹**（`buildSearchFolderRow`：文件夹名 + 路径 + 模型数，点击 `enterFolderFromSearch()` 退出搜索并进入该目录）；**匹配的模型**（`buildSearchItemRow`：文件名 + 位置 + 大小/类别，点击 `showSearchItemInfoDialog()` 弹出信息对话框：位置/分类·格式·大小/类别文件 + 取消/下载（已下载则为导入）→ 走既有 `onItemAction` 下载/详情/导入链路）。
  - 清除：清空输入并隐藏「清除」按钮（按钮仅在有文字时显示）→ 回到目录浏览。
  - 取消 / 返回键 / 顶栏返回键：`closeSearch()` 退出搜索、恢复进入搜索前的目录与滚动；`onBackPressed` 与 `storeBack` 统一走 `handleBackNav()`（搜索态优先退出搜索，否则 `goUp()`，根目录再 finish）。
  - 与现有目录浏览兼容：格式筛选（全部/ONNX/RKNN/HEF/ENGINE）在搜索态仍生效（文件按 `matchesFormat`、文件夹按 `dirMatches`）；搜索态隐藏路径栏；`render()` 统一调度，下载/导入/详情/进度刷新逻辑未改（`refreshActionButtons` 照常）。
- 纯规则：新增 `StoreSearchRules`（`normalizeQuery` 去空白转小写 / `matchesName` 忽略大小写子串 / `isActiveQuery`）+ `verify/src/com/yu/remote/StoreSearchRulesTest.java` 20 项 PASS。
- 其他：`strings_text.xml` 新增 10 条搜索文案、`app_version=v3.0.17`；`app/build.gradle` 3.0.17/317；`README.md` 模型仓库条目补充搜索说明。
- 验证：`StoreSearchRulesTest` 20 项 PASS；`build_apk.sh` 通过（正式签名 CN=YuRemote），aapt2 确认 3.0.17 / 317；**真机未执行**（当时 adb 无设备连接）——设备连上后按以下要点手测：点「搜索」展开搜索框 → 输入 `dawan` 应列出匹配模型（带位置/大小）→ 点击弹信息框（取消/下载）→ 输入 `三角洲` 应列出匹配文件夹 → 点击进入该目录并退出搜索 → 输入不存在词显示无结果提示 → 点「清除」回目录浏览 → 「取消」/返回键退出搜索回原目录 → 格式筛选/下载/导入照常。

## 24. v3.0.18 / 318：每天首次打开 APP 自动检查更新（静默 + 「更新 / 取消」提示，2026-12-25）

- 需求：每天首次打开 APP 自动检查一次更新；无更新静默不提示；有更新弹提示（「更新」/「取消」）；「取消」后按设备本地日期当天内不再提示、次日恢复；检查失败/网络异常不影响使用、不提示。
- 实现：
  - `UpdateRules`：新增 `localDateKey(epochMillis, TimeZone)`（设备本地日期 `yyyy-MM-dd`，时区敏感）与 `shouldRunDailyCheck(lastHandledDateKey, todayKey)`（同日跳过、跨天/未处理/非法值放行、todayKey 空不放行）——纯规则，`UpdateRulesTest` 新增 11 项断言（含 UTC / Asia-Shanghai / America-New_York 跨日用例），共 94 项 PASS。
  - `MainActivity`：`onCreate` 末尾（`UpdateManager.setListener` 后）调 `maybeDailyUpdateCheck()`：
    - SharedPreferences `yu_remote / update_daily_date` 记录「已处理日期」；日期为设备本地日期（`TimeZone.getDefault()`）。
    - 流程：读日期 → 同日则跳过 → `UpdateChecker.fetch` 静默拉清单（无 toast、无 loading 提示）→ 无更新：记当天日期并静默结束；有更新：记当天日期 + 弹 `showDailyUpdatePrompt`（标题「发现新版本 vX」；正文：当前/最新版本、必需/重要标记、更新内容列表、安装包名与大小；按钮「取消」/「更新」）。
    - 「更新」→ `UpdateManager.start(this, m)`（既有下载 → 校验 → 授权 → 系统安装确认 → 覆盖安装全链路）；「取消」→ 仅关闭（展示时已记日期 → 当天不再提示）；关闭弹窗（返回/点外部）同样按取消处理。
    - 检查失败/网络异常：`onError` 只清标志，不弹提示、不写日期（当天再次打开可重试），不影响 APP 正常使用。
    - 与手动检查互斥：`dailyChecking` 与手动 `updateChecking` 互不重复弹窗；Activity 重建/切前台重复触发时因日期已记而跳过。
  - 版本：`app/build.gradle` 3.0.18 / 318，`app_version=v3.0.18`，README/DELIVERY 同步；`update.json` 重新生成（3 条 changelog），走 `release.sh` immutable 发布 + 魔搭镜像同步。
- 真机验证（NX629J Android 11，用带本功能的 versionCode=316 测试包模拟“旧版在线”，线上最新 3.0.18/318）：
  1. 首次启动 → 弹「发现新版本 v3.0.18」（当前 v3.0.16(316) → 最新 v3.0.18(318) + 更新内容 + 安装包 91.3MB；按钮「取消 / 更新」）；
  2. 点「取消」→ 弹窗关闭；强杀再开（同一天）→ 首页正常、**无任何更新弹窗**（当天不再提示）；
  3. `pm clear`（清除本地日期记录，等价次日首次打开）→ 启动 → 提示再次弹出；
  4. 点「更新」→ 约 3 秒内完成下载/校验并进系统安装器「YUv2 Hub 版本 3.0.18 | 95.73MB」→ 点「安装」→ 升级成功（versionCode=318 / 3.0.18）；
  5. 3.0.18 再启动：线上已是最新 → 静默无弹窗（标题「v3.0.18 · 点按检查更新」）。
  logcat 无 FATAL。检查失败/网络异常静默由代码路径（onError 只清标志、不提示不记日期）与纯规则测试覆盖，未单独断网真机复测。

## 25. v3.0.19 / 319：魔搭上传设置首次打开自动导入目录 .json 配置 + 教程网址可点击（2026-12-25）

- 自动导入（需求 1）：
  - `BundleUploadRules.extractConfigFromJson(jsonText)`（纯规则，新增 12 项断言，`BundleUploadRulesTest` 共 61 项 PASS）：从任意 JSON 提取上传配置——仓库 ID 兼容 `repo_id / repoId / repo / repository`，访问令牌兼容 `access_token / accessToken / token`；两者为非空字符串且仓库 ID 符合 `owner/repo` 才有效，否则返回 null（字段不完整 / 非法 JSON / 数值型令牌等）。
  - `BundleUploadConfig` 新增：`isAutoImportDone / markAutoImportDone`（SharedPreferences `yu_remote / upload_config_auto_import_done`，只检查一次）；`autoImportFromDir(context)` 扫描 `Download/YUv2资产包/` 下 `%.json`（Android 10+ 走 MediaStore Downloads 查询；低版本走公共目录 File 列表），跳过标准配置文件名 `yu_asset_upload_config*.json`，按文件名排序取第一个有效文件 → `save()` 为标准配置并返回其展示文件名；无有效文件 / 不可读 / 异常 → 返回 null。
  - `BundleUploadConfigActivity.onCreate`：若尚未做过自动导入检查：本地配置为空时调用 `autoImportFromDir()`，成功则重新 `load()` 回填输入框并 toast「已从 <文件名> 自动导入上传配置」；无论是否导入成功都 `markAutoImportDone()`，之后打开页面只用已保存的标准配置，不再自动覆盖用户填写的内容（本地已有配置时也直接标记，不扫描）。
  - 新文案 `upload_config_imported`。
- 教程链接（需求 2）：`UploadGuideActivity` 新增 `linkifyGuideUrls / applyUrlSpans / openWithBrowser`——遍历页面内 TextView，用正则 `https?://[^\s，。；、）)]+` 找到魔搭社区网址（`https://www.modelscope.cn`、`.../my/settings/token`、`.../models/用户名/仓库名` 等 3 处），加 `ClickableSpan`：颜色为主题蓝 `?attr/yu_action_blue`（深色 #2F6BF0 / 浅色 #2563EB）、带下划线，`LinkMovementMethod` 点击；点击 `Intent.ACTION_VIEW` + `CATEGORY_BROWSABLE` 交给系统默认浏览器打开，无浏览器则 toast「没有可打开链接的浏览器」。只加样式不改教程文案与链接地址（`getText().toString()` 与原字符串一致）。新文案 `guide_open_link_failed`。
- 版本：3.0.19 / 319、`app_version=v3.0.19`、README/DELIVERY 同步；`update.json` 重新生成走 `release.sh` 发布。
- 真机验证（NX629J Android 11，3.0.19-319）：
  1. 首次打开自动导入：先在 3.0.18 上保存一份配置（MediaStore 生成 app 所有的 `yu_asset_upload_config (1).json`，含 repo + 测试令牌），用 shell 改名为普通名 `repo_settings.json` → 覆盖升级到 3.0.19（保留数据、无自动导入标记）→ 首次进入「魔搭上传设置」：仓库 ID 回填 `C995411602/yu_asset_bundles`、令牌框回填 34 位（来自该 json）、状态「当前配置：C995411602/yu_asset_bundles」，底部 toast「已从 repo_settings.json 自动导入上传配置」（截图确认）；同时 APP 自动写出标准配置文件（新 `yu_asset_upload_config (1).json`，owner=com.yu.remote）。
  2. 目录无有效 json 时保持默认：3.0.19 清数据后首次进入配置页 → 两个输入框显示 hint、状态「当前未配置上传仓库与访问令牌」。
  3. 不再覆盖用户配置：把仓库 ID 改为 `C995411602/edited_after_import` 保存 → 返回再进入 → 仍为该新值（未被 `repo_settings.json` 原值覆盖）；之后改回 `C995411602/yu_asset_bundles` 并恢复真实令牌（39 位）保存，重进显示 39 位掩码与正确仓库；删除测试用的 `repo_settings.json` 与残留 owner=NULL 旧配置，目录只剩 app 所有的标准配置。
  4. 教程链接：进入「查看上传配置教程」→ 第 1、2 步正文里的 `https://www.modelscope.cn`、`https://www.modelscope.cn/my/settings/token` 显示为蓝色带下划线（文案与地址不变，截图确认）→ 点第 2 步的网址 → 前台切到系统浏览器 `cn.nubia.browser`（地址栏显示 ModelScope），返回键回到教程页。

## 26. v3.0.20 / 320：模型仓库下载改存公共目录（与资产包同级），导入成功才删除（2026-12-25）

- 需求：下载完成后保存到与资产包目录同级的目录，不再下载完即删；只有点「导入」成功后才删本次导入的模型；未导入时持续保留；清理逻辑不得影响资产包或其它已下载模型。
- 保存位置：公共下载目录 `Download/YUv2模型/<仓库内目录>/<文件名>`（与 `Download/YUv2资产包/` 同级；保留仓库分类目录层级，如 `Download/YUv2模型/三角洲行动/单板大碗rk3588,rknn模型/dawan1202.rknn`），类别文件（`*类别.txt`）同规则存放。不再使用应用私有 `cache/store`。
- 新增 `ModelStoreFiles`：
  - `publicFile/displayPath`（仓库路径→公共目录目标）、`listCompleted(ctx)`（Android 10+ 查 MediaStore Downloads `Download/YUv2模型/%`，仅返回已完成条目并顺手删除本目录内遗留的 `IS_PENDING=1`/`.part` 未完成条目；低版本递归目录扫描跳过 `.part` 并清掉遗留 `.part`）、`isComplete(map, path, expectedSize)`（存在且大小一致才算已下载）；
  - `openSink(ctx, repoPath)`：Android 10+ 已有同名条目则复用覆盖、否则新建 `IS_PENDING=1` 条目；低版本写 `.part`。`Sink.open()/commit()/abort()`：校验通过才 `commit()`（清除 pending / `.part` 改名）；失败/取消 `abort()` 丢弃未完成内容；
  - `deleteCompleted(ctx, repoPath)`：只删单个文件（导入成功后按 item.path 与 item.labelsPath 分别调用）；
  - `openInput(ctx, repoPath)`：Android 10+ 用 `findEntry` 定位 MediaStore 条目后经 `ContentResolver.openInputStream(uri)` 读取，低版本 `FileInputStream(publicFile)`（修复导入时按 File 路径直读公共目录报 `EACCES`）。
- `ModelScopeStore`：`download(File...)` 改为 `downloadToStream(url, OutputStream, expectedSize, expectedSha, progress, cancel)`（流式 + 大小/SHA-256 校验，失败/取消抛 IOException），不再自行落盘；`cleanupLocalFiles`/`localFileFor`（旧版 cache 命名/清理）保留，仅供清理旧缓存与既有测试使用。
- `StoreActivity`：
  - `buildItems`：处理前调用一次 `ModelStoreFiles.listCompleted(this)`；`localModel/localLabels` 指向公共目录目标文件；`isComplete` 命中才置 `STATE_DOWNLOADED`（重启后仍显示已下载可直接导入）；
  - `startDownload`：新增 `downloadRepoFile(...)` 用 `openSink → open → downloadToStream → close → commit`，失败/取消 `abort()`；模型成功后继续下类别文件；生命周期/进度/弹窗/按钮逻辑不变；
  - `onImportSuccess`：仅调用 `ModelStoreFiles.deleteCompleted(this, item.path)` 与（有类别文件时）`deleteCompleted(this, item.labelsPath)`，删除本次导入文件；其它已下载模型与 `Download/YUv2资产包/` 目录不受影响；移除旧 `deleteQuietly(File)`/`localFileFor`；
  - `onCreate` 的 `ModelScopeStore.cleanupLocalFiles(cache/store)` 仅清理旧版私有缓存遗留（含 `.part`），不会触及新公共目录、已下载模型或资产包；导入失败/取消仍保留已下载文件。
- 纯规则：`StoreFileRules.MODEL_FOLDER = "YUv2模型"`、`modelRelPathFor(repoPath)`（去首尾斜杠保留目录层级）；`StoreFileRulesTest` 新增 6 项断言。
- `ApiClient`：新增 `FileSource { name(); length(); open(); }` 与 `fileSource(File)`；原 `importModel(File, modelType, gameProfile, labelsFile, progress)` 保留并委托到新核心 `importModel(FileSource modelFile, ..., FileSource labelsFile, Progress)`，上传体改为 `writeFileTo(OutputStream, FileSource, ...)` 流式写出；`StoreActivity.startImport` 用 `repoFileSource(...)` 经 MediaStore 读取已下载模型/类别文件。
- `StoreActivity` 搜索结果行修复：新增空安全包装 `setRowProgress/setRowProgressVisible/setRowStateText`（搜索 `renderSearch` 生成的卡片行未绑定 `progressBar/stateText`，修复搜索后点下载的空指针）。
- 版本：`app/build.gradle` 3.0.20 / 320、`app_version=v3.0.20`、README/DELIVERY 头部同步；`update.json` 未改动（仍为 3.0.19，发版时由 `release.sh --write-update` 生成）；当时未 commit / 未 push；发现 3.0.20 常规目录下载崩溃后由 3.0.21 修复，并随 v3.0.21 发布。
- 真机验证（NX629J Android 11，3.0.20-320，2026-12-25）：
  1. 下载保存位置：搜索 `9w` → 下载 `9w v5 320.rknn`（2,768,565 B）→ MediaStore 条目 `Download/YUv2模型/反恐精英 2/cs2/rknn/9w v5 320.rknn`，`owner=com.yu.remote`、`is_pending=0`、大小与仓库一致；再下载 `apex v5n 320.rknn` → `Download/YUv2模型/Apex 英雄/APEX onnx (1)/apex v5n 320.rknn`（3.9 MB）两者并存；`Download/YUv2资产包/` 原有 3 个文件不变；强杀重启 APP 后两文件仍在且条目显示「导入」。
  2. 导入成功（3.0.20-320 覆盖安装后）：搜索 `9w` → 条目详情「已下载，可点击『导入』」→ 确认「导入」→ 导入完成，仅 `9w v5 320.rknn` 被删除，重新点开该条目恢复为「下载」；`apex v5n 320.rknn` 仍在原处；`Download/YUv2资产包/` 3 个文件不变。
  3. 导入失败保留：关闭 Wi-Fi（`wifi_on=0`）后对 `apex v5n 320.rknn` 点「导入」并确认 → 等待网络失败 → 文件仍在，MD5 导入前后一致（`a55604438fde7ea975f043a624afefd3`），条目详情仍为「导入」（可重试）；恢复 Wi-Fi 后 `wifi_on=1`。
  4. 遗留：未做「下载中取消/断网」的 `abort()` 真机专项验证（逻辑：Sink.abort 丢弃 `IS_PENDING=1` 条目或删 `.part`，在 `downloadRepoFile` finally 中调用）。


## 27. v3.0.21 / 321：修复模型仓库常规目录点「下载」崩溃（StackOverflowError，2026-12-25）

- 现象：3.0.20 在模型仓库的常规目录列表中点击条目「下载」，APP 卡住随即退出模型仓库（进程崩溃）。搜索结果的下载不触发（搜索卡片行未绑定行内进度条/状态文本）。
- 根因：`StoreActivity` 3.0.20 新增的空安全包装 `setRowProgress / setRowProgressVisible / setRowStateText`（原意：搜索行无 progressBar/stateText 时跳过）方法体写成了自调用（`setRowProgress(item, progress)` 调自己），常规行 `progressBar != null` 时进入无限递归 → `java.lang.StackOverflowError`（`logcat -b events`：`am_crash ... java.lang.StackOverflowError`，`dumpsys activity exit-info` reason=4 APP CRASH）。
- 修复：四个包装改为调用真实控件：`item.progressBar.setProgress(progress)` / `setVisibility(visibility)` / `item.stateText.setText(resId)` / `setText(text)`，空判断保留。
- 版本：`app/build.gradle` 3.0.21 / 321，`strings_text.xml` `app_version = v3.0.21`，README/DELIVERY 头部同步；`update.json` 已重新生成（commit `d34a1b1`）并推送 `main`；已通过 `release.sh` 发布 GitHub Release `v3.0.21`（2026-12-25T12:31:36Z，immutable=true，附件 `YUv2Hub-v3.0.21.apk` 95,734,400 B / sha256 `95e33c125f27bb1ae31569c8c5cc548559c50d031a7ea82b6ba613ef26124d4b`，直链 Range 206），并同步魔搭镜像 `C995411602/YuRemote-update`（APK + update.json，回读版本 321 / sha 一致，魔搭直链 Range 206）。
- 真机验证（NX629J Android 11，3.0.21-321 覆盖安装）：
  1. 进入「Air6s 模型」文件夹（常规目录行，行内进度条/状态文本已绑定）→ 点 `20240131.onnx` 的「下载」→ 弹详情弹窗并开始下载 → 2 秒内完成显示「已下载，可点击『导入』」，无崩溃（`dumpsys activity exit-info` 最新记录为 `USER REQUESTED`，`logcat` 无 FATAL）；`Download/YUv2模型/Air6s 模型/20240131.onnx`（11,912,153 B）与 `20240131类别.txt`（10 B）落盘；`Download/YUv2资产包/` 仍 3 个文件。
  2. 关闭弹窗回到列表：该条目状态「已下载，可点击『导入』」、按钮变「导入」，其余条目仍为「下载」。
  3. 搜索路径回归（3.0.20 时已验证，本次未重复）：搜索结果行 progressBar/stateText 为空，包装空判断直接跳过，不抛 NPE。
  4. 备注：验证过程在手机 `Download/YUv2模型/` 留下 `反恐精英 2/cs2/rknn/9w v5 320.rknn`（搜索路径测试下载）、`Air6s 模型/20240131.onnx` 及 `20240131类别.txt`（本机测试下载）三个文件，未删除。

## 28. 方案 B：页面组件双向复用 + 自定义布局（开发文档 v1.0，2026-12-26，基线 3.0.21 未升版未发版）

- 依据：`C:/Users/99541/WorkBuddy/spaces/2026_12_01_15-14-48/YUapp组件双向复用开发文档-方案B-2026-12-26.md`（v1.0）。**已确认决策**：Q-01 P2 拖拽本次同批实现；Q-02~Q-12 全部按文档默认；B 系列按 A 方案（B1A 文案写 `strings_text.xml`、B2A 编辑态工具行右侧一行「＋ 添加组件 / 恢复默认 / 完成」+ 提示行放下方 + 常态左侧小字「布局」、B3A 新增 `layout_reset_confirm`=「恢复」、B4A 选择器第二行显示来源文案 + 备注另起一行、B5A 新增 `glyph_up/down`=▲/▼、B6A 自定义 wrapper `dispatchTouchEvent` 拦截、B7A v>SCHEMA 禁自动写回、B8A 新增 `bg_layout_edit_frame.xml`、B9A `ComponentHost` 静态一次性测试钩子、B10 文案以 §5.8 原文为准）。
- 新增资源：`comp_log.xml`、`comp_web_console.xml`、`comp_model_store.xml`、`comp_device_admin.xml`、`comp_run_details.xml`、`comp_device_status.xml`（片段内 id 一律 `comp_<key>_*`，不设外层 marginTop）；`layout_edit_bar.xml`（工具行 include 到两页）、`dialog_component_picker.xml`、`drawable/bg_layout_edit_frame.xml`；`strings_text.xml` 新增 §5.8 全部 24 条 + 补审文案（`layout_edit_bar_label`=布局、`layout_reset_confirm`=恢复、`glyph_up/glyph_down`=▲/▼、`layout_comp_web_console`/`layout_comp_run_details`/`layout_comp_device_status` 显示名、`layout_picker_source_home/device/here` 来源说明）。
- 新增 Java（16 个，全部包内零第三方依赖）：`ComponentRegistry`（纯常量表：key/显示名资源名/白名单/默认归属/备注时机/片段名，`SCHEMA_VERSION=1`，`targetZoneFor`）、`LayoutConfig`（不可变值对象 + 确定性 `toJson`）、`LayoutConfigRules`（纯 Java：`normalize` C1~C9、`add/remove/move/nextDirection/resetDefaults/migrate`，不 import android.*）、`LayoutConfigStore`（纯 Java + 最薄 `Prefs` 接口：主备双槽、回退/写回、同步 commit、保存失败内存回滚不复写备份、`resetToDefault`、`current`）、`ComponentController`、`HostEnv`、`ComponentHost`（装配/异常隔离/状态分发与回放/reload/dispose/编辑态 chrome/空态占位/`EditFrame` 触摸拦截与常态 600ms 长按/`createStore`/测试钩子）、`LayoutEditController`（编辑状态机/工具行/添加/移除/▲▼/恢复默认/返回键/pause/配置变化）、`ComponentPickerDialog`、`ComponentDragHelper`（P2：300ms 起拖、跟手、让位动画、边缘自动滚动、跨区落位线、`onDrop`）、`LogComponent`、`WebConsoleComponent`、`ModelStoreComponent`（迁移 `openModelStore` 防重入/toast/AlertDialog/IO）、`DeviceAdminComponent`、`RunDetailsComponent`、`DeviceStatusComponent`。
- 改造：`LogPanel`（单 view → 弱引用多视图订阅：`attach` 幂等并渲染全量、`detach`、`add` 广播，40 条上限不变）；`activity_main.xml`（内层顶部 include `homeEditBar`；`modelStoreEntryButton`+`deviceEntryButton` 两区块替换为 `homeComponentHost`；其余锁定区原样）；`activity_device.xml`（顶部 include `deviceEditBar`；`webConsoleEntry`+状态卡 → `deviceHostUpper`；运行详情+操作日志 → `deviceHostLower`；资产包区 133–321 行原样保留）；`MainActivity`（删 `openModelStore/storeChecking/modelStoreEntryButton/deviceEntryButton` 绑定；新增 store/host/editController；`onCreate` 末尾 `install`；`onResume/onPause/onDestroy/onBackPressed/onConfigurationChanged` 接入；`fetchState` 成功/失败分支追加 `host.dispatchState`）；`DeviceActivity`（删旧 6 个 View 绑定/`webConsoleEntry` 监听/`renderDetails/stateLabel`/初始 baseUrl 行；新增双 zone host/editController；`fetchDetails` 成功/失败改用 `host.dispatchState`；生命周期/返回键/配置变化接入；资产包与 Manager 监听全部保留）。
- 规则落点：C8 仅 `v < schema` 时按默认相邻已存在组件之后插回、无相邻追加默认区末尾；C9 `v > schema` 只读不写回、用户主动操作后以 v=1 写回；`move` 的 `toIndex` 以移除源后的列表为基准；`nextDirection` 跨区 = 前序区末尾 / 后序区首部（§3.4/L-17；§5.4 表中「末尾（下移）/首部（上移）」括号对调按笔误处理）。
- 文档未定义细节的处理（已在代码注释标明）：① `targetZoneFor`：组件默认归属区不存在于当前页时落到该页首个宿区（首页的 `model_store` 加到设备页 → `upper` 末尾，供 A-07）；② A.2 间距表与基线冲突：原设备页「操作日志」标题 `marginTop=18dp`，若 wrapper 12dp + 片段内 18dp 会多 12dp，按「偏差以基线为准」将 18dp 收归 wrapper、片段不再自带 → 默认外观与基线一致；③ §5.2 读时 corrections 回写与 C9 冲突处按 C9 优先。
- 构建与测试（2026-12-26）：
  - `bash scripts/build_apk.sh` 通过（未改 `app/build.gradle`，版本仍 3.0.21 / 321；产物 `build/YUv2 Hub.apk` 95,776,060 B；正式证书 SHA-256 `ceb2bd34…5745`）；`grep` 确认无新增依赖。
  - `verify/src/com/yu/remote/LayoutConfigRulesTest.java`：**72 项断言全 PASS**（L-01~L-24 全覆盖：默认解析、主/备回退、C1 结构/多类非法、C2/C3/C5、C4 未知 key 往返、C6 空数组、add/remove/move/nextDirection、边界禁用、跨区、失败回滚写序、v2 只读不写回 + 主动操作写回、迁移插入/无相邻/同版本不插、往返一致）；`StoreFileRulesTest` 32 项仍全 PASS。
  - 真机（NX629J Android 11 `ba8e166a`，1080×2340@3x ≈ 360dp 宽；装本地构建覆盖 3.0.21）：
    - T-01 基线：`shots/layoutB/baseline_home.png` / `baseline_device.png`（改前）+ `new_home.png` / `new_device.png`（改后）；A-01 通过：顶栏/连接区/预览/指标/模型卡/快捷槽/底栏/资产包位置与样式不变（仅整体下移新增工具行 32dp），默认绿组件间距对齐（修正 log 后 label y：设备页 2049 = 基线 1953 + 96px）；首页默认 [模型仓库, 设备管理]、设备页默认 upper [网页控制中心, 设备状态卡] / lower [运行详情, 操作日志]。
    - 编辑态入口：工具行「编辑布局」进入（截图 `edit_home_on`）；常态长按绿组件 900ms 进入且不触发跳转（未误入设备页）；编辑态点组件内部（设备管理/模型仓库行）不跳转（R7 点击屏蔽）。
    - 添加/选择器：首页选择器 6 项（模型仓库/设备管理置灰「已在当前页」；设备状态卡带备注「与首页连接状态条信息部分重叠」；模型仓库带备注「非设备页『从仓库下载资产包』」）；添加「操作日志」到首页成功并显示共享历史；设备页选择器仅 5 项（无「设备管理」）、模型仓库显示「来自首页」+「添加」、设备页上不显示两条备注。
    - 空态/恢复默认：首页移除三项全部后编辑态占位「暂无组件 · 点击「添加组件」添加」、退出编辑常态占位「暂无组件 · 点击上方「编辑布局」添加」；恢复默认弹窗标题/正文/取消/恢复符合文案，确认后仅当前页回默认（另一页配置不动）。
    - 排序：首页 ▲ 交换后设备管理/操作日志顺序变化并重装；设备页 lower 首项「运行详情」上移跨资产包区到 upper 末尾（性能显示在导出资产包上方，资产包区不挪位、日志仍在 lower）；P2 拖拽：首页长按拖拽把「设备管理」拖到「模型仓库」上方成功落位并保存（顺序翻转）；拖拽到屏幕底部触发边缘自动滚动；设备页跨区拖拽把「设备状态卡」拖入 lower 停在「运行详情」后（随后恢复默认）；全程未 detach 组件 View、无崩溃。
    - 持久化/生命周期：强杀重启后首页拖拽顺序与设备页跨区配置保留；明↔暗主题切换（`recreate`）正常；编辑态按 Home 键（onPause）后回 APP 自动退出编辑；编辑态按系统返回键退出编辑且停留原页（A-22）。
    - 回归：网页控制中心组件点击进入 `WebConsoleActivity` 正常；模型仓库加入设备页后点击经校验进入 `StoreActivity`（A-07 正向）；`DeviceActivity` 返回、资产包 5 按钮区域/进度框布局未改、`onResume` 订阅代码未改；`MainActivity` 轮询/预览/快捷槽/电源/更新/热键蒙层代码未改。
    - A-20 异常隔离：`am force-stop` 后 `am start -n com.yu.remote/.MainActivity --es yu_layout_test_fail_attach model_store` → 该条目显示「组件加载失败：模型仓库」占位，另一组件与锁定区正常，`logcat -s YuLayout` 有装配失败堆栈 + LogPanel 记录；进入/退出编辑触发重装后自动恢复为正常「模型仓库」（钩子一次性已消费）。
- 未覆盖/未完成项（如实记录）：
  - A-13 真机改 prefs 破坏主槽：release 包非 debuggable，adb 无法写 `/data/data/com.yu.remote/shared_prefs/yu_layout.xml`，未在真机注入损坏配置（备份回退/默认回退/写回逻辑由 JVM L-03/L-04/L-22/L-23 覆盖；`load` 分支与 `LogPanel` 日志已在默认初始化路径验证）。
  - A-11 旋转/分屏：未在真机实际旋转（`configChanges` 不重建，已加 `onConfigurationChanged` 退出编辑；`onPause` 退出编辑已实测）。
  - A-16/A-17/A-18 全量回归未逐项重跑：预览全屏/移动数据确认、快捷槽长按配置、模型切换弹窗、资产包导出/导入/上传/下载全流程本次仅核对代码路径未改 + 页面正常渲染/入口可点；上传/下载任务进行中调整绿组件顺序未专项实测。
  - A-02 两页日志“同时实时”依赖 `LogPanel` 广播（attach 渲染历史已验证；两页同时在前台不存在，切页后可见最新，未做同屏双页观测）。
  - 发布：按用户要求本次**未 commit、未 push、未升版本、未执行任何远程更新/同步/发布**；`README.md` 当前版本仍 3.0.21，待产品确定发版时再按 §23/发版流程升版（T-25）。
- 研发规范（附录 A.4，新增组件检查项）：新增可复用组件须同时 ① `ComponentRegistry` 登记（key/显示名资源/白名单/默认归属/备注/片段布局名）② 新增 `comp_<key>.xml`（id 带前缀、无外层 marginTop；如顶距≠表值需在 `ComponentHost.TOP_MARGIN_DP` 补一行）③ 实现 `ComponentController`（只搬不改口径 + 异常不外抛、root 内按前缀查找）④ 补 L 系列默认配置断言与 A 系列真机用例 ⑤ 在本节/DELIVERY 组件清单补一行。

- 修复（2026-12-26，用户反馈「完成编辑布局保存后上下滚动会误切回编辑态」）：根因是常态长按检测放在 `ComponentHost.EditFrame.dispatchTouchEvent`——触摸起点落在非可点击组件（运行详情/状态卡/日志）时无子 View 消费 DOWN，手势由外层 ScrollView 接管，wrapper 收不到 MOVE/UP/CANCEL，600ms 定时器仍触发进入编辑。修复：`EditFrame` 常态不再监听长按（只透传 `super.dispatchTouchEvent`）；改由 `LayoutEditController.onPageTouch(MotionEvent)` 在 `MainActivity/DeviceActivity.dispatchTouchEvent` 页面级统一判定：DOWN 命中可视滚动区内某组件 wrapper 才启动 600ms 计时，MOVE 位移 > touchSlop（含 ScrollView 接管滑动）、UP/CANCEL、退出编辑/重新按下均撤销计时；编辑态事件仍走 wrapper（浮层/拖拽不变）。真机验证（ba8e166a，新构建覆盖安装）：设备页点运行详情后等待、从运行详情/状态卡/日志慢速上滑下滑 5 次、保存（▼ 交换）并点「完成」后再上下滚动 4 次均保持常态（仅「编辑布局」按钮、无浮层/无编辑工具行）；态内点击「网页版/控制中心」入口与「设备管理」行跳转正常；故意长按非可点击运行详情 900ms 仍能进入编辑；首页正常点击「设备管理」进入设备页、长按行 900ms 进入编辑、「完成」后滚动保持常态；无崩溃日志。

- 修复（2026-12-26，用户反馈「控制中心加到首页后与相邻组件上下紧贴」）：根因附录 A.2 将 `web_console` 顶距固定为 0（仅适配设备页首项），加到首页落在其他组件后仍为 0。修改 `ComponentHost.install/renderEntry`：仅当 `web_console` 位于页面首个槽位（配置首个宿区的渲染 index=0，即设备页默认首项）保持 0 顶距；非首槽位（首页追加/插在其他组件后、设备页 lower 等）按其他组件统一 12dp。真机实测：默认首页添加「网页控制中心」后模型仓库→设备管理 36px(12dp)、设备管理→控制中心 36px（修复前 0）；设备页默认首项仍 447==工具行底 447、状态卡 714 与基线一致；添加/完成/滚动流程正常；测毕首页已恢复默认。

## 29. 修复：控制中心刷新卡在「正在加载控制台…」+ 模型详情「导入」按钮下载完成后未变绿（2026-12-26，基于 3.0.21 本地构建，未升版/未发版）

- 现象 1：点击控制中心右上角「刷新」后一直停留「正在加载控制台…」，无法完成加载。
  - 根因：`WebConsoleActivity.reloadHome()` 在 GeckoView 模式（本机 WebView 83 < 90，走内置 GeckoView）下调用 `load(homeUrl)`→`GeckoSession.loadUri(url)`；刷新目标与当前页面同 URL（含 `#/control/hotkeys` 同 hash），GeckoView 162 将同址 `loadUri` 视为无操作、`reload()` 也只回调 `onLocationChange` 不派发 `onPageStart/onPageStop`（实测 logcat `GeckoBridge` 无 pageStart/pageStop），`showLoading()` 后无 `hideStatePanel()` 收尾，面板一直停留。另记录 `.local` 经 mDNS 解析后首页实际地址 `homeLoadUrl`，避免刷新回原始主机名。
  - 修改：`WebConsoleActivity.reloadHome()`：Gecko 模式下直接 `recreate()` 重建 Activity 与 GeckoSession，走首开同款完整加载流程（包含 `onPageStart/onPageStop`）；WebView 模式保持 `load(homeLoadUrl)`；新增字段 `homeLoadUrl` 在两条首开路径记录实际加载的首页地址（`resolvedUrl()`）。`GeckoConsole` 未改。
  - 真机验证（ba8e166a，新构建覆盖安装）：控制中心首开正常（无 `wcStateText`/加载面板节点）；点「刷新」后 logcat `GeckoBridge` 出现新的 `pageStart → pageStop success=true`（about:blank + 控制台 URL），加载面板消失、页面正常渲染（截图可见控制台内容）；无「正在加载控制台…」残留。
- 现象 2：模型仓库下载完成后，详情弹窗「导入」按钮仍为灰色，未变为绿色可用态。
  - 根因：`StoreActivity.setDetailImportEnabled(true)` 把背景设为 `bg_store_import_ready`（shape 的 `<solid>` 引用 `?attr/yu_action_blue`），该带主题属性的 drawable 经 `setBackgroundResource` 在该 Dialog 的 TextView 上实际解析为透明填充（截图像素采样：按钮区域颜色 = 弹窗卡片底色 `#EDF3F9`，仅文字 `yu_stop_text` 白色可见，视觉上仍像禁用灰色），且色相为蓝非用户预期的绿色主按钮。`onDownloadSuccess`/`updateDetailDialogForDownloaded` 均已调用 `setDetailImportEnabled(true)`，按钮 `clickable=true` 已生效但不可见。
  - 修改：`StoreActivity.setDetailImportEnabled(boolean)` 可用态改为代码生成 `GradientDrawable`（左右方向 `?attr/yu_grad_primary_start → yu_grad_primary_end`，圆角 12dp，与现有 `bg_button_primary` 一致），文字色 `?attr/yu_start_text`（深色字），与主按钮「启动/激活/扫描」风格统一；禁用态保持 `bg_button_ghost` + `yu_text_hint` + alpha 0.6。）
  - 真机验证（ba8e166a）：① 已下载模型（TYv11s_320.rknn）打开详情弹窗：`storeDetailImport` clickable=true，按钮像素为绿色渐变（如 RGB 88,207,162），文字深色，截图确认明显绿色；② 现场下载 `Air6s 模型/20240131.onnx`（11.4MB）：下载完成状态切「已下载，可点击『导入』」，导入按钮同样为绿色渐变可点击；③ 关闭/取消等原流程不变。测试在手机 `Download/YUv2模型/` 留下本次下载的 `Air6s 模型/20240131.onnx` 与类别文件（未删除）。
- 构建：`bash scripts/build_apk.sh` 通过（仍 3.0.21 / 321，未改 build.gradle/update.json/scripts；未 commit / 未 push / 未发版）。

## 30. v3.0.22 / 322 发布记录（2026-12-26）

- 发布内容（相对线上 v3.0.21）：① 方案 B 页面组件双向复用与自定义布局（见 §28）；② 控制中心/模型仓库/布局相关修复（见 §28、§29，§28/§29 中「未升版/未发版」状态由本次发布终结）；版本 `3.0.22` / `versionCode 322`，`app_version=v3.0.22`。
- 构建与校验：`bash scripts/build_apk.sh` 通过；aapt2 `versionCode=322 versionName=3.0.22`；产物 `build/YUv2 Hub.apk` 95,776,060 字节，sha256 `d6384312ec688cf302b4f5116802e0e40490ee259a8a9bf5c15fdc30a3805ffe`，正式证书 `CN=YuRemote`（指纹 `ceb2bd34…5745`）；`LayoutConfigRulesTest` 72 项全 PASS、`StoreFileRulesTest` 32 项全 PASS。
- GitHub Release：`v3.0.22`（immutable=true，2026-12-26T07:14Z 发布，附件 `YUv2Hub-v3.0.22.apk` 95,776,060 B / sha256 一致，直链 Range 206）；`update.json` 更新为 322/v3.0.22，含 6 条 changelog。
- 魔搭镜像 `C995411602/YuRemote-update`：已上传 `apk/YUv2Hub-v3.0.22.apk` 与 `update.json`，回读版本 322 / sha 一致，直链 Range 206。
- 仓库同步说明：本机到 `github.com` 的 git 传输经系统代理返回 `CONNECT tunnel failed, response 502`（`api.github.com` / `uploads.github.com` 正常），故 `main` 通过 GitHub Git Data API 同步：本地提交 `72a0aa6`（tree `969080e`）→ 远程 `main` 提交 `488de55`（内容/tree 与本地逐字节一致，仅提交元数据经 GitHub 归一化）；文档更新提交随后同样以 API 同步（远程 tree 与本地一致）。本地分支保留 `72a0aa6` 与其后续文档提交，远程 `main` 为 API 生成的等价提交，后续如需常规 `git push` 应先解除代理 502 并 `git fetch` 对齐历史。

## 31. v3.0.23 / 323：应用更名为 NORI 并替换图标（2026-12-28）

- 变更：应用名 `YUv2 Hub` → `NORI`（`strings.xml` 的 `app_name`、`strings_text.xml` 的 `title_brand`），启动图标、自适应/v26 启动器资源、前景/单色层、Home 顶栏 logo 与 `activity_main.xml` 的 `appLogo` 尺寸同步替换为 NORI 圆角 N 标识；`ic_launcher_bg` 改为 `#FFFAFAFA`；图标母版留档 `nori-brand/nori_app_icon.png`，生成脚本 `scripts/gen_nori_icons.py`。
- 未改动：`applicationId`（`com.yu.remote`）、正式签名（`CN=YuRemote`，指纹 `ceb2bd34…5745`）、功能代码与业务路径（`Download/YUv2资产包/`、`Download/YUv2模型/` 等）。
- 版本与构建：`3.0.23` / `versionCode 323`；`bash scripts/build_apk.sh` 通过；aapt2 核验 `package=com.yu.remote versionCode=323 versionName=3.0.23 application-label=NORI`；产物 `build/YUv2 Hub.apk` 95,751,760 字节，sha256 `6727420a9983c91f97eb8f631788b787b55b15c2ffccc218c0458d8b886d6c32`；`LayoutConfigRulesTest` 72 项全 PASS。
- GitHub Release：`v3.0.23`（immutable=true，附件 `YUv2Hub-v3.0.23.apk` 95,751,760 B，digest 一致，直链 Range 206）；`update.json` 版本 323 / v3.0.23，changelog 2 条。
- 魔搭镜像：`C995411602/YuRemote-update` 已同步 `apk/YUv2Hub-v3.0.23.apk` 与 `update.json`，回读 323 / sha 一致，直链 Range 206。
- 仓库同步：本机 git 至 `github.com` 仍受代理 502 影响，`main` 通过 GitHub Git Data API 同步：本地提交 `4e35db7`（tree `73b1d01`）→ 远程 `e52a110`（tree 一致）；文档提交同样以 API 同步。当前本地与远程历史提交 SHA 不同但 tree 一致，后续常规 push 前需先解除代理并 fetch/rebase。

## 32. v3.0.24 / 324：构建产物与发布附件改用 NORI 命名（2026-12-28）

- 变更：`scripts/build_apk.sh` 编译产物 `build/YUv2 Hub.apk` → `build/NORI.apk`；`scripts/release.sh` 默认 APK 路径与 Release 附件名改为 `NORI.apk` / `NORI-vX.Y.Z.apk`（`update.json` 的 `apk.name`、GitHub 与魔搭 URL、魔搭镜像 `apk/NORI-vX.Y.Z.apk` 自动跟随）；`UpdateRules` 清单缺 `apk.name` 时的回退名改为 `NORI-vX.Y.Z.apk`；`UpdateRulesTest` 对应断言同步（94 项全 PASS）；README 相关路径同步。
- 未改动：应用名/图标（NORI）、`applicationId=com.yu.remote`、签名 `CN=YuRemote`、功能代码；v3.0.23 及更早 Release 的旧附件名（`YUv2Hub-*`）保留（immutable 不可改）；旧版本可通过应用内更新升级到 3.0.24，下载文件名取 `update.json` 的 `apk.name`。
- 版本与构建：`3.0.24` / `versionCode 324`；`bash scripts/build_apk.sh` 输出 `build/NORI.apk`（95,751,760 B，sha256 `0cb19537c9dbac94892ad977629c6d82872bc6492f565681c5558709d4ed9493`，CN=YuRemote）；aapt2 核验 `com.yu.remote` / 324 / 3.0.24 / label NORI；`UpdateRulesTest` 94 项 PASS。
- GitHub Release：`v3.0.24`（immutable=true，附件 `NORI-v3.0.24.apk` 95,751,760 B，digest 一致，直链 Range 206）；`update.json` 324 / v3.0.24，changelog 2 条（更新 / 兼容说明）。
- 魔搭镜像：已上传 `apk/NORI-v3.0.24.apk` 与 `update.json`，回读 324 / sha 一致，直链 Range 206。
- 仓库同步：本机 git 至 `github.com` 仍受代理 502 影响，`main` 继续通过 GitHub Git Data API 同步：本地提交 `dcf9ec4`（tree `c10689b`）→ 远程 `40cc937`（tree 一致）；文档提交同步后 tree 同样一致。

## 33. v3.0.25 / 325：首页预设 A/B 备注输入框（2026-12-29）

- 变更：首页预设 A/B 卡片底行右侧新增无背景、无边框的备注输入框（`quickNoteA`/`quickNoteB`，60dp、右对齐、12sp、仅汉字且最多 4 个、按槽位持久化到 `yu_remote` 的 `quick_model_a_note` / `quick_model_b_note`）；备注文字颜色为红色（`?attr/yu_danger`）；结束输入（点备注框外、软键盘完成键、返回键收起键盘、页面暂停）后清除输入框焦点并隐藏光标。
- 交互：点击/长按备注框不触发卡片点击切换或长按配置；预设名、卡片背景/内边距与其他逻辑未改；版本 3.0.25 / 325，应用名与图标仍为 NORI。
- 构建：`bash scripts/build_apk.sh` 通过，产物 `build/NORI.apk` 95,755,934 B，sha256 `01cf33e48628561f62aeaacb6aa07512387ed426a4f0687c093ee49f44522d36`（`CN=YuRemote`）；aapt2 核验 `com.yu.remote` / 325 / 3.0.25 / label NORI。
- GitHub Release：`v3.0.25`（immutable=true，附件 `NORI-v3.0.25.apk` 95,755,934 B，digest 一致，直链 Range 206）；`update.json` 325 / v3.0.25，changelog 1 条。
- 魔搭镜像：`apk/NORI-v3.0.25.apk` 与 `update.json` 已同步，回读 325 / sha 一致，直链 Range 206。
- 说明：本次首次上传附件经系统代理失败（curl 56/28，draft 已清理），改以 `env -u HTTPS_PROXY -u HTTP_PROXY -u https_proxy -u http_proxy bash scripts/release.sh` 直连发布成功；仓库 `main` 仍用 GitHub Git Data API 同步（本地 `7693e91` / tree `cf47100` → 远程 `1f961e9`，内容 tree 一致），后续常规 git push 前仍需解除代理并 fetch/rebase。
