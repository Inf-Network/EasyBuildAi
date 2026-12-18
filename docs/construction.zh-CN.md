# P3：施工、提交历史与会话管理

默认使用插件目录内的 SQLite，无需创建数据库角色。可按 [数据库说明](database.zh-CN.md) 切换 PostgreSQL，然后重启服务端。
插件仍以 Spigot 1.21.11 / JDK 21 为目标。WorldEdit 7.4.2 用于圈选；本地 MCP 需要 Node.js 24+。

## 游戏内操作

| 命令 | 行为 | 权限（默认） |
| --- | --- | --- |
| `/ebai select <半径> [full \| <向下格数> <向上格数>]` | 以脚部所在方块为中心生成 WorldEdit 长方体选区，完成后可点击开工 | `easybuildai.command.select`（所有人） |
| `/ebai sessions [页码]` | 每页 8 条，查看自己的会话。在同一排点击查看、传送、命名或复制活动会话的恢复提示词 | `easybuildai.command.sessions`（所有人） |
| `/ebai status` | 打开自己的会话列表 | `easybuildai.command.sessions`（所有人） |
| `/ebai status <uuid>` | 查看范围、最近 5 个任务的状态、已处理/总数、冲突和失败原因 | `easybuildai.command.status`（所有人） |
| `/ebai name <uuid>` | 打开铁砧命名界面，点结果槽保存，关闭不保存 | `easybuildai.command.name`（所有人） |
| `/ebai name <uuid> <名称>` | 起名或改名，可包含空格，1–48 字符；名称随会话持久化 | `easybuildai.command.name`（所有人） |
| `/ebai tp <uuid>` | 传送到自己的建筑附近；无安全落点或世界未加载时拒绝，不修改世界 | `easybuildai.command.teleport`（所有人） |
| `/ebai expand <uuid>` | 将当前 WorldEdit 长方体选区并入自己的活动工程 | `easybuildai.command.expand`（所有人） |
| `/ebai expand <uuid> <格数>` | 沿玩家当前视角方向扩展 | `easybuildai.command.expand`（所有人） |
| `/ebai expand <uuid> <方向> <格数>` | 从工程在该方向的最外侧继续扩展 | `easybuildai.command.expand`（所有人） |
| `/ebai ai-expand` | 开启或关闭本人的 AI 扩区授权，默认关闭，永久保存 | `easybuildai.command.ai-expand`（所有人） |
| `/ebai ai-expand status` | 查看本人的 AI 扩区授权状态 | `easybuildai.command.ai-expand`（所有人） |
| `/ebai finish <uuid>` | 软删除自己的工程，释放选区并保留历史 | `easybuildai.command.finish`（所有人） |
| `/ebai reopen <uuid>` | 重新审批原选区并开启原工程 | `easybuildai.command.reopen`（所有人） |
| `/ebai commit <uuid> [说明]` | 无运行或排队任务时保存 checkpoint，返回提交 ID | `easybuildai.command.commit`（所有人） |
| `/ebai history <uuid>` | 查看最近 20 个提交和回溯按钮；MCP history 可读全部提交 | `easybuildai.command.status`（所有人） |
| `/ebai preview <uuid> <提交ID>` | 仅向本人显示已加载的回溯变更；不改动世界，不创建任务 | `easybuildai.command.restore`（所有人） |
| `/ebai preview cancel` | 退出个人预览；预览也会在 60 秒后自动退出 | `easybuildai.command.restore`（所有人） |
| `/ebai restore <uuid> <提交ID>` | 回溯到指定提交，以新任务逐批执行 | `easybuildai.command.restore`（所有人） |
| `/ebai rollback <uuid> <任务ID>` | 按单次任务日志回滚，包括中断任务 | `easybuildai.command.restore`（所有人） |
| `/ebai admin session delete <uuid>` | 显示名称、UUID、提交数，30 秒内点击确认永久删除；保留世界方块 | `easybuildai.admin.session.delete`（OP） |

