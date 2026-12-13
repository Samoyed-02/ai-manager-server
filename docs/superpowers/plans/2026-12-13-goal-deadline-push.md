# 목표 마감 알림 + 웹 푸시 구현 계획

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 알림함에 저장되는 모든 알림을 아이폰 홈 화면 앱으로 웹 푸시하고, 진행 중인 목표의 마감(D-7/3/1/0)을 하루 한 번 묶은 알림으로 만든다.

**Architecture:**
- VAPID 키가 설정된 서버에서만 푸시 빈(`push` 패키지)이 생긴다.
- 알림 저장 트랜잭션 안에서 `NotificationSaved` 이벤트를 발행한다. 커밋 후 리스너가 유효한 세션의 구독으로 보낸다.
- 마감 알림은 5분마다 도는 스케줄러가 만든다. 목표를 선점한 뒤 Claude로 문구를 한 번 쓰고, 기존 `Notification`으로 저장한다.

**Tech Stack:** Kotlin 2.3, Spring Boot 4.1, JdbcClient, Flyway, `com.zerodeplibs:zerodep-web-push-java:2.1.5`(JDK `HttpClient`), Testcontainers

**Spec:** `docs/superpowers/specs/2026-12-13-goal-deadline-push-design.md`

## Global Constraints
- 환경 변수와 프로퍼티는 다음과 같이 대응한다. 값은 모두 한 줄 base64url이다.
  - `APP_VAPID_PUBLIC_KEY` → `app.vapid.public-key`: 비압축 P-256 점, 65바이트
  - `APP_VAPID_PRIVATE_KEY` → `app.vapid.private-key`: PKCS#8 DER
  - `APP_VAPID_SUBJECT` → `app.vapid.subject`: `mailto:` 주소
- `application.yml`에 빈 기본값을 넣지 않는다. 키가 없으면 푸시 빈이 생기지 않아야 한다(`@ConditionalOnProperty("app.vapid.private-key")`).
- 공개 데모(`app.demo-mode=true`)에서는 마감 알림을 만들지 않는다. 데모 서버에는 VAPID 키를 넣지 않는다.
- 마감 알림 조건
  - 시각: 한국 시간(`RoutineSchedule.ZONE`) 09:00 이후
  - 대상: `status = ACTIVE`이고 `due_date - today ∈ {7, 3, 1, 0}`
  - 빈도: 목표마다 하루 한 번
  - 묶음: 한 번 실행에서 선점한 목표들은 알림 하나로 묶는다
- 알림 제목
  - 목표 1개: `목표 마감 D-N`(N=0이면 `목표 마감 오늘`)
  - 목표 여러 개: `목표 마감 N개`
- 고정 문구(Claude 실패 시, 목표마다 한 줄)
  - D-0: `오늘이 '<제목>' 마감일이야.`
  - 그 외: `'<제목>' 마감이 N일 남았어.`
- 푸시 페이로드는 JSON `{"title":"수피 · <알림 제목>","body":"<본문 앞 200자>","notificationId":"<uuid>","url":"/?notification=<uuid>"}`이다. TTL은 1일, urgency는 normal이다.
- 구독 endpoint는 https이고, 호스트가 허용 목록 안이어야 한다.
  - 허용 목록: `web.push.apple.com`, `*.push.apple.com`, `fcm.googleapis.com`, `updates.push.services.mozilla.com`, `*.notify.windows.com`
  - `p256dh`와 `auth`는 base64url(`[A-Za-z0-9_-]+={0,2}`)이고 각 200자 이하다.
