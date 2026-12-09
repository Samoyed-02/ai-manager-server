# second-brain 읽기 도구 설계 (짧은 설계)

## 의도
수피(채팅·통화)가 "오늘 뭐 해야 해?", "이번 주 마감 공고 알려줘"에 second-brain 저장소의 마크다운을 근거로 답한다. 읽기 전용.

## 목표 / 비목표 / 실패 조건
- 목표: `goals/`, `daily/`, `career/jobs/`를 읽어 오늘 할 일·목표·마감 임박 공고를 답한다.
- 비목표: second-brain에 쓰기, 다른 폴더 읽기, 공고 수집 자동화.
- 실패 조건: 데모 서버나 다른 사용자에게 노트 내용(메일 요약 포함)이 보이는 것. 위 세 폴더 밖 파일이 읽히는 것.

## 제약
- 서버는 Railway에서 돈다 → 맥의 로컬 경로를 못 본다. GitHub에 push된 내용만 보인다.
- 공고 형식(사용자 결정): `career/jobs/*.md` 파일 하나에 공고 하나, 프런트매터 `deadline: YYYY-MM-DD`. 폴더·템플릿은 second-brain 저장소에서 따로 만든다.
- 날짜 기준은 `Asia/Seoul` (기존 `ContextService`와 같음).

## 방법 (검토한 것)
- **A. 질문 종류별 고정 도구 하나 — 선택.** 호출 한 번에 답, 날짜 계산은 서버가 정확히, 세 폴더 밖은 구조상 못 읽음. 새 질문 유형마다 view 추가가 단점.
- B. 범용 목록/읽기 도구 두 개: 유연하지만 답 하나에 3~5회 호출(통화에 느림), 날짜 비교를 모델이 해서 틀릴 수 있음.
- C. 시스템 프롬프트에 항상 주입: 관련 없는 대화에도 토큰·요청 비용, 민감한 메일 요약이 늘 실림.

## 설계
- `tool/SecondBrainTool.kt`: `AgentTool` 구현, 이름 `read_second_brain`, 채팅·통화 공용.
  - 입력 `view`: `today` | `goals` | `jobs_due`, `jobs_due`일 때 선택 `days`(1~60, 기본 7).
  - `today`: `daily/<오늘>.md` 본문(없으면 "오늘 노트 없음"이라고 명시) + `status: active` 목표 요약.
  - `goals`: 목표별 `title`, `deadline`, `progress`, `status` (`goals/README.md` 제외).
  - `jobs_due`: 오늘 ≤ `deadline` ≤ 오늘+days 인 공고를 마감일 순으로, 프런트매터 전체 + 파일 경로.
- GitHub Contents API(`GET /repos/{repo}/contents/{path}`)를 Spring `RestClient`로 호출. 새 의존성 없음.
- 설정: `app.second-brain.repo`(기본 `Samoyed-02/second-brain`), `app.second-brain.token`(환경변수 `APP_SECOND_BRAIN_TOKEN` — Spring이 `app.second-brain.token`으로 묶는다. `application.yml`에 빈 기본값을 두면 빈 값이어도 도구가 켜져서 두지 않는다, 이 저장소 하나에 Contents: read만 준 fine-grained 토큰).
- 토큰이 없으면 도구를 등록하지 않는다 → 데모 서버는 토큰을 넣지 않아 도구 자체가 없다. 추가로 `app.demo-mode=true`면 `run()`에서 거절(`CreateTaskTool`과 같은 방식).
- 오류: GitHub 실패·토큰 만료는 `ToolResult.error`로 모델에게 "second-brain을 못 읽었다"를 전달. 프런트매터 없는/깨진 파일은 건너뛰고 결과에 건너뛴 경로를 남긴다.
- 테스트: GitHub 응답을 가짜로 두고 view별 필터(특히 `jobs_due` 날짜 경계, 오늘 노트 없음)를 검증.

## 내 판단 (고쳐도 됨)
- `days` 기본 7, 최대 60.
- 캐시 없음. shortcut: 호출마다 GitHub 요청(공고 N개면 N+1회), 공고가 수십 개를 넘으면 Git Trees API나 짧은 캐시로 바꾼다.
- 프런트매터는 `key: value` 줄 파서로 읽는다(SnakeYAML은 날짜를 `Date`로 바꿔 버린다). 평평한 프런트매터만 지원.

## 빌더에게 맡기는 것
- 결과 JSON의 정확한 필드 모양, 도구 description 문구.

## 남은 위험
- daily-brief 루틴이 노트를 push하지 않으면 `today`가 오늘 노트를 못 본다. second-brain 쪽에서 자동 push 여부를 확인해야 한다.
