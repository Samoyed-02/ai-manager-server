package com.samoyed.ai_manager_server.push

import com.samoyed.ai_manager_server.TestAuth
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** VAPID 키가 없는 서버(공개 데모 등)는 푸시 API가 없다 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class PushOffTest {

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var testAuth: TestAuth

    @Test
    fun `키가 없으면 푸시 API는 모두 404`() {
        mvc.get("/push/public-key") { header("Authorization", testAuth.bearer) }.andExpect { status { isNotFound() } }
        mvc.post("/push/subscriptions") {
            header("Authorization", testAuth.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = subscriptionJson("https://web.push.apple.com/x", "a", "b")
        }.andExpect { status { isNotFound() } }
        mvc.delete("/push/subscriptions") {
            header("Authorization", testAuth.bearer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"endpoint":"https://web.push.apple.com/x"}"""
        }.andExpect { status { isNotFound() } }
    }
}
