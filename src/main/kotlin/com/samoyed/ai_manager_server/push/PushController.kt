package com.samoyed.ai_manager_server.push

import com.samoyed.ai_manager_server.config.SESSION_ATTRIBUTE
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import java.net.URI
import java.util.UUID

private const val B64URL = "^[A-Za-z0-9_-]+={0,2}$"

data class SubscriptionKeys(
    @field:NotNull @field:Size(max = 200) @field:Pattern(regexp = B64URL) val p256dh: String?,
    @field:NotNull @field:Size(max = 200) @field:Pattern(regexp = B64URL) val auth: String?,
)

/** 브라우저 PushSubscription.toJSON() 그대로 */
data class SubscribeRequest(
    @field:NotNull @field:Size(max = 1000) val endpoint: String?,
    @field:NotNull @field:Valid val keys: SubscriptionKeys?,
)

data class UnsubscribeRequest(@field:NotNull @field:Size(max = 1000) val endpoint: String?)

private val ALLOWED_HOSTS = setOf("web.push.apple.com", "fcm.googleapis.com", "updates.push.services.mozilla.com")
private val ALLOWED_SUFFIXES = listOf(".push.apple.com", ".notify.windows.com")

/** 서버가 이 주소로 요청을 보내므로(SSRF) 알려진 푸시 서비스의 https 주소만 받는다 */
fun isAllowedPushEndpoint(endpoint: String): Boolean {
    val uri = runCatching { URI(endpoint) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" && uri.port == -1 && (host in ALLOWED_HOSTS || ALLOWED_SUFFIXES.any { host.endsWith(it) })
}

/** VAPID 키가 없는 서버에는 이 컨트롤러가 없어 세 API 모두 404다 */
@RestController
@RequestMapping("/push")
@ConditionalOnProperty("app.vapid.private-key")
class PushController(
    private val subscriptions: PushSubscriptions,
    @Value("\${app.vapid.public-key}") private val publicKey: String,
) {
    @GetMapping("/public-key")
    fun publicKey() = mapOf("publicKey" to publicKey)

    @PostMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribe(@Valid @RequestBody req: SubscribeRequest, http: HttpServletRequest) {
        val endpoint = req.endpoint!!
        if (!isAllowedPushEndpoint(endpoint)) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "지원하지 않는 푸시 주소입니다")
        subscriptions.upsert(currentSession(http), endpoint, req.keys!!.p256dh!!, req.keys.auth!!)
    }

    @DeleteMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unsubscribe(@Valid @RequestBody req: UnsubscribeRequest) {
        subscriptions.delete(req.endpoint!!)
    }

    private fun currentSession(http: HttpServletRequest): UUID =
        http.getAttribute(SESSION_ATTRIBUTE) as UUID? ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "로그인한 세션에서만 할 수 있습니다")
}
