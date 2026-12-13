package com.samoyed.ai_manager_server.goal

import com.anthropic.client.AnthropicClient
import com.anthropic.core.http.Headers
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.services.blocking.MessageService
import com.samoyed.ai_manager_server.TestcontainersConfiguration
import com.samoyed.ai_manager_server.activity.ActivityCategory
import com.samoyed.ai_manager_server.claude.API_ERROR_BODY
import com.samoyed.ai_manager_server.routine.NotificationRepository
import com.samoyed.ai_manager_server.routine.RoutineSchedule
import com.samoyed.ai_manager_server.task.anyArg
import com.samoyed.ai_manager_server.task.claudeResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@SpringBootTest
@Import(TestcontainersConfiguration::class)
class GoalDeadlineNotifierTest {

    @MockitoBean(answers = Answers.RETURNS_SELF)
    lateinit var client: AnthropicClient

    @Autowired lateinit var notifier: GoalDeadlineNotifier
    @Autowired lateinit var goals: GoalRepository
    @Autowired lateinit var notifications: NotificationRepository
    @Autowired lateinit var jdbc: JdbcClient

    private val messageService: MessageService = mock(MessageService::class.java)
    private val sent = mutableListOf<MessageCreateParams>()
    private val today = LocalDate.of(2026, 12, 14)

    @BeforeEach
    fun setUp() {
        listOf("notifications", "activity_logs", "goals").forEach { jdbc.sql("delete from $it").update() }
        `when`(client.messages()).thenReturn(messageService)
        sent.clear()
        replies { claudeResponse(text = "마감이 다가와. 오늘 30분만 해 보자.") }
        at(9, 30)
        notifier.demoMode = false
    }

    private fun at(hour: Int, minute: Int) {
        notifier.clock = Clock.fixed(today.atTime(LocalTime.of(hour, minute)).atZone(RoutineSchedule.ZONE).toInstant(), RoutineSchedule.ZONE)
    }

    private fun goal(title: String, daysLeft: Long, status: GoalStatus = GoalStatus.ACTIVE): UUID =
        goals.save(Goal(title, ActivityCategory.STUDY, dueDate = today.plusDays(daysLeft)).also { it.status = status }).id

    private fun replies(answer: () -> Any) {
        `when`(messageService.create(anyArg(MessageCreateParams::class.java))).thenAnswer {
            sent += it.getArgument<MessageCreateParams>(0)
            answer()
        }
    }

    private fun userText() = sent.last().messages().single().content().asString()

    @Test
    fun `D-7·3·1·0 목표만 알림 하나로 묶는다`() {
        listOf(7L, 3L, 1L, 0L, 2L, -1L).forEach { goal("목표$it", it) }
        goal("끝난목표", 1, GoalStatus.DONE)

        notifier.poll()

        val n = notifications.findAll().single()
        assertEquals("목표 마감 4개", n.title)
        assertEquals("마감이 다가와. 오늘 30분만 해 보자.", n.body)
        val text = userText()
        listOf("목표7", "목표3", "목표1", "목표0").forEach { assertTrue(text.contains(it), it) }
        listOf("목표2", "목표-1", "끝난목표").forEach { assertTrue(!text.contains(it), it) }
        assertTrue(text.indexOf("목표0") < text.indexOf("목표1") && text.indexOf("목표3") < text.indexOf("목표7"))
    }

    @Test
    fun `9시 전에는 만들지 않는다`() {
        goal("토익", 3)
        at(8, 59)

        notifier.poll()

        assertEquals(0, notifications.count())
        assertEquals(0, sent.size)
    }

    @Test
    fun `같은 날 다시 돌아도 다시 보내지 않는다`() {
        goal("토익", 3)

        notifier.poll()
        notifier.poll()

        assertEquals(1, notifications.count())
        assertEquals("목표 마감 D-3", notifications.findAll().single().title)
    }

    @Test
    fun `9시 이후 새로 대상이 된 목표는 별도 알림으로 한 번 나간다`() {
        goal("토익", 0)
        val later = goal("포트폴리오", 10)
        notifier.poll()

        jdbc.sql("update goals set due_date = :d where id = :id").param("d", today.plusDays(3)).param("id", later).update()
        notifier.poll()
        notifier.poll()

        val titles = notifications.findAll().sortedBy { it.createdAt }.map { it.title }
        assertEquals(listOf("목표 마감 오늘", "목표 마감 D-3"), titles)
        assertTrue(userText().contains("포트폴리오") && !userText().contains("토익"))
    }

    @Test
    fun `Claude가 실패하면 고정 문구로 보낸다`() {
        goal("A", 0)
        goal("B", 3)
        replies { throw UnauthorizedException.builder().headers(Headers.builder().build()).body(API_ERROR_BODY).build() }

        notifier.poll()

        val body = notifications.findAll().single().body
        assertTrue(body.contains("오늘이 'A' 마감일이야."), body)
        assertTrue(body.contains("'B' 마감이 3일 남았어."), body)
    }

    @Test
    fun `데모 모드에서는 만들지 않는다`() {
        goal("토익", 3)
        notifier.demoMode = true

        notifier.poll()

        assertEquals(0, notifications.count())
    }
}
