# 首次启动 IPv6 报错：定位与修复

版本：v1（versionCode 2）
现象：全新安装后首次启动，后台地址为默认主机名时，连接报底层异常，消息形如
`网络异常：Error at index 1 in: "8c20:6:1794:0:ff:b080:87f0:8080"`。

---

## 一、根因

`ApiClient.endpoint()` 在把主机名解析成 IP 时，**没有校验协议族**：

```java
// 修复前 ApiClient.java
ip = InetAddress.getByName(host).getHostAddress();   // ← 可能返回 IPv6
...
return (secure ? "https" : "http") + "://" + target + ":" + port;
```

若路由器为该主机名发布了 AAAA 记录（很多路由器会为设备名同时发布 A 与 AAAA，链路本地 `fe80::` 也常见），
`getHostAddress()` 返回的是**不带方括号的 IPv6 字面量**，拼成 `http://fe80::1c2b:3fff:fe4a:1:8080` 后：

```java
new URL("http://fe80::1c2b:3fff:fe4a:1:8080")   // 抛 MalformedURLException
```

`MalformedURLException` 属于 `IOException`，被统一兜成「网络异常：…」，于是首次启动就报错，且信息看不出是 IPv6 导致。

首次启动必然触发：此时没有 `last_good_base` 缓存，只能走「默认主机名 → 解析 → 连接」这条链。

实测证据（同一表达式，JVM 强制 IPv6 解析）：

```
resolved = 2409:8c20:6:1794:0:ff:b080:87f0 (Inet6Address)
旧逻辑后果: MalformedURLException: Error at index 1 in: "8c20:6:1794:0:ff:b080:87f0:8080"
```

---

## 二、最小改动（3 处）

| # | 文件:行 | 改动 | 作用 |
|---|---|---|---|
| 1 | `ApiClient.java:95,103` | 系统解析与 mDNS 结果都加 `instanceof Inet4Address` 判定，非 IPv4 一律当作解析失败 | **核心修复**：IPv6 永远不会被拼进 URL |
| 2 | `ApiClient.java:85` | 配置本身是 IPv6（含 `:`）时直接抛「仅支持局域网 IPv4 地址」 | 用户手填 IPv6 时给出可读提示，而不是底层异常 |
| 3 | `MainActivity.java:108` | `System.setProperty("java.net.preferIPv4Stack", "true")`（`onCreate` 首行，早于任何网络类初始化） | 全局禁用 IPv6 协议栈，socket 只建 AF_INET |

附带一致性修正：`ApiClient.java:52-53` 裸 IPv6（`fe80::1` 这种）不再被 `lastIndexOf(':')` 误切成 `host=fe80:` + `port=1`，改为整串当 host、端口取默认值，报错文案才完整。

**未改动的部分**（本来就只处理 IPv4，无需动）：
`NetworkScanner.java:95` 接口枚举已过滤 `Inet4Address`；`:169` 网关已判 `Inet4Address`；`MdnsResolver` 只解析 A 记录（4 字节 → IPv4）。

---

## 三、验证方法

### 1. 静态判据（编译产物层面）

```bash
aapt2 dump badging build/YuRemote.apk | head -1
# 期望：versionCode='2' versionName='v1'
```

### 2. 首次启动无 IPv6 异常（设备层面）

```bash
adb shell pm clear com.yu.remote      # 模拟全新安装
adb logcat -c
adb shell am start -n com.yu.remote/.MainActivity
sleep 8
adb logcat -d | grep -iE "MalformedURL|AF_INET6|Inet6Address"
```

**判据**：应用 pid 下无上述关键字（系统 `InetDiagMessage ... family=AF_INET6` 属内核统计日志，与应用无关）。
另查崩溃缓冲：`adb logcat -d -b crash | grep com.yu.remote` 应为空。

### 3. 界面判据

- 顶部「本机 …」只显示点分十进制 IPv4，例如 `本机 192.168.3.27 · 网段 192.168.3.0/24 · 网关 192.168.3.1`；**不应出现 `fe80::`、`2409:` 等**
- 状态显示 `已停止`（或运行中）、模型名、`授权有效`、`最后错误：无`
- 操作日志出现 `就绪：http://…:8080` → `网络已连接，重新检测后台地址` → `地址可用，保持 http://…`

### 4. 负面用例（IPv6 输入必须被明确拒绝，不能崩）

在地址栏填 IPv6（`fe80::1` / `[fe80::1]:8080` / `2408:8207::1`）后保存，期望：

```
ApiException[0] 仅支持局域网 IPv4 地址，当前配置为 IPv6：fe80::1
```

> 注：`adb shell input text` 会吞掉 `:` 之后的字符，命令行输入 IPv6 不可靠；
> 该项用同一份源码的 JVM 级验证更准（见 `verify/src/GuardTest.java`）。

### 5. JVM 级回归（不依赖设备）

```bash
cd YuRemote
JAVA=../toolchain/jdk/jdk-17.0.21.1+2/bin
$JAVA/javac -encoding UTF-8 -d verify/out -cp verify/json.jar \
  verify/shim/android/os/Build.java verify/shim/android/content/Context.java \
  verify/shim/android/net/wifi/WifiManager.java \
  app/src/main/java/com/yu/remote/ApiClient.java \
  app/src/main/java/com/yu/remote/MdnsResolver.java verify/src/GuardTest.java
$JAVA/java -cp "verify/out;verify/json.jar" GuardTest
```

期望输出：

```
fe80::1 -> normalize=http://fe80::1 | ApiException[0] 仅支持局域网 IPv4 地址，当前配置为 IPv6：fe80::1
[fe80::1]:8080 -> normalize=http://[fe80::1]:8080 | ApiException[0] 仅支持局域网 IPv4 地址，当前配置为 IPv6：[fe80::1]
2408:8207::1 -> normalize=http://2408:8207::1 | ApiException[0] 仅支持局域网 IPv4 地址，当前配置为 IPv6：2408:8207::1
192.168.3.240 -> normalize=http://192.168.3.240:8080 | 连通
```

---

## 四、实测结果

- 首次启动（`pm clear` 后冷启动）：地址 `http://aiassistance-v2.local:8080`，本机 `192.168.3.27 / 192.168.3.0/24 / 网关 192.168.3.1`，状态 `已停止`、模型已识别、`最后错误：无`
- 崩溃缓冲：`0` 条
- 日志中无 `MalformedURL` / `Inet6Address`
- IPv6 输入：三种写法均返回明确中文提示，无崩溃
- IPv4 直连 `192.168.3.240:8080` 仍正常连通（回归通过）
