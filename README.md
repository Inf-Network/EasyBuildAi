# EasyBuildAi

EasyBuildAi 是面向 Minecraft 建筑服的 AI 施工插件，支持在 WorldEdit 或 FAWE 选区内通过本地 MCP 控制 AI 分批建造、读取地形、预览世界、保存建筑版本及回溯施工历史。

## 安装

- 服务端使用 Java 21 和 Spigot / Paper 1.21.11。
- 安装 WorldEdit 或 FastAsyncWorldEdit（FAWE），二选一。
- 将 `EasyBuildAi-1.1.1.jar` 放入服务端 `plugins/`，启动服务器，并按下方「服务端连接配置」设置公开连接地址。
- 运行 AI 客户端的电脑需要 Node.js 24 或更高版本，以及支持 stdio MCP 的客户端。

## 游戏内快速开始

1. 执行 `/ebai help`，点击「复制安装并配对提示词」，发送给 AI 客户端。收到配对请求后回游戏点击确认。
2. 执行 `/ebai select 20` 以当前位置为中心创建选区，或用 WorldEdit 木斧手动圈选长方体区域。
3. 执行 `/ebai start`（也可点击快捷选区后的「开工」按钮）。通过区域审批后，复制「开工提示词」，附上自己的建筑需求发送给 AI。
4. AI 绑定施工会话后，可读取范围内的方块、生成计划并分批施工。游戏内执行 `/ebai status` 可查看施工会话及任务进度。
5. 想继续之前的工程时，执行 `/ebai resume`，选择会话并将恢复提示词交给 AI。

如果服务器同时安装了 EasyBuildX，也可使用 `/ebx ai world mark` 或 `/ebx ai world mark 48 24 48` 快捷开工，仍需通过项目施工权限检查。

## 游戏内指令与权限

| 命令 | 说明 | 权限 | 默认 |
| --- | --- | --- | --- |
| `/ebai help` | 查看连接指南，复制安装及配对提示词 | `easybuildai.command.pair` | 所有人 |
| `/ebai key confirm <请求ID>` | 确认自己的配对请求（通常点击聊天按钮） | `easybuildai.command.pair` | 所有人 |
| `/ebai key revoke` | 撤销本服 MCP 配对 | `easybuildai.command.pair` | 所有人 |
| `/ebai version` | 查看插件版本，支持控制台 | `easybuildai.command.version` | 所有人 |
| `/ebai selection` | 查看自己的 WorldEdit 选区，仅限游戏内 | `easybuildai.command.selection` | 所有人 |
| `/ebai select <半径> [full \| <向下格数> <向上格数>]` | 以自身为中心创建 WorldEdit 长方体选区，仅限游戏内 | `easybuildai.command.select` | 所有人 |
| `/ebai start` | 审批当前长方体选区并创建施工会话 | `easybuildai.command.start` | 所有人 |
| `/ebai resume [uuid]` | 复制原会话恢复提示词；多个会话先选择 | `easybuildai.command.status` | 所有人 |
| `/ebai status` | 打开自己的建筑会话菜单 | `easybuildai.command.sessions` | 所有人 |
| `/ebai status <uuid> [chat]` | 查看施工范围和任务进度，可指定聊天版 | `easybuildai.command.status` | 所有人 |
| `/ebai sessions [页码]` | 查看全部本人会话、状态及点击操作 | `easybuildai.command.sessions` | 所有人 |
| `/ebai name <uuid>` | 打开铁砧命名界面，点结果槽保存，关闭不保存 | `easybuildai.command.name` | 所有人 |
| `/ebai name <uuid> <名称>` | 设置或修改名称，支持空格 | `easybuildai.command.name` | 所有人 |
| `/ebai tp <uuid>` | 安全传送到自己的建筑 | `easybuildai.command.teleport` | 所有人 |
| `/ebai expand <uuid>` | 将当前 WorldEdit 选区并入工程 | `easybuildai.command.expand` | 所有人 |
| `/ebai expand <uuid> <格数>` | 沿玩家当前视角方向扩展 | `easybuildai.command.expand` | 所有人 |
| `/ebai expand <uuid> <方向> <格数>` | 向指定方向扩展工程 | `easybuildai.command.expand` | 所有人 |
| `/ebai ai-expand` | 切换本人在本服的 AI 扩区授权，永久保存，默认关闭 | `easybuildai.command.ai-expand` | 所有人 |
| `/ebai ai-expand status` | 查看本人的 AI 扩区授权 | `easybuildai.command.ai-expand` | 所有人 |
| `/ebai finish <uuid>` | 结束自己的工程，释放选区并保留历史 | `easybuildai.command.finish` | 所有人 |
| `/ebai reopen <uuid>` | 重新审批原选区并开启原工程 | `easybuildai.command.reopen` | 所有人 |
| `/ebai commit <uuid> [说明]` | 保存建筑提交 | `easybuildai.command.commit` | 所有人 |
| `/ebai history <uuid>` | 查看提交历史 | `easybuildai.command.status` | 所有人 |
| `/ebai preview <uuid> <提交ID>` | 仅向自己显示回溯预览，不修改世界 | `easybuildai.command.restore` | 所有人 |
| `/ebai preview cancel` | 退出回溯预览 | `easybuildai.command.restore` | 所有人 |
| `/ebai restore <uuid> <提交ID>` | 回溯到建筑提交 | `easybuildai.command.restore` | 所有人 |
| `/ebai rollback <uuid> <任务ID>` | 按施工日志回滚 | `easybuildai.command.restore` | 所有人 |
| `/ebai admin session delete <uuid>` | 确认后永久删除会话及历史，保留世界方块 | `easybuildai.admin.session.delete` | OP |

