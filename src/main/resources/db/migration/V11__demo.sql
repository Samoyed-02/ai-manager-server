-- 공개 데모 서버(app.demo-mode=true)에서만 쓴다. 운영에서는 비어 있다
-- 데모 방문자(세션)가 만든 대화. 목록·조회를 방문자별로 나눈다
alter table conversations add column demo_session_id uuid;
create index idx_conversations_demo_session on conversations (demo_session_id, updated_at desc) where demo_session_id is not null;

-- 데모 입장(ISSUE, IP별)과 사용량(CHAT·VOICE, 세션별·하루 전체) 기록
create table demo_usage (
    id         bigserial primary key,
    kind       varchar(10) not null check (kind in ('ISSUE', 'CHAT', 'VOICE')),
    session_id uuid,
    ip         varchar(64),
    used_at    timestamptz not null default now()
);
create index idx_demo_usage on demo_usage (kind, used_at desc);
