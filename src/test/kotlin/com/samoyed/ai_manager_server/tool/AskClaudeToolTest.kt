package com.samoyed.ai_manager_server.tool

import com.anthropic.client.AnthropicClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.models.messages.ContentBlock
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.ServerToolUsage
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlock
import com.anthropic.models.messages.Usage
import com.samoyed.ai_manager_server.claude.ClaudeCallLogCapture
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
import java.util.Optional

/** 통화 중 판단이 필요한 질문을 Claude에게 넘기는 도구 */
@SpringBootTest
@Import(TestcontainersConfiguration::class)
class AskClaudeToolTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var registry: ToolRegistry
    @Autowired lateinit var memories: MemoryRepository
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var context: com.samoyed.ai_manager_server.profile.ContextService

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
            // web_search를 보내지 않으면 검색 도구를 붙이지 않는다(붙이기만 해도 비용이 크게 는다)
            { assertTrue(request.tools().isEmpty) },
            { assertEquals(com.anthropic.models.messages.OutputConfig.Effort.LOW, request.outputConfig().get().effort().get()) },
        )
    }

    @Test
    fun `검색했으면 검색 전 문장은 빼고 결과 뒤의 답만 돌려주고, 검색 횟수를 남긴다`() {
        replies { searchedResponse() }

        val (result, logged) = ClaudeCallLogCapture().use { log ->
            registry.execute(ASK_CLAUDE_TOOL, mapOf("question" to "오늘 서울 날씨 어때?", "web_search" to true), voice, mutableMapOf()) to log.single().second
        }

        assertAll(
            { assertEquals(1L, sent.single().tools().get().single().asWebSearchTool20260209().maxUses().get()) },
            { assertTrue(result.ok) },
            { assertEquals("서울은 지금 맑고 3도예요.", result.content) },
            { assertEquals("1", logged["web_search_requests"]) },
        )
    }

    @Test
    fun `검색 뒤 앞에 붙은 영어 메모 줄은 빼고 한국어 답만 돌려준다`() {
        replies { searchedResponse(answer = "Search results weren't useful, so I'll answer from what I know.\n서울 지하철 기본요금은 1,550원이에요.") }

        val result = registry.execute(ASK_CLAUDE_TOOL, mapOf("question" to "지하철 요금", "web_search" to true), voice, mutableMapOf())

        assertEquals("서울 지하철 기본요금은 1,550원이에요.", result.content)
    }

    @Test
    fun `검색이 길어져 멈추면 이어 받지 않고 그때까지의 답이 없으면 안내를 돌려준다`() {
        replies { searchedResponse(answer = null, stopReason = StopReason.PAUSE_TURN) }

        val result = registry.execute(ASK_CLAUDE_TOOL, mapOf("question" to "최근 뉴스 알려 줘", "web_search" to true), voice, mutableMapOf())

        assertAll(
            { assertFalse(result.ok) },
            { assertEquals(1, sent.size) },
        )
    }

    /** "찾아볼게요" → 검색 → 결과 → 답 순서의 응답 */
    private fun searchedResponse(answer: String? = "서울은 지금 맑고 3도예요.", stopReason: StopReason = StopReason.END_TURN): Message {
        fun text(t: String): ContentBlock {
            val tb = mock(TextBlock::class.java)
            `when`(tb.text()).thenReturn(t)
            return mock(ContentBlock::class.java).also { `when`(it.text()).thenReturn(Optional.of(tb)) }
        }
        val use = mock(ContentBlock::class.java).also { `when`(it.isServerToolUse()).thenReturn(true) }
        val found = mock(ContentBlock::class.java).also { `when`(it.isWebSearchToolResult()).thenReturn(true) }
        val tools = mock(ServerToolUsage::class.java).also { `when`(it.webSearchRequests()).thenReturn(1L) }
        val usage = mock(Usage::class.java)
        `when`(usage.inputTokens()).thenReturn(100L)
        `when`(usage.outputTokens()).thenReturn(20L)
        `when`(usage.serverToolUse()).thenReturn(Optional.of(tools))
        // 다른 stub을 설정하는 도중에 mock을 만들면 안 되므로 목록을 먼저 만든다
        val blocks = listOfNotNull(text("잠깐 찾아볼게요."), use, found, answer?.let(::text))
        val message = mock(Message::class.java)
        `when`(message.content()).thenReturn(blocks)
        `when`(message.stopReason()).thenReturn(Optional.of(stopReason))
        `when`(message.usage()).thenReturn(usage)
        return message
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
    fun `검색한 위임은 하루 한도까지만 하고, 넘으면 Claude를 부르지 않는다`() {
        val tool = AskClaudeTool(client, context, "test-model")
        replies { claudeResponse(text = "맑아요.") }

        val results = (1..ASK_SEARCHES_PER_DAY + 1).map { tool.run(ToolInput(mapOf("question" to "날씨", "web_search" to true)), voice) }

        assertAll(
            { assertEquals(ASK_SEARCHES_PER_DAY, results.count { it.ok }) },
            { assertTrue(results.last().content.contains("검색 한도")) },
            { assertEquals(ASK_SEARCHES_PER_DAY, sent.size) },
            // 검색 없는 위임은 한도와 상관없다
            { assertTrue(tool.run(ToolInput(mapOf("question" to "계획")), voice).ok) },
        )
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
