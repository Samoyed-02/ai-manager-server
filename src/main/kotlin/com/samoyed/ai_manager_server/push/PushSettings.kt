package com.samoyed.ai_manager_server.push

import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.core.type.AnnotatedTypeMetadata

/**
 * 셋 다 없거나 비어 있으면 푸시를 끈다(false). 셋 다 있으면 켠다(true).
 * 일부만 있으면 설정 실수라 조용히 끄지 않고 빠진 변수를 알리며 서버 시작을 멈춘다
 */
fun pushEnabled(publicKey: String?, privateKey: String?, subject: String?): Boolean {
    val values = mapOf("APP_VAPID_PUBLIC_KEY" to publicKey, "APP_VAPID_PRIVATE_KEY" to privateKey, "APP_VAPID_SUBJECT" to subject)
    val missing = values.filterValues { it.isNullOrBlank() }.keys
    if (missing.size == values.size) return false
    check(missing.isEmpty()) { "APP_VAPID_PUBLIC_KEY, APP_VAPID_PRIVATE_KEY, APP_VAPID_SUBJECT를 모두 넣어야 합니다. 빠진 것: ${missing.joinToString()}" }
    // Apple은 subject가 없거나 형식이 틀리면 푸시를 거부한다
    check(subject!!.startsWith("mailto:") || subject.startsWith("https:")) { "APP_VAPID_SUBJECT는 mailto: 또는 https:로 시작해야 합니다" }
    return true
}

class PushEnabledCondition : Condition {
    override fun matches(context: ConditionContext, metadata: AnnotatedTypeMetadata): Boolean = context.environment.let {
        pushEnabled(it.getProperty("app.vapid.public-key"), it.getProperty("app.vapid.private-key"), it.getProperty("app.vapid.subject"))
    }
}

/** 푸시 관련 빈은 VAPID 키 세 개가 모두 있을 때만 만든다 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Conditional(PushEnabledCondition::class)
annotation class ConditionalOnPush

/** 푸시 서비스 본문 길이 제한. 이모지(서로게이트 쌍) 중간에서 자르지 않는다 */
fun truncateForPush(text: String, max: Int): String {
    val trimmed = text.trim()
    if (trimmed.length <= max) return trimmed
    val end = if (Character.isHighSurrogate(trimmed[max - 1])) max - 1 else max
    return trimmed.take(end)
}
