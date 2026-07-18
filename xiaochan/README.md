## 小蚕
使用spring boot + vue3开发
## tips
- 浏览器收藏网址时直接带上token参数，会自动识别，避免token丢失,例如：http://xxxx.com/?token=xxxxxxxxx

## 自动抢单部署

首次安装可以执行 `ddl.sql`。已有数据库请先执行
`migrations/001_auto_grab_monitor.sql`，该脚本只新增字段/表，不会删除用户、地址、监控或通知历史。

需要 JDK 17、MySQL 8+ 和 Node.js。推荐按以下顺序启动：

1. 在 `mcp` 目录配置并启动 MCP bridge（默认 `127.0.0.1:7788`）。
2. 在本目录执行 `mvn spring-boot:run` 启动 Java API（默认 `10234`）。
3. 在 `xiaocan-front` 目录执行 `npm run dev` 启动前端（默认 `5173`）。

已有数据库不要重新执行 `ddl.sql`，只执行迁移脚本。Java 的数据库连接由
`MYSQL_HOST`、`MYSQL_PORT`、`MYSQL_DB`、`MYSQL_USER`、`MYSQL_PASSWORD` 控制。

Java 自动抢单还需要设置 `XIAOCAN_MCP_URL`、`XIAOCAN_MCP_BRIDGE_TOKEN`（非回环部署时）
以及 `XIAOCAN_MCP_OWNER_USER_ID`。最后一个变量必须填写 Java 数据库中的本地用户 ID；留空会安全地关闭真实抢单。
小蚕的 X-Sivir/X-Vayne/x-Teemo 凭据可在登录后的“小蚕配置”页面按用户保存；
账号页的城市和坐标是可选回退值，监控配置中的地址优先。非本机 MCP 地址必须使用 HTTPS
或其他受保护的内网通道，避免凭据在 HTTP 请求体中明文传输。

自动抢单配置不使用 cron、开始/结束小时或运行星期：启动时间为空时保存后立即执行，
明确失败或无匹配时按检测间隔重试（默认 30 分钟，1-1440 分钟），成功创建订单后自动停用。
如果 MCP 返回 `GRAB_OUTCOME_UNKNOWN`，或 Java 发起 bridge 请求后发生超时/断连，系统会将账本记为
`UNKNOWN` 并安全停用当前任务；此时必须先在“小蚕配置”中查看最近订单，确认没有重复订单后再手动启用。
只有手动重新启用才会开始新的周期。普通通知配置不填 cron 时仍按原有时间窗口执行：
指定门店/关键字在每小时 `:00`、`:30` 检查，最低实付在每小时 `:45` 检查。

登录后“小蚕配置”页面的“最近订单”按钮调用 `GET /api/xiaocan/orders`，
返回最近小蚕订单的白名单投影以及 `code`、`configured`、`authenticated`、
`autoGrabAuthorized` 诊断字段。`XIAOCAN_AUTH_INVALID` 表示上游明确拒绝了
小蚕 token；`OWNER_ALLOWLIST_EMPTY`/`OWNER_USER_MISMATCH` 表示订单查询可用，
但 Java 的自动抢单部署白名单尚未允许当前本地用户。响应不会返回 token 或原始 RPC 数据。
## [前端 github](https://github.com/lyrric/xiaocan-front)
## 更新记录
- 2026年7月15日
 - 同门店活动折叠显示
 - 可快速搜索美团赏金的活动信息
 - 增加了小蚕-美团赏金的活动信息
- 2026年7月10日 支持corn表达式（未测试）
- 2026年7月7日 
  - 运行了一段时间，未发现恶性BUG
  - 增加了门店关键字监控配置
- 2026-04-20 基本完成，待测试.
- 2026-04-17 重构中，全采用全后端分离，支持H5，改动较大
- 2025年 小蚕有ip检测机制，用了接口请求后，过一段时间后，ip会被封禁，app也会无法使用，用代理可能避免这个问题。
- 2025年8月30日 ip检测机制应该是判断有没有调用其它接口，优化后目前运行了两天暂时未被block。
- 2025年9月21日 取消了轮训和通知，加入了新的页面，可以手动查询活动列表。后期可能会做更加复杂的轮训推送。
- 2025年9月22日 优化了列表，搜索使用官方的搜索接口。不排序则使用官方的分页接口。其它情况获取一批次的数据，手动排序过滤
- 2025年9月23日 添加了活动可抢通知功能，每十分钟检测一次，新增了通知管理页面。
- 2025年9月24日 
    - 添加了自定义通知功能，支持金额差小于指定数值的活动通知，每30分钟检测一次。
    - 优化了不同规则的通知逻辑。
- 2025年11.21 移除不必要的接口调用，修改获取门店列表接口
- 2025年11.25 X-Nami采用算法生成不再固定。

## 注意
- 小蚕有检测机制，调用频率过高会被腾讯云WAF拦截，会被封禁几个小时（奇怪的是封禁时间内使用登录信息去访问又是可以的）。
- spt来源：[WxPusher消息推送平台](https://wxpusher.zjiecode.com/docs/#/)
- promotion_id活动id，同一个门店的promotion_id，每天是不一样的。
## todo
- [x] 通知提醒模式1：指定门店活动提醒
- [x] 通知提醒模式2：自定义通知例如：金额差小于指定数值的  
- [x] 自动抢单活动监控（手动启用后执行）
- [x] 通知历史  
- [ ] 以及再次通知
## 小蚕加密逻辑
请求头有几个参数值得注意。
- 新增了Header头校验X-Platform:mini
- X-Garen：毫秒时间戳
- servername：调用服务名
- methodname：调用方法名称
- X-Nami：好像没什么意义，固定或者随机生成均可
- X-Ashe: 加密参数，加密逻辑为
  - 将serverName + "." + methodName相加，得到字符串A。
  - 将字符串A转换为小写得到字符串B。
  - 将字符串B进行MD5加密得到字符串C。
  - 字符串C + X-Garen + X-Nami得到字符串D。
  - 将字符串D进行MD5加密得到字符串E，E即为X-Ashe的值。
## 截图
### 活动列表页
![image](images/index.png) 
### 地址管理
![image](images/location.png)
### 通知管理
![image](images/monitor-list.png)
![image](images/monitor-list-task.png)
### 推送记录
![image](images/push-store.png)
