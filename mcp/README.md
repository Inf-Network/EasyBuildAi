# EasyBuildAi Builder MCP

这是 EasyBuildAi 的本地 MCP 服务。AI 可以将建筑配方转换为方块计划并提交到 Minecraft 服务器，经游戏内配对和区域审批后，在 WorldEdit 选区内分批施工。施工记录支持查询、保存版本和回溯。

## 安装

需要 Node.js 24 或更新版本，以及安装了 EasyBuildAi 和 WorldEdit 的游戏服。服务器管理员需配置 EasyBuildAi 的公开连接地址，远程连接使用 HTTPS。

在 AI 客户端添加一个 **stdio** MCP 服务，启动命令为：

```sh
npx --yes @infnetwork/easybuildai-mcp
```

支持 `mcpServers` 配置的客户端可使用：

```json
{
  "mcpServers": {
    "easybuildai-builder": {
      "command": "npx",
      "args": ["--yes", "@infnetwork/easybuildai-mcp"]
    }
  }
}
```

如需固定版本，将包名改为 `@infnetwork/easybuildai-mcp@1.0.0`。使用 JavaScript 配方和导出功能时，macOS 需要系统自带的 `sandbox-exec`，Linux 需要 `/usr/bin/bwrap`（Bubblewrap）。

## 配对和施工

1. 在游戏中执行 `/ebai help`，把复制的配对指引交给 AI。收到游戏内请求后点击确认。连接地址和配对码以游戏内显示为准。
2. 用 WorldEdit 圈出长方体区域并执行 `/ebai start`。通过审批后，复制开工提示词，附上建筑要求并发给 AI。
3. AI 使用 `use_session` 绑定提示词里的会话，再用 `session` 查询最新的 `relative_regions`。使用 `plan_recipe` 或 `plan` 提交方块计划，再通过 `execute` 开始施工，并用 `status` 查看进度。
4. 需要保存施工版本时用 `commit`，用 `history` 查看保存记录。可用 `restore` 恢复指定版本，或用 `rollback` 回滚单次任务。

## 读取地形和方块

绑定会话后，可先用 `read_heightmap` 查看表层高度和方块，再用 `read_blocks` 查看小片区域里的完整方块状态。两者都需要 `work_ref`、包含两端的相对坐标和正整数步长 `step`。详见 [读取施工区域](https://github.com/Inf-Network/EasyBuildAi/blob/main/docs/construction.zh-CN.md#读取施工区域)。

## 恢复会话

断线后在游戏内执行 `/ebai resume [UUID]`，将恢复提示词交给 AI。AI 使用 `resume_session` 取得原会话的计划、任务进度和工作引用（`work_ref`）。恢复只读取进度，不会重跑施工任务。忘记会话 UUID 时可用 `list_sessions` 查找，有多个候选时由玩家选择。

若写操作发送后未收到响应，请用 `retry_request` 和原请求 ID 重试。这样已受理的请求会返回原结果。工作引用和配对数据保存在本机用户目录的 `~/.easybuildai/`。

[服务端安装与配置](https://github.com/Inf-Network/EasyBuildAi#readme) · [完整施工说明](https://github.com/Inf-Network/EasyBuildAi/blob/main/docs/construction.zh-CN.md)

## 许可证

MCP 自有代码采用 [MIT](LICENSE) 许可证。随包分发的配方辅助代码保留其 [Apache 2.0 许可证](recipe/LICENSE)，依赖库各自适用其原有许可证。
