package com.samoyed.ai_manager_server.tool

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.ToolUnion
import com.anthropic.models.messages.UserLocation
import com.anthropic.models.messages.WebSearchTool20260209
import com.anthropic.models.messages.OutputConfig
import com.samoyed.ai_manager_server.chat.ConversationChannel
import com.samoyed.ai_manager_server.claude.createLogged
import com.samoyed.ai_manager_server.memory.SensitiveInfoFilter
import com.samoyed.ai_manager_server.profile.ContextService
import com.samoyed.ai_manager_server.routine.RoutineSchedule
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

const val ASK_CLAUDE_TOOL = "ask_claude"
const val MAX_ASK_QUESTION = 2_000
const val MAX_ASK_CALL_CONTEXT = 4_000
/** 검색은 몇 초씩 걸려서 한 번 위임에 한 번만 한다(2번 검색한 질문이 11.6초). 페이지 읽기(web fetch)는 더 느려서 넣지 않는다 */
const val MAX_ASK_WEB_SEARCHES = 1L
/** 검색한 위임은 1회 약 $0.06~0.14라 하루(한국 날짜) 횟수를 묶는다. 데모는 방문자가 많아 조금 더 둔다 */
const val ASK_SEARCHES_PER_DAY = 30
const val ASK_SEARCHES_PER_DAY_DEMO = 50
/** 통화 중 침묵이 길어지지 않게 짧게 기다리고 재시도하지 않는다 */
private val ASK_TIMEOUT: Duration = Duration.ofSeconds(20)

private const val ASK_SYSTEM = """
너는 개인 AI 비서의 생각 담당이야. 통화 중인 음성 비서가 판단이 필요한 질문을 너에게 넘겼고, 네 답은 음성 비서가 그대로 소리 내어 읽는다.
- 1~2문장으로 짧게, 말로 듣기 좋은 문장으로 답해. 목록, 마크다운, 링크, 이모지는 쓰지 마.
- 아래 맥락(기억, 목표, 최근 대화, 활동)을 활용해 이 사용자에게 맞게 답해. 맥락에 없는 사실은 지어내지 말고 모른다고 말해.
- 웹 검색을 쓸 수 있으면 한 번만 검색해. 검색했으면 URL은 말하지 말고 출처 이름은 한 번만 짧게 말해. 주의할 점은 꼭 필요할 때만 한마디로.
- 검색이 잘 됐는지, 어떻게 찾았는지 같은 과정은 말하지 마. 답만 항상 한국어로 말해.
- 웹 검색을 쓸 수 없는데 최신 정보가 필요한 질문이면, 지어내지 말고 최신 정보는 확인하지 못했다고 말해.
- 웹 검색 말고 다른 도구는 없어. 등록·기록이 필요하면 음성 비서가 하도록 무엇을 하면 되는지만 말해.
"""

private val ASK_WEB_SEARCH = ToolUnion.ofWebSearchTool20260209(
    WebSearchTool20260209.builder()
        .maxUses(MAX_ASK_WEB_SEARCHES)
        .userLocation(UserLocation.builder().country("KR").timezone("Asia/Seoul").build())
        .build()
)

/**
 * 통화(Gemini Live) 전용: 판단이 필요한 질문을 Claude에게 넘긴다. Gemini는 듣고 말하고, 생각은 Claude가 한다.
 * 채팅의 전체 맥락을 쓰지만 도구는 주지 않는다(실행은 음성 비서가 기존 도구로 한다)
 */
