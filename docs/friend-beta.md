# 지인 베타 서버 세팅

지인 2~3명이 2주 동안 실제로 써 보는 테스트용이다. 채용 담당자 같은 방문자에게는 기존 공개 데모(30분마다 초기화)를 쓴다.

지인마다 **운영 모드 서버(Railway) + Postgres + 웹 앱(Vercel)을 따로** 띄운다. 서버 코드는 고칠 게 없다. 환경 변수의 자세한 설명은 [deploy-checklist.md](deploy-checklist.md)에 있다.

아래 순서를 지인 한 명당 한 번씩 반복한다.

## 0. 시작 전에 (한 번만)

- **지인에게 알리고 동의 받기**
  - 운영자인 내가 DB에서 대화와 기억을 볼 수 있다.
  - 채팅은 Anthropic(Claude) API로, 통화 음성은 Google(Gemini) API로 전달된다.
  - 테스트 기간은 2주이고, 끝나면 데이터를 지운다.
  - 건강이나 금융 정보처럼 너무 민감한 이야기는 넣지 말아 달라고 부탁한다.
- **아이폰 iOS 16.4 이상인지 확인한다.** 휴대폰 알림(웹 푸시)에 필요하다.

## 1. 로그인 정보와 키 만들기

내 컴퓨터의 서버 저장소에서 실행한다.

```sh
./gradlew -q hashPassword --console=plain   # 지인 비밀번호(12자 이상) 입력 → APP_PASSWORD_HASH
./gradlew -q totpSecret --console=plain     # APP_TOTP_SECRET + otpauth:// URI (지인 인증 앱 등록용)
./gradlew -q vapidKeys --console=plain      # APP_VAPID_PUBLIC_KEY / APP_VAPID_PRIVATE_KEY
```

- **비밀번호:** 원래 비밀번호는 지인에게 전달한 뒤 어디에도 남기지 않는다.
- **otpauth URI:** QR 코드로 만들어 지인이 인증 앱으로 찍게 한다.
- **푸시 키:** 서버마다 새로 만든다. 다른 서버와 같이 쓰지 않는다.

## 2. Anthropic 키

- **지인 전용 키:** Claude Console에서 지인 전용 API 키를 따로 만들고 월 지출 한도를 건다. 운영 모드에는 사용량 제한이 없어서 이것이 유일한 비용 상한이다.
- **확인할 것:** 지출 한도를 키 단위로 걸 수 있는지, 아니면 workspace를 나눠야 하는지 확인한다.
- **웹 검색:** 조직 설정의 웹 검색이 켜져 있는지 확인한다. 꺼져 있으면 채팅이 모두 실패한다.

## 3. Railway

1. **프로젝트와 DB:** 새 프로젝트를 만들고 Postgres 18을 추가한다. `select version();`으로 버전을 확인한다.
2. **서버 서비스:** 이 GitHub 저장소(`main`)로 서비스를 추가한다. 빌드는 `Dockerfile`로 자동이다. Settings → Deploy에서 Healthcheck Path `/actuator/health`, Timeout `120`을 넣는다(비어 있으면 뜨지 못한 배포도 트래픽을 받는다).
3. **Variables**

   ```
   SPRING_DATASOURCE_URL=jdbc:postgresql://${{Postgres.PGHOST}}:${{Postgres.PGPORT}}/${{Postgres.PGDATABASE}}
   SPRING_DATASOURCE_USERNAME=${{Postgres.PGUSER}}
   SPRING_DATASOURCE_PASSWORD=${{Postgres.PGPASSWORD}}
   APP_PASSWORD_HASH=<1단계>
   APP_TOTP_SECRET=<1단계>
   ANTHROPIC_API_KEY=<2단계 지인 전용 키>
   ALLOWED_ORIGINS=<지인 웹 앱 Vercel 주소>
   APP_TRUST_FORWARDED_FOR=true
   JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75
   APP_VAPID_PUBLIC_KEY=<1단계>
   APP_VAPID_PRIVATE_KEY=<1단계>
   APP_VAPID_SUBJECT=mailto:<내 이메일>
   ```

   - `DEMO_MODE`는 **넣지 않는다.** 켜지면 30분마다 초기화된다.
   - `APP_SECOND_BRAIN_TOKEN`도 **넣지 않는다.** 내 second-brain 저장소용이다.
   - 푸시 키 세 개는 한 번에 넣는다. 일부만 넣으면 빠진 변수를 알리며 서버가 시작되지 않는다.
4. **공개 도메인:** 공개 도메인을 만들고 서버 주소를 메모한다.

## 4. 웹 앱 (프론트엔드 저장소)

- 지인용 Vercel 프로젝트가 지인 서버 주소를 가리키게 하고, Gemini 키를 설정한다.
- 그 Vercel 주소를 3단계의 `ALLOWED_ORIGINS`에 넣는다.

## 5. 배포 후 확인 (지인에게 넘기기 전에)

```sh
curl -s https://<서버>/actuator/health   # {"status":"UP"}
curl -s -o /dev/null -D - https://<서버>/actuator/health | grep -i strict-transport   # 헤더가 있으면 APP_TRUST_FORWARDED_FOR 적용됨
```

- [ ] **로그인:** 웹 앱에 로그인한다. 내 인증 앱에도 잠깐 등록해서 확인하고, 확인이 끝나면 지운다.
- [ ] **채팅:** 한 번 보내서 응답이 끝까지 나오는지 본다. 날씨처럼 최신 정보가 필요한 질문으로 웹 검색이 되는지도 본다.
- [ ] **통화:** 한 번 걸어서 동작하는지 본다.
- [ ] **목표 마감 알림:** 마감이 3일 남은 목표를 하나 만든다. 오전 9시 이후 5분 안에 알림함에 "목표 마감 D-3"이 생기는지 본다. 확인이 끝나면 목표를 지운다.
- [ ] **휴대폰 알림:** 웹 앱에 푸시 화면이 생긴 뒤 확인한다. 홈 화면 앱을 닫은 상태로 알림이 오는지, 누르면 채팅이 열리는지 본다.
- [ ] **정리:** 확인용으로 만든 대화와 기억을 지운다. 기본 주간 회고 루틴(일요일 21:00)은 그대로 둔다.

## 6. 지인에게 전달

- **전달할 것:** 웹 앱 주소, 비밀번호, 인증 앱 QR. 비밀번호와 QR은 서로 다른 채널로 보낸다.
- **아이폰 설정 순서:** 사파리로 접속 → 공유 → 홈 화면에 추가 → 홈 화면 앱에서 로그인(비밀번호 + 인증 앱 코드) → 설정에서 휴대폰 알림 켜기
- **후기에서 물어볼 것:** 수피가 먼저 말을 거는 게 도움이 됐는지, 귀찮았는지 함께 묻는다.

## 7. 2주 동안

- **서버 상태:** Railway에서 메모리 사용량과 로그에 오류가 반복되지 않는지 본다.
- **비용:** Anthropic Console에서 지인 키별 사용량을 확인한다.
- **배포:** `main`에 병합하면 지인 서버도 함께 배포된다. 테스트 기간에는 위험한 변경을 병합하지 않는다.

## 8. 종료

1. **데이터 전달:** 지인이 원하면 데이터를 넘겨준다. 대화와 기억을 내보내는 기능은 없어서 DB에서 직접 꺼내야 한다.
2. **Railway:** 프로젝트를 통째로 지운다. DB와 백업도 함께 지워진다.
3. **Anthropic:** 지인 전용 API 키를 폐기한다.
4. **Vercel:** 지인용 프로젝트를 지운다.
