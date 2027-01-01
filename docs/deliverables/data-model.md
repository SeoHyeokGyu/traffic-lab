# 데이터 모델

> 상태: 초안 (팀 검토 후 확정)
> 시나리오마다 담당자가 자기 절을 쓴다. 정합성 검증식(기능 명세 §5)이 쓰는 값이 모두 어디에 있는지 보이게 한다.
> 근거: [결정 기록 004](decisions/004-platform-target-db.md)(DB 분리), [016](decisions/016-db-migration-access.md)(Flyway)

## 1. 공통 규칙

- 대상 DB는 시나리오마다 스키마 하나(`ticketing`, `subscription`, `delivery`)를 쓰고, 서비스는 자기 스키마 권한만 가진 계정으로 붙는다(결정 004).
- 모든 행에 `run_id`(uuid)를 둔다. `reset`은 `run_id`로 지우고, `prepare`는 새 데이터를 만들기 전에 남은 행을 한 번 더 지운다(§4.7).
- Redis 키와 Kafka 메시지에도 `runId`를 넣는다. Redis 키는 `<시나리오>:{runId}:...` 형식이라 `reset`이 접두어로 지운다.
- 시각은 `timestamptz`, 이름은 `snake_case`. 테이블과 인덱스는 각 서비스의 Flyway 마이그레이션으로 만든다(결정 016). 대상 DB의 스키마와 계정은 `target-db`가 처음 뜰 때 초기화 스크립트(`infra/target-db/init/`)가 만든다.
- 검증에 쓰는 값이 부하 쪽 집계(load-runner)에만 있으면 "출처: 부하 집계"로 적는다. 대상 서비스는 그 값을 갖지 않는다.

## 2. 5.1 좌석 지정 티켓 예매 (담당 A)

스키마 `ticketing`. 사람 테이블은 두지 않는다. 가상 사용자 ID(예: `u-31`)를 그대로 쓴다.
외래 키를 두지 않는다. 외래 키는 삽입마다 부모 행에 락을 걸어 락 전략 비교에 섞인다. 아래 그림의 선은 값으로 이어지는 관계다.

지금 구현한 전략은 "대기열 없음", "락 없음", "DB 비관적 락"이다. 나머지 전략이 쓰는 컬럼, Redis 키, 검증식, 지표는 설계이며 해당 절에 "미구현"으로 적는다.

```mermaid
erDiagram
    seat ||--o{ seat_hold : "점유 기록"
    seat_hold ||--o| payment : "결제"
    seat {
        uuid run_id PK
        text seat_id PK
        text status
        int version
        uuid current_hold_id
    }
    seat_hold {
        uuid hold_id PK
        uuid run_id
        text seat_id
        text user_id
        text status
        timestamptz expires_at
    }
    payment {
        uuid payment_id PK
        uuid run_id
        uuid hold_id
        text user_id
    }
```

### 2.1 `seat`

`prepare`가 `payment`, `seat_hold`, `seat`를 `TRUNCATE`로 비운 뒤 좌석 수만큼 만든다. 실험은 한 번에 하나라 남은 행은 모두 이전 실험 것이다. 한 열에 25석.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `run_id` | uuid | PK 1 |
| `seat_id` | text | PK 2. `열-번호` (예 `A-12`) |
| `row_label` | text | 열 (`A`, `B`, ...) |
| `seat_number` | int | 열 안의 번호 |
| `status` | text | `AVAILABLE`, `HELD`, `SOLD` |
| `version` | int | 낙관적 락 버전. 0에서 시작하고, 전략과 상관없이 점유 · 결제 · 만료가 좌석을 갱신할 때마다 1 올린다. 이 값으로 충돌을 감지하는 전략은 미구현 |
| `current_hold_id` | uuid null | 지금 점유 중이거나 판매된 점유. 만료로 풀리면 비운다 |
| `fencing_token` | bigint null | Redis 분산 락에서 마지막으로 반영된 토큰. 더 작은 토큰의 갱신은 거절한다. 미구현이라 항상 비어 있다 |
| `updated_at` | timestamptz | |

### 2.2 `seat_hold`

점유 성공 한 번에 한 행. 상태가 바뀌어도 행을 지우지 않아 이력이 남는다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `hold_id` | uuid | PK |
| `run_id` | uuid | |
| `seat_id` | text | |
| `user_id` | text | |
| `status` | text | `HELD`, `PAID`, `EXPIRED` |
| `held_at` | timestamptz | 점유 성공 시각 |
| `expires_at` | timestamptz | `held_at` + 점유 유지 시간 |
| `paid_at` | timestamptz null | |
| `expired_at` | timestamptz null | 만료 작업이 푼 시각 |
| `admission_ticket_id` | text null | Redis 대기열 전략에서 쓴 입장 표. 미구현이라 항상 비어 있다 |
| `admission_token_expires_at` | timestamptz null | 점유할 때 확인한 입장 토큰의 만료 시각. 미구현이라 항상 비어 있다 |

