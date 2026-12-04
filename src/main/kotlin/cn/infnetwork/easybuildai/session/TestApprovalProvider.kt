package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildAuthorizationDecision
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest

/** Opt-in administrator diagnostic; disabled by default. */
internal class TestApprovalProvider(private val mode: String, private val delayMillis: Long) : BuildAuthorizationProvider {
    override fun authorize(request: BuildAuthorizationRequest): BuildAuthorizationDecision {
        return when (mode) {
            "allow" -> BuildAuthorizationDecision.allow()
            "deny" -> BuildAuthorizationDecision.deny("测试审批器拒绝本次开工。")
            "error" -> error("Configured test approval failure")
            "timeout" -> {
                Thread.sleep(delayMillis)
                BuildAuthorizationDecision.allow()
            }
            else -> error("Unknown test approval mode")
        }
    }
}