- 커밋 메시지 끝에 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`을 붙인다.

## Review Focus
1. **폐기된 세션의 기기:** 로그아웃(`revoked_at` 설정)한 세션의 구독으로는 보내지 않는다(Task 3 테스트).
2. **구독 삭제 반영:** 410 응답이면 구독이 실제로 DB에서 지워진다. AFTER_COMMIT 리스너에서 쓰기가 사라지는 회귀를 막는다(Task 3 테스트).
3. **루틴 알림 푸시:** 루틴 실행으로 저장된 알림이 리스너까지 도착한다. 트랜잭션 밖 발행 회귀를 막는다(Task 3 테스트).
4. **늦게 대상이 된 목표:** 9시 이후 마감일을 바꿔 새로 대상이 된 목표는 다음 실행에서 별도 알림으로 나가고, 이미 알린 목표는 다시 나가지 않는다(Task 4 테스트).
5. **긴 문구:** 알림 본문이 200자를 넘어도 푸시 본문은 200자로 잘리고, 알림함에는 전문이 남는다(Task 3 테스트).

---

### Task 1: VAPID 키 생성과 설정

**Files:**
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/push/VapidKeys.kt`
- Modify: `src/main/kotlin/com/samoyed/ai_manager_server/auth/AuthSetup.kt`(`"vapid-keys"` 명령 추가)
- Modify: `build.gradle.kts`(의존성, `vapidKeys` 태스크)
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/push/VapidKeysTest.kt`

**Interfaces:**
- Produces:
  - `data class VapidKeys(val publicKey: String, val privateKey: String)`: 둘 다 base64url이고 패딩이 없다.
  - `fun generateVapidKeys(): VapidKeys`: JDK `KeyPairGenerator("EC")`, `secp256r1`을 쓴다. 공개키는 X·Y를 각 32바이트로 0 패딩한 뒤 `0x04 + X + Y`로 만든다.
  - `fun vapidKeyPair(keys: VapidKeys): com.zerodeplibs.webpush.VAPIDKeyPair`: `VAPIDKeyPairs.of(PrivateKeySources.ofPKCS8Bytes(..), PublicKeySources.ofUncompressedBytes(..))`

- [ ] **Step 1: 실패하는 테스트 작성**
  ```kotlin
  @Test fun `생성한 키는 라이브러리가 읽고 공개키가 그대로 나온다`() {
      val keys = generateVapidKeys()
      val pair = vapidKeyPair(keys)
      assertEquals(65, Base64.getUrlDecoder().decode(keys.publicKey).size)
      assertEquals(keys.publicKey, Base64.getUrlEncoder().withoutPadding().encodeToString(pair.extractPublicKeyInUncompressedForm()))
  }
  ```
- [ ] **Step 2: 실행해서 실패 확인**
  - 실행: `./gradlew test --tests '*VapidKeysTest'`
  - 기대: 컴파일 실패
- [ ] **Step 3: 구현**
  - `implementation("com.zerodeplibs:zerodep-web-push-java:2.1.5")`를 추가한다.
  - `VapidKeys.kt`를 만든다.
  - `AuthSetup`에 `"vapid-keys"` 명령을 추가한다. 세 줄을 출력한다: `APP_VAPID_PUBLIC_KEY=...`, `APP_VAPID_PRIVATE_KEY=...`, `APP_VAPID_SUBJECT=mailto:<본인 이메일>  # 직접 채우기`
  - `build.gradle.kts`에 `totpSecret`과 같은 모양으로 `vapidKeys` 태스크를 추가한다.
- [ ] **Step 4: 실행해서 통과 확인**
  - 실행: `./gradlew test --tests '*VapidKeysTest' && ./gradlew -q vapidKeys --console=plain`
  - 기대: PASS. 세 줄이 출력된다.
- [ ] **Step 5: 커밋** `feat: generate VAPID keys for web push`

### Task 2: 구독 저장과 API

