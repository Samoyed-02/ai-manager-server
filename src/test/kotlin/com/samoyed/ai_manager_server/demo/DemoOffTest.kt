package com.samoyed.ai_manager_server.demo

import com.anthropic.client.AnthropicClient
import com.samoyed.ai_manager_server.TestAuth
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

/** 운영(데모 설정 없음)에서는 데모 API가 없다 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class DemoOffTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var testAuth: TestAuth

    @Test
    fun `운영에서는 데모 API가 404다`() {
        mvc.post("/auth/demo").andExpect { status { isNotFound() } }
        mvc.post("/demo/voice-quota") { header("Authorization", testAuth.bearer) }.andExpect { status { isNotFound() } }
    }
}
