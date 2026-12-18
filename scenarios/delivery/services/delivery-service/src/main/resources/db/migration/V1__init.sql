-- 5.3 점심 피크 배달 주문 (docs/deliverables/data-model.md §4). 스키마 delivery 는 target-db 초기화 스크립트가 만든다.
-- 외래 키를 두지 않는다(ticketing 의 결정 004 변경 기록과 같은 이유: 삽입마다 부모 행에 락을 걸지 않는다).
-- 테이블 이름은 orders 로 쓴다. order 는 SQL 예약어다.

CREATE TABLE store (
    run_id          uuid        NOT NULL,
    store_id        text        NOT NULL,
    name            text        NOT NULL,
    category        text        NOT NULL,
    is_open         boolean     NOT NULL,
    min_order_amount int        NOT NULL,
    delivery_fee    int         NOT NULL,
    updated_at      timestamptz NOT NULL,
    PRIMARY KEY (run_id, store_id)
);

CREATE TABLE orders (
    order_id              uuid        PRIMARY KEY,
    run_id                uuid        NOT NULL,
    user_id               text        NOT NULL,
    store_id              text        NOT NULL,
    amount                int         NOT NULL,
    status                text        NOT NULL,
    fail_reason           text,
    payment_attempts      int         NOT NULL DEFAULT 0,
    payment_id            uuid,
    created_at            timestamptz NOT NULL,
    payment_finished_at   timestamptz,
    completed_at          timestamptz,
    failed_at             timestamptz,
    reconcile_attempts    int         NOT NULL DEFAULT 0,
    reconciled_at         timestamptz
);

CREATE INDEX orders_run_status_idx ON orders (run_id, status);
CREATE INDEX orders_run_status_payment_finished_idx ON orders (run_id, status, payment_finished_at);
