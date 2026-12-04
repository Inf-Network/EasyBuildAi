package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildAuthorizationDecision
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

internal data class ApprovalService(val name: String, val priority: Int, val provider: BuildAuthorizationProvider)

/** Bounded pools keep hung third-party services from creating unlimited threads or requests. */
internal class BuildApprovals(private val timeoutMillis: Long) : AutoCloseable {
    private fun pool(size: Int, name: String) = ThreadPoolExecutor(
        size, size, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(32),
        { task -> Thread(task, name).apply { isDaemon = true } },
    )
    private val coordinators = pool(2, "EasyBuildAi-approval-coordinator")
    private val providers = pool(4, "EasyBuildAi-approval-provider")

    init { require(timeoutMillis in 1..60_000) }

    fun authorize(request: BuildAuthorizationRequest, services: List<ApprovalService>): CompletableFuture<BuildAuthorizationDecision> {
        val result = CompletableFuture<BuildAuthorizationDecision>()
        try {
            coordinators.execute {
                try {
                    result.complete(check(request, services))
                } catch (_: Exception) {
                    result.complete(BuildAuthorizationDecision.deny("审批服务暂时不可用，请稍后重试。"))
                }
            }
        } catch (_: RejectedExecutionException) {
            result.complete(BuildAuthorizationDecision.deny("审批请求过多，请稍后重试。"))
        }
        return result
    }

    private fun check(request: BuildAuthorizationRequest, services: List<ApprovalService>): BuildAuthorizationDecision {
        for (service in services.sortedWith(compareByDescending<ApprovalService> { it.priority }.thenBy { it.name })) {
            val future = providers.submit<BuildAuthorizationDecision> { service.provider.authorize(request) }
            val decision = try {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
                    ?: return BuildAuthorizationDecision.deny("审批服务 ${service.name} 返回无效结果。")
            } catch (_: Exception) {
                future.cancel(true)
                return BuildAuthorizationDecision.deny("审批服务 ${service.name} 出错或超时，请稍后重试。")
            }
            if (!decision.allowed()) return decision
        }
        return BuildAuthorizationDecision.allow()
    }

    override fun close() {
        coordinators.shutdownNow()
        providers.shutdownNow()
    }
}