인덱스: `(run_id, seat_id)`, `(run_id, status, expires_at)` (만료 작업용).

"락 없음"에서는 같은 좌석에 `HELD`나 `PAID` 행이 둘 이상 생길 수 있다. 이것을 막지 않는 것이 기준선이다. 그래서 `(run_id, seat_id, status)`에 유일 제약을 두지 않는다.

### 2.3 `payment`

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `payment_id` | uuid | PK |
| `run_id` | uuid | |
| `hold_id` | uuid | 유일 |
| `user_id` | text | |
| `paid_at` | timestamptz | |

결제를 `seat_hold.paid_at`에만 두지 않고 테이블을 나눈 것은 검증식 "확정된 좌석 수 = 결제 완료 수"가 서로 다른 두 기록을 비교하게 하기 위해서다.

### 2.4 Redis (Redis 대기열, Redis 분산 락)

미구현. `ticketing-service`는 아직 Redis를 쓰지 않는다. 아래는 설계다.

| 키 | 형식 | 내용 |
| --- | --- | --- |
| `ticketing:{runId}:queue` | sorted set | 대기 중인 입장 표. 점수 = 진입 순번 |
| `ticketing:{runId}:seq` | 문자열 (INCR) | 진입 순번 발급 |
| `ticketing:{runId}:ticket:{ticketId}` | hash | `userId`, `enteredSeq`, `enteredAt`, `admittedAt`, `admittedSecond`, `tokenExpiresAt`, `abandonedAt` |
| `ticketing:{runId}:admitted:{epochSecond}` | 문자열 (INCR) | 그 초에 입장시킨 인원 |
| `ticketing:{runId}:lock:{seatId}` | 문자열 | 분산 락. 값은 펜싱 토큰 |
| `ticketing:{runId}:fence` | 문자열 (INCR) | 펜싱 토큰 발급 |

- 대기열 기록은 DB에 쓰지 않는다. 대기열 경로에 DB 쓰기가 끼면 진입 축 비교에 DB 부하가 섞인다. 검증은 Redis의 입장 표를 읽는다.
- 키에는 실험 지속 시간보다 넉넉한 만료 시간(1시간)을 걸어, `reset`이 실패해도 남지 않게 한다.

### 2.5 정합성 검증식과 쓰는 값

| 검증식 (§5.1) | 적용 | 쓰는 값 |
| --- | --- | --- |
| `noDoubleSale` 같은 좌석이 두 명 이상에게 확정된 건수 = 0 | 전체 | `seat_hold`: `status = 'PAID'`를 `seat_id`로 묶어 2건 이상인 좌석 수 |
| `confirmedEqualsPaid` 확정된 좌석 수 = 결제 완료 수 | 전체 | `seat`: `status = 'SOLD'` 수 / `payment` 행 수 |
| `noStaleHold` 만료됐는데 점유로 남은 좌석 = 0 | 전체 | `seat_hold`: `status = 'HELD'`이고 `expires_at` < 검증 시각 - 1초(만료 작업 주기). VERIFYING 유예 시간이 지난 뒤, 기준 시각을 정하고 만료 작업이 한 번 더 끝나기를 기다렸다가(최대 5초) 센다 |
| `holdResponsesRecorded` 점유 성공 응답 수 = 기록된 점유 수 | 전체 | 대상 서비스가 201로 답하기로 한 횟수(메모리에서 센다. 계약의 `verify`는 부하 집계를 넘기지 않는다) / `seat_hold` 행 수. 응답이 부하 생성기에 닿지 못한 경우(타임아웃, 끊긴 연결)는 잡지 못한다 |
| `noHoldWithoutToken` (미구현) 입장 토큰 없이 또는 만료된 토큰으로 처리된 점유 = 0 | Redis 대기열 | `seat_hold`: `admission_ticket_id`가 없거나 `held_at` > `admission_token_expires_at`. Redis 입장 표에 그 표가 있는지도 본다 |
| `admissionOrder` (미구현) 입장 순서가 진입 순서와 어긋난 건수 = 0 | Redis 대기열 | Redis 입장 표: `admittedSecond` 순으로 정렬했을 때 앞 초에 입장한 표의 `enteredSeq`가 뒤 초의 것보다 큰 경우. 같은 초 안은 따지지 않는다 |
| `admissionRate` (미구현) 초당 입장 인원 ≤ 허용 인원 | Redis 대기열 | `ticketing:{runId}:admitted:{epochSecond}`의 최댓값 |
| `tokenBucketRate` (미구현) 초당 통과 요청 수 ≤ 충전량 + 버킷 크기 | 토큰 버킷 | 출처: 부하 집계의 초당 429가 아닌 점유 요청 수. 계약의 `verify`는 부하 집계를 넘기지 않아 대상 서비스가 계산할 수 없다. 어디서 계산할지는 구현할 때 정한다 |

