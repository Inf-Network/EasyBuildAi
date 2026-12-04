package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildAuthorizationDecision
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest
import cn.infnetwork.easybuildai.api.BuildOperation
import cn.infnetwork.easybuildai.api.BuildRegion
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuildApprovalsTest {
    private val request = BuildAuthorizationRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
        BuildRegion(0, 0, 0, 31, 15, 23), BuildOperation.CREATE_SESSION)

    @Test fun `no service allows and all services follow priority then plugin name`() {
        BuildApprovals(1000).use { approvals ->
            assertTrue(approvals.authorize(request, emptyList()).get(2, TimeUnit.SECONDS).allowed())
            val called = mutableListOf<String>()
            val caller = Thread.currentThread()
            fun service(name: String, priority: Int) = ApprovalService(name, priority, BuildAuthorizationProvider {
                assertTrue(Thread.currentThread() !== caller)
                assertEquals(request, it)
                called.add(name)
                BuildAuthorizationDecision.allow()
            })
            val services = listOf(service("Z", 1), service("B", 4), service("A", 4), service("C", 2))
            assertTrue(approvals.authorize(request, services).get(2, TimeUnit.SECONDS).allowed())
            assertEquals(listOf("A", "B", "C", "Z"), called)
        }
    }

    @Test fun `denial preserves reason and stops later services`() {
        BuildApprovals(1000).use { approvals ->
            var laterCalled = false
            val services = listOf(
                ApprovalService("first", 2) { BuildAuthorizationDecision.deny("没有建造许可") },
                ApprovalService("later", 1) { laterCalled = true; BuildAuthorizationDecision.allow() },
            )
            val decision = approvals.authorize(request, services).get(2, TimeUnit.SECONDS)
            assertFalse(decision.allowed())
            assertEquals("没有建造许可", decision.reason())
            assertFalse(laterCalled)
        }
    }

    @Test fun `exception and timeout fail closed without calling later services`() {
        for (mode in listOf("error", "timeout")) {
            BuildApprovals(50).use { approvals ->
                var laterCalled = false
                val interrupted = CountDownLatch(1)
                val services = listOf(
                    ApprovalService("test", 2) {
                        if (mode == "error") error("Private diagnostic")
                        try { CountDownLatch(1).await() } finally { interrupted.countDown() }
                        BuildAuthorizationDecision.allow()
                    },
                    ApprovalService("later", 1) { laterCalled = true; BuildAuthorizationDecision.allow() },
                )
                val decision = approvals.authorize(request, services).get(2, TimeUnit.SECONDS)
                assertFalse(decision.allowed())
                assertFalse(decision.reason().contains("Private diagnostic"))
                assertFalse(laterCalled)
                if (mode == "timeout") assertTrue(interrupted.await(1, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun `null result from Java provider denies and stops later services`() {
        BuildApprovals(1000).use { approvals ->
            var laterCalled = false
            val services = listOf(
                ApprovalService("invalid", 2) { null },
                ApprovalService("later", 1) { laterCalled = true; BuildAuthorizationDecision.allow() },
            )
            assertFalse(approvals.authorize(request, services).get(2, TimeUnit.SECONDS).allowed())
            assertFalse(laterCalled)
        }
    }

    @Test fun `closed approval engine rejects new requests`() {
        val approvals = BuildApprovals(100)
        approvals.close()
        assertFalse(approvals.authorize(request, emptyList()).get(1, TimeUnit.SECONDS).allowed())
    }
}
