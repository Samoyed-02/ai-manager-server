package com.samoyed.ai_manager_server.demo

import com.samoyed.ai_manager_server.routine.RoutineSchedule
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.UUID
import javax.sql.DataSource

/** 데모 서버에서 요청마다 붙는 방문자 세션 id. 운영에서는 붙지 않아 null이다 */
const val DEMO_SESSION_ATTRIBUTE = "demoSessionId"

fun HttpServletRequest.demoSession(): UUID? = getAttribute(DEMO_SESSION_ATTRIBUTE) as UUID?

const val DEMO_ISSUES_PER_HOUR = 10

/** 세션당 한도와 데모 전체 하루(한국 날짜) 한도 */
enum class DemoQuota(val perSession: Int, val perDay: Int) { CHAT(20, 300), VOICE(3, 20) }

/**
 * 공개 데모(app.demo-mode=true)의 입장 제한, 사용량 한도, 예시 데이터 초기화.
 * 방문자는 예시 데이터를 함께 쓰고(대화 목록만 방문자별), 30분마다 예시 데이터로 되돌린다.
 * shortcut: 기억·목표·루틴은 30분 동안 방문자끼리 공유된다. 방문자가 늘면 세션별 스키마로 분리한다
 */
@Service
@ConditionalOnProperty("app.demo-mode", havingValue = "true")
class DemoService(
    private val jdbc: JdbcClient,
    private val dataSource: DataSource,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 입장을 기록한다. IP당 시간당 한도를 넘었으면 기록을 지우고 남은 초를 돌려준다 */
    fun issue(ip: String): Long? {
        val id = record("ISSUE", null, ip.take(64))
        // 기록을 먼저 남기고 센다. 동시에 온 요청도 서로의 기록을 본다(로그인 제한과 같은 방식)
        val since = now().minusHours(1)
        val recent = jdbc.sql("select used_at from demo_usage where kind = 'ISSUE' and ip = :ip and used_at > :since and id <> :id order by used_at")
            .param("ip", ip.take(64)).param("since", since).param("id", id).query(OffsetDateTime::class.java).list().filterNotNull()
        if (recent.size < DEMO_ISSUES_PER_HOUR) return null
        delete(id)
        return Duration.between(now(), recent.first().plusHours(1)).seconds.coerceAtLeast(1)
    }

    /** 한 번 쓴 것으로 기록한다. 세션 한도나 하루 한도를 넘었으면 기록을 지우고 다음 날까지 남은 초를 돌려준다 */
    fun consume(quota: DemoQuota, session: UUID): Long? {
        val id = record(quota.name, session, null)
        val bySession = count("session_id = :session", quota, id, "session" to session)
        val today = count("used_at >= :since", quota, id, "since" to startOfToday().toOffsetDateTime())
        if (bySession < quota.perSession && today < quota.perDay) return null
        delete(id)
        return Duration.between(ZonedDateTime.now(RoutineSchedule.ZONE), startOfToday().plusDays(1)).seconds.coerceAtLeast(1)
    }

    /** 예시 데이터로 되돌리고, 하루 지난 방문자 세션과 오래된 사용량 기록을 지운다 */
    @EventListener(ApplicationReadyEvent::class)
    @Scheduled(cron = "0 0,30 * * * *", zone = "Asia/Seoul")
    fun reset() {
        tx.executeWithoutResult {
            ResourceDatabasePopulator(ClassPathResource("demo/seed.sql")).execute(dataSource)
            jdbc.sql("delete from auth_sessions where created_at < :t").param("t", now().minusDays(1)).update()
            jdbc.sql("delete from demo_usage where used_at < :t").param("t", now().minusDays(2)).update()
        }
        log.info("demo data reset")
    }

    private fun record(kind: String, session: UUID?, ip: String?): Long =
        jdbc.sql("insert into demo_usage (kind, session_id, ip, used_at) values (:kind, :session, :ip, :now) returning id")
            .param("kind", kind).param("session", session).param("ip", ip).param("now", now()).query(Long::class.java).single()

    private fun count(where: String, quota: DemoQuota, exclude: Long, param: Pair<String, Any>): Int =
        jdbc.sql("select count(*) from demo_usage where kind = :kind and id <> :id and $where")
            .param("kind", quota.name).param("id", exclude).param(param.first, param.second).query(Int::class.java).single()

    private fun delete(id: Long) = jdbc.sql("delete from demo_usage where id = :id").param("id", id).update()

    private fun startOfToday(): ZonedDateTime = ZonedDateTime.now(RoutineSchedule.ZONE).toLocalDate().atStartOfDay(RoutineSchedule.ZONE)

    private fun now(): OffsetDateTime = OffsetDateTime.now()
}