**Files:**
- Create: `src/main/resources/db/migration/V12__push.sql`
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/push/PushSubscriptions.kt`
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/push/PushController.kt`
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/push/PushApiTest.kt`, `PushOffTest.kt`

**Interfaces:**
- Consumes: `VapidKeys`(Task 1), `SESSION_ATTRIBUTE`, `SESSION_IDLE`(auth)
- Produces:
  - `V12__push.sql`
    - spec 1절의 `push_subscriptions` 테이블을 만든다.
    - `alter table goals add column deadline_noticed_on date;`를 함께 넣는다(Task 4가 쓴다).
  - `data class StoredSubscription(val endpoint: String, val p256dh: String, val auth: String)`
  - `@Component @ConditionalOnProperty("app.vapid.private-key") class PushSubscriptions(jdbc: JdbcClient)`
    - `fun upsert(sessionId: UUID, endpoint: String, p256dh: String, auth: String)`: `on conflict (endpoint) do update`로 키와 session_id를 갱신한다.
    - `fun delete(endpoint: String): Boolean`
    - `fun active(): List<StoredSubscription>`: `auth_sessions`와 조인한다. 조건은 `revoked_at is null and expires_at > now() and last_used_at > now() - SESSION_IDLE`이다.
  - `@RestController @ConditionalOnProperty("app.vapid.private-key") class PushController`
    - `GET /push/public-key` → `{"publicKey": ...}`
    - `POST /push/subscriptions` → 204. 본문 `{endpoint, keys:{p256dh, auth}}`이고, 검증에 실패하면 400이다.
    - `DELETE /push/subscriptions` → 204. 본문 `{endpoint}`이다.
  - `fun isAllowedPushEndpoint(endpoint: String): Boolean`(top-level, `PushController.kt`): Global Constraints의 허용 목록을 따른다. `java.net.URI`로 파싱한다.

- [ ] **Step 1: 실패하는 테스트 작성**
  - `PushApiTest`
    - `@SpringBootTest(properties = [키 3개])`를 쓴다. 키는 테스트용 고정값이고, Task 1의 `generateVapidKeys()`로 미리 만든 상수다.
    - `@AutoConfigureMockMvc`와 `TestAuth`를 쓴다.
  - 테스트 목록
    - `공개키를 돌려준다`
    - `애플 주소 구독을 저장하고 같은 주소면 키를 갱신한다`: 두 번 POST한 뒤 `push_subscriptions` count가 1이고 p256dh가 두 번째 값인지 본다.
    - `허용 목록 밖이거나 http 주소면 400`: `https://evil.example.com/x`, `http://web.push.apple.com/x`, `https://web.push.apple.com.evil.com/x`
    - `키 형식이 틀리면 400`: `p256dh = "a b"`, 201자
    - `구독을 지운다`
    - `로그인하지 않으면 401`
  - `PushOffTest`: 키 없이 띄운 앱에서 `GET /push/public-key`, `POST`, `DELETE`가 모두 로그인 상태에서 404인지 본다.
- [ ] **Step 2: 실행해서 실패 확인**
  - 실행: `./gradlew test --tests '*Push*Test'`
  - 기대: FAIL
- [ ] **Step 3: 마이그레이션, `PushSubscriptions`, `PushController` 구현**
  - 컨트롤러가 없을 때의 404가 `ApiExceptionHandler`에서 다른 상태로 바뀌면, 그쪽을 고치지 말고 테스트 결과를 보고한다.
- [ ] **Step 4: 실행해서 통과 확인**
  - 실행: `./gradlew test --tests '*Push*Test' --tests '*MigrationUpgradeTest'`
  - 기대: PASS
- [ ] **Step 5: 커밋** `feat: store web push subscriptions per login session`

### Task 3: 알림 저장 시 푸시 발송

**Files:**
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/push/WebPushSender.kt`
- Modify: `src/main/kotlin/com/samoyed/ai_manager_server/routine/RoutineEntities.kt`(이벤트 클래스 추가)
- Modify: `src/main/kotlin/com/samoyed/ai_manager_server/routine/RoutineRunner.kt:96-117`(`complete`에서 발행)
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/push/WebPushSenderTest.kt`

**Interfaces:**
- Consumes: `PushSubscriptions.active()/delete()`(Task 2), `vapidKeyPair()`(Task 1)
- Produces:
  - `data class NotificationSaved(val notificationId: UUID)`(`RoutineEntities.kt`)
  - **발행 규칙:** 알림을 저장하는 트랜잭션 안에서 `ApplicationEventPublisher.publishEvent(NotificationSaved(id))`를 호출한다. Task 4도 이 규칙을 따른다.
  - `@Component @ConditionalOnProperty("app.vapid.private-key") class WebPushSender`
    - `@TransactionalEventListener(phase = AFTER_COMMIT) fun onSaved(e: NotificationSaved)`
    - `internal var send: (HttpRequest) -> Int`: 기본은 JDK `HttpClient`(connect 3초, 요청 10초)의 `send(..., discarding()).statusCode()`다. 테스트에서 바꿔 끼운다.
  - 발송 동작
    - 알림을 id로 읽는다.
    - 페이로드는 Global Constraints를 따른다. JSON은 Spring이 빈으로 주는 Jackson 3 `tools.jackson.databind.json.JsonMapper`를 주입받아 만든다.
    - 각 구독에 `StandardHttpClientRequestPreparer.getBuilder().pushSubscription(..).vapidJWTSubject(subject).pushMessage(json).ttl(1, DAYS).urgencyNormal().build(keyPair).toRequest()`로 보낸다.
    - 404/410이면 `PushSubscriptions.delete`를 호출한다. 이 삭제는 `TransactionTemplate`에 `PROPAGATION_REQUIRES_NEW`를 걸어서 한다.
    - 그 밖의 상태나 예외는 `log.warn`만 남기고 다음 구독으로 넘어간다.