完整命令名为 `/easybuildai`，表中使用 `/ebai` 简写。`<参数>` 为必填，`[参数]` 为可选，实际输入无需括号。会话 UUID 可从 `/ebai sessions` 查看，也支持 Tab 补全。

MCP 施工需要 `easybuildai.command.build`，世界预览需要 `easybuildai.preview`，默认均开放。自定义方块实体 NBT 需要 `easybuildai.command.block-nbt`（默认 OP）。回溯他人会话还需 `easybuildai.history.bypass`（默认 OP）及区域审批。

## 读取与创建 WorldEdit 选区

在同一台服务端安装 WorldEdit 或 FastAsyncWorldEdit（FAWE），二选一。已在 Paper 1.21.11
分别实测 WorldEdit 7.4.2 Bukkit 版和 FAWE 2.16.3 Paper 版。两者均通过选区读取、开工、扩区、
普通方块施工、带 NBT 的方块实体写入和任务回滚测试。其他 WorldEdit 分支如果提供兼容的 API，
也可能可用，目前尚未测试。

用 `//wand` 或 `//pos1` 与 `//pos2` 建立选区，然后执行 `/ebai selection`。命令显示选区所在世界、
包围盒坐标和尺寸，以及 WorldEdit 报告的选区体积。对于非长方体选区，包围盒仍是外围长方体。
命令读取的是你在 WorldEdit 中保存的选区，切换世界后也会显示选区原本所在的世界。

也可以用 `/ebai select 20`，以玩家脚部所在方块为中心，六个方向各扩展 20 格，得到
`41 × 41 × 41` 的长方体。`/ebai select 20 5 40` 表示水平四周各 20 格、向下 5 格、向上 40 格，
尺寸为 `41 × 46 × 41`。`/ebai select 20 full` 表示水平四周各 20 格、高度覆盖当前世界底部到顶部。
所有格数均为非负整数，包含中心方块和两端坐标，高度自动裁剪到世界有效范围。
命令会替换自己已有的 WorldEdit 选区并同步 WorldEdit CUI，可继续用木斧或 WorldEdit 命令调整。
成功后显示坐标、尺寸和体积，符合开工范围限制且有开工权限时提供「开工」按钮，点击执行 `/ebai start`。
超过开工范围限制时仍会创建选区并提示原因。主世界完整高度为 384 格，使用全高度选区开工时，
管理员需相应调整 `session.max-axis`（默认 256），并检查 `session.max-volume`（默认 1,000,000，含空气）。
快捷选区使用 `easybuildai.command.select` 权限（默认所有人）；开工仍需完成配对并通过范围检查与审批。

