# 数据库配置与迁移

P3 按 McGis 的 `DatabaseHelper` + Exposed 模式组织持久化，默认使用 SQLite，可选 PostgreSQL。
缺省或未填写 `database.type` 时使用 SQLite，文件为 `plugins/EasyBuildAi/easybuildai.db`。
保留 DatabaseHelper + Exposed 模式，不需要安装数据库服务。旧配置即使存在 PostgreSQL 的 url/用户名，
只要没有显式设置 type，也会使用 SQLite。切换数据库不会自动复制原数据库中的历史。

```yaml
database:
  type: sqlite
  file: easybuildai.db
```

SQLite 文件必须位于插件数据目录内，关闭服务端后备份该文件。使用 PostgreSQL 时显式设置
`type: postgresql`，连接字段继续参考 McGis。`database.url` 不包含 `jdbc:postgresql://` 前缀，用户名、密码分开配置：

```yaml
database:
  type: postgresql
  url: localhost:5432/easybuildai?sslmode=disable
  username: easybuildai
  password: '替换为实际密码'
```

管理员预先创建数据库与角色，并授予该角色建表、读写与序列权限。远程部署按实际环境配置
PostgreSQL 的 TLS 参数。每个游戏服使用独立数据库，避免多个运行实例同时维护同一份内存快照。
数据库不可用或迁移失败时插件不会开放施工；不自动回退到另一种存储。

`storage/DatabaseHelper.kt` 负责连接与关闭，`BuildTables.kt` 用 Exposed 定义表。
`construction/BuildDatabase.kt` 通过 Exposed 事务完成写入，只在提交成功后发布新的内存快照，
游戏主线程查询会话和任务时不执行远程数据库查询。会话、计划、任务、checkpoint 和请求去重记录
保存在带 `ebai_` 前缀的表中；删除及关联历史清理在同一事务完成，并写入审计记录。
schema 版本保存在 `ebai_metadata`，不识别的版本拒绝加载。

首次启动自动导入 P2 的 `plugins/EasyBuildAi/sessions.properties`。导入和完成标记处于同一事务；
保留原文件作为备份，之后以数据库为准。无法解析的旧记录会使启动失败，不能通过忽略记录释放占区。
备份与恢复应同时考虑数据库、玩家配对文件和需要保留的 Minecraft 世界。

自动化默认使用文件 SQLite 的 Exposed 后端，不会连接生产库。
PostgreSQL 集成测试需要专用、可清理的数据库，角色名为 `ebai_test`，密码为空，地址通过
`EBAI_TEST_PG_URL=127.0.0.1:端口/测试数据库` 传入：

```sh
./gradlew test postgresIntegration constructionIntegration
```

`postgresIntegration` 验证实际 PostgreSQL 的事务回滚、重启读取、请求去重和关联删除。
`constructionIntegration` 启动实际 MCP stdio 和签名 HTTP 接口，使用 PostgreSQL 与模拟世界验证施工链路。
不设置测试地址时普通 `test` 跳过 PostgreSQL 测试；两个显式集成任务则要求设置地址。
