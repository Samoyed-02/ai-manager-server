package com.samoyed.ai_manager_server.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class SensitiveInfoFilterTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "사용자의 주민번호는 900101-1234567이다",
            "카드번호 4111 1111 1111 1111로 결제한다",
            "카드 4111-1111-1111-1111",
            "월급 계좌는 110-123-456789이다",
            "전화번호는 010-1234-5678",
            "API 키는 sk-ant-api03-abcdefghijklmnopqrstuv",
            "AWS 키 AKIAIOSFODNN7EXAMPLE 사용",
            "깃허브 토큰 ghp_abcdefghijklmnopqrstuvwxyz0123",
            "토큰 a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8",
            "비밀번호: abc123!",
            "와이파이 비번은 qwer1234",
            "password=hunter2!",
            "PW=abc12345",
            """{"password":"hunter2!"}""",
            "엄마 번호는 01012345678",
            "아빠 번호 010 9876 5432",
            "메일은 soopi.test+1@example.co.kr로 보내",
        ]
    )
    fun `민감 정보는 걸러낸다`(text: String) {
        assertTrue(SensitiveInfoFilter.isSensitive(text), text)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "사용자는 2026-12-01까지 정보처리기사 합격이 목표다",
            "사용자는 비밀번호를 자주 바꾸는 편이다",
            "사용자는 1Password manager를 쓴다",
            "사용자는 매일 3시간 알고리즘을 공부한다",
            "사용자는 백준 1234번 문제를 풀었다",
            "사용자는 토익 900점이 목표다",
            "카드 번호처럼 보이지만 검사에 실패하는 4111 1111 1111 1112",
            "사용자는 2027년 2월 졸업 예정이다",
            "사용자는 Spring Boot 4와 Kotlin 2.3을 쓴다",
            "주문번호 2026111812345678 배송 조회",
            "주문번호 1234567890123",
            "백준 123456789번",
            "오후 3:30에 회의",
            "Kotlin 2.3.21로 올렸다",
            "2026-11-18 15:30에 통화",
        ]
    )
    fun `평범한 기억은 통과시킨다`(text: String) {
        assertFalse(SensitiveInfoFilter.isSensitive(text), text)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "내 주민번호는 900101-1234567이야|내 주민번호는 [가림]이야",
            "카드 4111-1111-1111-1111로 결제해|카드 [가림]로 결제해",
            "계좌 110-123-456789로 보내 줘|계좌 [가림]로 보내 줘",
            "엄마 번호 010-1234-5678 저장해|엄마 번호 [가림] 저장해",
            "와이파이 비번은 qwer1234 이고 내일 바꿀 거야|와이파이 [가림] 이고 내일 바꿀 거야",
            "키는 sk-ant-api03-abcdefghijklmnopqrstuv 야|키는 [가림] 야",
            "2026-12-01까지 3시간씩 공부할래|2026-12-01까지 3시간씩 공부할래",
            "와이파이 비밀번호는 테스트 1234야. 나 요즘 등산 다녀.|와이파이 [가림]. 나 요즘 등산 다녀.",
            "비번은 사과 나무 7788이야|[가림]",
            "도어락 비밀번호는 1 2 3 4야|도어락 [가림]",
            "비밀번호가 테스트 1234|[가림]",
            "비밀번호는 3일 전에 바꿨어|[가림] 전에 바꿨어",
            "비밀번호를 자주 바꾸는 편이야|비밀번호를 자주 바꾸는 편이야",
            "비밀번호 바꾼 지 3일 됐어|비밀번호 바꾼 지 3일 됐어",
            "암호화폐는 비트코인 1개 있어|암호화폐는 비트코인 1개 있어",
        ],
    )
    fun `민감한 부분만 가리고 나머지 문장은 남긴다`(text: String, expected: String) {
        assertEquals(expected, SensitiveInfoFilter.redact(text))
    }

    @Test
    fun `웹 앱이 이미 가린 표시는 그대로 둔다`() {
        val text = "엄마 메일은 [이메일], 번호는 [전화번호], 월급은 [계좌번호]로 받아"
        assertEquals(text, SensitiveInfoFilter.redact(text))
    }

    @Test
    fun `통화로 내보낼 때는 id를 남기고 나머지만 가린다`() {
        val id = "3f2b8c1e-9a4d-4e6f-8b2a-1c3d5e7f9a0b"
        val text = """{"id":"$id","message":"엄마한테 010-1234-5678로 전화, 메일 mom@example.com"}"""

        assertEquals(
            """{"id":"$id","message":"엄마한테 [가림]로 전화, 메일 [가림]"}""",
            SensitiveInfoFilter.redactKeepingIds(text),
        )
        // 입력을 받을 때 쓰는 redact는 그대로 UUID 모양 토큰도 가린다
        assertFalse(SensitiveInfoFilter.redact(text).contains(id))
    }
}