@Component
class AskClaudeTool(
    private val client: AnthropicClient,
    private val context: ContextService,
    @Value("\${claude.model}") private val model: String,
    @Value("\${app.demo-mode:false}") demoMode: Boolean = false,
) : AgentTool {
    private val log = LoggerFactory.getLogger(javaClass)
    private val searchesPerDay = if (demoMode) ASK_SEARCHES_PER_DAY_DEMO else ASK_SEARCHES_PER_DAY

    /** shortcut: 오늘 검색한 위임 수를 서버 메모리에만 센다(재시작하면 초기화, 인스턴스 하나 전제). 인스턴스를 늘리면 DB로 옮긴다 */
    private var searchDay: LocalDate? = null
    private var searchesToday = 0

    override val name = ASK_CLAUDE_TOOL
    override val description = """
        판단이 필요한 질문을 생각 담당(Claude)에게 넘기고 답을 받는다. 조언, 계획 세우기, 기억·목표·활동을 엮어서 생각해야 하는 질문일 때 호출해.
        날씨·환율·주가·일정·뉴스처럼 최신 정보가 필요한 질문도 호출하고, 그때는 web_search를 true로 보내(생각 담당이 웹 검색을 한다).
        인사, 잡담, 단순한 사실 확인, 등록·기록 요청은 직접 처리해. 기다리는 동안 "잠깐 생각해 볼게요"처럼 짧게 말하고,
        받은 답은 줄이거나 바꾸지 말고 그대로 전해.
    """.trimIndent()
    override val inputSchema = objectSchema(
        listOf("question"),
        "question" to stringProp("사용자의 질문. 사용자가 한 말에 가깝게", MAX_ASK_QUESTION),
        "call_context" to stringProp("이번 통화에서 나온, 질문을 이해하는 데 필요한 내용. 생각 담당은 통화 내용을 볼 수 없다", MAX_ASK_CALL_CONTEXT),
        "web_search" to mapOf("type" to "boolean", "description" to "날씨·환율·주가·일정·뉴스처럼 최신 정보가 필요하면 true. 아니면 생략하거나 false"),
    )
    /** 통화 전용이라 VOICE_TOOL_WINDOW(10분) 동안의 상한이다. Claude 호출 비용을 묶는다 */
    override val maxPerReply = 10
    override val voiceOnly = true

    override fun run(input: ToolInput, ctx: ToolContext): ToolResult {
        if (ctx.channel != ConversationChannel.VOICE) return ToolResult.error("$ASK_CLAUDE_TOOL 은(는) 통화에서만 쓸 수 있어.")
        // 채팅 입력처럼 Claude로 보내기 전에 가린다
        val question = SensitiveInfoFilter.redact(input.string("question", MAX_ASK_QUESTION))
        val callContext = input.optionalString("call_context", MAX_ASK_CALL_CONTEXT)?.let(SensitiveInfoFilter::redact)
        // 검색 도구는 붙이기만 해도 입력이 약 6천 토큰 늘어(비용 약 4.5배) 필요할 때만 붙인다
        val search = input.optionalBoolean("web_search") == true
        if (search && !takeSearch()) {
            return ToolResult.error("오늘 검색 한도를 다 썼어. 사용자에게 지금은 최신 정보를 찾을 수 없다고 짧게 알려.")
        }
        val params = MessageCreateParams.builder()
            .model(model)
            // 기본 사고(thinking)가 400토큰을 다 써서 답이 잘리거나 비었다(live-check 20번). 사고 끄기는 이 모델이 400으로 거절해서,
            // 노력 수준을 낮춰 사고와 지연을 줄이고 상한은 넉넉히 둔다
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .maxTokens(1024)
            .system(ASK_SYSTEM.trimIndent() + "\n\n" + context.forClaude())
            .apply { if (search) addTool(ASK_WEB_SEARCH) }
            .addUserMessage(if (callContext == null) question else "[이번 통화에서 나온 내용]\n$callContext\n\n[질문]\n$question")
            .build()
        val message = try {
            client.createLogged(params, "voice_ask", UUID.randomUUID(), model, ASK_TIMEOUT, maxRetries = 0)
        } catch (e: Exception) {
            log.warn("ask_claude failed: {}", e.javaClass.simpleName)
            return ToolResult.error("지금은 깊이 생각하기 어렵다고 짧게 말하고, 아는 범위에서 답해.")
        }
        // 검색이 길어져 pause_turn으로 멈춰도 이어 받지 않는다(통화 대기를 늘리지 않는다). 그때까지의 답이 있으면 쓴다
        val text = spokenAnswer(message)
        return when {
            message.stopReason().orElse(null) == StopReason.REFUSAL || text.isEmpty() ->
                ToolResult.error("이 질문에는 답을 받지 못했어. 사용자에게 다르게 물어봐 달라고 해.")
            else -> ToolResult(true, text, "Claude에게 물어봄")
        }
    }

    @Synchronized
    private fun takeSearch(): Boolean {
        val today = LocalDate.now(RoutineSchedule.ZONE)
        if (searchDay != today) {
            searchDay = today
            searchesToday = 0
        }
        if (searchesToday >= searchesPerDay) return false
        searchesToday++
        return true
    }

    /** 검색했으면 마지막 검색 결과 뒤의 글만 답으로 쓴다. 검색 전의 "찾아볼게요" 같은 문장을 음성 비서가 읽지 않게 */
    private fun spokenAnswer(message: Message): String {
        val blocks = message.content()
        val lastSearch = blocks.indexOfLast { it.isServerToolUse() || it.isWebSearchToolResult() }
        val text = blocks.drop(lastSearch + 1).mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim()
        // 검색 뒤 "Search results weren't useful, …" 같은 영어 메모 줄이 앞에 붙은 적이 있다(live-check 21번). 한글 답이 있으면 그 앞의 한글 없는 줄은 뺀다
        val lines = text.lines()
        val firstKorean = lines.indexOfFirst { line -> line.any { it in '가'..'힣' } }
        return if (firstKorean > 0) lines.drop(firstKorean).joinToString("\n").trim() else text
    }
}
