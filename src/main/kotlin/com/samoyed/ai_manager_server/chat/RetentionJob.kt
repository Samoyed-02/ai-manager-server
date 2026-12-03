package com.samoyed.ai_manager_server.chat

import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.OffsetDateTime

/** 대화·통화 원문과 끝난 문서 작업을 보관하는 기간 */
val RETENTION: Duration = Duration.ofDays(90)

/**
 * 원문 보관 기간이 지난 기록을 지운다.
 * - 대화(채팅·통화): 마지막 활동(updated_at) 기준. 메시지는 on delete cascade로 함께 지워지고,
 *   기억·활동 기록은 남고 출처 대화 연결만 비워진다(on delete set null).
 * - 문서 작업: 지시문·맥락에 대화 내용이 들어 있어 끝난 작업도 지운다. 완성된 문서는 남는다(task_id set null)
 */
@Component
class RetentionJob(private val jdbc: JdbcClient) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    fun purge() {
        val before = OffsetDateTime.now().minus(RETENTION)
        val conversations = jdbc.sql("delete from conversations where updated_at < :t").param("t", before).update()
        val tasks = jdbc.sql("delete from tasks where status in ('DONE', 'FAILED') and coalesce(finished_at, created_at) < :t")
            .param("t", before).update()
        log.info("retention purge: conversations={} tasks={}", conversations, tasks)
    }
}
