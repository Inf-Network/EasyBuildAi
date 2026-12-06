# 施工审批 API

使用 JDK 21，编译时依赖 `build/libs/EasyBuildAi-1.0.0-api.jar`（`./gradlew apiJar`）。
Gradle 示例：`compileOnly(files("libs/EasyBuildAi-1.0.0-api.jar"))`。
API JAR 只包含 `cn.infnetwork.easybuildai.api` 下的 Java 类型，不需要 Kotlin 运行库。
不要把这些类打包进第三方插件；运行时使用 EasyBuildAi 提供的同一份类。
第三方 `plugin.yml` 声明 `depend: [EasyBuildAi]`，在启用时注册，在停用时注销。

```java
import cn.infnetwork.easybuildai.api.BuildAuthorizationDecision;
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider;
import org.bukkit.plugin.ServicePriority;

// 在第三方 JavaPlugin.onEnable() 中：
getServer().getServicesManager().register(BuildAuthorizationProvider.class, request -> {
    // 查询线程安全的领地快照或外部权限服务，不能直接读取/修改 Bukkit 世界。
    boolean allowed = permissionBackend.mayBuild(
        request.playerId(), request.serverId(), request.worldId(),
        request.region(), request.operation());
    return allowed ? BuildAuthorizationDecision.allow()
        : BuildAuthorizationDecision.deny("该区域尚未获得建造许可。");
}, this, ServicePriority.Normal);

// 在 onDisable() 中：getServer().getServicesManager().unregisterAll(this);
```

`BuildAuthorizationRequest` 和 `BuildRegion` 为 Java record，所有字段不可变。
请求包含玩家、服务器、世界 UUID、世界绝对坐标闭区间及操作类型。
`CREATE_SESSION` 在创建、扩展或重新开启会话时调用。扩展时逐个审批新增的长方体，重开时逐个审批所有区域。`EXECUTE_PLAN` 在施工、回溯或回滚的首次世界写入前逐个审批工程区域。
区域两端均包含，尺寸使用 long 计算。

EasyBuildAi 从 `ServicesManager.getRegistrations` 获取所有注册项。每项按优先级
从高到低执行，同级按插件名称的自然顺序排序；同一插件同级多次注册时按注册集合顺序执行，
建议每个插件只注册一次。任何拒绝、null、异常或超时都会停止后续调用。无服务时通过外部审批。
拒绝原因是面向玩家的纯文本，请勿包含凭据或内部诊断。

`authorize` 在后台线程中调用，多个申请可能并发。实现必须线程安全并响应线程中断，
自行为数据库和网络设置超时。不得直接访问要求主线程的 Bukkit API；需要世界信息时应由
第三方插件自行维护线程安全快照，避免通过同步等待主线程造成死锁。
服务超时后取消调用并拒绝当前申请，忽略中断的第三方调用可能仍在后台继续运行；
线程池及排队长度有界，耗尽时新申请会被拒绝。

开始审批前检查配对、选区有效性、范围限制与区域冲突；审批后在主线程重新检查权限、
配对绑定及其撤销版本、选区、世界边界、服务注册项与冲突，最后原子保存会话。
审批结果仅对应本次请求，不缓存为后续施工的永久授权。手动建造和 WorldEdit 的保护仍由
原有插件负责。

自动化验证：`./gradlew test` 覆盖无服务、多服务排序、任一拒绝、异常、超时及停止后续调用，
并覆盖并发重叠、存储失败、重启恢复、闭区间范围和体积限制。真实服务端仍需验证
WorldEdit 选区、聊天复制按钮，以及第三方领地插件的实际联动。
