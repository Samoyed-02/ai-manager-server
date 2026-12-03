package com.samoyed.ai_manager_server.demo

import com.anthropic.client.AnthropicClient
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.mockito.Answers
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/** 공개 데모 서버(app.demo-mode=true) */
@SpringBootTest(properties = ["app.demo-mode=true"])
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class DemoApiTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var demo: DemoService
    @Autowired lateinit var json: ObjectMapper

    private data class Visitor(val bearer: String, val session: UUID)

    @BeforeEach
    fun setUp() {
        jdbc.sql("delete from demo_usage").update()
        demo.reset()
    }

    @Test
    fun `비밀번호 없이 데모 세션을 받고, IP당 시간당 10번까지`() {
        val first = visitor()
        mvc.get("/memories") { header("Authorization", first.bearer) }.andExpect { status { isOk() } }
        repeat(DEMO_ISSUES_PER_HOUR - 1) { visitor() }

        mvc.post("/auth/demo").andExpect {
            status { isTooManyRequests() }
            jsonPath("$.error") { value("too_many_attempts") }
            jsonPath("$.retryAfterSeconds") { value(org.hamcrest.Matchers.greaterThan(0)) }
        }
    }

    @Test
    fun `통화는 세션당 3번, 데모 전체 하루 20번`() {
        val a = visitor()
        repeat(3) { mvc.post("/demo/voice-quota") { header("Authorization", a.bearer) }.andExpect { status { isOk() } } }
        mvc.post("/demo/voice-quota") { header("Authorization", a.bearer) }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.error") { value("demo_quota") }
        }

        // 다른 방문자들이 오늘 이미 20번 썼다
        jdbc.sql("delete from demo_usage where kind = 'VOICE'").update()
        repeat(DemoQuota.VOICE.perDay) { usage("VOICE", UUID.randomUUID()) }
        val b = visitor()
        mvc.post("/demo/voice-quota") { header("Authorization", b.bearer) }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun `채팅은 세션당 20번을 넘으면 Claude를 부르기 전에 429`() {
        val a = visitor()
        repeat(DemoQuota.CHAT.perSession) { usage("CHAT", a.session) }

        mvc.post("/chat") {
            header("Authorization", a.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"message":"안녕"}"""
        }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.error") { value("demo_quota") }
        }
    }

    @Test
    fun `통화의 ask_claude도 채팅 한도에 함께 센다`() {
        val a = visitor()
        repeat(DemoQuota.CHAT.perSession) { usage("CHAT", a.session) }

        mvc.post("/tools/ask_claude") {
            header("Authorization", a.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"args":{"question":"계획 세워 줘"}}"""
        }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.error") { value("demo_quota") }
        }
    }

    @Test
    fun `대화 목록과 내용은 방문자마다 따로 보인다`() {
        val a = visitor()
        val b = visitor()
        val call = mvc.post("/voice/calls") {
            header("Authorization", a.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"startedAt":"2026-12-03T12:30:00Z","turns":[{"role":"user","text":"나 오늘 러닝했어"}]}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id = json.readTree(call).get("conversationId").asText()

        mvc.get("/conversations") { header("Authorization", a.bearer) }.andExpect { jsonPath("$.length()") { value(1) } }
        mvc.get("/conversations") { header("Authorization", b.bearer) }.andExpect { jsonPath("$.length()") { value(0) } }
        mvc.get("/conversations/$id/messages") { header("Authorization", b.bearer) }.andExpect { status { isNotFound() } }
        mvc.delete("/conversations/$id") { header("Authorization", b.bearer) }.andExpect { status { isNotFound() } }
        mvc.get("/conversations/$id/messages") { header("Authorization", a.bearer) }.andExpect { jsonPath("$.length()") { value(1) } }
    }

    @Test
    fun `다른 방문자의 세션은 보이지도 끊기지도 않는다`() {
        val a = visitor()
        val b = visitor()

        mvc.get("/auth/sessions") { header("Authorization", a.bearer) }.andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].current") { value(true) }
        }
        mvc.delete("/auth/sessions") { header("Authorization", a.bearer) }.andExpect { jsonPath("$.revoked") { value(0) } }
        mvc.delete("/auth/sessions/${b.session}") { header("Authorization", a.bearer) }.andExpect { status { isNotFound() } }
        mvc.get("/memories") { header("Authorization", b.bearer) }.andExpect { status { isOk() } }
    }

    @Test
    fun `문서 작성은 API와 도구 모두 꺼져 있다`() {
        val a = visitor()
        mvc.post("/tasks") {
            header("Authorization", a.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"type":"document","instruction":"자기소개서"}"""
        }.andExpect {
            status { isForbidden() }
            jsonPath("$.error") { value("demo_disabled") }
        }
        mvc.post("/tools/create_task") {
            header("Authorization", a.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"args":{"instruction":"자기소개서"}}"""
        }.andExpect { jsonPath("$.ok") { value(false) } }
        assertEquals(0, count("tasks"))
    }

    @Test
    fun `초기화하면 예시 데이터로 돌아오고 방문자 대화는 지워진다`() {
        val a = visitor()
        jdbc.sql("delete from memories").update()
        jdbc.sql("insert into conversations (title, demo_session_id) values ('방문자 대화', :s)").param("s", a.session).update()

        demo.reset()

        assertAll(
            { assertEquals(15, count("memories")) },
            { assertEquals(3, count("goals")) },
            { assertEquals(3, count("routines")) },
            { assertEquals(1, count("reviews")) },
            { assertEquals(1, count("documents")) },
            { assertEquals(2, count("notifications")) },
            { assertTrue(count("activity_logs") > 10) },
            { assertEquals(0, jdbc.sql("select count(*) from conversations where demo_session_id is not null").query(Int::class.java).single()) },
            { assertTrue(jdbc.sql("select brief_md from profile").query(String::class.java).single().contains("김하늘")) },
        )
        // 방문자 세션은 초기화해도 이어서 쓸 수 있다
        mvc.get("/memories") { header("Authorization", a.bearer) }.andExpect { status { isOk() } }
    }

    private fun visitor(): Visitor {
        val body = mvc.post("/auth/demo").andExpect { status { isOk() } }.andReturn().response.contentAsString
        val node = json.readTree(body)
        return Visitor("Bearer " + node.get("token").asText(), UUID.fromString(node.get("sessionId").asText()))
    }

    private fun usage(kind: String, session: UUID) =
        jdbc.sql("insert into demo_usage (kind, session_id) values (:k, :s)").param("k", kind).param("s", session).update()

    private fun count(table: String): Int = jdbc.sql("select count(*) from $table").query(Int::class.java).single()
}