구현한 검증식이 DB에서 읽는 값은 모두 한 트랜잭션(REPEATABLE READ, 읽기 전용)에서 읽어 같은 순간을 본다. 그 전에 새 요청을 막고 처리 중인 요청이 끝나기를 기다린다.

### 2.6 시나리오 지표와 쓰는 값

| 지표 | 출처 | 상태 |
| --- | --- | --- |
| 점유 만료로 풀린 좌석 수(`ticketing_hold_expired_total`), 중복 판매 수(`ticketing_double_sold`), 락 대기 시간(`ticketing_lock_wait_seconds`, 비관적 락에서 락을 얻은 요청만) | 대상 서비스가 `/actuator/prometheus`로 내보냄 (`run_id` 레이블) | 구현. `experiment-service`가 부하 중 5초마다, 그리고 요약 전에 한 번 Prometheus에서 읽어 1초 지표와 요약에 넣는다. 시계열이 없으면 비우고, 조회에 실패하면 마지막으로 읽은 값을 쓴다(1초 지표는 30초까지) |
| 대기열 길이(`ticketing_queue_length`), 입장 인원(`ticketing_admitted_total`), 재시도 횟수(`ticketing_optimistic_retry_total`) | 위와 같음 | 미구현 |
| 좌석 점유 성공률, 결제 지연 | 부하 집계 | 구현 |
| 대기 시간, 순번 확인 요청 수, 포기율 | 부하 집계 | 미구현 |

## 3. 5.2 공모주 청약 (담당 B)

스키마 `subscription`. 사람 테이블은 두지 않는다. 가상 사용자 ID(예: `user-<runId>-42`)를 그대로 쓴다.
대량 쓰기·배치 INSERT 시 부모 행 락 경합을 피하기 위해 외래 키를 두지 않는다.

DB 접근은 **JPA(`Persistable`) + `JdbcTemplate`/`JdbcClient` 병행**으로 한다(결정 016). 회차 생성과 단건(`direct-db`) 접수는 JPA를 쓰고, `ON CONFLICT DO NOTHING` 배치 INSERT·배정 저장·정합성 검증·`reset` 정리는 SQL이 그대로 드러나는 `JdbcTemplate`/`JdbcClient`를 쓴다. 마이그레이션은 `subscription-service` 모듈의 Flyway SQL 파일(`V1__init.sql`)로 둔다.

```mermaid
erDiagram
    subscription_round ||--o{ subscription_order : "청약 접수"
    subscription_order ||--o| subscription_allocation : "배정 · 환불"
    subscription_round {
        uuid run_id PK
        bigint total_shares
        bigint max_shares_per_user
        bigint share_price
        timestamptz deadline_at
        text intake_strategy
        text allocation_strategy
    }
    subscription_order {
        uuid subscription_id PK
        uuid run_id
        text user_id
        bigint quantity
        bigint deposit_amount
        timestamptz received_at
        timestamptz persisted_at
    }
    subscription_allocation {
        uuid subscription_id PK
        uuid run_id
        text user_id
        bigint requested_quantity
        bigint allocated_shares
        bigint deposit_amount
        bigint refund_amount
        timestamptz allocated_at
    }
```

### 3.1 `subscription_round`

`prepare`가 실험 시작 시 1행 만든다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `run_id` | uuid | PK |
| `total_shares` | bigint | 공모 수량 |
| `max_shares_per_user` | bigint | 1인 청약 한도 |
| `share_price` | bigint | 공모가 (증거금률 100%) |
| `deadline_at` | timestamptz | 청약 마감 시각 |
| `intake_strategy` | text | `direct-db`, `kafka`, `in-memory-batch`, `redis-stream` |
| `allocation_strategy` | text | `single-batch`, `partitioned-batch` |
| `created_at` | timestamptz | |

