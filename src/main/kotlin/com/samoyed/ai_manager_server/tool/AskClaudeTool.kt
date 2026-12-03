package com.samoyed.ai_manager_server.tool

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.OutputConfig
import com.samoyed.ai_manager_server.chat.ConversationChannel
import com.samoyed.ai_manager_server.claude.createLogged
import com.samoyed.ai_manager_server.claude.text
import com.samoyed.ai_manager_server.memory.SensitiveInfoFilter
import com.samoyed.ai_manager_server.profile.ContextService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

const val ASK_CLAUDE_TOOL = "ask_claude"
const val MAX_ASK_QUESTION = 2_000
const val MAX_ASK_CALL_CONTEXT = 4_000
/** 통화 중 침묵이 길어지지 않게 짧게 기다리고 재시도하지 않는다 */
private val ASK_TIMEOUT: Duration = Duration.ofSeconds(20)

private const val ASK_SYSTEM = """
너는 개인 AI 비서의 생각 담당이야. 통화 중인 음성 비서가 판단이 필요한 질문을 너에게 넘겼고, 네 답은 음성 비서가 그대로 소리 내어 읽는다.
- 2~4문장으로 짧게, 말로 듣기 좋은 문장으로 답해. 목록, 마크다운, 링크, 이모지는 쓰지 마.
- 아래 맥락(기억, 목표, 최근 대화, 활동)을 활용해 이 사용자에게 맞게 답해. 맥락에 없는 사실은 지어내지 말고 모른다고 말해.
- 너는 도구를 쓸 수 없어. 등록·기록이 필요하면 음성 비서가 하도록 무엇을 하면 되는지만 말해.
"""

/**
 * 통화(Gemini Live) 전용: 판단이 필요한 질문을 Claude에게 넘긴다. Gemini는 듣고 말하고, 생각은 Claude가 한다.
 * 채팅의 전체 맥락을 쓰지만 도구는 주지 않는다(실행은 음성 비서가 기존 도구로 한다)
 */
@Component
class AskClaudeTool(
    private val client: AnthropicClient,
    private val context: ContextService,
    @Value("\${claude.model}") private val model: String,
) : AgentTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = ASK_CLAUDE_TOOL
    override val description = """
        판단이 필요한 질문을 생각 담당(Claude)에게 넘기고 답을 받는다. 조언, 계획 세우기, 기억·목표·활동을 엮어서 생각해야 하는 질문일 때 호출해.
        인사, 잡담, 단순한 사실 확인, 등록·기록 요청은 직접 처리해. 기다리는 동안 "잠깐 생각해 볼게요"처럼 짧게 말하고,
        받은 답은 줄이거나 바꾸지 말고 그대로 전해.
    """.trimIndent()
    override val inputSchema = objectSchema(
        listOf("question"),
        "question" to stringProp("사용자의 질문. 사용자가 한 말에 가깝게", MAX_ASK_QUESTION),
        "call_context" to stringProp("이번 통화에서 나온, 질문을 이해하는 데 필요한 내용. 생각 담당은 통화 내용을 볼 수 없다", MAX_ASK_CALL_CONTEXT),
    )
    /** 통화 전용이라 VOICE_TOOL_WINDOW(10분) 동안의 상한이다. Claude 호출 비용을 묶는다 */
    override val maxPerReply = 10
    override val voiceOnly = true

    override fun run(input: ToolInput, ctx: ToolContext): ToolResult {
        if (ctx.channel != ConversationChannel.VOICE) return ToolResult.error("$ASK_CLAUDE_TOOL 은(는) 통화에서만 쓸 수 있어.")
        // 채팅 입력처럼 Claude로 보내기 전에 가린다
        val question = SensitiveInfoFilter.redact(input.string("question", MAX_ASK_QUESTION))
        val callContext = input.optionalString("call_context", MAX_ASK_CALL_CONTEXT)?.let(SensitiveInfoFilter::redact)
        val params = MessageCreateParams.builder()
            .model(model)
            // 기본 사고(thinking)가 400토큰을 다 써서 답이 잘리거나 비었다(live-check 20번). 사고 끄기는 이 모델이 400으로 거절해서,
            // 노력 수준을 낮춰 사고와 지연을 줄이고 상한은 넉넉히 둔다
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .maxTokens(1024)
            .system(ASK_SYSTEM.trimIndent() + "\n\n" + context.forClaude())
            .addUserMessage(if (callContext == null) question else "[이번 통화에서 나온 내용]\n$callContext\n\n[질문]\n$question")
            .build()
        val message = try {
            client.createLogged(params, "voice_ask", UUID.randomUUID(), model, ASK_TIMEOUT, maxRetries = 0)
        } catch (e: Exception) {
            log.warn("ask_claude failed: {}", e.javaClass.simpleName)
            return ToolResult.error("지금은 깊이 생각하기 어렵다고 짧게 말하고, 아는 범위에서 답해.")
        }
        val text = message.text()
        return when {
            message.stopReason().orElse(null) == StopReason.REFUSAL || text.isEmpty() ->
                ToolResult.error("이 질문에는 답을 받지 못했어. 사용자에게 다르게 물어봐 달라고 해.")
            else -> ToolResult(true, text, "Claude에게 물어봄")
        }
    }
}
