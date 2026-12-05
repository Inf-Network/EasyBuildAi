# EasyBuildAi 开发协作

EasyBuildAi 是 Spigot 1.21.11 插件，使用 JDK 21、Kotlin 和仓库自带的 Gradle Wrapper。
命令统一通过 `com.github.zrll12:CommandSystem:1.0` 注册，同时绑定执行器与补全器。
命令入口位于 `src/main/kotlin/cn/infnetwork/easybuildai/command/`。
新增权限需同步更新 `plugin.yml` 和中文使用文档；Bukkit 世界操作遵循主线程要求。

数据库使用 `storage/DatabaseHelper.kt` + Exposed，默认使用 SQLite，可选 PostgreSQL。
配置保持 `database.url / username / password` 格式，参见 `docs/database.zh-CN.md`。
世界操作只在主线程执行；数据库和外部审批在后台执行。P2 会话文件导入必须保留原文件并原子记录迁移完成。

## 本地验证

- 开始前运行 `git status --short --branch`，识别并保留其他协作者的未提交工作。
- 完整验证和打包：`./gradlew clean check shadowJar`；Windows 使用 `gradlew.bat clean check shadowJar`。
- Kotlin 警告视为错误；Java 编译启用 `-Xlint:all -Werror`。
- 可安装产物为 `build/libs/EasyBuildAi-<版本>.jar`，不要使用 `-plain.jar`。
- 自动化检查不能替代真实 Spigot 服验证；交接中分别说明实际验证范围。

## Git 提交

以下规范参考 `/Users/zrll/Documents/proj/mtr-timetable/agent.md`，在本项目独立生效。

- 开发过程中按独立、可验证的目标定期提交，每次优先控制在约 300–500 行变更；小修复可更短。
- 反复试验的方案在结论确定、验证通过后提交，不提交中间状态或失败的试验。
- 第三方插件、自动生成文件和二进制素材按完整版本单独提交，可超过行数目标。
- 提交前检查当前分支和暂存差异，运行相关验证。按路径或差异块选择性暂存，禁止用 `git add .` 混入密钥或无关改动。
- 使用 Conventional Commits：`<type>(<scope>): <中文描述>`，作用域可省略，必要技术名称保留英文。
- 独立功能、Bug 修复、重构验证通过后独立提交；测试、文档以及本次任务的小修复随对应功能一起提交。
- 推送或改写已有历史须有用户授权。

## 分支与合并

- 每次提交前检查分支；若在 `main`，先创建并切换到工作分支。
- 工作分支使用 `codex/<简短任务名>`，一个分支集中处理一个任务。
- 用户要求合并到 `main` 时，创建以 `main` 为目标的 PR，并使用 squash merge，每个 PR 在 `main` 上只产生一个提交。
- PR 写明行为变化、实际执行的验证命令和结果，并区分自动化覆盖与真实服务器验证。
