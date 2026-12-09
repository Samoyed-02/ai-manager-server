package com.samoyed.ai_manager_server.tool

import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

/** 운영처럼 토큰을 넣으면 앱이 뜨고 도구가 등록된다 */
@SpringBootTest(properties = ["app.second-brain.token=test-token"])
@Import(TestcontainersConfiguration::class)
class SecondBrainWiringTest {

    @Autowired
    lateinit var registry: ToolRegistry

    @Test
    fun `토큰이 있으면 read_second_brain이 등록된다`() {
        assertNotNull(registry.find("read_second_brain"))
    }
}