### 3.2 `subscription_order`

청약 접수 1건당 1행. `(run_id, user_id)`에 유일 제약을 두어 1인 1회 청약을 보장한다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `subscription_id` | uuid | PK |
| `run_id` | uuid | |
| `user_id` | text | `(run_id, user_id)` 유일 |
| `quantity` | bigint | 신청 수량 |
| `deposit_amount` | bigint | 예치 증거금 (`quantity * share_price`) |
| `received_at` | timestamptz | 서버가 요청을 수신한 시각 (마감 판정 · 확정 지연 기준) |
| `persisted_at` | timestamptz | DB에 저장 완료된 시각 |

인덱스: `(run_id, received_at)`.

### 3.3 `subscription_allocation`

`postprocess` 배정 배치 완료 후 청약자당 1행 저장한다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `subscription_id` | uuid | PK |
| `run_id` | uuid | |
| `user_id` | text | |
| `requested_quantity` | bigint | 신청 수량 |
| `allocated_shares` | bigint | 배정 수량 |
| `deposit_amount` | bigint | 예치 증거금 |
| `refund_amount` | bigint | 환불액 (`deposit_amount - allocated_shares * share_price`) |
| `allocated_at` | timestamptz | |

인덱스: `(run_id)`.

### 3.4 비동기 버퍼 저장소 (Kafka · 메모리 · Redis Streams)

| 대상 | 이름 / 형식 | 내용 |
| --- | --- | --- |
| Kafka 토픽 | `subscription-orders` (파티션 3, 복제 1) | `userId`를 키로 `SubscriptionOrder` JSON 발행. 컨슈머 그룹 `subscription-intake`가 배치로 읽어 `ON CONFLICT DO NOTHING` 저장 |
| Redis Streams | `subscription:orders:{runId}` | 컨슈머 그룹 `subscription-intake`가 `XREADGROUP`으로 배치 읽기 후 `XACK`. `reset` 시 스트림 키 삭제 |
| 인메모리 큐 | `LinkedBlockingQueue<SubscriptionOrder>` | 가상 스레드 플러셔가 배치 크기·주기마다 꺼내 `saveBatch` 호출 |

### 3.5 정합성 검증식과 쓰는 값

| 검증식 (§5.2) | 적용 | 쓰는 값 |
| --- | --- | --- |
| `noLostSubscriptions` 접수 성공 응답 수 = DB 저장 수 | 전체 | 서비스 성공 응답 카운터(`acceptedCount`) / `subscription_order` 행 수 |
| `noDuplicateSubscriptions` 중복 저장 0건 | 전체 | `subscription_order`: `user_id`별 `COUNT(*) > 1` 초과 건수 합 |
| `noAfterDeadlineAccepted` 마감 후 수신 접수 0건 | 전체 | `subscription_order`: `received_at > deadline_at` 행 수 |
| `allocationSumMatches` 배정 합계 = `min(공모 수량, 청약 합계)` | 전체 | `min(total_shares, SUM(quantity))` / `SUM(subscription_allocation.allocated_shares)` |
| `allocatedNotExceedRequested` 사람마다 배정 수량 ≤ 청약 수량 | 전체 | `subscription_allocation`: `allocated_shares > requested_quantity` 행 수 |
| `refundAndAllocatedEqualsDeposit` 사람마다 환불액 + 배정 금액 = 예치한 증거금 | 전체 | `subscription_allocation`: `(refund_amount + allocated_shares * share_price) <> deposit_amount` 행 수 |
| `noUnallocatedSubscriptions` 배정 또는 환불 미계산 청약 = 0 | 전체 | `subscription_order` LEFT JOIN `subscription_allocation`: `a.subscription_id IS NULL OR a.allocated_shares < 0 OR a.refund_amount < 0` 행 수 |

### 3.6 시나리오 지표와 쓰는 값

| 지표 | 출처 |
| --- | --- |
| 접수 확정 지연(`subscription_confirmation_seconds`), 저장 대기 건수(`subscription_pending_count`), 마감 후 거절 건수(`subscription_after_deadline_rejected_total`), 배정 진행률·소요시간·처리건수(`subscription_allocation_*`) | 대상 서비스 `/actuator/prometheus` (`run_id` 레이블) |
| 최고 접수 TPS, 접수 지연 p99 | 부하 집계 |

## 4. 5.3 점심 피크 배달 주문 (담당 C)

스키마 `delivery`. 사람 테이블은 두지 않는다. 가상 사용자 ID(예: `u-31`)를 그대로 쓴다.
테이블 이름은 `orders`로 쓴다. `order`는 SQL 예약어다(결정 004 변경 기록과 같은 이유).

