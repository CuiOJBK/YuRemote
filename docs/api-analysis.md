# YU v2 控制台「启动 / 停止」接口抓包分析报告

抓包目标：`http://192.168.3.144:8080/#/dashboard`（YU v2 控制台）
抓包时间：2026-11-27 22:05–22:07
设备固件：`v2.385` / 后端 `nginx` 反向代理

---

## 一、结论速览

| 操作 | 方法 | 完整 URL | 请求体 | 鉴权字段 |
|---|---|---|---|---|
| 启动实时推理 | POST | `http://192.168.3.144:8080/api/control/start` | 无（`Content-Length: 0`） | **无 Cookie、无 Token、无 Authorization** |
| 停止实时推理 | POST | `http://192.168.3.144:8080/api/control/stop` | 无（`Content-Length: 0`） | 同上 |
| 状态回读 | GET | `http://192.168.3.144:8080/api/state` | — | 同上（控制台每 1500 ms 轮询一次） |

两个按钮共用同一个处理函数，仅在 `shouldStop` 判定处切换路径：

```js
// static/app.js:16245  startButton 的 click 处理
const path = shouldStop ? "/api/control/stop" : "/api/control/start";
const nextRuntime = await api(path, { method: "POST" });
```

`shouldStop = runtime.running || runtime.status === "starting" || runtime.status === "reconnecting"`。
即同一个物理电源键在「已运行」时点一次发 stop，在「已停止/故障」时点一次发 start。UI 上的红/绿配色与文案只是状态渲染结果，接口本身没有 toggle 端点。

---

## 二、启动请求原始报文

### 请求

```http
POST /api/control/start HTTP/1.1
Host: 192.168.3.144:8080
Accept: */*
Accept-Language: zh-CN,zh;q=0.9
Origin: http://192.168.3.144:8080
Referer: http://192.168.3.144:8080/
User-Agent: Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36
Content-Length: 0
```

- **查询参数**：无
- **请求体**：无
- **Cookie**：无（响应全程未下发 `Set-Cookie`，服务端不建立会话）
- **Token / Authorization / CSRF**：无
- `Origin` / `Referer` 是浏览器对同源 `fetch` 自动附加的头，回放时任意值均可，服务端不校验（去掉这两个头同样返回 200）

### 响应

```http
HTTP/1.1 200 OK
Server: nginx
Content-Type: application/json
Content-Length: 4799
Connection: keep-alive
```

```json
{
  "ok": true,
  "data": {
    "running": false,
    "status": "starting",
    "selected_model_id": "ty_v11s_320",
    "detection": { "model_loaded": false, "inference_fps": 240.0, "inference_ms": 9.29 },
    "license": { "valid": true, "status": "active" },
    "last_error": "",
    "updated_at_ms": 1795788366698
  }
}
```

注意：`POST` 返回的是**运行时状态对象本身**，不是整包状态；`status` 此时为 `starting`、`running` 仍为 `false`，真实运行需再轮询 `/api/state` 确认（实测约 1 秒后 `running=true`、`model_loaded=true`、约 166–240 fps）。

---

## 三、停止请求原始报文

```http
POST /api/control/stop HTTP/1.1
Host: 192.168.3.144:8080
Accept: */*
Origin: http://192.168.3.144:8080
Referer: http://192.168.3.144:8080/
Content-Length: 0
```

```json
{ "ok": true, "data": { "running": false, "status": "stopped", ... } }
```

与启动请求结构完全一致，仅路径不同 —— **对应关系：`/api/control/start` ↔ `/api/control/stop`，其余全同**。

---

## 四、状态回读（App 状态反馈的数据源）

`GET /api/state` 返回整包状态，运行时数据在 `data.state`：

| 界面字段 | JSON 路径 | 实测样例 |
|---|---|---|
| 运行状态 | `data.state.running` / `data.state.status` | `true` / `running` |
| 模型名 | `data.state.detection.model_name` | `TY_v11s_320.rknn` |
| 推理帧率 | `data.state.detection.inference_fps` | `240` |
| 单帧耗时 | `data.state.detection.inference_ms` | `8.8` |
| 采集帧率 | `data.state.capture.capture_fps` | `240` |
| 端到端延迟 | `data.state.latency.preprocess_to_track_ms` | `9.1` |
| 授权 | `data.state.license.valid` | `true` |
| 最后错误 | `data.state.last_error` | `""` |

前端轮询周期：`initLiveStatePolling()` 中固定 `1500 ms`。App 采用同周期。

---

## 五、错误与异常形态

| 场景 | 实测响应 | 处理建议 |
|---|---|---|
| 用 GET 打 control 端点 | `405 METHOD NOT ALLOWED`，`Allow: OPTIONS, POST`，响应体是 **text/html** 错误页 | 必须用 POST；解析失败时以 HTTP 码为准 |
| 业务失败 | `{"ok": false, "error": "..."}`（HTTP 200/4xx 均可能出现） | 以 `ok === false` 为准，不能只看状态码 |
| 授权失效 | `401` + 错误文案（`未激活 / 已过期 / 已撤销 / 设备被冻结` 等） | 前端会跳激活页；App 应提示「未激活」 |
| 地址不可达 | 无响应 | 连接超时 4 s、读超时 8 s，给出中文提示 |

`api()` 的判定逻辑即 `!response.ok || data.ok === false` 两者任一成立都算失败：

```js
if (!response.ok || data.ok === false) { throw new Error(data.error || `HTTP ${response.status}`); }
```

---

## 六、为什么不需要鉴权

