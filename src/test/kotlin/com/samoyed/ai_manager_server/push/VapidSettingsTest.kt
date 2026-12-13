package com.samoyed.ai_manager_server.push

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class VapidSettingsTest {

    @Test
    fun `셋 다 없거나 비어 있으면 푸시를 끈다`() {
        assertFalse(pushEnabled(null, null, null))
        assertFalse(pushEnabled("", " ", ""))
    }

    @Test
    fun `셋 다 있으면 켠다`() {
        assertTrue(pushEnabled("pub", "priv", "mailto:me@example.com"))
        assertTrue(pushEnabled("pub", "priv", "https://example.com"))
    }

    @Test
    fun `일부만 있으면 빠진 변수 이름을 알려 주며 실패한다`() {
        val e = assertThrows<IllegalStateException> { pushEnabled("", "priv", null) }
        assertTrue(e.message!!.contains("빠진 것: APP_VAPID_PUBLIC_KEY, APP_VAPID_SUBJECT"), e.message)
    }

    @Test
    fun `subject가 mailto나 https가 아니면 실패한다`() {
        val e = assertThrows<IllegalStateException> { pushEnabled("pub", "priv", "me@example.com") }
        assertTrue(e.message!!.contains("APP_VAPID_SUBJECT"), e.message)
    }

    @Test
    fun `이모지 중간에서 자르지 않는다`() {
        val text = "가".repeat(199) + "😀" + "끝"
        assertEquals("가".repeat(199), truncateForPush(text, 200))
        assertEquals("가".repeat(199) + "😀", truncateForPush(text, 201))
        assertEquals("짧음", truncateForPush("  짧음 ", 200))
    }
}
