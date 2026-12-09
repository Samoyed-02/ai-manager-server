# second-brain 읽기 도구 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 수피가 `read_second_brain` 도구로 second-brain 저장소의 `goals/`, `daily/`, `career/jobs/`를 읽어 오늘 할 일·목표·마감 임박 공고에 답한다.

**Architecture:** `SecondBrainRepo`가 GitHub Contents API로 폴더 목록과 파일 원문을 가져오고, `SecondBrainTool`(`AgentTool`)이 프런트매터를 읽어 view별로 거른 JSON을 돌려준다. 토큰 설정이 있을 때만 두 빈이 등록된다.

**Tech Stack:** Kotlin, Spring Boot 4.1 (`RestClient`, `@ConditionalOnProperty`), JUnit 5, Mockito, `MockRestServiceServer`.

**Spec:** `docs/superpowers/specs/2026-12-09-second-brain-reader-design.md`

## Global Constraints

- 읽기 전용. 읽는 경로는 `goals/`, `daily/`, `career/jobs/` 세 폴더뿐. 경로는 모델 입력에서 받지 않는다.
- 저장소 기본값 `Samoyed-02/second-brain`, 설정 키 `app.second-brain.repo`, `app.second-brain.token`.
- 토큰은 환경변수 `APP_SECOND_BRAIN_TOKEN`(Spring relaxed binding으로 `app.second-brain.token`). `application.yml`에 빈 기본값을 두지 않는다 — 빈 문자열이어도 `@ConditionalOnProperty`가 켜지기 때문. (스펙의 `SECOND_BRAIN_TOKEN`에서 바꿈, Task 2에서 스펙도 고친다.)
- `app.demo-mode=true`면 `run()`이 거절한다.
- 날짜 기준 `Asia/Seoul`.
- 새 의존성 없음.
- 프런트매터 파싱은 SnakeYAML 대신 `key: value` 줄 파서. SnakeYAML은 `2027-01-31`을 `java.util.Date`로 바꿔 버려 날짜 처리가 더 번거롭다. 스펙의 "SnakeYAML 사용"을 이렇게 바꾼다(`shortcut: 평평한 프런트매터만 읽음, 중첩 필드가 필요해지면 SnakeYAML로`).
- 도구 문구와 오류 메시지는 기존 도구처럼 반말 한국어.

## Review Focus

1. `career/jobs/` 폴더가 아직 없음(GitHub 404) → `jobs_due`가 빈 목록을 정상 반환, 오류 아님.
2. 공고 파일의 `deadline`이 없거나 `2026-13-01`·`"2026-12-12"`(따옴표) 같은 값 → 따옴표는 벗겨 읽고, 못 읽으면 그 파일만 `skipped`에 경로를 넣고 나머지는 반환.
3. 마감일 경계: 오늘 마감은 포함, 어제 마감은 제외, 오늘+days 마감은 포함, 오늘+days+1은 제외.
4. 오늘 데일리 노트가 없음(push 안 됨) → `today`가 `daily_note: null`과 이유 문장을 주고 목표는 그대로 반환.
5. GitHub 401/5xx·네트워크 오류 → `ToolResult.error`, 예외가 밖으로 새지 않고 메시지에 토큰이 들어가지 않음. Windows에서 만든 CRLF 줄바꿈 파일도 프런트매터가 읽혀야 함(Task 2 파서 테스트).

---

### Task 1: `SecondBrainRepo` — GitHub에서 목록과 원문 가져오기

**Files:**
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainRepo.kt`
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainRepoTest.kt`

**Interfaces:**
- Produces:
  - `class SecondBrainException(message: String) : RuntimeException(message)`
  - `@Component @ConditionalOnProperty("app.second-brain.token") class SecondBrainRepo(builder: RestClient.Builder, @Value("\${app.second-brain.repo:Samoyed-02/second-brain}") repo: String, @Value("\${app.second-brain.token}") token: String)`
  - `fun listMarkdown(dir: String): List<String>` — `dir` 바로 아래 `type == "file"`이고 `.md`로 끝나는 항목의 `path`, 이름순. 404면 빈 리스트.
  - `fun read(path: String): String?` — 파일 원문. 404면 null.
  - 그 밖의 HTTP 오류·I/O 오류는 `SecondBrainException("second-brain을 못 읽었어 (HTTP <status>)")`. 메시지에 토큰·응답 본문을 넣지 않는다.