UUID 参数支持 CommandSystem 的 Tab 补全；会话补全按可访问性过滤，提交和任务 ID 按前面的会话过滤。
拥有 `easybuildai.history.bypass`（默认 OP）的账号可回溯/回滚他人会话；该权限只放行所有权检查，
仍需 `easybuildai.command.restore`、配对、在线身份、区域审批及边界检查。
管理员删除命令可以补全全部会话。列表、命名和传送始终面向本人会话。

列表的状态包括活跃、收尾中、已结束及任务进行中。任务状态为排队、校验、施工、完成、停止、失败或中断。
进度是已处理的位置数，回溯/回滚的冲突位置也计入已处理，冲突数单独显示。
安全传送寻找选区中部附近的实心落脚面及两格通行空间，避开液体、火、岩浆、仙人掌等危险方块；
若现有建筑没有符合条件的落点，命令会保持玩家位置。

## 快捷选区与开工

在游戏内执行 `/ebai select 20`，以脚部所在方块为中心，向东、西、南、北、上、下各扩展 20 格，
生成 `41 × 41 × 41` 的 WorldEdit 长方体选区。也可用 `/ebai select 20 5 40` 指定水平四周各 20 格、
向下 5 格、向上 40 格，生成 `41 × 46 × 41` 的选区；`/ebai select 20 full` 则覆盖当前世界的完整高度。
格数均为非负整数，中心方块和两端坐标均包含，高度自动裁剪至世界有效范围。

快捷选区会替换玩家已有的 WorldEdit 选区并同步 CUI，之后可用 WorldEdit 继续调整，
用 `/ebai selection` 查看。符合范围限制且有开工权限时会显示「开工」按钮，点击执行 `/ebai start`，
完成配对、范围与区域冲突检查和审批后创建施工会话。超过开工限制时会先生成选区并提示原因，
可调整选区或联系管理员调整 `session.max-axis` 和 `session.max-volume`。
主世界完整高度为 384 格，默认单边上限为 256 格。体积包含空气。

## 扩展施工范围

圈出同一世界的新长方体后执行 `/ebai expand <uuid>`。原区域和新增区域都可施工，两者之间的空隙仍在工程外。也可直接运行 `/ebai expand <uuid> west 5`，将工程西侧最外层面向西延伸 5 格。支持 `east`（+X）、`west`（−X）、`up`（+Y）、`down`（−Y）、`south`（+Z）、`north`（−Z）。也可以看向目标方向后执行 `/ebai expand <uuid> 5`，插件会从当前视线中选择最接近的轴向。抬头或低头足够多时可向上或向下扩展。

首次选区的最小角永久对应 `(0, 0, 0)`。向西、下、北扩展后可能出现负坐标。原方案、任务和回溯记录的坐标不变。扩展要求工程处于活动状态且没有施工或回溯任务。新增范围要通过开工审批、世界边界和重叠检查。现有 `session.max-axis` 限制整个工程的最大跨度，`session.max-volume` 只计算获批区域内的方块，重叠部分计一次。每个工程最多包含 32 个范围片段。

开工和恢复提示词引导 AI 调用 `session({work_ref})` 查询当前范围。返回的 `relative_regions` 是可施工的闭区间列表，`relative_bounds` 仅表示所有区域的外接长方体，`world_origin` 是固定原点的世界坐标。扩展完成后可用原 `work_ref` 重新查询。

### 允许 AI 自行扩区

在游戏内执行 `/ebai ai-expand` 开启授权，再次执行关闭。`/ebai ai-expand status` 查看当前状态。
默认关闭，设置按玩家保存在本服数据库，对本人全部现有和后续工程生效，跨退出、重启、工程结束和删除保留。
游戏权限 `easybuildai.command.ai-expand` 控制玩家能否切换或查看授权，默认所有人。

开启后，AI 可调用 MCP 的 `expand`，例如下面的请求向西扩展 5 格。

```json
{"work_ref":"工程工作引用", "direction":"west", "blocks":5}
```

