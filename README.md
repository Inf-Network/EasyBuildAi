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

| `/easybuildai selection` | 查看自己的 WorldEdit 选区，仅限游戏内 | `easybuildai.command.selection` | 所有人 |

别名为 `/ebai`，根命令帮助、参数解析和 Tab 补全交由 CommandSystem 处理。

## 读取 WorldEdit 选区

在同一台服务端安装 [WorldEdit 7.3.8 Bukkit 版](https://modrinth.com/plugin/worldedit/version/ecqqLKUO)。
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
