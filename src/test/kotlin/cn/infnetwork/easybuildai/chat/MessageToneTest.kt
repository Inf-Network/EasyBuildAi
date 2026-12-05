package cn.infnetwork.easybuildai.chat

import net.md_5.bungee.api.chat.ClickEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessageToneTest {
    @Test fun `short lines preserve words and Unicode code points`() {
        assertEquals(listOf("alpha beta", "gamma"), chatLines("alpha beta gamma", 10))
        assertEquals(listOf("建筑", "会话", "😀"), chatLines("建筑会话😀", 4))
        val lines = chatLines("状态：任务进行中。请等待当前批次完成。\n下一行", 12)
        assertTrue(lines.all { line -> line.codePoints().toArray().let { it.size + it.count { cp -> cp >= 128 } } <= 12 })
        assertEquals("下一行", lines.last())
    }

    @Test fun `message categories differ and copy action retains full identifier`() {
        assertEquals(MessageTone.entries.size, MessageTone.entries.map { it.color }.toSet().size)
        val id = "a28a1521-26ef-4e61-9137-c0e658e12d07"
        val action = MessageAction.copy("复制 UUID", id)
        assertEquals(ClickEvent.Action.COPY_TO_CLIPBOARD, action.click.action)
        assertEquals(id, action.click.value)
    }
}
