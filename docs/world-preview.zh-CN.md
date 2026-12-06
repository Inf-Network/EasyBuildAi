# P7 MCP 世界预览

世界预览默认启用。已有配置若明确设置了 `world-preview.enabled: false`，改为 `true` 后重启。
预览使用配对和施工共用的 `pairing-port`（默认 `20382`），旧版的 `world-preview.port` 已停用。
反代将 `/v1/preview` 的 WebSocket 请求转发到 `127.0.0.1:20382/v1/preview` 并保留 HTTP Upgrade。
远程入口使用 WSS。本机 MCP 可以直接使用 `http://127.0.0.1:20382` 作为配对地址，预览会自动使用 WS。
客户端使用支持预览的 MCP 和 Node.js 24 或更高版本。

在线工程所有者需要配对和 `easybuildai.preview` 权限。`use_session` 在绑定或恢复时启动后台预热，
`preview_status` 显示已就绪和总区块段数量，`preview_stop` 关闭订阅并释放缓存。`render_world` 返回
384 × 288 的 PNG，由本地 MCP 在无头 Chrome 中调用 Lodestone，使用其内置资源包的方块模型和贴图。
运行 MCP 的电脑需要安装 Google Chrome，也可以通过 `EBAI_PREVIEW_CHROME` 指定 Chromium 可执行文件。
内置资源包未收录的方块可能不显示。省略相机时按工程边界取景，也可以指定相对工程原点的
`camera.position`、`camera.target` 和垂直视角 `camera.fov`。`simulated_plan` 用显式给出的方块状态
叠加推演施工、回滚或恢复，可用空气表示移除。

方块数据只来自获批区域内已加载的区块。缺失区块段计入总覆盖范围，相机可以在工程外取景。
活动工程通过 `/ebai expand` 扩区后，已有订阅会自动更新范围并补齐受影响的区块段。MCP 保留其余缓存。
如果新增范围与已有缓存共用一个区块段，该段在补齐前会暂时从 `ready_sections` 中扣除。
服务端监听玩家放置和挖掘，合并同一坐标的人工改动。WorldEdit、流体等其他操作可用
`preview_refresh(work_ref)` 强制刷新。它会丢弃原缓存并重新订阅，用 `preview_status` 查看补齐进度。
刷新沿用全服采集预算，只读取已加载区块。断线后下次调用预览工具会重订阅并重建快照。

默认全服每 4 tick 最多采一个区块快照。后台工作线程负责 zstd 级别 1 编码和 WebSocket 发包，
`world-preview.send-concurrency` 控制全服后台发送作业数，默认 `1`，范围 `1–8`，重启后生效。
每条连接顺序发送，不同连接共享全服预览载荷预算，默认
128 KiB/s，每条方块消息最多表示 4,096 个位置。长 tick、施工和 P6 读取期间让出采集机会。
服务端最多接受 8 个活动预览订阅，MCP 进程最多缓存 2 个会话，每个会话的估算缓存上限为 96 MiB。

## 隔离 Spigot 实测

Apple M2 Max，Spigot 1.21.11，JDK 21，WorldEdit 7.4.2，1 个 Mineflayer 玩家。工程大小为
64 × 144 × 64（589,824 格，144 个区块段）。密集场景将其中 262,144 格填成随机分布的 8 种方块。
同一进程先测无订阅，再测预热。各阶段取三次 `tick query`，每次覆盖最近 100 tick。表中为三次
读数的中位数，CPU 为 JVM 进程累计 CPU 秒除以墙钟秒，百分比以单核为基准。

| 密集场景 | P50 | P95 | P99 | JVM CPU |
| --- | ---: | ---: | ---: | ---: |
| 无订阅 | 1.9 ms | 2.5 ms | 5.7 ms | 6.7% |
| 预热 | 1.8 ms | 3.3 ms | 7.0 ms | 8.9% |
| 变化 | −0.1 ms | +0.8 ms | +1.3 ms | +2.2 个百分点 |

密集场景在 29.1 秒补齐，zstd 载荷为 158,811 字节，平均约 5.3 KiB/s。12 次人工放置和挖掘
合计发送 672 字节，延迟中位数约 204 ms，最大 767 ms，含机器人操作与 100 ms 轮询间隔。
换相机及 AI 施工、回滚和恢复均观测到零额外方块帧。载荷统计不含 WS、TCP 和 TLS 开销。
同尺寸稀疏场景在 28.8 秒内发送 7,658 字节，两个阶段 JVM 均使用约 8.9% 的单核 CPU。
三次读数的 P95 中位数从 3.9 ms 变为 3.7 ms，P99 中位数从 6.2 ms 变为 15.1 ms，
预热单窗口最高 P99 为 24.8 ms。两组短测的尾延迟波动明显。
这是单玩家本地短测，多订阅、高负荷生产服和公网 WSS 的表现仍待测量。

发包迁移到后台后的同规格密集复测中，无订阅到预热的 P95 为 3.9 → 4.7 ms，P99 为 5.6 → 7.4 ms，
JVM CPU 为 7.9% → 8.8%。预热耗时 29.1 秒，zstd 载荷为 158,796 字节。
向东扩展一格跨越区块边界，原连接只补发 36 个新区块段，共 6,933 字节。再向东扩展一格仍落在同批区块段，
原连接只刷新这 36 段，共 2,122 字节。以上传输量只计方块载荷。

在仓库根目录复跑，依次传入 Spigot JAR、WorldEdit JAR、已接受的 EULA 和 Mineflayer 入口文件。

```sh
npm run build --prefix mcp
./gradlew clean check shadowJar
EBAI_PREVIEW_BENCHMARK=1 EBAI_PREVIEW_DENSE=1 node mcp/test/spigot-cross-server.mjs \
  "$SPIGOT_JAR" "$WORLDEDIT_JAR" "$TEST_EULA" "$MINEFLAYER_ENTRY"
```
