# MCP Monorepo

个人 MCP monorepo，基于 pnpm workspace。

## Packages

- `packages/weather-mcp`: 天气预报 MCP
- `packages/xiaocan-workflow-mcp`: 小蚕霸王餐 MCP — 搜索店铺、抢单、订单管理、本地流程跟踪

## 快速开始

```bash
pnpm install
cp .env.example .env   # 编辑 .env 填入你的凭据
```

## Weather MCP

```bash
pnpm start:weather
# SSE: http://localhost:7777/mcp
```

## XiaoCan MCP

```bash
pnpm start:xiaocan
# SSE: http://localhost:7788/mcp
```

生产启动不会监听源码变化。开发时需要热重载可执行：

```bash
pnpm dev:xiaocan
```

没有安装 pnpm 时，可单独安装并启动 workflow 包：

```bash
cd packages/xiaocan-workflow-mcp
npm install
npm run start
```

### 环境变量（单账号回退）

从仓库根目录执行 `pnpm start:xiaocan` 时，在 `mcp/.env` 配置；若直接进入
`packages/xiaocan-workflow-mcp` 执行 `npm run start`，则在该 package 目录的 `.env`
配置（程序按当前工作目录加载 `.env`）：

| 变量 | 必填 | 说明 |
|------|------|------|
| `XIAOCAN_TOKEN` | 是* | 小蚕 JWT token（X-Sivir），抓包获取 |
| `XIAOCAN_USER_ID` | 是* | 用户 ID（X-Vayne） |
| `XIAOCAN_SILK_ID` | 是* | 设备标识（x-Teemo） |
| `XIAOCAN_CITY_CODE` | 否 | 默认城市代码，默认 310100（上海） |
| `XIAOCAN_LAT` | 否 | 默认纬度 |
| `XIAOCAN_LNG` | 否 | 默认经度 |

`*` 仅表示没有使用 `xiaocan-login` 或 bridge 的 per-request `auth` 时，
这三个值需要一起提供。环境变量和 `~/.xiaocan-mcp/auth.json` 是单账号
回退凭据；不要把它们当作多用户配置存储。环境变量在 MCP 进程首次加载时
读取，修改后需要重启进程。

不填 env 也可以通过 `xiaocan-login` 工具在会话中设置，持久化到 `~/.xiaocan-mcp/auth.json`。

### 工具列表

**小蚕 API 工具（调用真实 RPC 接口）：**

| 工具 | 说明 |
|------|------|
| `xiaocan-search-stores` | 搜索附近可抢单店铺，返回距离/返现/名额/评价要求 |
| `xiaocan-get-promotion-detail` | 查看活动详情（美团/饿了么/京东各平台） |
| `xiaocan-grab-order` | 抢单 |
| `xiaocan-get-orders` | 已抢订单列表 |
| `xiaocan-search-address` | 搜索地址获取坐标和 cityCode |
| `xiaocan-login` | 设置/持久化登录凭据 |
| `xiaocan-login-status` | 查看登录状态 |

**本地流程跟踪工具：**

| 工具 | 说明 |
|------|------|
| `create-workflow` | 创建流程记录 |
| `list-workflows` | 列出所有流程 |
| `get-workflow` | 查看流程详情 |
| `update-workflow` | 更新流程字段 |
| `advance-workflow` | 推进状态 |
| `next-action` | 下一步建议 |
| `review-notes-draft` | 评价草稿 |

### Java 监控自动抢单桥接

Java 项目的指定门店监控可在显式开启后调用 MCP 的 loopback bridge：

```text
POST http://127.0.0.1:7788/internal/xiaocan/grab-order
```

请求默认只包含 `requestId`、`promotionId`、坐标、`cityCode` 和
`storePlatform`。为支持账号级配置，bridge 也接受可选的请求级 `auth`：

```json
{
  "requestId": "monitor-42:118912249:2:<activation-run-uuid>",
  "accountId": 42,
  "promotionId": 118912249,
  "lat": 30.676992,
  "lng": 103.885092,
  "storePlatform": 2,
  "cityCode": 510115,
  "auth": {
    "token": "<X-Sivir>",
    "userId": 123456,
    "silkId": 987654321,
    "cityCode": 510115
  }
}
```

