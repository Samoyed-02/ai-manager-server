package com.samoyed.ai_manager_server.push

import org.springframework.test.context.DynamicPropertyRegistry
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** 푸시를 켠 서버처럼 띄우는 테스트용 VAPID 키. 테스트 실행마다 새로 만든다 */
object TestVapid {
    val keys = generateVapidKeys()

    fun register(registry: DynamicPropertyRegistry) {
        registry.add("app.vapid.public-key") { keys.publicKey }
        registry.add("app.vapid.private-key") { keys.privateKey }
        registry.add("app.vapid.subject") { "mailto:test@example.com" }
    }
}

private val b64 = Base64.getUrlEncoder().withoutPadding()

/** 브라우저가 만드는 것과 같은 모양의 구독 키(p256dh: 비압축 P-256 공개키, auth: 16바이트) */
fun browserKeys(): Pair<String, String> {
    val pub = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public as ECPublicKey
    fun fixed(b: java.math.BigInteger) = b.toByteArray().dropWhile { it == 0.toByte() }.toByteArray().let { ByteArray(32 - it.size) + it }
    return b64.encodeToString(byteArrayOf(4) + fixed(pub.w.affineX) + fixed(pub.w.affineY)) to b64.encodeToString(ByteArray(16) { it.toByte() })
}

fun subscriptionJson(endpoint: String, p256dh: String, auth: String) =
    """{"endpoint":"$endpoint","expirationTime":null,"keys":{"p256dh":"$p256dh","auth":"$auth"}}"""
