package com.samoyed.ai_manager_server.demo

import com.samoyed.ai_manager_server.auth.AuthService
import com.samoyed.ai_manager_server.auth.LoginResponse
import com.samoyed.ai_manager_server.config.SESSION_ATTRIBUTE
import com.samoyed.ai_manager_server.config.WebConfig
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.util.UUID

/** 데모 서버에만 있는 API. 운영에서는 등록되지 않아 404다 */
@RestController
@ConditionalOnProperty("app.demo-mode", havingValue = "true")
class DemoController(private val demo: DemoService, private val auth: AuthService, private val web: WebConfig) {

    /** 비밀번호·인증 코드 없이 데모 세션을 준다. IP당 시간당 DEMO_ISSUES_PER_HOUR번 */
    @PostMapping("/auth/demo")
    fun issue(http: HttpServletRequest): ResponseEntity<Any> {
        demo.issue(web.clientIp(http))?.let { return tooMany("too_many_attempts", it) }
        val session = auth.issueSession("데모 방문자")
        return ResponseEntity.ok(LoginResponse(session.token, session.sessionId, session.expiresAt))
    }

    /** 통화를 시작할 때마다 부른다(웹 앱 서버가 Gemini 토큰을 만들기 전). 성공하면 1회 차감 */
    @PostMapping("/demo/voice-quota")
    fun voiceQuota(http: HttpServletRequest): ResponseEntity<Any> {
        val session = http.getAttribute(SESSION_ATTRIBUTE) as UUID
        return demo.consume(DemoQuota.VOICE, session)?.let { tooMany("demo_quota", it) } ?: ResponseEntity.ok(emptyMap<String, Any>())
    }

    private fun tooMany(error: String, retryAfter: Long): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", retryAfter.toString()).body(mapOf("error" to error, "retryAfterSeconds" to retryAfter))
}

/**
 * 데모 서버에서 로그인한 요청마다 방문자 세션을 붙이고(대화 목록 분리), 채팅 한도를 세고, 비용이 큰 문서 작성 API를 막는다
 */
@Configuration
@ConditionalOnProperty("app.demo-mode", havingValue = "true")
class DemoWebConfig(private val demo: DemoService) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(object : HandlerInterceptor {
            override fun preHandle(req: HttpServletRequest, res: HttpServletResponse, handler: Any): Boolean {
                val session = req.getAttribute(SESSION_ATTRIBUTE) as UUID? ?: return true
                req.setAttribute(DEMO_SESSION_ATTRIBUTE, session)
                if (req.method != "POST") return true
                when (req.requestURI) {
                    "/tasks" -> return write(res, 403, """{"error":"demo_disabled"}""")
                    // ask_claude도 Claude를 부르므로 채팅 한도에 함께 센다
                    "/chat", "/tools/ask_claude" -> demo.consume(DemoQuota.CHAT, session)?.let {
                        res.setHeader("Retry-After", it.toString())
                        return write(res, 429, """{"error":"demo_quota","retryAfterSeconds":$it}""")
                    }
                }
                return true
            }
        })
    }

    private fun write(res: HttpServletResponse, status: Int, json: String): Boolean {
        res.status = status
        res.contentType = "application/json"
        res.writer.write(json)
        return false
    }
}