WorldEdit API 是可选依赖，由 WorldEdit 或兼容分支提供。服务端未启用兼容插件时，选区命令会提示原因，版本命令仍可使用。

## 圈地、审批与工程管理

完成配对后，在**当前世界**使用 WorldEdit 的长方体选区（`//sel cuboid`），用 `//pos1` 和
`//pos2` 标记范围，然后执行 `/ebai start`。玩家留在原世界。所有审批通过且会话保存成功后，
点击「复制开工提示词」，在末尾补充建造需求。AI 绑定会话后用 MCP 的 `status` 查询当前范围。首次选区最小角对应固定的 `(0, 0, 0)`，之后可以用 `/ebai expand` 扩展原工程。

默认单边上限为 256、体积上限为 1,000,000 方块，可在 `config.yml` 的 `session.max-axis`
和 `session.max-volume` 调整。必须位于世界高度、Minecraft 坐标限制和当前世界边界内；
边界检查要求整个方块都在边界内。不完整、其他世界或非长方体选区会被拒绝。
审批期间若配对、权限、世界或选区发生变化，需要重新开工。

需要 AI 自行扩大施工范围时，在游戏内执行一次 `/ebai ai-expand` 开启授权。授权按玩家保存在本服数据库，
对本人已有和后续工程生效，跨退出和重启保留。再次执行会关闭，可用 `/ebai ai-expand status` 查看状态。
MCP 的 `expand` 接收 `work_ref`、`direction`（`east/west/up/down/south/north`）和正整数 `blocks`，
从工程指定方向最外侧扩展并返回新范围。`status` 的 `ai_expansion_enabled` 表示此开关。
AI 扩区需要 `easybuildai.command.expand` 权限、在线配对身份、空闲活动工程，并通过范围、冲突和区域审批。
审批期间关闭或重新切换授权会使原审批失效。人工 `/ebai expand` 可独立使用。

内置区域许可只禁止**同世界活动会话重叠**；没有第三方审批服务时不额外限制土地归属。
有领地、地皮等保护需求的管理员应安装审批集成。外部审批按 Bukkit 服务优先级从高到低，
同级按插件名称排序，全部允许才创建会话；拒绝、异常、超时或审批器变更均拒绝开工。
每个审批器的超时由 `approval.timeout-millis` 控制（1–60000 毫秒，默认 5000）。
外部审批使用有界后台线程池，不在游戏主线程等待；同一玩家只能有一个等待中的开工请求。
保存前再次检查重叠，两个同时获批的重叠申请最多创建一个会话。

会话、任务与历史保存在数据库中（默认 SQLite，可选 PostgreSQL），启动时自动导入并保留
旧 `sessions.properties`。重启后仍保留 UUID、玩家、服务器、世界、原始范围、名称和状态。
`/ebai status` 打开建筑会话菜单，`/ebai status <uuid>` 可直接打开工程详情。工程页支持传送、改名、并入当前 WorldEdit 选区、结束或重新开启施工。可点「手动提交当前进度」，或进入「版本历史」预览和回溯。点击近期任务可查看进度、冲突和错误，符合条件时可回滚。菜单按工程状态和玩家权限显示操作。`/ebai sessions` 在聊天栏列出本人会话，UUID 支持 Tab 补全。
默认无需外部数据库；使用 PostgreSQL 时配置数据库，见 [数据库说明](docs/database.zh-CN.md)。

管理员可在测试服设置 `approval.test-provider` 为 `allow`、`deny`、`error` 或 `timeout`
并重启，以检查允许、拒绝、异常和超时；默认 `disabled`。测试审批器也通过 Bukkit
ServicesManager 注册，不应在正式服启用。多服务顺序和拒绝后短路由自动化测试覆盖。

第三方审批插件的 Java 接入、线程约束和 API 依赖方式见 [审批 API](docs/authorization-api.zh-CN.md)。

## 实时施工、版本与回溯

MCP 提供 `list_sessions`、`set_requirement`、`use_session`、`plan_recipe`、`plan`、`execute`、`status`、`commit`、`history`、
`restore`、`rollback`、`retry_request` 和独立 `export` 工具。本地执行
`npm ci --prefix mcp && npm run build --prefix mcp` 后重启 MCP 进程加载新增工具。

