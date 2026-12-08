-- 5.1 좌석 지정 티켓 예매 (docs/deliverables/data-model.md §2). 스키마 ticketing 은 target-db 초기화 스크립트가 만든다.
-- 외래 키를 두지 않는다. 외래 키는 삽입마다 부모 행에 FOR KEY SHARE 락을 걸어 락 전략 비교에 섞인다.

CREATE TABLE seat (
    run_id          uuid        NOT NULL,
    seat_id         text        NOT NULL,
    row_label       text        NOT NULL,
    seat_number     int         NOT NULL,
    status          text        NOT NULL,
    version         int         NOT NULL,
    current_hold_id uuid,
    fencing_token   bigint,
    updated_at      timestamptz NOT NULL,
    PRIMARY KEY (run_id, seat_id)
);

CREATE TABLE seat_hold (
    hold_id                    uuid        PRIMARY KEY,
    run_id                     uuid        NOT NULL,
    seat_id                    text        NOT NULL,
    user_id                    text        NOT NULL,
    status                     text        NOT NULL,
    held_at                    timestamptz NOT NULL,
    expires_at                 timestamptz NOT NULL,
    paid_at                    timestamptz,
    expired_at                 timestamptz,
    admission_ticket_id        text,
    admission_token_expires_at timestamptz
);

-- (run_id, seat_id, status) 에 유일 제약을 두지 않는다. "락 없음"에서 같은 좌석에 HELD · PAID 가 둘 이상 생기는 것이 기준선이다.
CREATE INDEX seat_hold_run_seat_idx ON seat_hold (run_id, seat_id);
CREATE INDEX seat_hold_run_status_expires_idx ON seat_hold (run_id, status, expires_at);

CREATE TABLE payment (
    payment_id uuid        PRIMARY KEY,
    run_id     uuid        NOT NULL,
    hold_id    uuid        NOT NULL UNIQUE,
    user_id    text        NOT NULL,
    paid_at    timestamptz NOT NULL
);