DB 접근은 `JdbcClient`로 한다(결정 016). 결제 결과에 따라 주문 상태를 바꾸는 조건부 갱신과, 검증에 쓰는 집계 SQL이 결과를 좌우하므로 실행되는 SQL이 코드에 그대로 보여야 한다. 마이그레이션은 `delivery-service` 모듈의 Flyway SQL 파일로 둔다.

```mermaid
erDiagram
    store ||--o{ orders : "주문"
    orders ||--o{ mock_payment : "승인 (external-mock, 메모리)"
    store {
        uuid run_id PK
        text store_id PK
        text name
        boolean is_open
    }
    orders {
        uuid order_id PK
        uuid run_id
        text user_id
        text store_id
        text status
        text fail_reason
        int payment_attempts
    }
    mock_payment {
        uuid payment_id PK
        uuid run_id
        uuid order_id
        text idempotency_key
        text status
    }
```

### 4.1 `store`

`prepare`가 가게 수만큼 만든다. 가게 조회 API(`GET /delivery/stores/{storeId}`)가 PK로 한 행을 읽는다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `run_id` | uuid | PK 1 |
| `store_id` | text | PK 2. `s-001` 형식 |
| `name` | text | |
| `category` | text | 화면 · 응답용. 검증에 쓰지 않는다 |
| `is_open` | boolean | 1차는 모두 `true` |
| `min_order_amount` | int | 원 |
| `delivery_fee` | int | 원 |
| `updated_at` | timestamptz | |