默认通过 recipe 生成相对坐标计划并在游戏内分批施工，不生成 NBT；只有明确要求文件时才导出。
施工前重新审批并预检整单，写入前持久记录原状态和拟写入状态。
中断任务可查询和回滚，提交历史支持 checkpoint 回溯，保留后续人工修改并报告冲突。
存在未确认的崩溃批次时，先回滚对应任务再保存 checkpoint，避免把未确认的方块记作完成。
工程不会默认自动结束，历史也会一直保留。管理员可分别配置 `session-history.auto-finish-days` 和 `session-history.retention-days`，让闲置工程先结束，再按已结束工程的保留期永久清理。

`/ebai sessions` 提供名称、活跃状态、查看、点击传送和命名入口；`/ebai name <uuid> <名称>` 可直接改名。
完整命令、权限、MCP 参数、recipe 示例和清理配置见 [施工使用说明](docs/construction.zh-CN.md)。

方块实体可在施工计划中携带 SNBT。详见[方块实体与 NBT](docs/construction.zh-CN.md#方块实体与-nbt)。

## MCP 世界预览

世界预览默认启用，可通过 `world-preview.enabled: false` 关闭。预览与配对、施工共用 `pairing-port`。MCP 在绑定活动工程后预热方块缓存，用 `render_world`
选择相机和渲染 PNG。配置、权限、部署和性能数据见 [世界预览说明](docs/world-preview.zh-CN.md)。

## 服务端连接配置

服务端默认不启动配对 HTTP 接口。管理员安装 JAR 后，在 `plugins/EasyBuildAi/config.yml` 填入
`public-base-url`，例如 `https://build.example.net/ebai`，然后重启服务器。
该 HTTPS 地址由反向代理提供。把公开地址下的 `/v1/` 转发到
`http://127.0.0.1:20382/v1/`，去掉示例中的 `/ebai` 前缀。代理应限制请求体大小和读取超时。
本地开发时，如果 MCP 和游戏服运行在同一台机器，可以直接填写
`public-base-url: "http://127.0.0.1:20382"`，无需反向代理。只写 `127.0.0.1:20382` 也可以。
端口需与 `pairing-port` 一致。远程连接仍须使用 HTTPS。
EasyBuildAi 首次启用时自动生成并保存自己的 `server-id`，即使没有配置配对地址。复制配置到另一台服时将这个值留空，让新服重新生成。

### 插件直接提供 HTTPS

在 `plugins/EasyBuildAi/config.yml` 配置客户端实际访问的域名或 IP。HTTPS 与 WSS 共用 `pairing-port`。

```yaml
public-base-url: 'https://build.example.net:20382'
pairing-port: 20382
tls:
  mode: 'auto'
  bind-address: '0.0.0.0'
```

`tls.mode` 默认为 `auto`。配置不带路径的 HTTPS 地址时，插件首次启动会用 JDK 的 `keytool` 在 `plugins/EasyBuildAi/tls/self-signed/` 生成证书。证书有效期为 365 天，绑定 `public-base-url` 的主机名或 IP。启动时和运行期间每小时检查一次，在到期前 7 天内或已到期时沿用原私钥续签，新连接使用续签后的证书。将 `server.p12` 和 `password` 保留在服务端。

MCP 首次连接时验证证书的主机名和有效期，再将自签名证书的公钥按主机和端口记入 `~/.easybuildai/tls-pins/`。HTTPS 和 WSS 共用信任记录，沿用原私钥续签时可直接重连。首次连接依赖当时的网络可信。若服务器确实更换了密钥，先通过可信渠道核对新身份，再移除报错中指定的旧记录。已有配置显式设为 `off` 的服可改为 `auto` 启用此模式。

自备证书时，将带私钥和完整证书链的 PKCS#12 文件放在 `plugins/EasyBuildAi/tls/server.p12`，配置 `tls.mode: 'pkcs12'`，并给游戏服进程设置 `EBAI_TLS_KEYSTORE_PASSWORD`。`tls.keystore` 可以指定其他路径。有 PEM 私钥和完整证书链时，可以用 `openssl pkcs12 -export -inkey privkey.pem -in fullchain.pem -out server.p12` 打包。使用反代时保留 `tls.mode: 'off'`，证书和私钥由反代管理。

在运行 AI 客户端的电脑上安装 Node.js 24 或更高版本。在客户端添加 stdio MCP 服务器，命令为 `npx`，参数如下：

```json
["--yes", "@infnetwork/easybuildai-mcp"]
```

从源码运行时，在仓库根目录执行 `npm ci --prefix mcp && npm run build --prefix mcp`，
然后用 `node <EasyBuildAi 的绝对路径>/mcp/dist/index.js` 启动。
在游戏中执行 `/ebai help` 查看当前服务器的连接地址。点击「复制安装并配对提示词」并发给 AI 后，
回游戏点击确认。AI 可用 `pair_status` 查看确认结果，
`pair_status` 同时验证连通性。首次确认连接成功后，在线玩家会收到连接完成提示。
连接指引和配对命令使用 `easybuildai.command.pair` 权限，默认开放给所有玩家。玩家可用 `/ebai key revoke`
撤销本服绑定。撤销之后，原公钥的未使用挑战也不能继续认证。

客户端密钥保存于用户目录的 `~/.easybuildai/`，同一客户端可在多台服分别注册。
服务器将已确认的公钥保存在数据库。升级时会导入旧的 `player-keys.properties`，已有客户端可以继续使用原配对。工具只返回配对或连接状态。

## 构建与开发

```sh
./gradlew clean check shadowJar
```

Windows 使用 `gradlew.bat clean check shadowJar`。将 `build/libs/EasyBuildAi-1.1.1.jar`
放入服务端 `plugins/` 后重启服务器。`-plain.jar` 不包含运行依赖，不能用于安装。`-api.jar` 仅供第三方插件编译依赖，也不用于安装。

### 本地开发服

```sh
./gradlew runServer
```

Windows 使用 `gradlew.bat runServer`。任务会下载本地 Paper
测试服，使用 `run/` 保存测试世界，并自动加载本项目打包后的插件。此处使用 Minecraft 1.21.11
及 JDK 21，插件仍以 Spigot API 为编译目标。第一次运行后，阅读并同意 Minecraft EULA 的用户需自行设置
`run/eula.txt`，然后再次运行。在控制台输入 `stop` 可关闭服务端。
从旧版升级时，先备份 `run/` 中需要保留的世界。

测试选区时，把 WorldEdit 或 FAWE 的服务端插件放入 `run/plugins/`。测试配对时，
在首次启动生成的 `run/plugins/EasyBuildAi/config.yml` 配置 HTTPS 入口，见上方「服务端连接配置」。

### 依赖

命令框架通过 [JitPack](https://jitpack.io/#zrll12/CommandSystem/1.0) 引入
`com.github.zrll12:CommandSystem:1.0`，使用其注解注册方式。
按[上游要求](https://github.com/zrll12/CommandSystem/tree/1.0)，产物包含 Kotlin 标准库、
反射库和 Brigadier；CommandSystem 与 Brigadier 重定位到插件内部包以避免冲突。
Spigot API 由服务器提供，WorldEdit API 由服务端上的 WorldEdit 或兼容插件提供。

协作、提交和分支规范见 [AGENTS.md](AGENTS.md)。

### 验证

配对自动化联调运行 `./gradlew pairingIntegration`，需要已构建的 MCP、Node.js、OpenSSL
及 JDK 21。该检查在两个临时 HTTPS 后端上启动实际 MCP stdio 进程，覆盖配对、确认、
验签、挑战过期和并发重放。游戏内点击确认仍须在实际 Spigot 服务端验收。

完整验证：`./gradlew clean check shadowJar apiJar pairingIntegration`，`npm test --prefix mcp`。
真实 PostgreSQL 和实际 MCP 施工联调需专用测试库，按 [数据库说明](docs/database.zh-CN.md) 配置后运行
`./gradlew postgresIntegration constructionIntegration`。隔离 Paper 实服烟测入口为
`mcp/test/paper-smoke.py --help`，需要已接受的 EULA、本地测试 PostgreSQL、Paper 1.21.11、
WorldEdit 7.4.2 和缓存依赖；只修改临时测试世界。