- [ ] **Step 1: 실패하는 테스트 작성** — `MockRestServiceServer.bindTo(builder).build()`로 만든 서버에 `RestClient.Builder`를 묶어 `SecondBrainRepo(builder, "o/r", "t0ken")`을 만든다.
  - `목록은 md 파일 경로만 이름순으로 준다`: `GET https://api.github.com/repos/o/r/contents/goals` 응답 `[{"name":"b.md","path":"goals/b.md","type":"file"},{"name":"a.md","path":"goals/a.md","type":"file"},{"name":"img.png","path":"goals/img.png","type":"file"},{"name":"sub","path":"goals/sub","type":"dir"}]` → `listOf("goals/a.md","goals/b.md")`. 요청 헤더 `Authorization: Bearer t0ken`, `X-GitHub-Api-Version: 2022-11-28`를 `expect(header(...))`로 확인.
  - `폴더가 없으면 빈 목록`: 404 → `emptyList()`.
  - `파일은 raw로 읽는다`: `GET .../contents/daily/2026-12-09.md`, `Accept: application/vnd.github.raw+json` 확인, 본문 `"# hi"` → `"# hi"`.
  - `없는 파일은 null`: 404 → `null`.
  - `인증 실패는 토큰 없이 예외`: 401 → `SecondBrainException`, `message`에 `"401"` 포함, `"t0ken"` 미포함.

- [ ] **Step 2: 실패 확인** — `./gradlew test --tests '*SecondBrainRepoTest'` → 컴파일 실패(클래스 없음).

- [ ] **Step 3: 구현** — `builder.baseUrl("https://api.github.com").defaultHeader(...)`로 `RestClient`를 만든다. 목록 응답은 `List<Map<String, Any?>>`로 받는다(DTO 안 만듦). 404 판정은 `HttpClientErrorException.NotFound`를 잡고, 다른 `RestClientException`은 `SecondBrainException`으로 바꾼다(상태 코드는 `RestClientResponseException.statusCode.value()`, 없으면 `"network"`).

- [ ] **Step 4: 통과 확인** — 같은 명령 → 5개 PASS.

- [ ] **Step 5: 커밋**
```bash
git add src/main/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainRepo.kt src/test/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainRepoTest.kt
git commit -m "feat: read second-brain markdown from GitHub"
```

### Task 2: `read_second_brain` 도구

**Files:**
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainTool.kt`
- Modify: `src/main/kotlin/com/samoyed/ai_manager_server/tool/Tools.kt:54` — `private fun json` → `internal fun json`
- Modify: `src/test/kotlin/com/samoyed/ai_manager_server/tool/ToolApiTest.kt` — `도구 목록을 함수 선언 형태로 준다`에 `read_second_brain`이 목록에 없다는 단언 추가(테스트 설정엔 토큰이 없음)
- Modify: `docs/superpowers/specs/2026-12-09-second-brain-reader-design.md` — 환경변수 이름을 `APP_SECOND_BRAIN_TOKEN`으로, "SnakeYAML 사용"을 줄 파서로
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainToolTest.kt`

**Interfaces:**
- Consumes: Task 1의 `SecondBrainRepo.listMarkdown`, `read`, `SecondBrainException`.
- Produces:
  - `internal fun frontmatter(text: String): Map<String, String>` — 첫 줄이 `---`이면 다음 `---` 줄까지의 `key: value`를 읽는다. CRLF 허용, 값 양끝 공백과 감싼 `"`/`'` 제거, 프런트매터가 없으면 빈 맵.
  - `@Component @ConditionalOnProperty("app.second-brain.token") class SecondBrainTool(private val repo: SecondBrainRepo, @Value("\${app.demo-mode:false}") private val demoMode: Boolean = false) : AgentTool`
  - `internal var clock: Clock = Clock.system(ZoneId.of("Asia/Seoul"))` (테스트에서 고정)
  - `name = "read_second_brain"`, `maxPerReply = 3`, `voiceOnly = false`
  - 입력: `view` enum `TODAY|GOALS|JOBS_DUE`(필수, `input.enum<SecondBrainView>`), `days` 정수 1~60(선택, 기본 7, `input.optionalInt`).
  - 결과(`json(...)`):
    - `GOALS`: `goals` = 목표마다 `{path, title, deadline, progress, status}`(값 없으면 null). `goals/README.md` 제외.
    - `TODAY`: `date`, `daily_note`(본문 원문 또는 null), `daily_note_missing_reason`(null 아니면 `"오늘(<date>) 노트가 GitHub에 없어. 아직 push 안 됐을 수 있어."`), `active_goals` = `status == "active"`인 GOALS 항목.
    - `JOBS_DUE`: `from`, `to`, `jobs` = `{path, deadline, ...프런트매터 나머지}`를 `deadline` 오름차순, `skipped` = 마감일을 못 읽은 경로.
  - `summary`: `"second-brain: <view> 읽음"`.