`direction` 支持 `east/west/up/down/south/north`，`blocks` 为 1–60,000,000 的整数，
实际范围仍受 `session.max-axis`、`session.max-volume`、世界高度和边界限制。
扩区要求在线配对身份、本人活动工程、`easybuildai.command.expand` 权限，且工程无施工或回溯任务。
新增范围需要通过区域冲突检查与所有第三方审批。审批期间关闭授权或先关闭再开启，会使原审批失效。
MCP 提供扩区操作，授权开关由游戏内命令管理。人工 `/ebai expand` 可独立使用。

`status`、`use_session` 和成功扩区响应均包含 `ai_expansion_enabled`，表示玩家当前的持久授权开关。
成功扩区还返回新的 `relative_regions`、`relative_bounds` 和固定的 `world_origin`。
响应丢失时用 `retry_request` 和原 `request_id` 重试，已受理请求会返回原结果。

## MCP 施工流程

在仓库执行 `npm ci --prefix mcp && npm run build --prefix mcp`，重启本地 MCP 进程加载新增工具。
已注册的入口仍是 `mcp/dist/index.js`。P1 的 pair / pair_status / connect 保持兼容。

1. 游戏中 `/ebai start` 审批并创建会话，复制提示词。
2. AI 调用 `use_session({server, uuid})`，获得明确且持久化的 `work_ref`。没有默认或最近会话回退。
3. 用 `session({work_ref})` 查询最新的 `relative_regions`。默认用 `plan_recipe({work_ref, recipe, offset})`，也可用 `plan({work_ref, plan})` 直接提交方块数据。
4. 调用 `execute({work_ref, plan_id})` 入队，然后轮询 `status({work_ref})`。
5. 可用 `commit({work_ref, message})` 保存建筑提交，或用 `history` / `restore({work_ref, commit_id})` 回溯。
6. 建造完成后向玩家报告结果。回滚单次任务用 `rollback({work_ref, task_id})`。

直接计划格式：

```json
{"version":1,"blocks":[{"x":0,"y":0,"z":0,"state":"minecraft:stone"}]}
```

坐标是以原始选区最小角为原点的整数，可为负数。每个方块须位于至少一个获批区域内，区间两端均包含。重复坐标、未知字段、越界、
无效状态、独立实体和自定义方块均拒绝。空气清除须显式使用 `minecraft:air`；省略的位置不修改。
计划 JSON 的传输负载上限为 3 MB，过大时拆分为多个计划。
计划提交返回计划 ID、受影响方块数和区块数，不写世界。MCP 提交/执行需 `easybuildai.command.build`（默认所有人）。
玩家在提交与实际执行期间需要在线并保持配对和权限。

### 方块实体与 NBT

方块计划可以放置箱子、告示牌等原版方块实体。需要设置数据时，在对应方块上附加可选的 `nbt` 字段。它是一个 SNBT 复合标签字符串。例如，在箱子的第一个格子放 3 个石头：

```json
{"version":1,"blocks":[{"x":0,"y":0,"z":0,"state":"minecraft:chest","nbt":"{Items:[{Slot:0b,id:'minecraft:stone',count:3}]}"}]}
```

自定义 NBT 需要 `easybuildai.command.block-nbt`，默认仅 OP。任务写入已有快照的 NBT 时也需要此权限。普通方块不能附加 NBT。服务器根据方块状态及施工位置确定方块实体类型和位置，忽略 NBT 根标签中的 `id`、`x`、`y`、`z`。每个输入 NBT 最多 16 KiB，最大嵌套深度为 32。方块实体需要兼容的 WorldEdit，命令方块和结构控制方块不接受施工或覆盖。

配方可用 `api.createBlockNbt({...})` 构造 NBT，传给 `api.setBlock(structure, pos, block, properties, nbt)`。导出为 NBT 或 `.schem` 时，配方中的方块实体 NBT 必须提供原版 `id`。实时施工则可以省略它。完工记录保存服务器回读到的实际 NBT，回溯或回滚时，后续玩家对 NBT 的修改会被视为冲突并保留。若服务器在一个批次尚未确认时退出，无法确认实际写入结果的方块会按冲突处理。

