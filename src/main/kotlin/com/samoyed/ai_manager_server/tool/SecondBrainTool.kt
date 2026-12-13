package com.samoyed.ai_manager_server.tool

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

// SDK의 jsonMapper()는 null을 빼 버려, "노트 없음"을 null로 보여주려고 기본 매퍼를 쓴다
private val mapper = ObjectMapper()

enum class SecondBrainView { TODAY, GOALS, JOBS_DUE }

/**
 * 첫 줄이 ---이면 다음 --- 줄까지의 `key: value`. CRLF 허용, 감싼 따옴표 제거.
 * shortcut: 평평한 프런트매터만 읽음, 중첩 필드가 필요해지면 SnakeYAML로 (SnakeYAML은 날짜를 Date로 바꿔 버린다)
 */
internal fun frontmatter(text: String): Map<String, String> {
    val lines = text.lines().map { it.trimEnd('\r') }
    if (lines.firstOrNull()?.trim() != "---") return emptyMap()
    return lines.drop(1).takeWhile { it.trim() != "---" }.mapNotNull { line ->
        val i = line.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
        line.substring(0, i).trim() to line.substring(i + 1).trim().removeSurrounding("\"").removeSurrounding("'")
    }.toMap()
}

/**
 * second-brain의 오늘 노트·목표·마감 임박 공고를 읽는다. 읽기 전용, 세 폴더 밖은 읽지 않는다.
 * 폴더 하나를 GraphQL 요청 한 번에 읽는다(today는 2번). 캐시는 없다
 */
@Component
@ConditionalOnProperty("app.second-brain.token")
class SecondBrainTool(
    private val repo: SecondBrainRepo,
    @Value("\${app.demo-mode:false}") private val demoMode: Boolean = false,
) : AgentTool {
    internal var clock: Clock = Clock.system(ZoneId.of("Asia/Seoul"))

    override val name = "read_second_brain"
    override val description = """
        사용자의 second-brain 노트를 읽는다. 읽기 전용.
        "오늘 뭐 해야 해?"면 today(오늘 데일리 노트와 진행 중인 목표), 목표 진행 상황은 goals,
        "이번 주 마감 공고"처럼 마감 임박 채용 공고는 jobs_due(days일 안에 마감, 기본 7, 끝난(stage: done) 공고는 뺀다).
        결과에 없는 내용은 지어내지 마.
    """.trimIndent()
    override val inputSchema = objectSchema(
        listOf("view"),
        "view" to stringProp("TODAY 오늘 할 일, GOALS 목표, JOBS_DUE 마감 임박 공고", enum = SecondBrainView.entries.map { it.name }),
        "days" to mapOf("type" to "integer", "description" to "JOBS_DUE에서 오늘부터 며칠 안 마감까지 (1~60, 기본 7)"),
    )
    override val maxPerReply = 3

    override fun run(input: ToolInput, ctx: ToolContext): ToolResult {
        val view = input.enum<SecondBrainView>("view")
        val days = input.optionalInt("days", 1..60) ?: 7
        if (demoMode) return ToolResult.error("공개 데모에서는 second-brain을 읽을 수 없어. 사용자에게 데모에서는 이 기능이 꺼져 있다고 알려.")
        val today = LocalDate.now(clock)
        val body = try {
            when (view) {
                SecondBrainView.TODAY -> today(today)
                SecondBrainView.GOALS -> mapOf("goals" to goals())
                SecondBrainView.JOBS_DUE -> jobsDue(today, today.plusDays(days.toLong()))
            }
        } catch (e: SecondBrainException) {
            return ToolResult.error(e.message!!)
        }
        return ToolResult(true, mapper.writeValueAsString(body), "second-brain: ${view.name.lowercase()} 읽음")
    }

    private fun today(date: LocalDate): Map<String, Any?> {
        val note = repo.read("daily/$date.md")
        return mapOf(
            "date" to date.toString(),
            "daily_note" to note,
            "daily_note_missing_reason" to if (note == null) "오늘($date) 노트가 GitHub에 없어. 아직 push 안 됐을 수 있어." else null,
            "active_goals" to goals().filter { it["status"] == "active" },
        )
    }

    private fun goals(): List<Map<String, String?>> =
        repo.readDir("goals").filterKeys { !it.endsWith("/README.md") }.map { (path, text) ->
            val fm = frontmatter(text)
            mapOf("path" to path) + listOf("title", "deadline", "progress", "status").associateWith { fm[it] }
        }

    private fun jobsDue(from: LocalDate, to: LocalDate): Map<String, Any> {
        val skipped = mutableListOf<String>()
        val jobs = repo.readDir("career/jobs").mapNotNull { (path, text) ->
            val fm = frontmatter(text)
            if (fm["stage"] == "done") return@mapNotNull null // 탈락·철회 등 끝난 공고
            val deadline = fm["deadline"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            if (deadline == null) skipped += path
            deadline?.takeIf { it in from..to }?.let { Triple(it, path, fm) }
        }.sortedBy { it.first }.map { (_, path, fm) -> mapOf("path" to path) + fm }
        return mapOf("from" to from.toString(), "to" to to.toString(), "jobs" to jobs, "skipped" to skipped)
    }
}
