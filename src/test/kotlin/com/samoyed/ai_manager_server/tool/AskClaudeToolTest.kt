package com.samoyed.ai_manager_server.tool

import com.anthropic.client.AnthropicClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.services.blocking.MessageService
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import com.samoyed.ai_manager_server.chat.ConversationChannel
import com.samoyed.ai_manager_server.memory.Memory
import com.samoyed.ai_manager_server.memory.MemoryCategory
import com.samoyed.ai_manager_server.memory.MemoryRepository
import com.samoyed.ai_manager_server.task.anyArg
import com.samoyed.ai_manager_server.task.claudeResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.mockito.Answers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoBean

/** 통화 중 판단이 필요한 질문을 Claude에게 넘기는 도구 */
@SpringBootTest
@Import(TestcontainersConfiguration::class)
class AskClaudeToolTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var registry: ToolRegistry
    @Autowired lateinit var memories: MemoryRepository
    @Autowired lateinit var jdbc: JdbcClient

    private val messageService: MessageService = mock(MessageService::class.java)
    private val sent = mutableListOf<MessageCreateParams>()
    private val voice = ToolContext(ConversationChannel.VOICE, null)

    @BeforeEach
    fun setUp() {
        jdbc.sql("delete from memories").update()
        `when`(client.messages()).thenReturn(messageService)
        sent.clear()
    }

    @Test
    fun `전체 맥락과 가린 질문으로 Claude에게 묻고 답을 돌려준다`() {
        memories.save(Memory(MemoryCategory.GOAL, "사용자는 정보처리기사 실기 합격이 목표다"))
        replies { claudeResponse(text = "이번 주는 SQL 기출부터 풀어 보세요.") }

        val result = registry.execute(
            ASK_CLAUDE_TOOL,
            mapOf("question" to "실기 준비 어떻게 할까? 내 번호는 010-1234-5678이야", "call_context" to "오늘 러닝을 했다고 말함"),
            voice, mutableMapOf(),
        )

        val request = sent.single()
        val user = request.messages().single().content().asString()
        assertAll(
            { assertTrue(result.ok) },
            { assertEquals("이번 주는 SQL 기출부터 풀어 보세요.", result.content) },
            { assertTrue(request.system().get().asString().contains("사용자는 정보처리기사 실기 합격이 목표다")) },
            { assertTrue(request.system().get().asString().contains("소리 내어 읽는다")) },
            { assertTrue(user.contains("오늘 러닝을 했다고 말함")) },
            { assertTrue(user.contains("[가림]")) },
            { assertFalse(user.contains("010-1234-5678")) },
            { assertTrue(request.tools().isEmpty) },
            { assertEquals(com.anthropic.models.messages.OutputConfig.Effort.LOW, request.outputConfig().get().effort().get()) },
        )
    }

    @Test
    fun `Claude가 실패하면 통화가 이어지게 ok=false와 안내를 돌려준다`() {
        replies { throw AnthropicIoException("read timed out") }

        val result = registry.execute(ASK_CLAUDE_TOOL, mapOf("question" to "계획 세워 줘"), voice, mutableMapOf())

        assertFalse(result.ok)
        assertTrue(result.content.contains("아는 범위에서 답해"))
    }

    @Test
    fun `통화에서 10분에 10번까지만 Claude에게 묻는다`() {
        assertEquals(10, registry.find(ASK_CLAUDE_TOOL)!!.maxPerReply)
    }

    @Test
    fun `채팅에서는 쓸 수 없다`() {
        val result = registry.execute(ASK_CLAUDE_TOOL, mapOf("question" to "계획"), ToolContext(ConversationChannel.CHAT, null), mutableMapOf())

        assertFalse(result.ok)
        assertTrue(sent.isEmpty())
    }

    private fun replies(answer: () -> Any) {
        `when`(messageService.create(anyArg(MessageCreateParams::class.java))).thenAnswer {
            sent += it.getArgument<MessageCreateParams>(0)
            answer()
        }
    }
}