recipe 沿用本地 Minecraft Builder skill 的 Lodestone 接口：

```js
export default function build(api) {
  const structure = api.createStructure([5, 3, 5]);
  api.fill(structure, [0, 0, 0], [4, 0, 4], 'minecraft:stone_bricks');
  for (let x = 0; x < 5; x++) {
    api.setBlock(structure, [x, 1, 0], 'minecraft:oak_planks');
    api.setBlock(structure, [x, 1, 4], 'minecraft:oak_planks');
  }
  return { structure, metadata: { name: 'example' } };
}
```

提供 createStructure、setBlock、fill、hollowBox、line、sphere、cylinder 等 helper，默认计算连接状态。配方内继续使用从零开始的局部坐标。`plan_recipe` 的可选 `offset` 指定配方局部原点在工程中的位置，可以传负坐标，例如 `[-5, 0, 0]`。
runner 使用隔离子进程、Node 权限限制及 OS 沙箱，私钥、配对文件、签名模块、网络及子进程不提供给 recipe。
超时 10 秒，内存限制 128MB；结构单边不超过 256、包围盒体积不超过 1,000,000，最多 32,768 个显式方块。
macOS 使用 sandbox-exec，Linux 需安装 `/usr/bin/bwrap`；缺少 OS 沙箱或在不支持的平台上会拒绝执行，不降级为无隔离执行。

