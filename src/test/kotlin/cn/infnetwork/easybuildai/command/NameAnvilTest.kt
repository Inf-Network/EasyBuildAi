package cn.infnetwork.easybuildai.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NameAnvilTest {
    @Test fun `both entry points accept spaced names and reject invalid input`() {
        assertEquals("水晶 宫殿", validatedBuildName("  水晶 宫殿  "))
        assertNull(validatedBuildName("   "))
        assertNull(validatedBuildName("a".repeat(49)))
        assertNull(validatedBuildName("a\nb"))
        assertNull(validatedBuildName("§a名称"))
    }
}
