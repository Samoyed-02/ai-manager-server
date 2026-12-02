package com.samoyed.ai_manager_server.memory

/**
 * 남기면 안 되는 정보(주민번호, 카드·계좌·전화번호, 이메일, 키·토큰, 비밀번호)를 찾는다.
 * - redact: 채팅 질문과 통화 원문을 저장하기 전에 해당 부분만 [가림]으로 바꾼다. 그래서 DB와 Claude에 원문이 가지 않는다.
 * - redactKeepingIds: 통화(Gemini)로 내보내는 맥락과 도구 결과용. 도구가 써야 하는 id(UUID)는 남긴다.
 * - isSensitive: 기억은 모든 대화의 맥락에 들어가므로, 걸리면 가리지 않고 통째로 버린다.
 */
object SensitiveInfoFilter {
    const val MASK = "[가림]"

    private val residentNumber = Regex("""(?<!\d)\d{6}[- ]?[1-4]\d{6}(?!\d)""")

    /** 카드번호 후보. 숫자만 남겨 13~19자리이고 Luhn 검사를 통과하면 카드번호로 본다 */
    private val cardCandidate = Regex("""(?<!\d)\d(?:[ -]?\d){12,18}(?!\d)""")

    /** 계좌·전화번호처럼 하이픈으로 나뉜 숫자열. 날짜(8자리)는 빼고 10자리 이상만 본다 */
    private val dashedNumber = Regex("""(?<!\d)\d{2,6}-\d{2,6}-\d{2,8}(?!\d)""")

    private val apiKey = Regex(
        """(?<![A-Za-z0-9])(?:sk-(?:ant-)?[A-Za-z0-9_-]{16,}|AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{20,}|xox[baprs]-[A-Za-z0-9-]{10,}|AIza[0-9A-Za-z_-]{35})"""
    )

    /** 글자와 숫자가 섞인 32자 이상의 무작위 문자열(토큰, 비밀 키) */
    private val longToken = Regex("""(?<![A-Za-z0-9])(?=[A-Za-z0-9_-]*\d)(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{32,}""")

    /** "비밀번호: abc123!", {"password":"abc123!"} 처럼 비밀번호 단어 뒤에 숫자나 기호가 섞인 값이 오는 경우 */
    private val password = Regex(
        """(?i)(?:비밀번호|비번|패스워드|암호|password|passwd|pw)["']?\s*(?:[:=]|은|는|이|가)?\s*["']?(?=\S*[0-9!@#$%^&*])[A-Za-z0-9!@#$%^&*()_+\-=.]{4,}"""
    )

    /**
     * 음성 받아쓰기처럼 값에 한글·띄어쓰기가 섞인 비밀번호 ("비밀번호는 테스트 1234야", "비번은 1 2 3 4").
     * 키워드 바로 뒤에 구분자가 있어야 하고, 같은 문장 안에서 숫자·기호가 든 낱말(앞 낱말 최대 2개, 이어지는 숫자 낱말 포함)까지 가린다.
     * "비밀번호는 3일 전에 바꿨어"처럼 값이 아닌 숫자도 가려지지만, 새는 것보다 낫다고 보고 받아들인다
     */
    private val spokenPassword = Regex(
        """(?i)(?:비밀번호|비번|패스워드|암호|password|passwd|pw)\s*(?:[:=]|은|는|이|가)\s*(?:[^\s.,!?]+\s+){0,2}?[^\s.,!?]*[0-9!@#$%^&*][^\s.,!?]*(?:\s+[^\s.,!?]*[0-9][^\s.,!?]*)*"""
    )

    /** 하이픈 없이 쓰거나 띄어 쓴 휴대폰 번호 (01012345678, 010 1234 5678) */
    private val mobile = Regex("""(?<!\d)01[016789][ -]?\d{3,4}[ -]?\d{4}(?!\d)""")

    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")

    private val uuid = Regex("""(?i)(?<![0-9a-z])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![0-9a-z])""")

    fun redact(text: String): String {
        var out = text
        for (rule in listOf(residentNumber, apiKey, longToken, password, spokenPassword, mobile, email)) out = rule.replace(out, MASK)
        // 카드를 먼저 본다. 하이픈 카드번호를 계좌 규칙이 앞 12자리만 가리면 끝 4자리가 남는다
        out = cardCandidate.replace(out) { m -> if (luhn(m.value.filter { it.isDigit() })) MASK else m.value }
        out = dashedNumber.replace(out) { m -> if (m.value.count { it.isDigit() } >= 10) MASK else m.value }
        return out
    }

    /** UUID는 긴 토큰 규칙(32자 이상)에 걸려 가려진다. 도구에 필요한 id가 사라지지 않게 UUID 사이 구간만 가린다 */
    fun redactKeepingIds(text: String): String {
        val out = StringBuilder()
        var last = 0
        for (m in uuid.findAll(text)) {
            out.append(redact(text.substring(last, m.range.first))).append(m.value)
            last = m.range.last + 1
        }
        return out.append(redact(text.substring(last))).toString()
    }

    fun isSensitive(text: String): Boolean = redact(text) != text

    private fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        val sum = digits.reversed().mapIndexed { i, c ->
            val d = c - '0'
            if (i % 2 == 1) (d * 2).let { if (it > 9) it - 9 else it } else d
        }.sum()
        return sum % 10 == 0
    }
}
