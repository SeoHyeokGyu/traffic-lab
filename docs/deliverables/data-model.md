# 데이터 모델

> 상태: 초안 (팀 검토 후 확정)
> 시나리오마다 담당자가 자기 절을 쓴다. 정합성 검증식(기능 명세 §5)이 쓰는 값이 모두 어디에 있는지 보이게 한다.
> 근거: [결정 기록 004](decisions/004-platform-target-db.md)(DB 분리), [016](decisions/016-db-migration-access.md)(Flyway)

## 1. 공통 규칙

- 대상 DB는 시나리오마다 스키마 하나(`ticketing`, `subscription`, `delivery`)를 쓰고, 서비스는 자기 스키마 권한만 가진 계정으로 붙는다(결정 004).
- 모든 행에 `run_id`(uuid)를 둔다. `reset`은 `run_id`로 지우고, `prepare`는 새 데이터를 만들기 전에 남은 행을 한 번 더 지운다(§4.7).
- Redis 키와 Kafka 메시지에도 `runId`를 넣는다. Redis 키는 `<시나리오>:{runId}:...` 형식이라 `reset`이 접두어로 지운다.
- 시각은 `timestamptz`, 이름은 `snake_case`. 스키마는 각 서비스의 Flyway 마이그레이션으로 만든다(결정 016).
- 검증에 쓰는 값이 부하 쪽 집계(load-runner)에만 있으면 "출처: 부하 집계"로 적는다. 대상 서비스는 그 값을 갖지 않는다.

## 2. 5.1 좌석 지정 티켓 예매 (담당 A)

스키마 `ticketing`. 사람 테이블은 두지 않는다. 가상 사용자 ID(예: `u-31`)를 그대로 쓴다.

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

`prepare`가 좌석 수만큼 만든다. 한 열에 25석.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `run_id` | uuid | PK 1 |
| `seat_id` | text | PK 2. `열-번호` (예 `A-12`) |
| `row_label` | text | 열 (`A`, `B`, ...). 앞자리 몰림 분포가 쓴다 |
| `seat_number` | int | 열 안의 번호 |
| `status` | text | `AVAILABLE`, `HELD`, `SOLD` |
| `version` | int | 낙관적 락 버전 |
| `current_hold_id` | uuid null | 지금 점유 중이거나 판매된 점유 |
| `fencing_token` | bigint null | Redis 분산 락에서 마지막으로 반영된 토큰. 더 작은 토큰의 갱신은 거절한다 |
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
| `admission_ticket_id` | text null | Redis 대기열 전략에서 쓴 입장 표 |
| `admission_token_expires_at` | timestamptz null | 점유할 때 확인한 입장 토큰의 만료 시각 |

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
| `noStaleHold` 만료됐는데 점유로 남은 좌석 = 0 | 전체 | `seat_hold`: `status = 'HELD'`이고 `expires_at` < 검증 시각 - 1초(만료 작업 주기). VERIFYING 유예 시간이 지난 뒤 센다 |
| `holdResponsesRecorded` 점유 성공 응답 수 = 기록된 점유 수 | 전체 | 출처: 부하 집계의 점유 성공 수 / `seat_hold` 행 수 |
| `noHoldWithoutToken` 입장 토큰 없이 또는 만료된 토큰으로 처리된 점유 = 0 | Redis 대기열 | `seat_hold`: `admission_ticket_id`가 없거나 `held_at` > `admission_token_expires_at`. Redis 입장 표에 그 표가 있는지도 본다 |
| `admissionOrder` 입장 순서가 진입 순서와 어긋난 건수 = 0 | Redis 대기열 | Redis 입장 표: `admittedSecond` 순으로 정렬했을 때 앞 초에 입장한 표의 `enteredSeq`가 뒤 초의 것보다 큰 경우. 같은 초 안은 따지지 않는다 |
| `admissionRate` 초당 입장 인원 ≤ 허용 인원 | Redis 대기열 | `ticketing:{runId}:admitted:{epochSecond}`의 최댓값 |
| `tokenBucketRate` 초당 통과 요청 수 ≤ 충전량 + 버킷 크기 | 토큰 버킷 | 출처: 부하 집계의 초당 429가 아닌 점유 요청 수 |

### 2.6 시나리오 지표와 쓰는 값

| 지표 | 출처 |
| --- | --- |
| 대기열 길이, 입장 인원, 점유 만료로 풀린 좌석 수, 중복 판매 수, 락 대기 시간, 재시도 횟수 | 대상 서비스가 `/actuator/prometheus`로 내보냄 (`run_id` 레이블) |
| 대기 시간, 순번 확인 요청 수, 포기율, 좌석 점유 성공률, 결제 지연 | 부하 집계 |

## 3. 5.2 공모주 청약 (담당 B)

작성 전.

## 4. 5.3 점심 피크 배달 주문 (담당 C)

작성 전.

## 5. 플랫폼 DB (`experiment-service`)

`experiment-service` 구현을 시작할 때 쓴다. 실행 이력, 1초 지표, manifest 보관, 허용 목록, 프리셋, 패스키가 들어간다.