- [ ] **Step 1: 실패하는 테스트 작성**
  - `@SpringBootTest(properties = [키 3개])`를 쓰고, `AnthropicClient`는 `@MockitoBean`으로 막는다.
  - 테스트용 구독 키는 EC P-256 공개키(비압축, base64url)와 16바이트 auth로 만든다. 세션은 `AuthService.issueSession`으로 만든다.
  - 테스트 목록
    - `루틴 알림이 저장되면 유효한 구독으로 보낸다`
      - REMINDER 루틴을 `RoutineRunner.poll()`로 실행한다.
      - `send`가 받은 요청의 URI가 구독 endpoint이고, `TTL` 헤더가 `86400`이며, 호출이 정확히 1번인지 본다.
    - `폐기된 세션의 구독으로는 보내지 않는다`: 세션 둘 중 하나를 `AuthService.revoke(id, null)`로 폐기한 뒤 호출이 1번인지 본다.
    - `410이면 구독이 DB에서 지워지고 다른 구독으로는 계속 보낸다`
      - 구독 둘 중 첫째 endpoint에 410을 준다.
      - 실행 후 `push_subscriptions` count가 1이고 호출이 2번인지 본다.
    - `본문이 200자를 넘어도 알림함에는 전문이 남는다`: 300자 리마인더를 보낸 뒤 `notifications.body` 길이가 300이고 `send` 호출이 1번인지 본다. 페이로드는 암호화돼서 테스트에서 직접 읽을 수 없으므로, 잘라 내는 로직은 `internal fun payload(n: Notification): String`로 분리해 따로 검증한다.
    - `payload는 제목에 수피를 붙이고 본문을 200자로 자른다`
- [ ] **Step 2: 실행해서 실패 확인**
  - 실행: `./gradlew test --tests '*WebPushSenderTest'`
  - 기대: FAIL
- [ ] **Step 3: 구현**
  - `RoutineRunner`에 `ApplicationEventPublisher`를 생성자로 주입한다.
  - `complete`의 `tx.executeWithoutResult` 안에서 `notifications.save(...)` 직후 발행한다.
  - `WebPushSender`를 구현한다.
- [ ] **Step 4: 실행해서 통과 확인**
  - 실행: `./gradlew test --tests '*WebPushSenderTest' --tests '*RoutineRunnerTest'`
  - 기대: PASS. 기존 RoutineRunner 테스트는 키 없이 돌아서 푸시 빈이 없어도 통과한다.
- [ ] **Step 5: 커밋** `feat: push saved notifications to subscribed devices`

### Task 4: 목표 마감 알림

**Files:**
- Create: `src/main/kotlin/com/samoyed/ai_manager_server/goal/GoalDeadlineNotifier.kt`
- Test: `src/test/kotlin/com/samoyed/ai_manager_server/goal/GoalDeadlineNotifierTest.kt`

**Interfaces:**
- Consumes: `deadline_noticed_on` 컬럼(Task 2), `NotificationSaved` 발행 규칙(Task 3), `GoalService.progress(goal, today)`, `GoalProgress.line()`, `ContextService.forClaude()`, `AnthropicClient.createLogged`, `Message.text()`
- Produces: `@Component class GoalDeadlineNotifier`
  - `@Scheduled(fixedDelay = 300_000) fun poll()`
  - `internal var clock: Clock = Clock.system(RoutineSchedule.ZONE)`
  - 생성자 인자: `@Value("\${claude.model}") model`, `@Value("\${app.demo-mode:false}") demoMode`
