package com.samoyed.ai_manager_server.push

import com.samoyed.ai_manager_server.routine.Notification
import com.samoyed.ai_manager_server.routine.NotificationRepository
import com.samoyed.ai_manager_server.routine.NotificationSaved
import com.zerodeplibs.webpush.PushSubscription
import com.zerodeplibs.webpush.httpclient.StandardHttpClientRequestPreparer
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

private const val MAX_PUSH_BODY = 200

/**
 * 알림함에 저장된 알림을 등록된 기기로 보낸다. 실패해도 알림함에는 남아 다음 대화에서 전해진다.
 * shortcut: 커밋 후 서버가 죽거나 푸시 서비스가 일시 오류면 그 푸시는 유실됨(알림함엔 남음), 유실이 문제되면 notifications.pushed_at 아웃박스로
 */
@Component
@ConditionalOnProperty("app.vapid.private-key")
class WebPushSender(
    private val subscriptions: PushSubscriptions,
    private val notifications: NotificationRepository,
    private val json: JsonMapper,
    txManager: PlatformTransactionManager,
    @Value("\${app.vapid.public-key}") publicKey: String,
    @Value("\${app.vapid.private-key}") privateKey: String,
    @Value("\${app.vapid.subject}") private val subject: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val keyPair = vapidKeyPair(VapidKeys(publicKey, privateKey))
    // AFTER_COMMIT 단계에서는 원래 트랜잭션이 끝나 있어, 쓰기는 새 트랜잭션으로 해야 반영된다
    private val newTx = TransactionTemplate(txManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    /** 테스트에서 바꿔 끼운다. 응답 상태 코드를 돌려준다 */
    internal var send: (HttpRequest) -> Int = { http.send(it, HttpResponse.BodyHandlers.discarding()).statusCode() }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onSaved(event: NotificationSaved) {
        val notification = notifications.findById(event.notificationId).orElse(null) ?: return
        val body = payload(notification)
        subscriptions.active().forEach { sub ->
            try {
                val status = send(request(sub, body))
                when (status) {
                    404, 410 -> newTx.executeWithoutResult { subscriptions.delete(sub.endpoint) }
                    in 200..299 -> {}
                    else -> log.warn("push failed status={} host={}", status, hostOf(sub.endpoint))
                }
            } catch (e: Exception) {
                log.warn("push failed host={} ({})", hostOf(sub.endpoint), e.javaClass.simpleName)
            }
        }
    }

    internal fun payload(n: Notification): String = json.writeValueAsString(
        mapOf(
            "title" to "수피 · ${n.title}",
            "body" to n.body.trim().take(MAX_PUSH_BODY),
            "notificationId" to n.id.toString(),
            "url" to "/?notification=${n.id}",
        )
    )

    private fun request(sub: StoredSubscription, body: String): HttpRequest {
        val subscription = PushSubscription().apply {
            endpoint = sub.endpoint
            keys = PushSubscription.Keys().apply { p256dh = sub.p256dh; auth = sub.auth }
        }
        return StandardHttpClientRequestPreparer.getBuilder()
            .pushSubscription(subscription)
            .vapidJWTSubject(subject)
            .pushMessage(body)
            .ttl(1, TimeUnit.DAYS)
            .urgencyNormal()
            .build(keyPair)
            .toRequestBuilder()
            // 발송은 스케줄러 스레드에서 하므로, 응답 없는 푸시 서비스가 다른 예약 작업을 막지 않게
            .timeout(Duration.ofSeconds(10))
            .build()
    }

    // endpoint 경로는 기기 식별자라 로그에는 호스트만 남긴다
    private fun hostOf(endpoint: String) = runCatching { java.net.URI(endpoint).host }.getOrNull()
}
