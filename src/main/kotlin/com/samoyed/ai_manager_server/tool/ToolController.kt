package com.samoyed.ai_manager_server.tool

import com.samoyed.ai_manager_server.chat.ConversationChannel
import com.samoyed.ai_manager_server.config.SESSION_ATTRIBUTE
import com.samoyed.ai_manager_server.memory.SensitiveInfoFilter.redactKeepingIds
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

data class ToolDeclaration(val name: String, val description: String, val parameters: Map<String, Any>)
data class ToolCallRequest(val args: Map<String, Any?> = emptyMap())
data class ToolCallResponse(val ok: Boolean, val result: String?, val error: String?, val summary: String?)

/**
 * 통화(Gemini)용 도구 중계. 클라이언트가 목록을 함수 선언으로 등록하고, 함수 호출이 오면 여기로 보낸 뒤 결과를 Gemini에 돌려준다.
 * 도구 실패(입력 오류 등)는 200 + ok=false로 돌려줘 모델이 사유를 보고 사용자에게 설명하게 한다
 */
@RestController
@RequestMapping("/tools")
class ToolController(private val registry: ToolRegistry, private val windows: VoiceToolWindows) {

    @GetMapping
    fun list(): List<ToolDeclaration> = registry.tools.map { ToolDeclaration(it.name, it.description, it.inputSchema) }

    @PostMapping("/{name}")
    fun call(@PathVariable name: String, @RequestBody(required = false) req: ToolCallRequest?, http: HttpServletRequest): ToolCallResponse {
        val tool = registry.find(name) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        // 통화에는 답변 단위가 없어, 도구별 상한을 세션별 VOICE_TOOL_WINDOW 동안에 적용한다
        val session = http.getAttribute(SESSION_ATTRIBUTE) as UUID
        val max = tool.maxPerReply
        if (max != null && !windows.tryAcquire(session, name, max)) {
            return ToolCallResponse(false, null, "최근 ${VOICE_TOOL_WINDOW.toMinutes()}분 동안 $name 은(는) 최대 ${max}번까지야. 더 부르지 말고 사용자에게 알려.", null)
        }
        val result = registry.execute(name, req?.args ?: emptyMap(), ToolContext(ConversationChannel.VOICE, null), mutableMapOf())
        if (!result.ok && max != null) windows.release(session, name)
        // 결과는 Gemini(Google)로 간다. 루틴 메시지 등에 든 번호·이메일은 가리고 id는 남긴다
        return if (result.ok) ToolCallResponse(true, redactKeepingIds(result.content), null, result.summary?.let(::redactKeepingIds))
        else ToolCallResponse(false, null, redactKeepingIds(result.content), null)
    }
}
