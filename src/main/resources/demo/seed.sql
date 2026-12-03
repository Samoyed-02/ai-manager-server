-- 공개 데모의 예시 데이터. DemoService.reset()이 30분마다 이 상태로 되돌린다.
-- 가상 인물이다. 문자열 안에 세미콜론을 쓰지 않는다(문장 구분자로 읽힌다).
truncate conversations, memories, goals, routines, notifications, activity_logs, reviews, tasks, documents, profile restart identity cascade;

insert into profile (id, brief_md, full_md) values (1,
'- 이름: 김하늘 (데모용 가상 인물)
- 3년 차 웹 퍼블리셔, 백엔드 개발자로 전환 준비 중
- 짧고 다정한 말투를 좋아함',
'# 김하늘 (데모용 가상 인물)

- 3년 차 웹 퍼블리셔. 내년 3월까지 백엔드 개발자로 이직하는 것이 목표
- 평일 저녁 8시부터 2시간 공부, 주말에는 동네 도서관에서 공부
- 화·목 아침 30분 러닝
- 고양이 두부와 함께 산다
- 짧고 다정한 답, 숫자로 보여 주는 기록을 좋아한다');

insert into memories (category, content, updated_at) values
('FACT', '사용자는 3년 차 웹 퍼블리셔이고 백엔드 개발자로 전환을 준비하고 있다', now() - interval '20 days'),
('GOAL', '사용자는 내년 3월까지 백엔드 개발자로 이직하는 것이 목표다', now() - interval '19 days'),
('PREFERENCE', '사용자는 짧고 다정한 답을 좋아한다', now() - interval '18 days'),
('ROUTINE', '사용자는 평일 저녁 8시부터 2시간 공부한다', now() - interval '17 days'),
('ROUTINE', '사용자는 화요일과 목요일 아침에 30분 러닝을 한다', now() - interval '16 days'),
('FACT', '사용자는 고양이 두부를 키운다', now() - interval '15 days'),
('PREFERENCE', '사용자는 아침보다 밤에 집중이 잘 된다', now() - interval '12 days'),
('PREFERENCE', '사용자는 커피 대신 녹차를 마신다', now() - interval '11 days'),
('FACT', '사용자는 주말에 동네 도서관에서 공부한다', now() - interval '10 days'),
('PROGRESS', '사용자는 정보처리기사 필기에 합격했고 실기를 준비하고 있다', now() - interval '8 days'),
('PROGRESS', '사용자는 스프링 부트로 개인 프로젝트인 가계부 API를 만들고 있다', now() - interval '6 days'),
('PREFERENCE', '사용자는 운동 기록을 숫자로 보는 것을 좋아한다', now() - interval '5 days'),
('OTHER', '사용자는 다음 달 친구 결혼식에서 축사를 맡았다', now() - interval '4 days'),
('PROGRESS', '사용자는 이번 주 알고리즘 문제를 12개 풀었다', now() - interval '2 days'),
('PROGRESS', '사용자는 가계부 API의 로그인 기능을 만들다가 JWT 만료 처리에서 막혔다', now() - interval '1 day');

insert into goals (title, description, category, weekly_target_minutes, due_date) values
('정보처리기사 실기 합격', '기출 10회분 풀기, 약한 SQL 파트 집중', 'STUDY', 300, current_date + 45),
('주 2회 러닝', '화·목 아침 30분', 'EXERCISE', 60, null),
('가계부 API 배포', '로그인, 지출 기록, 월별 통계까지 만들어 배포', 'WORK', 240, current_date + 30);

insert into routines (title, kind, message, days, time_of_day, next_run_at) values
('아침 브리핑', 'BRIEFING', '오늘 할 일과 목표 진행 상황을 짧게 정리해 줘', 'MON,TUE,WED,THU,FRI', '08:00',
 (date_trunc('day', now() at time zone 'Asia/Seoul') + interval '1 day 8 hours') at time zone 'Asia/Seoul'),
('러닝 알림', 'REMINDER', '오늘은 러닝하는 날이에요. 30분만 뛰어 볼까요?', 'TUE,THU', '07:00',
 (date_trunc('day', now() at time zone 'Asia/Seoul') + interval '1 day 7 hours') at time zone 'Asia/Seoul'),
('주간 회고', 'REVIEW', '지난 한 주를 돌아보고 다음 주에 집중할 것을 제안해 줘', 'SUN', '21:00',
 (date_trunc('week', now() at time zone 'Asia/Seoul') + interval '6 days 21 hours') at time zone 'Asia/Seoul');

insert into activity_logs (category, description, minutes, occurred_on, goal_id)
select 'STUDY', (array['정보처리기사 실기 기출', '알고리즘 문제 풀이', 'SQL 오답 정리'])[1 + d % 3], 60 + (d % 3) * 30, current_date - d,
       (select id from goals where title = '정보처리기사 실기 합격')
  from generate_series(1, 13) d
 where extract(isodow from current_date - d) between 1 and 5;

insert into activity_logs (category, description, minutes, occurred_on, goal_id)
select 'EXERCISE', '러닝 5km', 30, current_date - d, (select id from goals where title = '주 2회 러닝')
  from generate_series(1, 13) d
 where extract(isodow from current_date - d) in (2, 4);

insert into activity_logs (category, description, minutes, occurred_on, goal_id)
select 'WORK', '가계부 API 개발', 120, current_date - d, (select id from goals where title = '가계부 API 배포')
  from generate_series(1, 13) d
 where extract(isodow from current_date - d) in (6, 7);

insert into reviews (period_start, period_end, stats, content, routine_id, created_at)
select current_date - 13, current_date - 7,
       '공부 7건 10시간 30분, 운동 2건 1시간, 개발 2건 4시간',
       '이번 주는 평일 공부를 빠짐없이 했어요. 특히 SQL 오답 정리가 꾸준했어요.
러닝은 목표대로 두 번 했고, 주말에는 가계부 API에 4시간을 썼어요.
다음 주에는 실기 기출을 2회분 더 풀고, 막혀 있는 JWT 만료 처리를 먼저 끝내 보면 좋겠어요.',
       (select id from routines where title = '주간 회고'), now() - interval '6 days';

insert into documents (title, content, created_at, updated_at) values
('자기소개서 초안 - 백엔드 개발자 지원', '## 지원 동기

웹 퍼블리셔로 3년 동안 화면을 만들면서, 화면 뒤에서 데이터가 어떻게 흐르는지 궁금해졌습니다. 직접 가계부 API를 만들며 그 궁금함을 일로 바꾸고 싶다는 확신이 생겼습니다.

## 강점

- 사용자 화면을 오래 만들어 와서, API를 쓰는 쪽의 불편을 먼저 생각합니다.
- 정보처리기사 필기에 합격했고, 매일 2시간씩 공부하는 습관을 1년째 이어 가고 있습니다.', now() - interval '3 days', now() - interval '3 days');

insert into notifications (routine_id, title, body, created_at, read_at)
select id, '아침 브리핑', '오늘은 실기 기출 1회분과 가계부 API 로그인 기능이 남았어요. 저녁 8시에 시작해 볼까요?', now() - interval '2 hours', null
  from routines where title = '아침 브리핑';

insert into notifications (routine_id, title, body, created_at, read_at)
select id, '러닝 알림', '오늘은 러닝하는 날이에요. 30분만 뛰어 볼까요?', now() - interval '1 day', now() - interval '1 day'
  from routines where title = '러닝 알림';

-- 맥락에 나올 지난 대화 요약. 방문자 목록에는 보이지 않는다(demo_session_id 없음)
insert into conversations (title, channel, summary, created_at, updated_at, memory_processed_at) values
('통화 어제 저녁', 'VOICE', '실기 시험까지 남은 기간을 계산하고, 이번 주에는 SQL 파트를 먼저 끝내기로 함.', now() - interval '1 day', now() - interval '1 day', now() - interval '1 day'),
('JWT 만료 처리 질문', 'CHAT', '가계부 API에서 토큰이 만료됐을 때 재발급하는 방법을 물어봄. 리프레시 토큰을 따로 저장하는 방식을 추천받음.', now() - interval '2 days', now() - interval '2 days', now() - interval '2 days');