`accountId` 是 Java 应用的本地用户 ID，用于幂等隔离；`auth` 的四个字段
分别对应 `X-Sivir`、`X-Vayne`、`x-Teemo` 和城市码；
`auth` 省略时仍使用 MCP 的 env/auth.json 回退凭据。请求级凭据只在本次
RPC 中使用，不会调用 `setAuth` 或覆盖全局 AuthStore。MCP 自己执行真实
`GrabPromotionQuota`，bridge 响应、日志和幂等指纹都不会包含 JWT；指纹只
包含 `accountId` 与 `userId`/`silkId` 账号身份。Java 侧应在发送请求时使用当前登录用户的
凭据，并确保请求经过 loopback 或 `X-Bridge-Token` 保护。
配置 `XIAOCAN_MCP_BRIDGE_TOKEN` 后，`/internal/xiaocan/grab-order`、`/mcp` 和
`/mcp-messages` 三个入口都必须携带 `X-Bridge-Token`；MCP 客户端也要为 SSE GET
和消息 POST 配置该请求头。将 `MCP_HOST` 绑定到非本机地址时必须配置该 token，
并通过 HTTPS 传输，避免请求级小蚕凭据以明文经过网络。bridge 本身不自动重试；它在当前进程内按
`requestId` 缓存 48 小时的成功结果和“结果未知”状态。上游明确拒绝的确定失败不缓存，Java 监控会在
配置的检测间隔后重试；超时、断连或畸形响应可能发生在上游已创建订单之后，因此会返回
`GRAB_OUTCOME_UNKNOWN`。Java 必须持久化该状态并暂停任务，用户先通过最近订单确认后才能手动重新启用。

Java 为每次启用周期生成独立的 `runId`，因此新配置的完整 requestId 为
`monitor-{configId}:{promotionId}:{platform}:{runId}`。手动重新启用会换一个
`runId`；旧数据库行在首次编辑/重新启用前仍兼容三段 requestId。MCP 缓存只存在于
当前进程，跨进程/重启后的成功和结果未知保护由 Java 的持久化抢单记录承担。

未携带 `auth` 的旧请求仍然使用 bridge 进程的单账号回退凭据；多用户场景
必须为每个请求携带对应账号的 `accountId` 和 `auth`，不能让不同用户共用
同一组回退凭据。

Java 侧还应设置 `XIAOCAN_MCP_OWNER_USER_ID`（填 Java 数据库里的本地用户
ID，不是抓包 header 的 `X-Vayne`/小蚕 userId），只允许对应用户开启自动抢单；
未设置时自动抢单会 fail-closed，不会调用真实接口。

返回的 `promotionOrderId` 表示配额订单已创建；`warning` 可能表示附加红包
不可用。bridge 不会下外卖单、付款或提交评价。

#### 查看最近小蚕订单

Java 前端的“最近订单”页面通过同一个受保护 bridge 读取订单列表：

```text
POST http://127.0.0.1:7788/internal/xiaocan/orders
```

请求体支持 `orderStatus`（默认 `99` 表示全部）、`limit`（默认 20，最大
100）、`offset`，以及可选的请求级 `auth`。凭据只允许放在 JSON body，不能
放在 URL 查询参数中：

```json
{
  "accountId": 42,
  "orderStatus": 99,
  "limit": 20,
  "offset": 0,
  "auth": {
    "token": "<X-Sivir>",
    "userId": 123456,
    "silkId": 987654321,
    "cityCode": 510115
  }
}
```

成功响应只返回订单的白名单投影，不包含 token、请求头或原始 RPC payload：

当上游提供带明确单位的 `store_platform_order_money`/`user_rebate` 字段时，
响应中的 `orderAmount`/`cashbackAmount` 已换算为元；旧版未标注单位的通用
字段会保持原值，避免猜测金额单位。

```json
{
  "success": true,
  "code": "OK",
  "source": "request",
  "authStatus": {
    "configured": true,
    "valid": true,
    "source": "request",
    "reason": "upstream_ok"
  },
  "total": 1,
  "orders": [
    {
      "promotionOrderId": 91001,
      "orderIdStr": "XC-ORDER-91001",
      "storeName": "示例店",
      "status": 2,
      "createdAt": "2025-01-01T00:00:00.000Z",
      "createTime": 1735689600,
      "orderAmount": 1999,
      "cashbackAmount": 800,
      "promotionId": 81001,
      "platform": 2
    }
  ]
}
```

`MCP_AUTH_UNAVAILABLE`（HTTP 503）表示没有完整凭据；
`XIAOCAN_AUTH_INVALID`（HTTP 401）表示上游明确拒绝 token，通常需要重新
配置；`XIAOCAN_TIMEOUT`（HTTP 504）或 `UPSTREAM_ERROR`（HTTP 502）表示
暂时无法判断 token 是否有效。所有响应都带 `authStatus`，其中
`valid: null` 表示网络/上游故障导致状态未知。该接口只读，不会创建或修改
订单。

### 数据存储

- 工作流记录：`./data/workflows.json`（gitignore）
- 登录凭据：`~/.xiaocan-mcp/auth.json`（仅 `xiaocan-login` 工具写入）

### 抓包获取凭据

用 Proxyman/Charles 抓小蚕 App 请求，从任意一个 `/rpc` 请求的 header 中复制：
- `X-Sivir` → `XIAOCAN_TOKEN`
- `X-Vayne` → `XIAOCAN_USER_ID`
- `x-Teemo` → `XIAOCAN_SILK_ID`
