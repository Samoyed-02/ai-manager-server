package com.samoyed.ai_manager_server.tool

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 통화에는 채팅의 "답변 하나" 단위가 없어, 로그인 세션별로 이 시간 동안 센 횟수에 도구별 상한(maxPerReply)을 적용한다 */
val VOICE_TOOL_WINDOW: Duration = Duration.ofMinutes(10)

/**
 * 통화 도구 호출 횟수. 웹 앱이 보내는 값(통화 id 등)이 아니라 세션으로 세서, 토큰이 새도 우회할 수 없다.
 * shortcut: 서버 메모리에만 둔다(재시작하면 초기화, 인스턴스 하나 전제). 인스턴스를 늘리면 DB로 옮긴다
 */
@Component
class VoiceToolWindows {
    internal var clock: Clock = Clock.systemUTC()

    private class Window(val startedAt: Instant) {
        val used = mutableMapOf<String, Int>()
    }

    private val windows = ConcurrentHashMap<UUID, Window>()

    /** 한도 안이면 한 번 쓴 것으로 미리 세고 true. 실행은 잠금 밖에서 하므로(ask_claude는 수 초) 실패하면 release로 돌려놓는다 */
    fun tryAcquire(session: UUID, tool: String, max: Int): Boolean {
        val window = current(session)
        synchronized(window) {
            val used = window.used.getOrDefault(tool, 0)
            if (used >= max) return false
            window.used[tool] = used + 1
            return true
        }
    }

    fun release(session: UUID, tool: String) {
        val window = windows[session] ?: return
        synchronized(window) { window.used.computeIfPresent(tool) { _, n -> (n - 1).takeIf { it > 0 } } }
    }

    internal fun clear() = windows.clear()

    private fun current(session: UUID): Window {
        val now = clock.instant()
        windows.values.removeIf { expired(it, now) }
        return windows.compute(session) { _, old -> if (old == null || expired(old, now)) Window(now) else old }!!
    }

    private fun expired(window: Window, now: Instant) = !window.startedAt.plus(VOICE_TOOL_WINDOW).isAfter(now)
}