- [ ] **Step 1: 실패하는 테스트 작성** — `mock(SecondBrainRepo::class.java)`, `clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneId.of("Asia/Seoul"))`(한국 날짜 2026-12-09).
  - `frontmatter는 CRLF와 따옴표를 처리한다`: `"---\r\ntitle: \"A\"\r\ndeadline: 2026-12-12\r\n---\r\nbody"` → `mapOf("title" to "A", "deadline" to "2026-12-12")`; `"# no fm"` → 빈 맵.
  - `jobs_due는 오늘부터 days일까지 마감 순으로`: `career/jobs`에 deadline이 `2026-12-08`, `2026-12-09`, `2026-12-16`, `2026-12-17`, 없음, `2026-13-01`인 파일 6개, `days=7` → `jobs`의 deadline이 `["2026-12-09","2026-12-16"]`, `skipped`가 마지막 두 경로.
  - `공고 폴더가 없으면 빈 목록`: `listMarkdown("career/jobs")` → `emptyList()` → `ok == true`, `jobs` 비어 있음.
  - `today는 노트가 없어도 활성 목표를 준다`: `read("daily/2026-12-09.md")` → null, 목표 2개(active 1, done 1) → `daily_note == null`, 이유 문장 존재, `active_goals` 1개.
  - `goals는 README를 빼고 프런트매터를 준다`: `goals/README.md`, `goals/first-goal.md`(`title: 두번째 뇌 시스템 완성하기`, `deadline: 2027-01-31`, `progress: 90`, `status: active`) → 항목 1개, 값 일치.
  - `GitHub 오류는 도구 오류로`: `listMarkdown`이 `SecondBrainException("second-brain을 못 읽었어 (HTTP 401)")` → `ok == false`, content에 `"401"` 포함.
  - `데모 모드에서는 거절`: `demoMode = true` → `ok == false`, repo 호출 없음(`verifyNoInteractions(repo)`).
  - `days 범위 밖은 입력 오류`: `days = 61` → `ToolInputException`.

- [ ] **Step 2: 실패 확인** — `./gradlew test --tests '*SecondBrainToolTest'` → 컴파일 실패.

- [ ] **Step 3: 구현** — `SecondBrainTool.kt`에 `enum class SecondBrainView { TODAY, GOALS, JOBS_DUE }`, `frontmatter`, 도구 클래스. `run()`은 `SecondBrainException`만 잡아 `ToolResult.error(e.message!!)`. description은 "오늘 할 일·목표·마감 임박 공고를 물으면 호출. 읽기 전용. 결과에 없는 내용은 지어내지 마." 취지로. `Tools.kt`의 `json`을 `internal`로. `ToolApiTest` 단언 추가. 스펙 두 줄 수정.

- [ ] **Step 4: 통과 확인** — `./gradlew test --tests '*SecondBrainToolTest' --tests '*ToolApiTest'` → 모두 PASS.

- [ ] **Step 5: 전체 빌드** — `./gradlew build` → `BUILD SUCCESSFUL`.

- [ ] **Step 6: 커밋**
```bash
git add src/main/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainTool.kt src/main/kotlin/com/samoyed/ai_manager_server/tool/Tools.kt src/test/kotlin/com/samoyed/ai_manager_server/tool/SecondBrainToolTest.kt src/test/kotlin/com/samoyed/ai_manager_server/tool/ToolApiTest.kt docs/superpowers/specs/2026-12-09-second-brain-reader-design.md
git commit -m "feat: add read_second_brain tool for goals, daily notes and job deadlines"
```

## 배포 메모 (코드 아님)
- 운영 Railway 서비스에만 `APP_SECOND_BRAIN_TOKEN` 추가(fine-grained, `Samoyed-02/second-brain` 한 저장소, Contents: Read-only). 데모 서비스에는 넣지 않는다.