默认实时流程不生成 NBT。仅在用户明确要求文件时调用 `export({recipe, format, name})`，format 为 nbt 或 schem。
文件保存于 `~/.easybuildai/exports/`，不需要会话，也不访问服务器。NBT 保留稀疏结构；Sponge v3 `.schem`
需要完整体积，未显式定义的位置导出为空气。导出的 DataVersion 为 Minecraft 1.21.11 的 4671。
`.schem` 结构遵循 [Sponge v3 规范](https://github.com/SpongePowered/Schematic-Specification/blob/master/versions/schematic-3.md)。

写入请求在发送前保存请求 ID 和原始负载。断线后自动用新挑战重试，保持同一 ID 和负载；仍失败时，
错误信息包含请求 ID，可用 `retry_request({work_ref, request_id})` 恢复。服务端将受理和去重回执放在同一事务；
同一请求改变负载会拒绝，同一计划仅能成功入队一次。

## 分批执行、恢复与清理

```yaml
build:
  max-plan-blocks: 32768
  max-plan-chunks: 64
  blocks-per-tick: 128
  tick-budget-millis: 3
session-history:
  auto-finish-days: 0
  retention-days: 0
```

队列全局串行，因而共享区块的任务也严格串行。每批至多访问一个受影响区块，只保留一个插件区块票据，
使用 Spigot 同步区块 API；单次区块加载本身可能超过 tick 预算。每 tick 按方块数量和时间双预算推进。
首次写入前分批预检整单，包括方块状态、NBT 以及现有方块实体能否快照。预检失败时整单零写入。正式写入前重新调用全部区域审批服务，
并检查配对、权限、边界及区域冲突。运行中继续检查授权和范围。按指定方块状态关闭物理更新后放置，
recipe 会计算常见连接状态；直接计划应显式提供所需状态。

每批原状态和拟写入状态先通过后台事务落库，再在主线程写入。服务器重启或关闭时未完成任务标记中断，
不会自动重跑，可查询和回滚。回滚及回溯只恢复仍符合任务记录结果的位置，保留人工修改并报告冲突。
保存 checkpoint 不读取世界、不写方块，记录插件已确认完成的变更；存在崩溃前未确认的批次时，
须先回滚对应任务，再保存 checkpoint 或回溯到其他提交。回溯旧提交也能撤销后续新增的位置。
已结束会话仍可按权限回溯，任务期间临时占区，普通施工不会重新开放。

工程所有者可以在 `/ebai status <uuid>` 的状态行或会话列表点击「结束施工」和「重新开启」。`finish` 就是软删除。它取消排队任务，停止后续批次，收尾完成后释放选区，工程在列表中标为「已结束」。世界方块、工程 UUID、提交和施工记录均保留。`reopen` 要求配对有效、原选区可用且通过开工审批，随后用同一个 UUID 继续施工。已停止的任务不会自动重跑。两个操作仅在游戏内提供。只有管理员确认永久删除或保留期到期清理才会移除会话与历史，永久删除后无法重开。

两个到期规则可以独立开启。缺省、留空或设为 `0` 会关闭对应规则，正整数表示闲置天数。

- `session-history.auto-finish-days`：活动工程闲置满指定天数且没有排队或运行任务时，自动执行软删除，释放选区并保留工程与历史。所有者仍可重开。
- `session-history.retention-days`：只永久清理已结束且没有排队或运行任务的工程。从手动或自动结束时重新计时。在已结束工程上保存提交或执行回溯等写入会刷新保留期。关闭自动结束时，手动结束的工程仍适用此规则。

例如，配置自动结束为 7 天、历史保留为 30 天时，活动工程闲置满 7 天后先结束，再至少保留 30 天。重开后从重开时间重新计算活动工程的闲置期。查询、轮询和改名不会刷新计时。启用任一规则后，首次检查约在启动 1 分钟后，随后约每小时检查。

管理员确认永久删除和到期清理都会在同一事务移除会话、计划、任务、提交和请求去重记录，并记录 UUID、来源和时间供审计。世界方块保持现状。

## 断线与上下文恢复（P4）

- 游戏内执行 `/ebai resume [UUID]` 复制恢复提示词；`/ebai status` 提供同一入口，带 UUID 的状态页也可复制提示词。省略 UUID 仅在本人有唯一活动会话时直接使用，否则先点击选择。提示词包含当前公开地址、原 UUID 和任务进度，并让 AI 查询当前获批范围。
- AI 调用 `use_session` 时传入 `server`、`uuid` 和 `mode: "resume"` 来恢复原会话，先检查返回的 `plans`、`tasks`，再决定下一步。恢复只读取进度。已结束会话可用 `use_session` 的默认绑定模式查询历史和按现有权限回溯。
- 丢失 UUID 时，调用 `list_sessions(server)` 查看当前配对账号可访问的活动会话；多个候选必须由玩家选择。所有请求仍要求玩家在线且拥有相应权限。
- `use_session` 的绑定和恢复模式都返回结构化工作引用，后续调用必须携带 `work_ref`。每次调用生成独立引用并存储于本机 `~/.easybuildai/construction/`。MCP 重启后引用及其目标保持有效。没有目标的写操作会被拒绝。
- 玩家明确要求保存需求时调用 `set_requirement(work_ref, requirement)`（最多 16000 字符），原文保存在服务端会话，恢复时返回。明确变更才更新；未通过工具保存的聊天文字无法恢复。只读查询与恢复不更新会话活动时间。
- 网络异常后使用 `retry_request` 和原 `request_id` 重试写操作，勿另建计划代替未知结果的原请求。服务端重启中断的任务先查询，再按需回滚，不自动重跑。

## 读取施工区域

读取建议由 MCP 在初始化时下发，也会随 `use_session` 的结果返回。玩家可直接复制游戏内生成的开工提示并附上需求。

取得 `work_ref` 后，先用 `read_heightmap` 查看地形。它返回采样列在指定 Y 范围内的最高非空气方块及其相对高度。空列的 `y` 和 `state` 均为 `null`。需要逐层检查已有建筑时，优先用 `read_blocks` 的 `format: "columns"`，在一次调用中读取更多方块。格式保留完整方块状态（如 `minecraft:oak_log[axis=x]`）及空气，并合并同一列中连续相同的状态。不传 `format` 时仍返回逐方块的 `samples`。

两个工具均接收 `work_ref`、`min_x/min_y/min_z`、`max_x/max_y/max_z` 和正整数 `step`。坐标相对于首次选区的最小角，可以是负数，上下界均包含。读取长方体必须完全位于获批范围内，可以跨相邻区域。经过未获批的空隙时需要拆开查询。高度图从最小 X、Z 以 `step` 间隔抽样，每列仍逐格向下检查。精确读取的三个轴都按 `step` 抽样，`step: 1` 会读取范围内每个方块。先读高度图，再按需读取相关的建筑层。收到采样数超限时，缩小范围、增大步长或改用 `columns`，避免用原参数反复调用。收到频率限制时，等满错误消息提示的毫秒数。

`columns` 返回每列的 `x`、`z` 和从低到高的 `runs`。每项是 `[数量, 方块状态]`，从响应中的 `min_y` 开始，每个样本按 `step` 前进。例如 `min_y: 0`、`step: 1` 和 `runs: [[2, "minecraft:stone"], [3, "minecraft:air"]]` 表示 Y=0–1 是石头，Y=2–4 是空气。

只允许已配对、在线且有 `easybuildai.command.status` 权限的活动会话所有者读取。服务器只读取已加载区块，如遇未加载区块，请靠近相应区域后重试。读取不会写入世界、创建施工任务或延长会话保留期。主线程分 tick 捕获已加载区块的只读快照。逐方块扫描、高度计算和结果编码在独立后台线程完成。各区块可能在不同 tick 捕获，结果不保证来自同一个时刻。

服务器在 `config.yml` 的 `world-read` 中配置上限，同一时间只处理一次读取。

| 设置 | 默认值 | 含义 |
| --- | ---: | --- |
| `max-volume` | 262144 | 请求闭区间的最大体积，含未采样方块。 |
| `max-samples` | 16384 | 高度图的最大列数，或逐方块格式的最大采样数。 |
| `max-column-samples` | 65536 | 列压缩格式编码前的最大方块采样数。 |
| `max-chunks` | 128 | 单次读取最多捕获的区块数，只统计实际采样的区块。 |
| `min-step` | 1 | 允许的最小步长，增大可降低读取密度。 |
| `max-response-bytes` | 2097152 | 单次读取的 JSON 响应大小限制。 |
| `interval-millis` | 500 | 同一玩家两次受理读取之间的最短时间。 |
| `chunks-per-tick` | 1 | 主线程每 tick 最多捕获的区块快照数。 |
| `tick-budget-millis` | 2 | 捕获快照后若已达到时间预算，剩余区块留到下个 tick。单个快照由 Spigot 同步捕获，不能在中间暂停。 |

已有的 `world-read` 配置值会覆盖新默认值。原 `world-read.blocks-per-tick` 已由 `chunks-per-tick` 替代，施工使用的 `build.blocks-per-tick` 仍有效。

## 复跑 P5 跨服联调

从仓库根目录设置 `JAVA_HOME` 指向 JDK 21，运行 `./gradlew clean check shadowJar`，再运行
`npm ci --prefix mcp` 和 `npm run build --prefix mcp`。准备使用官方 BuildTools 构建的
Spigot 1.21.11 服务端 JAR、WorldEdit 7.4.2 Bukkit JAR、已接受 EULA 的文件，并在独立目录安装
`mineflayer@4.39.0`。传入 Mineflayer 的入口文件：

```sh
node mcp/test/spigot-cross-server.mjs <Spigot-JAR> <WorldEdit-JAR> <eula.txt> <mineflayer/index.js>
```

脚本在临时目录启动两套仅监听回环地址的测试服，使用本地测试玩家完成游戏命令和配对操作。
两套实例各有独立 SQLite、世界和审批配置。脚本通过本地代理丢弃服务端已受理的响应，
用同一个 MCP 身份验证重启后的重试与续接，退出时停止测试服并输出日志目录。
