# EasyBuildAi

面向 Spigot 1.21.11 的建筑辅助插件基础工程，使用 JDK 21 和 Kotlin 2.3.10。

## 构建与安装

```sh
./gradlew clean check shadowJar
```

Windows 使用 `gradlew.bat clean check shadowJar`。将 `build/libs/EasyBuildAi-0.1.0-SNAPSHOT.jar`
放入服务端 `plugins/` 后重启服务器。`-plain.jar` 不包含运行依赖，不能用于安装。

## 本地开发服

```sh
./gradlew runServer
```

Windows 使用 `gradlew.bat runServer`。和 InfAnimationManager 一样，任务会下载本地 Paper
测试服，使用 `run/` 保存测试世界，并自动加载本项目打包后的插件。此处使用 Minecraft 1.21.11
及 JDK 21，插件仍以 Spigot API 为编译目标。第一次运行后，阅读并同意 Minecraft EULA 的用户需自行设置
`run/eula.txt`，然后再次运行。在控制台输入 `stop` 可关闭服务端。
从旧版升级时，先备份 `run/` 中需要保留的世界。

测试选区时，把 WorldEdit 7.4.2 Bukkit 版放入 `run/plugins/`。测试 P1 配对时，
在首次启动生成的 `run/plugins/EasyBuildAi/config.yml` 配置 HTTPS 入口，见下方 MCP 说明。

## 命令与权限

| 命令 | 说明 | 权限 | 默认 |
| --- | --- | --- | --- |
| `/easybuildai version` | 查看插件版本，支持控制台 | `easybuildai.command.version` | 所有人 |

| `/easybuildai selection` | 查看自己的 WorldEdit 选区，仅限游戏内 | `easybuildai.command.selection` | 所有人 |

别名为 `/ebai`，根命令帮助、参数解析和 Tab 补全交由 CommandSystem 处理。

## 读取 WorldEdit 选区

在同一台服务端安装 [WorldEdit 7.4.2 Bukkit 版](https://modrinth.com/plugin/worldedit/version/p8T2aZ8U)。
用 `//wand` 或 `//pos1` 与 `//pos2` 建立选区，然后执行 `/ebai selection`。命令显示选区所在世界、
包围盒坐标和尺寸，以及 WorldEdit 报告的选区体积。对于非长方体选区，包围盒仍是外围长方体。
命令读取的是你在 WorldEdit 中保存的选区，切换世界后也会显示选区原本所在的世界。

WorldEdit 是可选依赖。未安装或未启用时，选区命令会提示原因，版本命令仍可使用。

## 依赖与开发

命令框架通过 [JitPack](https://jitpack.io/#zrll12/CommandSystem/1.0) 引入
`com.github.zrll12:CommandSystem:1.0`，使用其注解注册方式。
按[上游要求](https://github.com/zrll12/CommandSystem/tree/1.0)，产物包含 Kotlin 标准库、
反射库和 Brigadier；CommandSystem 与 Brigadier 重定位到插件内部包以避免冲突。
Spigot API 由服务器提供，WorldEdit API 由服务端上的 WorldEdit 插件提供。

协作、提交和分支规范见 [AGENTS.md](AGENTS.md)。

## P1：连接本地 MCP

服务端默认不启动配对 HTTP 接口。管理员安装 JAR 后，在 `plugins/EasyBuildAi/config.yml` 填入
`public-base-url`，例如 `https://build.example.net/ebai`，然后重启服务器。
该 HTTPS 地址由反向代理提供。把公开地址下的 `/v1/` 转发到
`http://127.0.0.1:20382/v1/`，去掉示例中的 `/ebai` 前缀。代理应限制请求体大小和读取超时。
本地开发时，如果 MCP 和游戏服运行在同一台机器，可以直接填写
`public-base-url: "http://127.0.0.1:20382"`，无需反向代理。只写 `127.0.0.1:20382` 也可以。
端口需与 `pairing-port` 一致。远程连接仍须使用 HTTPS。
EasyBuildAi 首次启用时自动生成并保存自己的 `server-id`，即使没有配置配对地址。复制配置到另一台服时将这个值留空，让新服重新生成。

在运行 AI 客户端的电脑上安装 Node.js 22 或更高版本，并在仓库根目录执行：

```sh
npm ci --prefix mcp
npm run build --prefix mcp
```

向 AI 客户端添加本地 stdio MCP 服务器，命令为 `node`，参数为
`<EasyBuildAi 的绝对路径>/mcp/dist/index.js`。然后在游戏中执行 `/ebai help`，
把复制的指引交给 AI，在游戏内点击确认。AI 可用 `pair_status` 查看确认结果，
也可以用 `connect` 额外测试连通性。第一次测试成功后，在线玩家会收到连接完成提示。
连接指引和配对命令使用 `easybuildai.command.pair` 权限，默认开放给所有玩家。玩家可用 `/ebai key revoke`
撤销本服绑定。撤销之后，原公钥的未使用挑战也不能继续认证。

客户端密钥保存于用户目录的 `~/.easybuildai/`，同一客户端可在多台服分别注册。
服务器只保存公钥。工具只返回配对或连接状态。

P1 自动化联调运行 `./gradlew pairingIntegration`，需要已构建的 MCP、Node.js、OpenSSL
及 JDK 21。该检查在两个临时 HTTPS 后端上启动实际 MCP stdio 进程，覆盖配对、确认、
验签、挑战过期和并发重放。游戏内点击确认仍须在实际 Spigot 服务端验收。
