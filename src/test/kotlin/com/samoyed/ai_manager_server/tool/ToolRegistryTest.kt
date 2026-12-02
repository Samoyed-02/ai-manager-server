package com.samoyed.ai_manager_server.tool

import com.samoyed.ai_manager_server.chat.ConversationChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ToolRegistryTest {

    private val broken = object : AgentTool {
        override val name = "broken"
        override val description = "항상 실패"
        override val inputSchema = objectSchema(emptyList())
        override val maxPerReply: Int? = null
        override fun run(input: ToolInput, ctx: ToolContext): ToolResult =
            throw IllegalStateException("select * from routines where id = 1 at /app/Tools.kt:42")
    }

    @Test
    fun `예상하지 못한 오류는 내부 정보 없이 고정 문구로 돌려준다`() {
        val result = ToolRegistry(listOf(broken)).execute("broken", emptyMap(), ToolContext(ConversationChannel.VOICE, null), mutableMapOf())

        assertFalse(result.ok)
        assertEquals("도구 실행 중 서버 오류가 났어. 사용자에게 잠시 후 다시 시도해 달라고 알려.", result.content)
    }
}
