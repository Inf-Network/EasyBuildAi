# EasyBuildAi

面向 Spigot 1.21.1 的建筑辅助插件基础工程，使用 JDK 21 和 Kotlin 2.3.10。

## 构建与安装

```sh
./gradlew clean check shadowJar
```

Windows 使用 `gradlew.bat clean check shadowJar`。将 `build/libs/EasyBuildAi-0.1.0-SNAPSHOT.jar`
放入服务端 `plugins/` 后重启服务器。`-plain.jar` 不包含运行依赖，不能用于安装。

## 命令与权限

| 命令 | 说明 | 权限 | 默认 |
| --- | --- | --- | --- |
| `/easybuildai version` | 查看插件版本，支持控制台 | `easybuildai.command.version` | 所有人 |

别名为 `/ebai`，根命令帮助、参数解析和 Tab 补全交由 CommandSystem 处理。

## 依赖与开发

命令框架通过 [JitPack](https://jitpack.io/#zrll12/CommandSystem/1.0) 引入
`com.github.zrll12:CommandSystem:1.0`，使用其注解注册方式。
按[上游要求](https://github.com/zrll12/CommandSystem/tree/1.0)，产物包含 Kotlin 标准库、
反射库和 Brigadier；CommandSystem 与 Brigadier 重定位到插件内部包以避免冲突。
Spigot API 由服务器提供，不打入插件。

协作、提交和分支规范见 [AGENTS.md](AGENTS.md)。当前仅包含插件启动和版本命令，尚未实现 AI 业务功能。
