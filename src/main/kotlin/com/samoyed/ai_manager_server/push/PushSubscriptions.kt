package com.samoyed.ai_manager_server.push

import com.samoyed.ai_manager_server.auth.SESSION_IDLE
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.util.UUID

data class StoredSubscription(val endpoint: String, val p256dh: String, val auth: String)

@Component
@ConditionalOnProperty("app.vapid.private-key")
class PushSubscriptions(private val jdbc: JdbcClient) {

    /** 같은 기기(endpoint)가 다시 등록하면 키와 세션을 바꾼다 */
    fun upsert(sessionId: UUID, endpoint: String, p256dh: String, auth: String) {
        jdbc.sql(
            """
            insert into push_subscriptions (session_id, endpoint, p256dh, auth) values (:session, :endpoint, :p256dh, :auth)
            on conflict (endpoint) do update set session_id = excluded.session_id, p256dh = excluded.p256dh, auth = excluded.auth
            """.trimIndent()
        ).param("session", sessionId).param("endpoint", endpoint).param("p256dh", p256dh).param("auth", auth).update()
    }

    fun delete(endpoint: String): Boolean =
        jdbc.sql("delete from push_subscriptions where endpoint = :endpoint").param("endpoint", endpoint).update() > 0

    /** 폐기(소프트 삭제)·만료된 세션의 구독은 뺀다. 기준은 AuthService.authenticate와 같다 */
    fun active(): List<StoredSubscription> =
        jdbc.sql(
            """
            select s.endpoint, s.p256dh, s.auth from push_subscriptions s join auth_sessions a on a.id = s.session_id
             where a.revoked_at is null and a.expires_at > now() and a.last_used_at > now() - :idleSeconds * interval '1 second'
            """.trimIndent()
        ).param("idleSeconds", SESSION_IDLE.seconds)
            .query { rs, _ -> StoredSubscription(rs.getString("endpoint"), rs.getString("p256dh"), rs.getString("auth")) }
            .list()
}
