-- 5.2 공모주 청약 (subscription 스키마는 target-db 초기화 스크립트가 생성한다).
-- 외래 키를 두지 않는다. 대량 쓰기·배치 INSERT 시 부모 행 락 경합을 피하기 위함이다.

CREATE TABLE subscription_round (
    run_id              uuid        PRIMARY KEY,
    total_shares        bigint      NOT NULL,
    max_shares_per_user bigint      NOT NULL,
    share_price         bigint      NOT NULL,
    deadline_at         timestamptz NOT NULL,
    intake_strategy     text        NOT NULL,
    allocation_strategy text        NOT NULL,
    created_at          timestamptz NOT NULL
);

CREATE TABLE subscription_order (
    subscription_id uuid        PRIMARY KEY,
    run_id          uuid        NOT NULL,
    user_id         text        NOT NULL,
    quantity        bigint      NOT NULL,
    deposit_amount  bigint      NOT NULL,
    received_at     timestamptz NOT NULL,
    persisted_at    timestamptz NOT NULL,
    UNIQUE (run_id, user_id)
);

CREATE INDEX subscription_order_run_received_idx
    ON subscription_order (run_id, received_at);

CREATE TABLE subscription_allocation (
    subscription_id    uuid        PRIMARY KEY,
    run_id             uuid        NOT NULL,
    user_id            text        NOT NULL,
    requested_quantity bigint      NOT NULL,
    allocated_shares   bigint      NOT NULL,
    deposit_amount     bigint      NOT NULL,
    refund_amount      bigint      NOT NULL,
    allocated_at       timestamptz NOT NULL
);

CREATE INDEX subscription_allocation_run_idx
    ON subscription_allocation (run_id);
