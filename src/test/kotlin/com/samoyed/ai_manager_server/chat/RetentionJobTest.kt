package com.samoyed.ai_manager_server.chat

import com.anthropic.client.AnthropicClient
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.mockito.Answers
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.OffsetDateTime
import java.util.UUID

/** 원문 90일 보관 */
@SpringBootTest
@Import(TestcontainersConfiguration::class)
class RetentionJobTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var job: RetentionJob
    @Autowired lateinit var jdbc: JdbcClient

    @BeforeEach
    fun setUp() {
        listOf("memories", "activity_logs", "documents", "tasks", "conversations").forEach { jdbc.sql("delete from $it").update() }
    }

    @Test
    fun `마지막 활동이 90일 지난 대화는 메시지까지 지우고 기억과 활동 기록은 남긴다`() {
        val old = conversation(daysAgo = 91)
        val recent = conversation(daysAgo = 89)
        jdbc.sql("insert into memories (category, content, source_conversation_id) values ('FACT', '사용자는 녹차를 마신다', :c)").param("c", old).update()
        jdbc.sql("insert into activity_logs (category, description, occurred_on, source_conversation_id) values ('STUDY', '알고리즘', current_date - 91, :c)").param("c", old).update()

        job.purge()

        assertAll(
            { assertEquals(listOf(recent), jdbc.sql("select id from conversations").query(UUID::class.java).list()) },
            { assertEquals(1, count("select count(*) from messages")) },
            { assertEquals(1, count("select count(*) from memories")) },
            { assertEquals(1, count("select count(*) from memories where source_conversation_id is null")) },
            { assertEquals(1, count("select count(*) from activity_logs where source_conversation_id is null")) },
        )
    }

    @Test
    fun `끝난 지 90일 지난 문서 작업은 지우고 완성된 문서는 남긴다`() {
        val old = task("DONE", daysAgo = 91)
        task("FAILED", daysAgo = 91)
        val recent = task("DONE", daysAgo = 89)
        val running = task("RUNNING", daysAgo = 91)
        jdbc.sql("insert into documents (task_id, title, content) values (:t, '자기소개서', '본문')").param("t", old).update()

        job.purge()

        assertAll(
            { assertEquals(setOf(recent, running), jdbc.sql("select id from tasks").query(UUID::class.java).set()) },
            { assertEquals(1, count("select count(*) from documents where task_id is null")) },
        )
    }

    private fun conversation(daysAgo: Long): UUID {
        val at = OffsetDateTime.now().minusDays(daysAgo)
        val id = jdbc.sql("insert into conversations (title, created_at, updated_at) values ('대화', :at, :at) returning id")
            .param("at", at).query(UUID::class.java).single()
        jdbc.sql("insert into messages (conversation_id, role, content) values (:c, 'user', '안녕')").param("c", id).update()
        return id
    }

    private fun task(status: String, daysAgo: Long): UUID {
        val at = OffsetDateTime.now().minusDays(daysAgo)
        return jdbc.sql("insert into tasks (type, instruction, status, created_at, finished_at) values ('document', '지시', :s, :at, :finished) returning id")
            .param("s", status).param("at", at).param("finished", if (status == "DONE" || status == "FAILED") at else null)
            .query(UUID::class.java).single()
    }

    private fun count(sql: String): Int = jdbc.sql(sql).query(Int::class.java).single()
}
