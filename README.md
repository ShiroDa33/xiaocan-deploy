# Xiaocan Deploy

小蚕前端、Java 后端、MCP bridge 和 MySQL 8 的单机 Docker Compose 部署。

## 服务结构

```text
浏览器 -> Nginx frontend -> /api -> Java :10234
                                      |-> MySQL :3306
                                      `-> MCP 127.0.0.1:7788
```

Java 和 MCP 共享网络命名空间。MCP 只监听该命名空间的回环地址，MySQL、
Java 和 MCP 都不发布宿主机端口。前端默认只绑定 VPS 的
`127.0.0.1:8080`，配置域名和 HTTPS 前不要改成公网 HTTP。

Redis 当前不是运行依赖。Java 必须保持单实例，因为验证码和部分运行期互斥
仍使用 JVM 内存。

## Hermes Agent 部署约束

部署 Agent 应遵守以下边界：

- 不修改或删除 VPS 原有宿主机 MySQL；本项目使用独立 Compose 数据卷。
- 不执行 `docker compose down -v`，不向公网发布 `3306/10234/7788`。
- 不把真实 `.env`、SQL 备份、Token、`auth.json` 或日志提交回 GitHub。
- 没有用户单独提供的数据库备份时，只能初始化空库，不要从 Git 仓库寻找
  生产数据，也不要猜测旧库迁移状态。
- 部署验收保持所有监控停用，只调用页面和只读接口，不调用真实抢单 RPC。
- 没有域名和 HTTPS 时保持 `WEB_BIND_ADDRESS=127.0.0.1`，通过 SSH 隧道访问。

## VPS 准备

需要 64 位 Linux、Docker Engine 和 Docker Compose plugin。建议至少 2 GB
内存和 10 GB 可用磁盘。防火墙只需开放 SSH；配置域名和 HTTPS 后再开放
`80/443`，不要开放 `3306`、`10234` 或 `7788`。

```bash
git clone https://github.com/ShiroDa33/xiaocan-deploy.git
cd xiaocan-deploy
cp .env.example .env
chmod 600 .env
```

编辑 `.env`，为两个 MySQL 密码和 `XIAOCAN_MCP_BRIDGE_TOKEN` 分别生成
新的随机值。例如：

```bash
openssl rand -hex 32
```

不要把 `.env`、数据库备份、`auth.json` 或日志提交到 Git。

启动前先做配置预检：

```bash
docker compose --env-file .env config --quiet
```

## 导入当前数据库

数据库包含本站 Token、小蚕 X-Sivir 和抢单幂等账本，备份文件必须视为密钥。
在本机使用交互式密码提示导出，文件放在仓库外：

```bash
mysqldump -h 127.0.0.1 -u root -p \
  --single-transaction --routines --triggers \
  --default-character-set=utf8mb4 --databases xiaocan \
  --result-file=xiaocan-backup.sql
```

将文件通过 `scp` 传到 VPS 的受限目录，然后只启动 Compose MySQL：

```bash
chmod 600 /root/xiaocan-backup.sql
docker compose up -d mysql
docker compose ps
docker compose exec -T mysql sh -c \
  'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD"' \
  < /root/xiaocan-backup.sql
```

`xiaochan/ddl.sql` 只会在全新空数据卷第一次初始化时运行。它包含
`DROP TABLE`，不得手动用于升级已有数据库。项目中的
`migrations/001_auto_grab_monitor.sql` 才是旧库的非破坏性升级脚本。

## 启动与检查

确认导入完成且所有监控任务保持停用，然后构建并启动：

```bash
docker compose up -d --build
docker compose ps
docker compose logs --tail=100 backend mcp frontend
curl -I http://127.0.0.1:8080/
```

Java 会等待 MCP 的 `127.0.0.1:7788` 就绪后再启动。若 frontend 长时间未
启动，先查看 `docker compose ps` 和 `docker compose logs backend mcp`；
这种等待是故障时的安全停机行为，不要通过删除 `WAIT_FOR_MCP` 绕过。

在本机建立 SSH 隧道后访问 `http://127.0.0.1:8080`：

```bash
ssh -L 8080:127.0.0.1:8080 root@23.80.82.250
```

部署健康检查和验收只能调用普通页面或只读接口，不能用真实
`GrabPromotionQuota` 验证服务。自动抢单授权用户默认为本站用户 `2`；启用
监控前先在“小蚕配置”中确认最近订单和授权状态。

## 更新

```bash
git pull --ff-only
docker compose up -d --build --force-recreate backend mcp frontend
docker compose ps
```

后端和 MCP 是一组共享网络命名空间的侧车，更新或重启时必须一起重建。

## 备份

下面的备份文件仍然包含明文凭据，不得放进仓库：

```bash
mkdir -p /root/xiaocan-backups
chmod 700 /root/xiaocan-backups
docker compose exec -T mysql sh -c \
  'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --databases "$MYSQL_DATABASE"' \
  | gzip > "/root/xiaocan-backups/xiaocan-$(date +%F-%H%M%S).sql.gz"
chmod 600 /root/xiaocan-backups/*.sql.gz
```

## 回滚

应用回滚只切回之前的 Git 提交，再一起重建 `backend`、`mcp` 和
`frontend`。不要执行 `docker compose down -v`，它会删除 Compose MySQL
数据卷。VPS 原有宿主机 MySQL 不属于本 Compose，不会在部署或回滚时修改。
