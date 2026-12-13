package com.samoyed.ai_manager_server.push

import com.samoyed.ai_manager_server.TestAuth
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class PushApiTest {

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun vapid(registry: DynamicPropertyRegistry) = TestVapid.register(registry)
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var testAuth: TestAuth
    @Autowired lateinit var jdbc: JdbcClient

    private val apple = "https://web.push.apple.com/QGuQyavXutnMH"

    @BeforeEach
    fun setUp() {
        jdbc.sql("delete from push_subscriptions").update()
    }

    private fun subscribe(body: String) = mvc.post("/push/subscriptions") {
        header("Authorization", testAuth.bearer)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    @Test
    fun `공개키를 돌려준다`() {
        mvc.get("/push/public-key") { header("Authorization", testAuth.bearer) }.andExpect {
            status { isOk() }
            jsonPath("$.publicKey") { value(TestVapid.keys.publicKey) }
        }
    }

    @Test
    fun `애플 주소 구독을 저장하고 같은 주소면 키를 갱신한다`() {
        val (p1, a1) = browserKeys()
        val (p2, a2) = browserKeys()
        subscribe(subscriptionJson(apple, p1, a1)).andExpect { status { isNoContent() } }
        subscribe(subscriptionJson(apple, p2, a2)).andExpect { status { isNoContent() } }

        assertEquals(1L, jdbc.sql("select count(*) from push_subscriptions").query(Long::class.java).single())
        assertEquals(p2, jdbc.sql("select p256dh from push_subscriptions").query(String::class.java).single())
    }

    @Test
    fun `허용 목록 밖이거나 http 주소면 400`() {
        val (p, a) = browserKeys()
        listOf("https://evil.example.com/x", "http://web.push.apple.com/x", "https://web.push.apple.com.evil.com/x", "not a url")
            .forEach { subscribe(subscriptionJson(it, p, a)).andExpect { status { isBadRequest() } } }
        assertEquals(0L, jdbc.sql("select count(*) from push_subscriptions").query(Long::class.java).single())
    }

    @Test
    fun `키 형식이 틀리면 400`() {
        val (p, a) = browserKeys()
        subscribe(subscriptionJson(apple, "a b", a)).andExpect { status { isBadRequest() } }
        subscribe(subscriptionJson(apple, p, "a".repeat(201))).andExpect { status { isBadRequest() } }
        subscribe("""{"endpoint":"$apple"}""").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `구독을 지운다`() {
        val (p, a) = browserKeys()
        subscribe(subscriptionJson(apple, p, a))
        mvc.delete("/push/subscriptions") {
            header("Authorization", testAuth.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"endpoint":"$apple"}"""
        }.andExpect { status { isNoContent() } }
        assertEquals(0L, jdbc.sql("select count(*) from push_subscriptions").query(Long::class.java).single())
    }

    @Test
    fun `로그인하지 않으면 401`() {
        mvc.get("/push/public-key").andExpect { status { isUnauthorized() } }
    }
}
