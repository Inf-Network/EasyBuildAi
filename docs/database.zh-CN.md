# 数据库配置与迁移

数据库沿用 McGis 的 `DatabaseHelper` + Exposed 模式，通过 `database.url`、`username` 和 `password` 配置连接。Exposed 根据完整 JDBC URL 选择驱动和方言，插件随包提供 SQLite 和 PostgreSQL 驱动。

默认配置使用 SQLite，`${dataFolder}` 会替换为插件数据目录的绝对路径。默认数据文件仍为 `plugins/EasyBuildAi/easybuildai.db`。

```yaml
database:
  url: 'jdbc:sqlite:${dataFolder}/easybuildai.db'
  username: ''
  password: ''
```

从旧配置升级时，将 `type` 和 `file` 换成对应的 JDBC URL。使用旧版自定义 SQLite 文件名时，把它填到 `jdbc:sqlite:${dataFolder}/` 后。使用 PostgreSQL 时，在原地址前加上 `jdbc:postgresql://`。切换数据库不会复制已有历史。

```yaml
database:
  url: 'jdbc:postgresql://localhost:5432/easybuildai?sslmode=disable'
  username: easybuildai
  password: '替换为实际密码'
```

管理员预先创建数据库与角色，并授予该角色建表、读写与序列权限。远程部署按实际环境配置
PostgreSQL 的 TLS 参数。每个游戏服使用独立数据库，避免多个运行实例同时维护同一份内存快照。
数据库不可用或迁移失败时插件不会开放施工；不自动回退到另一种存储。

`storage/DatabaseHelper.kt` 初始化数据库连接，`BuildTables.kt` 用 Exposed 定义表。
`construction/BuildDatabase.kt` 通过 Exposed 事务完成写入，只在提交成功后发布新的内存快照，
游戏主线程查询会话和任务时不执行远程数据库查询。会话、计划、任务、checkpoint 和请求去重记录
保存在带 `ebai_` 前缀的表中；删除及关联历史清理在同一事务完成，并写入审计记录。
schema 版本保存在 `ebai_metadata`，不识别的版本拒绝加载。

玩家 AI 扩区授权保存在 `ebai_objects` 的 `ai-expansion` 记录中，以玩家 UUID 为键，
保存开关和授权版本，默认关闭。授权记录独立于工程保存，工程删除与历史清理后继续保留。
切换开关和扩区保存共用数据库事务锁，审批期间授权版本发生变化时拒绝原扩区请求。

首次启动分别导入 `plugins/EasyBuildAi/player-keys.properties` 中已确认的玩家公钥和
`sessions.properties` 中的旧施工会话。每类记录和它的导入标记在同一事务提交。原文件作为备份保留，
之后配对、撤销和会话变更都写入数据库。已经导入的记录不会重复导入，撤销的公钥不会在重启后恢复。
服务器的 `ebai_pairing_keys` 表保存公钥和绑定版本。MCP 客户端的签名私钥仍由客户端本地保管。
备份与恢复应同时考虑数据库和需要保留的 Minecraft 世界。

自动化默认使用文件 SQLite 的 Exposed 后端，不会连接生产库。
PostgreSQL 集成测试需要专用、可清理的数据库，角色名为 `ebai_test`，密码为空，地址通过
`EBAI_TEST_PG_URL=127.0.0.1:端口/测试数据库` 传入：

```sh
./gradlew test postgresIntegration constructionIntegration
```

`postgresIntegration` 验证实际 PostgreSQL 的事务回滚、重启读取、请求去重和关联删除。
`constructionIntegration` 启动实际 MCP stdio 和签名 HTTP 接口，使用 PostgreSQL 与模拟世界验证施工链路。
不设置测试地址时普通 `test` 跳过 PostgreSQL 测试；两个显式集成任务则要求设置地址。
