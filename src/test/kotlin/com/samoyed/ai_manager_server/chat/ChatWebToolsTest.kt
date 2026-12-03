package com.samoyed.ai_manager_server.chat

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.MessageParam
import com.anthropic.services.blocking.MessageService
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import com.samoyed.ai_manager_server.claude.ClaudeCallLogCapture
import org.junit.jupiter.api.Assertions.assertEquals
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
import java.util.UUID

/** 채팅의 웹 검색·페이지 읽기. 스트림은 실제 API 모양의 JSON 이벤트로 만든다 */
@SpringBootTest
@Import(TestcontainersConfiguration::class)
class ChatWebToolsTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var chat: ChatService
    @Autowired lateinit var messages: ChatMessageRepository
    @Autowired lateinit var jdbc: JdbcClient

    private val messageService: MessageService = mock(MessageService::class.java)
    private val events = mutableListOf<ChatEvent>()

    @BeforeEach
    fun setUp() {
        jdbc.sql("delete from conversations").update()
        `when`(client.messages()).thenReturn(messageService)
        events.clear()
    }

    @Test
    fun `요청에 웹 검색과 페이지 읽기 도구가 횟수 제한과 함께 들어간다`() {
        val sent = messageService.streamsInOrder(chatStream { start(); text("답"); end("end_turn") })

        chat.respond(chat.prepare(null, "질문")) { events += it }

        val tools = sent.single().tools().get()
        val search = tools.single { it.isWebSearchTool20260209() }.asWebSearchTool20260209()
        val fetch = tools.single { it.isWebFetchTool20260209() }.asWebFetchTool20260209()
        assertAll(
            // 웹 도구 2개 + 서버 도구 10개 (통화 전용 ask_claude는 빠진다)
            { assertEquals(12, tools.size) },
            { assertTrue(tools.none { it.isTool() && it.asTool().name() == "ask_claude" }) },
            { assertEquals(6L, search.maxUses().get()) },
            { assertEquals("KR", search.userLocation().get().country().get()) },
            { assertEquals(3L, fetch.maxUses().get()) },
            { assertEquals(20_000L, fetch.maxContentTokens().get()) },
        )
    }

    @Test
    fun `검색 인용과 읽은 페이지가 답변 끝에 출처로 붙고 중복은 한 번만 나온다`() {
        val prepared = chat.prepare(null, "요즘 소식 알려줘")
        messageService.streamsInOrder(chatStream {
            start()
            webSearch("소식")
            text("첫째 소식.", citation = "https://news.example.com/a" to "기사 [A]")
            text(" 같은 기사.", citation = "https://news.example.com/a" to "기사 [A]")
            webFetch("https://blog.example.com/b", "블로그 B")
            text(" 블로그 내용.")
            end("end_turn", searches = 1, fetches = 1)
        })

        val (line, _) = ClaudeCallLogCapture().use { log ->
            chat.respond(prepared) { events += it }
            log.single()
        }

        val expectedFooter = "\n\n**출처**\n- [기사 (A)](https://news.example.com/a)\n- [블로그 B](https://blog.example.com/b)"
        assertAll(
            { assertEquals("첫째 소식. 같은 기사. 블로그 내용.$expectedFooter", lastAssistant(prepared.conversationId).content) },
            { assertEquals(MessageStatus.COMPLETE, lastAssistant(prepared.conversationId).status) },
            { assertEquals("웹 검색 1회\n웹 페이지 읽기 1회", lastAssistant(prepared.conversationId).actions) },
            { assertEquals(ChatEvent.Delta(expectedFooter), events[events.size - 2]) },
            { assertEquals(ChatEvent.Done(MessageStatus.COMPLETE), events.last()) },
            { assertTrue(line.contains("web_search_requests=1 web_fetch_requests=1 continuations=0"), line) },
        )
    }

    @Test
    fun `검색하지 않은 답변에는 출처를 붙이지 않는다`() {
        val prepared = chat.prepare(null, "안녕")
        messageService.streamsInOrder(chatStream { start(); text("안녕하세요"); end("end_turn") })

        chat.respond(prepared) { events += it }

        assertEquals("안녕하세요", lastAssistant(prepared.conversationId).content)
        assertEquals(null, lastAssistant(prepared.conversationId).actions)
    }

    @Test
    fun `pause_turn이면 받은 응답을 그대로 붙여 이어 받는다`() {
        val prepared = chat.prepare(null, "자세히 조사해줘")
        val sent = messageService.streamsInOrder(
            chatStream { start(inputTokens = 100); webSearch("조사"); text("앞부분."); end("pause_turn", outputTokens = 20, searches = 1) },
            chatStream { start(inputTokens = 300); text(" 뒷부분."); end("end_turn", outputTokens = 30, searches = 1) },
        )

        val (line, _) = ClaudeCallLogCapture().use { log ->
            chat.respond(prepared) { events += it }
            log.single()
        }

        assertEquals(2, sent.size)
        val (first, second) = sent
        val resent = second.messages().last()
        assertAll(
            // 인용이 없으니 검색한 페이지를 대신 붙인다
            { assertEquals("앞부분. 뒷부분.\n\n**검색한 페이지**\n- [검색 결과](https://example.com/result)", lastAssistant(prepared.conversationId).content) },
            { assertEquals(MessageStatus.COMPLETE, lastAssistant(prepared.conversationId).status) },
            // 이어 보낼 때는 멈춘 응답(검색 블록 포함)을 assistant 메시지로 그대로 붙인다
            { assertEquals(first.messages().size + 1, second.messages().size) },
            { assertEquals(MessageParam.Role.ASSISTANT, resent.role()) },
            { assertTrue(resent.content().asBlockParams().any { it.isServerToolUse() }) },
            { assertTrue(resent.content().asBlockParams().any { it.isWebSearchToolResult() }) },
            { assertTrue(line.contains("input_tokens=400 output_tokens=50"), line) },
            { assertTrue(line.contains("stop_reason=end_turn"), line) },
            { assertTrue(line.contains("web_search_requests=2 web_fetch_requests=0 continuations=1"), line) },
        )
    }

    @Test
    fun `입력 조각 없이 온 서버 도구 블록도 모아서 pause_turn을 이어 받는다`() {
        val prepared = chat.prepare(null, "날씨 알려줘")
        val sent = messageService.streamsInOrder(
            chatStream { start(); webSearch("서울 날씨", inputDelta = false); end("pause_turn", searches = 1) },
            chatStream { start(); text("맑아요."); end("end_turn") },
        )

        chat.respond(prepared) { events += it }

        val resent = sent.last().messages().last().content().asBlockParams()
        assertAll(
            { assertEquals(2, sent.size) },
            // 시작 블록에 있던 입력이 그대로 다시 보내진다
            { assertEquals("서울 날씨", resent.single { it.isServerToolUse() }.asServerToolUse()._input().asObject().get()["query"]!!.asString().get()) },
            { assertEquals(MessageStatus.COMPLETE, lastAssistant(prepared.conversationId).status) },
        )
    }

    @Test
    fun `인용이 없으면 검색한 페이지 중 답변과 겹치는 것을 붙인다`() {
        val prepared = chat.prepare(null, "요즘 소식")
        messageService.streamsInOrder(chatStream {
            start()
            webSearch("포털", resultUrl = "https://news.example.com/tech", title = "뉴스 홈", inputDelta = false)
            webSearch("무관", resultUrl = "https://wiki.example.com/wiki/City_Hall", title = "City Hall", inputDelta = false)
            webSearch("반도체", resultUrl = "https://news.example.com/1", title = "반도체 수출 사상 최대", inputDelta = false)
            webSearch("해킹", resultUrl = "https://news.example.com/2", title = "금융사 해킹 잇따라", inputDelta = false)
            text("반도체 수출이 사상 최대를 기록했고, 금융사 해킹이 잇따랐습니다.")
            end("end_turn", searches = 4)
        })

        chat.respond(prepared) { events += it }

        val expectedFooter = "\n\n**검색한 페이지**\n- [반도체 수출 사상 최대](https://news.example.com/1)\n- [금융사 해킹 잇따라](https://news.example.com/2)"
        assertEquals("반도체 수출이 사상 최대를 기록했고, 금융사 해킹이 잇따랐습니다.$expectedFooter", lastAssistant(prepared.conversationId).content)
    }

    @Test
    fun `이어 받기 한도를 넘기면 받은 만큼 TRUNCATED로 저장한다`() {
        val prepared = chat.prepare(null, "끝없이 조사해줘")
        val paused = { n: Int -> chatStream { start(); webSearch("q$n"); text("$n."); end("pause_turn") } }
        val sent = messageService.streamsInOrder(paused(1), paused(2), paused(3), paused(4))

        chat.respond(prepared) { events += it }

        assertAll(
            // 첫 요청 + 이어 받기 3번
            { assertEquals(4, sent.size) },
            { assertEquals("1.\n\n2.\n\n3.\n\n4.", lastAssistant(prepared.conversationId).content.substringBefore("\n\n**")) },
            { assertEquals(MessageStatus.TRUNCATED, lastAssistant(prepared.conversationId).status) },
            { assertEquals(ChatEvent.Done(MessageStatus.TRUNCATED), events.last()) },
        )
    }

    @Test
    fun `검색 앞에 혼자 나온 짧은 문장은 보내지도 저장하지도 않는다`() {
        val prepared = chat.prepare(null, "이번 주 뉴스")
        messageService.streamsInOrder(chatStream {
            start()
            text("Results are a JSON string; parse it.")
            webSearch("뉴스", inputDelta = false)
            text("이번 주 뉴스입니다.")
            end("end_turn", searches = 1)
        })

        chat.respond(prepared) { events += it }

        val content = lastAssistant(prepared.conversationId).content
        val streamed = events.filterIsInstance<ChatEvent.Delta>().joinToString("") { it.text }
        assertAll(
            { assertEquals("이번 주 뉴스입니다.", content.substringBefore("\n\n**")) },
            { assertEquals(content, streamed) },
        )
    }

    @Test
    fun `검색 앞의 긴 텍스트는 남기고 검색 뒤 답변과 빈 줄로 나눈다`() {
        val prepared = chat.prepare(null, "자세히 알려줘")
        val long = "가".repeat(200)
        messageService.streamsInOrder(chatStream {
            start()
            text(long)
            webSearch("더 찾기", inputDelta = false)
            text("추가로 찾은 내용입니다.")
            end("end_turn", searches = 1)
        })

        chat.respond(prepared) { events += it }

        assertEquals("$long\n\n추가로 찾은 내용입니다.", lastAssistant(prepared.conversationId).content.substringBefore("\n\n**"))
    }

    private fun lastAssistant(conversationId: UUID): ChatMessage =
        messages.findByConversationIdOrderByIdAsc(conversationId).last { it.role == "assistant" }
}