- 服务端为局域网直连（`nginx` 反代到本机推理服务），**不签发会话 Cookie**，也**不接受**自定义 Token；
- 控制台本身没有登录页，只有「设备授权」状态（`license.valid`），授权校验发生在 `/api/control/*` 内部而非 HTTP 层；
- 因此 App 只要与设备处于同一局域网，直接 `POST` 两个路径即可，无需携带任何凭证。若后续固件升级引入鉴权，只需在 `ApiClient.request()` 里补一个请求头即可，接口封装已预留单点。

---

## 七、App 侧的接口映射

| App 动作 | 实现位置 | 实际请求 |
|---|---|---|
| 点「启动」 | `MainActivity.perform(true)` → `ApiClient.start()` | `POST /api/control/start` |
| 点「停止」 | `MainActivity.perform(false)` → `ApiClient.stop()` | `POST /api/control/stop` |
| 状态刷新 | `pollTask`（1500 ms）→ `ApiClient.state()` | `GET /api/state` |

请求头由 `ApiClient` 统一设置：`Accept: application/json, */*`、`User-Agent: YuRemote/1.0 (Android …)`、`Origin`、`Referer`，POST 使用 `setFixedLengthStreamingMode(0)` 复刻浏览器的 `Content-Length: 0` 空体请求。

---

## 八、真机验证记录（NX629J / Android 11）

1. 启动点击 → 界面 `运行中`，性能行 `推理 240 帧/秒 · 8.8 ms · 采集 240 帧/秒 · 端到端 9.1 ms`，日志 `启动成功 · status=starting`（见 `docs/img/02-running.png`）；
2. 停止点击 → 界面 `已停止`，日志 `停止成功 · status=stopped`（见 `docs/img/03-stopped.png`）；
3. 服务端复核：`GET /api/state` → `running=false, status=stopped`，与 App 显示一致。

---

## 九、追加发现：Origin/Referer 必须与 Host 一致（403 案例）

v1.2 把默认地址改成主机名 `http://aiassistance-v2.local:8080` 后，启动按钮报：

```
启动失败 [403] 请从设备控制台页面执行此操作
```

原因是**安卓不解析 `.local`**，App 先用 mDNS 把主机名解析成 IP 再连接，于是：

| | 实际值 |
|---|---|
| TCP 连接目标 | `192.168.3.240:8080` |
| `Host`（由 URL 自动生成） | `192.168.3.240:8080` |
| `Origin` / `Referer`（照抄 baseUrl） | `http://aiassistance-v2.local:8080` |

设备端把 Origin 与 Host 对比，判为跨站请求，直接 403。curl 复现（用 stop 端点，无副作用）：

```bash
# Origin 写主机名、实际连 IP → 403
curl -X POST -H "Origin: http://aiassistance-v2.local:8080" \
     -H "Referer: http://aiassistance-v2.local:8080/" \
     http://192.168.3.240:8080/api/control/stop
# {"error": "请从设备控制台页面执行此操作", "ok": false}

# Origin 与连接地址一致 → 200
curl -X POST -H "Origin: http://192.168.3.240:8080" \
     -H "Referer: http://192.168.3.240:8080/" \
     http://192.168.3.240:8080/api/control/stop
# {"ok": true, ...}

# 不带 Origin（curl 默认）→ 200
```

**结论**：`Origin` / `Referer` 必须与真实连接的 `Host` 保持一致，否则返回 403。App 侧已改为用解析后的端点（IP:port）生成这两个头，主机名只用于界面显示与解析。

---

## 十、切换模型接口（v1.3 新增功能）

网页端 `applySelectedModel()` 调用的是：

```js
POST /api/models/select
Content-Type: application/json
{"model_id": "<模型 id>"}
```

实测（curl，Origin 与连接地址一致）：

```bash
curl -X POST -H "Content-Type: application/json" \
     -H "Origin: http://192.168.3.240:8080" -H "Referer: http://192.168.3.240:8080/" \
     -d '{"model_id":"cf-v11-320"}' http://192.168.3.240:8080/api/models/select
# 200，返回 data.config（含新的 model_id）、data.model、data.applied_preset
```

要点：

- 模型清单来自 `GET /api/state` 的 `data.models[]`，每项有 `id` / `display_name` / `game_profile` / `enabled`；
- **当前模型要看 `data.config.model_id`**，不能看 `data.state.detection.model_name`——停止状态下后者是上一次加载的模型，切换后不会立刻变；
- 切换在设备端立即生效：下次「启动」就会用新模型加载（实测切到 7-wa-v26s-256x 后启动，推理 238 帧/秒）。

---

## 十一、电源控制接口

网页端 `rebootSystemButton` / `poweroffSystemButton` 调用：

```js
POST /api/system/reboot     // 重启
POST /api/system/poweroff   // 关机
```

两个都是空请求体，先 `confirm()` 再发；Origin/Referer 需与 Host 一致（否则 403）。

实测重启时间线（PC 每 2 秒探测）：

```
16:58:58 200     指令前
16:59:05 000     掉线
16:59:15 000     仍在重启
16:59:23 503     控制台服务启动中
16:59:27 200     恢复
```

掉线约 20–25 秒，App 期间显示「等待设备重新连接」，恢复后自动回到正常界面。

关机实测：指令下发后 HTTP 无响应、ICMP 100% 丢包，设备彻底断电，**只能手动按电源键上电**。

App 侧两个必须处理的点：
- 指令下发后作废在途状态响应（`generation++`），否则关机前发出的 `/api/state` 会把「设备已关机」覆盖回旧状态；
- 过渡期（`powerTransition`）内不触发自动适配，避免对着一台已关机的设备狂扫 254 台主机。
