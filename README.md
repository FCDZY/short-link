# 短链接服务（short-link）

基于 Spring Boot 4 + MyBatis-Plus + Redis + RocketMQ 的短链接服务，提供短链生成、302 跳转、PV/UV 访问统计、过期短链清理等能力。

## 功能特性

- **短链生成**：雪花算法生成全局唯一 ID，Base62 编码得到短码，并做长度、合法性校验。
- **创建去重**：同一原始 URL 在分布式锁内做二次查询，避免并发重复创建。
- **跳转加速**：布隆过滤器拦截不存在的短码，Redis 缓存热点映射，缓存空值/过期标记防穿透。
- **并发回源**：缓存未命中时按短码加 Redisson 分布式锁，双重检查后回源数据库。
- **限流**：基于 Redis Lua 脚本的滑动窗口，按客户端 IP 限制创建频率。
- **访问统计**：跳转链路只投递 MQ 消息不阻塞；消费端用 Redis `INCR` 记 PV、`Bitmap` 对用户 IP 去重记 UV。
- **异步解耦**：RocketMQ 异步投递访问事件，消费失败重试，超过重试次数进入死信队列。
- **幂等消费**：以消息 `msgId` 做 Redis `SETNX` 占位，防止重复消费重复计数。
- **定时落库**：定时任务把 Redis 中的 PV/UV 批量 upsert 到 MySQL，并记录任务执行日志。
- **过期清理**：定时任务分批扫描已过期短链并标记为过期状态。

## 技术栈

| 组件 | 版本 / 说明 |
| --- | --- |
| JDK | 21（虚拟线程） |
| Spring Boot | 4.1.1（Web、Validation、Scheduling） |
| MyBatis-Plus | 3.5.15 |
| MySQL | 8.x |
| Redis | 6.x（Lettuce 连接池） |
| Redisson | 分布式锁 / 限流组件 |
| RocketMQ | 4.9.x（rocketmq-spring-boot-starter） |
| 构建 | Maven |

## 项目结构

```
src/main/java/org/example/shortlink
├── common         统一响应体、返回码、异常处理、常量
├── config         MyBatis-Plus、定时任务配置
├── controller     短链创建、跳转、统计查询接口
├── domai          DTO（请求/响应）
├── domain         实体、MQ 消息体
├── mapper         MyBatis-Plus Mapper
├── mq             生产者、消费者、死信消费者
├── service        业务接口与实现
├── support        布隆过滤器、限流、统计、幂等、定时任务工具
├── task           过期清理、统计落库定时任务
└── uitl           Base62、雪花 ID 工具
src/main/resources
├── application.yml          主配置（敏感项全部走环境变量）
├── application.example.yml  配置模板
├── ShortLinkMapper.xml
└── ShortLinkStatisticsMapper.xml
```

## 快速开始

### 1. 环境要求

- JDK 21+
- Maven 3.9+
- MySQL 8.x、Redis 6.x、RocketMQ 4.9.x（需先启动 NameServer 与 Broker）

### 2. 初始化数据库

创建数据库 `shortlink`，并按实体字段建立三张表：

| 表名 | 用途 |
| --- | --- |
| `t_short_link` | 短链主表，保存短码、原始链接、过期时间、状态 |
| `t_short_link_statistics` | 按天统计表，保存短码 + 日期的 PV/UV |
| `t_scheduled_task_log` | 定时任务执行日志 |

### 3. 配置

所有敏感配置通过环境变量注入，可直接使用默认值本地启动，也可以：

```bash
# 方式一：环境变量
export DB_HOST=127.0.0.1
export DB_PASSWORD=your-password
export REDIS_HOST=127.0.0.1
export REDIS_PASSWORD=your-password
export ROCKETMQ_NAME_SERVER=127.0.0.1:9876
```

```yaml
# 方式二：本地私有配置 application-local.yml（已被 .gitignore 忽略）
spring:
  datasource:
    password: your-password
  data:
    redis:
      password: your-password
```

`application.example.yml` 只保留配置结构，可复制为 `application-local.yml` 后填写真实值。

### 4. 启动

```bash
# 开发环境
mvn spring-boot:run

# 打包运行
mvn clean package -DskipTests
java -jar target/*.jar
```

## 接口说明

### 创建短链

```
POST /short-link/create
Content-Type: application/json

{
  "originalUrl": "https://www.example.com/very/long/path?query=1",
  "expireTime": "2027-01-01 00:00:00"
}
```

`expireTime` 可选，不传表示永久有效。

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "shortCode": "aB3xK9",
    "shortUrl": "http://localhost:8080/s/aB3xK9",
    "originalUrl": "https://www.example.com/very/long/path?query=1",
    "expireTime": "2027-01-01 00:00:00"
  },
  "timestamp": 1735689600000
}
```

### 访问跳转

```
GET /s/{shortCode}
```

返回 `302` 重定向到原始链接，同时异步记录一次访问。

### 统计查询

```
GET /short-link/stats/{shortCode}?date=20260101
```

`date` 格式为 `yyyyMMdd`，不传默认查当天，返回该短链当天的 PV 与 UV。

## 环境变量

| 变量名 | 说明 | 默认值 |
| --- | --- | --- |
| `SERVER_PORT` | 服务端口 | `8080` |
| `DB_HOST` / `DB_PORT` | MySQL 地址与端口 | `127.0.0.1` / `3306` |
| `DB_NAME` | 数据库名 | `shortlink` |
| `DB_USERNAME` / `DB_PASSWORD` | MySQL 账号密码 | `root` / 空 |
| `REDIS_HOST` / `REDIS_PORT` | Redis 地址与端口 | `127.0.0.1` / `6379` |
| `REDIS_PASSWORD` / `REDIS_DATABASE` | Redis 密码与库号 | 空 / `0` |
| `ROCKETMQ_NAME_SERVER` | RocketMQ NameServer 地址 | `127.0.0.1:9876` |
| `ROCKETMQ_PRODUCER_GROUP` | 生产者组名 | `short-link-producer-group` |
| `SHORT_LINK_DOMAIN` | 短链前缀（跳转路径为 `/s/{shortCode}`） | `http://localhost:8080/s` |

## 配置项

业务参数均带默认值，可在 `application.yml` 或 `application-local.yml` 中覆盖：

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `short-link.default-expire-days` | `30` | 未指定过期时间时的默认有效期（天） |
| `short-link.cache.ttl-seconds` | `3600` | 短链映射缓存 TTL（秒） |
| `short-link.cache.null-ttl-seconds` | `60` | 空值/过期标记缓存 TTL（秒） |
| `short-link.rate-limit.create-per-minute` | `30` | 单 IP 每分钟创建上限 |
| `short-link.lock.wait-time-ms` | `3000` | 分布式锁等待时间（毫秒） |
| `short-link.lock.lease-time-ms` | `10000` | 分布式锁租约时间（毫秒） |
| `short-link.cache.bloom.expected-insertions` | `1000000` | 布隆过滤器预估元素数 |
| `short-link.cache.bloom.false-probability` | `0.01` | 布隆过滤器误判率 |

## 说明

- 仓库中不含任何真实的主机地址、账号与密码，请通过环境变量或本地配置文件提供。
- 本地私有配置、`.env`、构建产物与 IDE 配置均已在 `.gitignore` 中忽略。
