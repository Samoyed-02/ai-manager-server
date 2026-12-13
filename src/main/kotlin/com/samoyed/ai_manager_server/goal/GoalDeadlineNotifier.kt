package com.samoyed.ai_manager_server.goal

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import com.samoyed.ai_manager_server.claude.createLogged
import com.samoyed.ai_manager_server.claude.text
import com.samoyed.ai_manager_server.profile.ContextService
import com.samoyed.ai_manager_server.routine.Notification
import com.samoyed.ai_manager_server.routine.NotificationRepository
import com.samoyed.ai_manager_server.routine.NotificationSaved
import com.samoyed.ai_manager_server.routine.RoutineSchedule
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/** 마감 며칠 전에 알리는지. 너무 잦으면 알림을 꺼 버리게 된다 */
private val NOTICE_DAYS = listOf(7L, 3L, 1L, 0L)
private val NOTICE_FROM: LocalTime = LocalTime.of(9, 0)
private val CLAUDE_TIMEOUT: Duration = Duration.ofMinutes(2)

private const val DEADLINE_SYSTEM = """
너는 사용자의 개인 AI 매니저 수피야. 마감이 다가온 목표들을 사용자에게 먼저 알려 줘.
한국어 반말, 목표당 한두 문장, 남은 일수가 적은 목표부터. 이번 주 진행을 근거로 오늘 할 수 있는 작은 행동 하나를 제안해.
인사말은 빼고, 지어내지 마.
"""

/** 진행 중인 목표의 마감 D-7·3·1·0을 하루 한 번, 알림 하나로 묶어 알림함에 넣는다 (푸시는 NotificationSaved로) */
@Component
class GoalDeadlineNotifier(
    private val jdbc: JdbcClient,
    private val tx: TransactionTemplate,
    private val goals: GoalRepository,
    private val goalService: GoalService,
    private val notifications: NotificationRepository,
    private val events: ApplicationEventPublisher,
    private val client: AnthropicClient,
    private val context: ContextService,
    @Value("\${claude.model}") private val model: String,
    @Value("\${app.demo-mode:false}") demoMode: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    internal var clock: Clock = Clock.system(RoutineSchedule.ZONE)
    internal var demoMode = demoMode

    @Scheduled(fixedDelay = 300_000)
    fun poll() {
        if (demoMode) return
        val now = clock.instant().atZone(RoutineSchedule.ZONE)
        if (now.toLocalTime().isBefore(NOTICE_FROM)) return
        val today = now.toLocalDate()
        // shortcut: 선점 후 문구 작성 전에 서버가 죽으면 그날 마감 알림이 빠짐, 문제되면 선점을 알림 저장과 같은 트랜잭션으로
        val claimed = claim(today)
        if (claimed.isEmpty()) return
        val due = goals.findAllById(claimed).map { goalService.progress(it, today) }.sortedBy { it.daysLeft }
        val body = write(due) ?: due.joinToString("\n") { fallback(it) }
        val title = due.singleOrNull()?.let { if (it.daysLeft == 0L) "목표 마감 오늘" else "목표 마감 D-${it.daysLeft}" } ?: "목표 마감 ${due.size}개"
        tx.executeWithoutResult {
            val saved = notifications.save(Notification(null, title, body))
            events.publishEvent(NotificationSaved(saved.id))
        }
        log.info("goal deadline notice for {} goal(s)", due.size)
    }

    /** 오늘 알릴 목표를 한 번에 선점한다. 재시작하거나 다시 돌아도 목표마다 하루 한 번 */
    private fun claim(today: LocalDate): List<UUID> =
        jdbc.sql(
            """
            update goals set deadline_noticed_on = :today
             where status = 'ACTIVE' and due_date in (:dates) and deadline_noticed_on is distinct from :today
            returning id
            """.trimIndent()
        ).param("today", today).param("dates", NOTICE_DAYS.map { today.plusDays(it) })
            .query(UUID::class.java).list().filterNotNull()

    /** 실패·거절·빈 응답이면 null (고정 문구로 보낸다). 재시도하지 않는다 */
    private fun write(due: List<GoalProgress>): String? = try {
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(500)
            .system(DEADLINE_SYSTEM.trimIndent() + "\n\n" + context.forClaude())
            .addUserMessage(due.joinToString("\n") { "- ${it.line()}" })
            .build()
        val message = client.createLogged(params, "goal-deadline", due.first().goal.id, model, CLAUDE_TIMEOUT)
        message.text().takeIf { it.isNotEmpty() && message.stopReason().orElse(null) != StopReason.REFUSAL }
    } catch (e: Exception) {
        log.warn("goal deadline text failed, using fallback ({})", e.javaClass.simpleName)
        null
    }

    private fun fallback(p: GoalProgress) =
        if (p.daysLeft == 0L) "오늘이 '${p.goal.title}' 마감일이야." else "'${p.goal.title}' 마감이 ${p.daysLeft}일 남았어."
}
