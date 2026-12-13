package com.samoyed.ai_manager_server.push

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Base64

class VapidKeysTest {

    @Test
    fun `생성한 키는 라이브러리가 읽고 공개키가 그대로 나온다`() {
        val keys = generateVapidKeys()
        val pair = vapidKeyPair(keys)
        assertEquals(65, Base64.getUrlDecoder().decode(keys.publicKey).size)
        assertEquals(keys.publicKey, Base64.getUrlEncoder().withoutPadding().encodeToString(pair.extractPublicKeyInUncompressedForm()))
    }
}
