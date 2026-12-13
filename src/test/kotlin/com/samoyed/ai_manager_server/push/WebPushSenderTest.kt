package com.samoyed.ai_manager_server.push

import com.anthropic.client.AnthropicClient
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import com.samoyed.ai_manager_server.auth.AuthService
import com.samoyed.ai_manager_server.routine.Notification
import com.samoyed.ai_manager_server.routine.NotificationRepository
import com.samoyed.ai_manager_server.routine.Routine
import com.samoyed.ai_manager_server.routine.RoutineKind
import com.samoyed.ai_manager_server.routine.RoutineRepository
import com.samoyed.ai_manager_server.routine.RoutineRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpRequest
import java.time.LocalTime
import java.time.OffsetDateTime

@SpringBootTest
@Import(TestcontainersConfiguration::class)
class WebPushSenderTest {

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun vapid(registry: DynamicPropertyRegistry) = TestVapid.register(registry)
    }

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var sender: WebPushSender
    @Autowired lateinit var runner: RoutineRunner
    @Autowired lateinit var routines: RoutineRepository
    @Autowired lateinit var notifications: NotificationRepository
    @Autowired lateinit var subscriptions: PushSubscriptions
    @Autowired lateinit var auth: AuthService
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var json: JsonMapper

    private val requests = mutableListOf<HttpRequest>()
    private var status: (String) -> Int = { 201 }

    @BeforeEach
    fun setUp() {
        listOf("push_subscriptions", "notifications", "routines").forEach { jdbc.sql("delete from $it").update() }
        requests.clear()
        status = { 201 }
        sender.send = { req -> requests += req; status(req.uri().toString()) }
    }

    private fun subscribe(endpoint: String) = auth.issueSession("phone").sessionId.also { session ->
        val (p, a) = browserKeys()
        subscriptions.upsert(session, endpoint, p, a)
    }

    private fun reminder(message: String) {
        routines.save(Routine("물 마시기", RoutineKind.REMINDER, message, "", LocalTime.of(8, 0), OffsetDateTime.now().minusMinutes(1)))
        runner.poll()
    }

    @Test
    fun `루틴 알림이 저장되면 유효한 구독으로 보낸다`() {
        subscribe("https://web.push.apple.com/a")

        reminder("물 마셔")

        val req = requests.single()
        assertEquals("https://web.push.apple.com/a", req.uri().toString())
        assertEquals("86400", req.headers().firstValue("TTL").orElse(null))
    }

    @Test
    fun `푸시 요청에는 응답 대기 제한이 있다`() {
        subscribe("https://web.push.apple.com/a")

        reminder("물 마셔")

        // 없으면 응답 없는 푸시 서비스 하나가 스케줄러 스레드(루틴·기억·정리 작업)를 멈춘다
        assertEquals(java.time.Duration.ofSeconds(10), requests.single().timeout().orElse(null))
    }

    @Test
    fun `폐기된 세션의 구독으로는 보내지 않는다`() {
        subscribe("https://web.push.apple.com/kept")
        auth.revoke(subscribe("https://web.push.apple.com/lost"), null)

        reminder("물 마셔")

        assertEquals(listOf("https://web.push.apple.com/kept"), requests.map { it.uri().toString() })
    }

    @Test
    fun `410이면 구독이 DB에서 지워지고 다른 구독으로는 계속 보낸다`() {
        subscribe("https://web.push.apple.com/gone")
        subscribe("https://web.push.apple.com/ok")
        status = { if (it.endsWith("/gone")) 410 else 201 }

        reminder("물 마셔")

        assertEquals(2, requests.size)
        assertEquals(listOf("https://web.push.apple.com/ok"), subscriptions.active().map { it.endpoint })
    }

    @Test
    fun `본문이 200자를 넘어도 알림함에는 전문이 남는다`() {
        subscribe("https://web.push.apple.com/a")

        reminder("가".repeat(300))

        assertEquals(300, notifications.findAll().single().body.length)
        assertEquals(1, requests.size)
    }

    @Test
    fun `payload는 제목에 수피를 붙이고 본문을 200자로 자른다`() {
        val n = Notification(null, "목표 마감 D-3", "나".repeat(250))

        val payload = json.readTree(sender.payload(n))

        assertEquals("수피 · 목표 마감 D-3", payload["title"].asString())
        assertEquals("나".repeat(200), payload["body"].asString())
        assertEquals(n.id.toString(), payload["notificationId"].asString())
        assertEquals("/?notification=${n.id}", payload["url"].asString())
    }
}
