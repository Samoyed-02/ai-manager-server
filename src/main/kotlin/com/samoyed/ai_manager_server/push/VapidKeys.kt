package com.samoyed.ai_manager_server.push

import com.zerodeplibs.webpush.VAPIDKeyPair
import com.zerodeplibs.webpush.VAPIDKeyPairs
import com.zerodeplibs.webpush.key.PrivateKeySources
import com.zerodeplibs.webpush.key.PublicKeySources
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** 웹 푸시 서버 키. 공개키는 비압축 P-256 점(65바이트), 개인키는 PKCS#8 DER. 둘 다 패딩 없는 base64url 한 줄 */
data class VapidKeys(val publicKey: String, val privateKey: String)

private val encoder = Base64.getUrlEncoder().withoutPadding()

fun generateVapidKeys(): VapidKeys {
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val point = (pair.public as ECPublicKey).w
    val uncompressed = byteArrayOf(4) + point.affineX.fixed32() + point.affineY.fixed32()
    return VapidKeys(encoder.encodeToString(uncompressed), encoder.encodeToString(pair.private.encoded))
}

fun vapidKeyPair(keys: VapidKeys): VAPIDKeyPair = VAPIDKeyPairs.of(
    PrivateKeySources.ofPKCS8Bytes(Base64.getUrlDecoder().decode(keys.privateKey)),
    PublicKeySources.ofUncompressedBytes(Base64.getUrlDecoder().decode(keys.publicKey)),
)

/** BigInteger는 부호 바이트가 붙거나 앞자리 0이 빠질 수 있어 정확히 32바이트로 맞춘다 */
private fun BigInteger.fixed32(): ByteArray {
    val raw = toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    return ByteArray(32 - raw.size) + raw
}