- 동작
  1. `demoMode`이거나 현재 시각이 09:00 이전이면 끝낸다.
  2. ACTIVE이고 `due_date`가 있으며, 남은 일수가 {7,3,1,0}이고 `deadline_noticed_on`이 오늘이 아닌 목표를 찾는다. 없으면 끝낸다.
  3. spec 3절의 `update ... returning id`로 선점한다. 선점된 목표만 다음 단계로 넘긴다.
     - 선점 위에 주석을 단다: `// shortcut: 선점 후 문구 작성 전에 서버가 죽으면 그날 마감 알림이 빠짐, 문제되면 선점을 알림 저장과 같은 트랜잭션으로`
  4. Claude에 한 번 요청한다(`createLogged(params, "goal-deadline", 첫 목표 id, model, Duration.ofMinutes(2))`, `maxTokens(500)`).
     - system: 지시문 + `"\n\n" + context.forClaude()`. 지시문은 spec 3절의 문장을 그대로 쓴다.
     - user: 남은 일수가 적은 순서로 목표마다 `"- <GoalProgress.line()>"` 한 줄
  5. 예외가 나거나, `REFUSAL`이거나, 빈 텍스트면 고정 문구로 대체한다.
  6. `tx.executeWithoutResult` 안에서 `Notification(null, 제목, 본문)`을 저장하고 `NotificationSaved`를 발행한다.

- [ ] **Step 1: 실패하는 테스트 작성**
  - `RoutineRunnerTest`처럼 Claude는 `messageService` mock으로 막고, `clock`은 고정 시각으로 둔다.
  - 테스트 목록
    - `D-7·3·1·0 목표만 알림 하나로 묶는다`
      - 오늘 + {7,3,1,0,2,-1}일 마감인 ACTIVE 목표와, 오늘 + 1일 마감인 DONE 목표를 만든다.
      - 알림이 1개이고, 제목이 `목표 마감 4개`이며, user 메시지에 4개 제목만 들어가는지 본다.
    - `9시 전에는 만들지 않는다`: 08:59
    - `같은 날 다시 돌아도 다시 보내지 않는다`: `poll()`을 두 번 호출해도 알림이 1개인지 본다.
    - `9시 이후 새로 대상이 된 목표는 별도 알림으로 한 번 나간다`
      - 첫 `poll()` 뒤에 다른 목표의 마감을 오늘 + 3으로 바꾸고 다시 `poll()`한다.
      - 알림이 2개이고, 두 번째 제목이 `목표 마감 D-3`인지 본다.
    - `Claude가 실패하면 고정 문구로 보낸다`
      - `UnauthorizedException`을 던지게 하고, 목표는 D-0 하나와 D-3 하나로 둔다.
      - 본문에 `오늘이 '<A>' 마감일이야.`와 `'<B>' 마감이 3일 남았어.`가 모두 있는지 본다.
    - `데모 모드에서는 만들지 않는다`
- [ ] **Step 2: 실행해서 실패 확인**
  - 실행: `./gradlew test --tests '*GoalDeadlineNotifierTest'`
  - 기대: FAIL
- [ ] **Step 3: `GoalDeadlineNotifier` 구현**
- [ ] **Step 4: 실행해서 통과 확인**
  - 실행: `./gradlew test --tests '*GoalDeadlineNotifierTest'`
  - 기대: PASS
- [ ] **Step 5: 커밋** `feat: bundle goal deadline notices into one daily notification`

### Task 5: 배포 문서와 전체 검증

**Files:**
- Modify: `docs/deploy-checklist.md`(필수 아님 → 선택 환경 변수 절)

- [ ] **Step 1: 배포 체크리스트에 VAPID 절 추가**
  - `./gradlew -q vapidKeys --console=plain` 사용법과 환경 변수 3개를 적는다.
  - 지인 서버마다 따로 만들고 데모 서버에는 넣지 않는다고 적는다.
  - 지인 안내 순서(spec 5절)를 넣는다.
- [ ] **Step 2: 전체 빌드**
  - 실행: `./gradlew build`(Docker 필요)
  - 기대: BUILD SUCCESSFUL. 테스트 수가 254 + 새 테스트 수와 같다.
- [ ] **Step 3: 커밋** `docs: deploy steps for web push keys`