- 가게 수 기본값은 100(초안)이다. 가상 사용자는 주문과 가게 조회 모두 가게를 고르게 고른다. 5.3은 가게 경합을 보는 시나리오가 아니다.
- 가게 조회는 일부러 DB를 읽는다. 주문과 같은 커넥션 풀을 써야 결제 장애가 가게 조회로 번지는지 볼 수 있다([§5.3 빈칸 점검](features-5.3-gaps.md) #8).

### 4.2 `orders`

주문 요청 한 번에 한 행. 상태가 바뀌어도 행을 지우지 않는다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `order_id` | uuid | PK. 결제 API에 보내는 멱등키로도 쓴다 |
| `run_id` | uuid | |
| `user_id` | text | |
| `store_id` | text | |
| `amount` | int | 원 |
| `status` | text | `PENDING`, `PAYMENT_UNKNOWN`, `COMPLETED`, `FAILED` (아래 표) |
| `fail_reason` | text null | `PAYMENT_ERROR`, `PAYMENT_TIMEOUT`, `CONNECTION_FAILED`, `CIRCUIT_OPEN`, `BULKHEAD_FULL`, `LATE_APPROVAL_CANCELLED` |
| `payment_attempts` | int | 결제 API를 부른 횟수. 서킷이 열려 부르지 않았으면 0 |
| `payment_id` | uuid null | 승인됐을 때 모의 결제 API가 돌려준 ID |
| `created_at` | timestamptz | 주문 요청을 받은 시각 |
| `payment_finished_at` | timestamptz null | 마지막 결제 호출이 끝난(응답 · 타임아웃 · 연결 실패) 시각 |
| `completed_at` | timestamptz null | |
| `failed_at` | timestamptz null | |
| `reconcile_attempts` | int | 확인 작업이 결제 API에 다시 물어본 횟수 |
| `reconciled_at` | timestamptz null | 확인 작업이 상태를 확정한 시각 |

인덱스: `(run_id, status)` (검증 · 상태별 건수), `(run_id, status, payment_finished_at)` (확인 작업).

**주문 상태**

| 상태 | 화면 표기 | 뜻 | 다음 상태 |
| --- | --- | --- | --- |
| `PENDING` | 처리 중 | 주문을 저장하고 결제를 부르는 중 | `COMPLETED`, `FAILED`, `PAYMENT_UNKNOWN` |
| `PAYMENT_UNKNOWN` | 결제 확인 중 | 마지막 결제 호출이 타임아웃이나 응답 도중 연결 끊김으로 끝나 승인 여부를 모름 | `FAILED` (확인 작업만 바꾼다) |
| `COMPLETED` | 완료 | 결제 승인됨 | - |
| `FAILED` | 실패 | 승인되지 않았거나, 늦게 도착한 승인을 취소함 | - |

- 결제 API가 503(`PAYMENT_UNAVAILABLE`)이나 연결 거절로 답하면 승인되지 않은 것이 확실하므로 바로 `FAILED`다. 승인 여부를 모를 때만 `PAYMENT_UNKNOWN`으로 둔다.
- 재시도 전략은 같은 `order_id`를 멱등키로 다시 부른다. 재시도 중 하나가 승인되면 `COMPLETED`다. 마지막 시도 결과를 모를 때만 `PAYMENT_UNKNOWN`이 된다.
- 주문 요청의 응답은 `PAYMENT_UNKNOWN`이어도 실패(504 `PAYMENT_TIMEOUT`)다. 응답 분류는 §5.3을 따른다.
- 서킷이 열려 바로 돌려준 주문, 벌크헤드가 받지 않은 주문도 행을 남긴다(`FAILED`, `payment_attempts = 0`). "완료 = 승인"과 상태별 건수에 같이 잡히게 하기 위해서다.

**확인 작업 (늦게 도착한 승인 처리)**

`delivery-service` 안에서 1초마다 돈다.

1. `status = 'PAYMENT_UNKNOWN'`인 주문을 읽는다.
2. 모의 결제 API의 `POST /payments/{orderId}/void`를 부른다. 결제 API 호출 경로(Toxiproxy)를 그대로 지난다.
   - 승인 기록이 있으면 취소(`CANCELLED`)하고 "승인됐었음"을 돌려준다 → 주문은 `FAILED`, `fail_reason = 'LATE_APPROVAL_CANCELLED'`.
   - 승인 기록이 없으면 그 멱등키를 무효(`VOIDED`)로 기록하고 "승인 없음"을 돌려준다 → 주문은 `FAILED`, `fail_reason = 'PAYMENT_TIMEOUT'`. 무효로 기록한 뒤에 같은 멱등키로 늦게 도착한 승인 요청은 409 `PAYMENT_VOIDED`로 거절된다.
3. 갱신은 `UPDATE ... WHERE order_id = ? AND status = 'PAYMENT_UNKNOWN'` 조건부로 한다.
4. 호출이 실패하면(장애가 아직 걸려 있음) `reconcile_attempts`만 올리고 다음 주기에 다시 한다.

- "승인 없으면 그냥 실패"로 끝내지 않고 무효 기록을 남기는 이유: 지연 장애에서는 확인한 뒤에 원래 승인 요청이 도착할 수 있다. 무효 기록이 없으면 그 승인이 실패 주문에 남아 검증 `noApprovalOnFailedOrder`가 실패한다.
- 장애가 걸린 동안은 확인 호출도 실패한다. VERIFYING에 들어갈 때 장애를 모두 해제하고 유예 시간(기본 30초) 안에 확인 작업이 끝나기를 기다린다.
- 확인 작업의 결제 API 호출은 재시도 증폭 배수에 넣지 않는다. 모의 결제 API가 승인 요청과 무효 요청을 따로 센다.

### 4.3 모의 결제 승인 기록 (`external-mock`)

`external-mock`이 갖는 기록이다. DB가 아니라 `external-mock` 메모리에 `runId`별로 둔다.

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `payment_id` | uuid | 승인 한 번에 하나 |
| `run_id` | uuid | |
| `order_id` | uuid | 요청 본문의 주문 ID. 주문 ID별 승인 횟수는 이것으로 묶는다 |
| `idempotency_key` | text | `Idempotency-Key` 헤더. `run_id` 안에서 유일 |
| `amount` | int | |
| `status` | text | `APPROVED`, `CANCELLED`, `VOIDED` |
| `approved_at` | timestamptz null | `VOIDED`는 승인된 적이 없으므로 null |
| `cancelled_at` | timestamptz null | 확인 작업이 취소한 시각 |

- 같은 멱등키의 재요청에는 새 승인을 만들지 않고 처음 결과를 돌려준다. 같은 키가 동시에 두 번 와도 하나만 승인되게 키 단위로 원자적으로 넣는다(`putIfAbsent`).
- 멱등키와 주문 ID를 따로 받는 이유: 주문 서비스가 재시도마다 다른 키를 보내는 실수를 하면 같은 주문에 승인이 둘 생긴다. 이것을 주문 ID로 묶어 잡는 것이 검증 `noDuplicateApproval`이다.
- 실패율 장애로 503을 돌려준 요청은 기록을 남기지 않는다.
- DB에 쓰지 않는 이유: 모의 결제 API가 대상 DB에 쓰면 주문 서비스와 같은 DB 인스턴스에 쓰기가 두 배로 늘어, 측정하려는 주문 서비스의 DB 지표에 섞인다. 5.1이 대기열 기록을 DB에 쓰지 않은 것과 같은 이유다. 실험 하나의 기록은 주문 수만큼(수천 ~ 수만 건)이라 메모리로 충분하다.
- `external-mock`이 실험 도중 다시 시작되면 기록이 사라진다. 이때 `verify`는 "결제 기록 없음"으로 검증 단계 오류를 돌려주고 실험은 FAILED가 된다.

**`external-mock` API (5.3 내부, 시나리오 계약 아님)**

| 요청 | 경로 | 응답 |
| --- | --- | --- |
| 승인 | `POST /payments` (`Idempotency-Key` 헤더, 본문 `orderId`, `amount`) | 201 승인 / 200 같은 키의 기존 결과 / 503 `PAYMENT_UNAVAILABLE` / 409 `PAYMENT_VOIDED` |
| 취소 또는 무효 | `POST /payments/{idempotencyKey}/void` | 200 `{ "wasApproved": true \| false }` |
| 검증용 목록 | `GET /internal/runs/{runId}/payments` | 기록 전체 |
| 정리 | `DELETE /internal/runs/{runId}` | 204 (`reset`, `prepare`가 부른다) |
| 실패율 설정 | `PUT` / `DELETE /internal/fault` (본문 `runId`, `errorRatePercent`) | 204. `delivery-service`가 계약의 `/internal/scenario/runs/{runId}/faults`를 받으면 이것을 부른다 ([장애 조건 형식](fault-condition-contract.md) §3) |

`/internal/**`은 Toxiproxy를 지나지 않고 `external-mock`을 바로 부른다. 검증과 정리가 장애에 막히면 안 된다.

### 4.4 초기화

- `prepare`: `delivery` 스키마의 모든 행(지금 실험 것이 아닌 것)을 지우고, `external-mock`의 남은 기록을 지운 뒤 가게를 만든다. 실험은 한 번에 하나라 다른 `run_id`의 행은 모두 남은 것이다(§4.7).
- `reset`: `run_id`로 `orders`, `store`를 지우고 `external-mock`의 `DELETE /internal/runs/{runId}`를 부른다.
- 확인 작업은 `prepare`가 받은 `run_id`의 주문만 본다.

### 4.5 정합성 검증식과 쓰는 값

모두 VERIFYING 유예 시간이 지난 뒤 센다. 불일치가 있으면 주문 ID 목록을 결과에 남긴다(§5.3).

| 검증식 (§5.3) | 적용 | 쓰는 값 |
| --- | --- | --- |
| `noDuplicateApproval` 같은 주문에 결제 승인이 두 번 이상 된 건수 = 0 | 전체 | 모의 결제 기록: `approved_at`이 있는 기록을 `order_id`로 묶어 2건 이상인 주문 수 (뒤에 취소됐어도 센다) |
| `noPendingOrder` 처리 중으로 남은 주문 = 0 | 전체 | `orders`: `status IN ('PENDING', 'PAYMENT_UNKNOWN')` 수 |
| `completedEqualsApproved` 완료된 주문 수 = 결제 승인된 주문 수 | 전체 | `orders`: `status = 'COMPLETED'` 수 / 모의 결제 기록: `status = 'APPROVED'`인 서로 다른 `order_id` 수 |
| `noApprovalOnFailedOrder` 실패로 끝난 주문인데 결제 승인이 남아 있는 건수 = 0 | 전체 | `orders`: `status = 'FAILED'`인 `order_id` ∩ 모의 결제 기록: `status = 'APPROVED'`인 `order_id` |
| `orderResponsesRecorded` 주문 성공 응답 수 = 완료된 주문 수 (제안, 명세에 없음) | 전체 | 출처: 부하 집계의 주문 성공 수 / `orders`: `status = 'COMPLETED'` 수 |

- 두 출처(`orders`와 모의 결제 기록)를 잇는 검증은 `delivery-service`의 `verify`가 `GET /internal/runs/{runId}/payments`로 기록을 받아 메모리에서 맞춘다.
- `orderResponsesRecorded`는 5.1의 `holdResponsesRecorded`와 같은 꼴이다. 응답은 성공인데 주문이 남지 않은 경우를 잡는다. 명세 §5.3에 넣을지는 팀 검토에서 정한다.

### 4.6 시나리오 지표와 쓰는 값

| 지표 | 출처 |
| --- | --- |
| 서킷 상태, 바로 실패한 주문 수, 주문 상태별 건수, 처리 중 요청 수, DB 커넥션 사용량, 결제 호출 커넥션 사용량 | `delivery-service`가 `/actuator/prometheus`로 내보냄 (`run_id` 레이블). 서킷 상태는 Resilience4j 지표를 그대로 쓴다 |
| 결제 API가 받은 승인 요청 수, 실패 응답 수, 무효 요청 수 | `external-mock`이 `/actuator/prometheus`로 내보냄 (`run_id` 레이블) |
| 주문 요청 수, 주문 에러율, 가게 조회 에러율 / 지연 p99 | 부하 집계. 가게 조회는 보조 요청으로 표시해 공통 지표에서 뺀다 |
| 재시도 증폭 배수 | `experiment-service`가 계산: `external-mock`의 승인 요청 수 ÷ 부하 집계의 주문 요청 수 |
| 회복 시간 | `experiment-service`가 계산: 부하 집계의 주문 에러율 시계열과 1초 지표 `faultActive`가 참에서 거짓으로 바뀐 초 |

- 가상 스레드를 쓰므로 "요청 처리 스레드 수"는 플랫폼 스레드 풀이 없어 의미가 약하다. 대신 처리 중 요청 수(`http.server.requests.active`)를 본다([§5.3 빈칸 점검](features-5.3-gaps.md) #10).
- Prometheus를 거치는 지표의 1초 해상도는 실험 중 수집 주기에 달려 있다(결정 007 남은 것, A가 기준 측정에서 정함).

## 5. 플랫폼 DB (`experiment-service`)

실행 이력, 1초 지표, manifest 보관, 허용 목록, 프리셋, 패스키가 들어간다. 지금은 실행 이력(실험과 상태 전이)만 있다.
마이그레이션은 `platform/experiment-service/src/main/resources/db/migration/`, 접근은 `JdbcClient`다(결정 016). 단순 저장 · 조회라 JPA 매핑을 두지 않았다.
접속 설정은 `infra/config-repo/experiment-service.yml`에 있다.

### 5.1 `experiment_run`

실험 하나. 상태가 바뀔 때마다 덮어쓴다. 서비스가 뜰 때 모두 읽어 메모리에 올리고, 읽기 API는 메모리에서 답한다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `run_id` | uuid | PK |
| `batch_id` | uuid | 반복 묶음 |
| `scenario_id` | varchar(64) | manifest id |
| `state` | varchar(16) | `RunState` |
| `created_at` | timestamptz | 실행 요청 시각. 목록 정렬 기준 |
| `updated_at` | timestamptz | 마지막 저장 시각 |
| `detail` | jsonb | 계약의 `RunDetail` 전체(설정, 장애, 요약, 검증 결과, 종료 사유) |

인덱스: `(created_at desc)`.

- 상세를 컬럼으로 나누지 않고 `RunDetail` 그대로 둔다. 계약 스키마가 바뀌어도 테이블을 고치지 않는다. 검색 · 비교에 필요한 값이 생기면 그때 컬럼으로 뺀다.
- 서비스가 다시 뜰 때 끝나지 않은 실험(QUEUED, PREPARING, RUNNING, VERIFYING)은 이어갈 수 없으므로 FAILED(`LOAD_ERROR`, "다시 시작")로 끝낸다. 이미 시작했던 실험은 부하 중지, `DELETE faults`, `reset`으로 정리한다. 대상 서비스를 제한 시간 안에 찾지 못하면 `DELETE faults`와 `reset`은 건너뛴다.
- 저장에 실패해도 실험은 계속한다. 종료 상태는 3번까지, 그 밖의 전이는 한 번만 시도하므로 전이 행이 빠질 수 있다.

### 5.2 `run_state_transition`

상태 전이 하나. 지우지 않는다(실험을 지우면 같이 지운다).

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `id` | bigint | PK, identity. 같은 실험 안의 순서 |
| `run_id` | uuid | FK `experiment_run`, `on delete cascade` |
| `from_state` | varchar(16) null | 처음 등록(QUEUED)이면 비움 |
| `to_state` | varchar(16) | |
| `occurred_at` | timestamptz | |
| `reason_code` | varchar(32) null | 종료 상태로 옮길 때 `EndReason.code` |
| `reason_message` | text null | 종료 사유 설명 |

인덱스: `(run_id, id)`.

### 5.3 아직 없는 것

- 1초 지표: 메모리에만 있어 서비스가 다시 뜨면 `GET /api/runs/{runId}/metrics`가 빈다. 녹화 재생(§4.8)과 비교 화면 전에 테이블을 더한다.
- manifest 보관, 허용 목록, 프리셋, 패스키: 해당 기능을 만들 때 더한다.
