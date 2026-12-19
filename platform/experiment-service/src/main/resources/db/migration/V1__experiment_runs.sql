-- 실험과 상태 전이 기록 (data-model.md §5). 실험 상세는 계약의 RunDetail 을 그대로 jsonb 로 둔다.
-- 목록 · 정렬에 쓰는 값만 컬럼으로 뺀다.
create table experiment_run (
    run_id      uuid primary key,
    batch_id    uuid        not null,
    scenario_id varchar(64) not null,
    state       varchar(16) not null,
    created_at  timestamptz not null,
    updated_at  timestamptz not null,
    detail      jsonb       not null
);

create index experiment_run_created_at_idx on experiment_run (created_at desc);

create table run_state_transition (
    id             bigint generated always as identity primary key,
    run_id         uuid        not null references experiment_run (run_id) on delete cascade,
    from_state     varchar(16),
    to_state       varchar(16) not null,
    occurred_at    timestamptz not null,
    reason_code    varchar(32),
    reason_message text
);

create index run_state_transition_run_idx on run_state_transition (run_id, id);
