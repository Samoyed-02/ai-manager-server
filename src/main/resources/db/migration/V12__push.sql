-- 웹 푸시 구독. 로그인 세션에 묶어, 세션이 폐기·만료되면 그 기기로는 보내지 않는다
create table push_subscriptions (
    id         uuid primary key default gen_random_uuid(),
    session_id uuid not null references auth_sessions (id) on delete cascade,
    endpoint   text not null unique,
    p256dh     text not null,
    auth       text not null,
    created_at timestamptz not null default now()
);

-- 목표 마감 알림을 오늘 이미 보냈는지 (하루 한 번)
alter table goals add column deadline_noticed_on date;
