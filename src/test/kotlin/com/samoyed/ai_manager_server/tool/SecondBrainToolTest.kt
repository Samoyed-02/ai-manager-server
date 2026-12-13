package com.samoyed.ai_manager_server.tool

import com.anthropic.core.jsonMapper
import com.samoyed.ai_manager_server.chat.ConversationChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class SecondBrainToolTest {

    private val repo = mock(SecondBrainRepo::class.java)
    private val ctx = ToolContext(ConversationChannel.CHAT, null)

    private fun tool(demoMode: Boolean = false) = SecondBrainTool(repo, demoMode).apply {
        // 한국 날짜 2026-12-09 12:00
        clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneId.of("Asia/Seoul"))
    }

    private fun run(vararg args: Pair<String, Any?>, demoMode: Boolean = false) = tool(demoMode).run(ToolInput(mapOf(*args)), ctx)
    private fun body(result: ToolResult) = jsonMapper().readTree(result.content)
    private fun fm(vararg lines: String) = "---\n" + lines.joinToString("\n") + "\n---\n본문"

    @Test
    fun `frontmatter는 CRLF와 따옴표를 처리한다`() {
        assertEquals(
            mapOf("title" to "A", "deadline" to "2026-12-12"),
            frontmatter("---\r\ntitle: \"A\"\r\ndeadline: 2026-12-12\r\n---\r\nbody"),
        )
        assertEquals(emptyMap<String, String>(), frontmatter("# no fm"))
    }

    @Test
    fun `jobs_due는 오늘부터 days일까지 마감 순으로`() {
        val files = mapOf(
            "career/jobs/a.md" to fm("deadline: 2026-12-08"),
            "career/jobs/b.md" to fm("deadline: 2026-12-16", "company: 크래프톤"),
            "career/jobs/c.md" to fm("deadline: 2026-12-09"),
            "career/jobs/d.md" to fm("deadline: 2026-12-17"),
            "career/jobs/e.md" to fm("company: 없음"),
            "career/jobs/f.md" to fm("deadline: 2026-13-01"),
        )
        `when`(repo.readDir("career/jobs")).thenReturn(files.toSortedMap())

        val result = run("view" to "jobs_due", "days" to 7)

        assertTrue(result.ok)
        val json = body(result)
        assertEquals(listOf("2026-12-09", "2026-12-16"), json["jobs"].map { it["deadline"].asText() })
        assertEquals("크래프톤", json["jobs"][1]["company"].asText())
        assertEquals(listOf("career/jobs/e.md", "career/jobs/f.md"), json["skipped"].map { it.asText() })
    }

    @Test
    fun `jobs_due는 끝난 공고를 결과와 건너뛴 목록 모두에서 뺀다`() {
        `when`(repo.readDir("career/jobs")).thenReturn(
            sortedMapOf(
                "career/jobs/applied.md" to fm("deadline: 2026-12-10", "stage: applied"),
                "career/jobs/done.md" to fm("deadline: 2026-12-10", "stage: done", "result: rejected"),
                "career/jobs/done-no-deadline.md" to fm("stage: done"),
            ),
        )

        val json = body(run("view" to "jobs_due"))

        assertEquals(listOf("career/jobs/applied.md"), json["jobs"].map { it["path"].asText() })
        assertEquals(0, json["skipped"].size())
    }

    @Test
    fun `공고 폴더가 없으면 빈 목록`() {
        `when`(repo.readDir("career/jobs")).thenReturn(sortedMapOf())

        val result = run("view" to "jobs_due")

        assertTrue(result.ok)
        assertEquals(0, body(result)["jobs"].size())
    }

    @Test
    fun `today는 노트가 없어도 활성 목표를 준다`() {
        `when`(repo.read("daily/2026-12-09.md")).thenReturn(null)
        `when`(repo.readDir("goals")).thenReturn(
            sortedMapOf("goals/a.md" to fm("title: 진행 중", "status: active"), "goals/b.md" to fm("title: 끝남", "status: done")),
        )

        val json = body(run("view" to "today"))

        assertTrue(json["daily_note"].isNull)
        assertTrue(json["daily_note_missing_reason"].asText().contains("2026-12-09"))
        assertEquals(listOf("진행 중"), json["active_goals"].map { it["title"].asText() })
    }

    @Test
    fun `goals는 README를 빼고 프런트매터를 준다`() {
        `when`(repo.readDir("goals")).thenReturn(
            sortedMapOf(
                "goals/README.md" to "# 목표",
                "goals/first-goal.md" to fm("title: 두번째 뇌 시스템 완성하기", "status: active", "deadline: 2027-01-31", "progress: 90"),
            ),
        )

        val goals = body(run("view" to "goals"))["goals"]

        assertEquals(1, goals.size())
        assertEquals("두번째 뇌 시스템 완성하기", goals[0]["title"].asText())
        assertEquals("2027-01-31", goals[0]["deadline"].asText())
        assertEquals("90", goals[0]["progress"].asText())
        assertEquals("active", goals[0]["status"].asText())
    }

    @Test
    fun `GitHub 오류는 도구 오류로`() {
        `when`(repo.readDir("goals")).thenThrow(SecondBrainException("second-brain을 못 읽었어 (HTTP 401)"))

        val result = run("view" to "goals")

        assertFalse(result.ok)
        assertTrue(result.content.contains("401"))
    }

    @Test
    fun `데모 모드에서는 거절`() {
        val result = run("view" to "goals", demoMode = true)

        assertFalse(result.ok)
        verifyNoInteractions(repo)
    }

    @Test
    fun `days 범위 밖은 입력 오류`() {
        assertThrows<ToolInputException> { run("view" to "jobs_due", "days" to 61) }
    }
}
