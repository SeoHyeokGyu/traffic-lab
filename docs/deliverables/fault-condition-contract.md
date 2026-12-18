# 장애 조건 설정 형식 (계약 변경안)

> 상태: 확정. C가 쓰고 PR #25로 머지, A가 3주차에 검토해 확정했다(계약 0.2, `DELETE faults` 204 정합성 수정 PR).
> 대상 파일: `platform/scenario-contract/src/main/openapi/contract.yaml` (원본 한 파일, 결정 015)
> 근거: [기능 상세 명세 §4.6](../features.md#46-장애-주입-f-flt-01), [§4.2](../features.md#42-실험-실행과-실험-대기열-f-exp-02-f-exp-03), [§5.3](../features.md#53-점심-피크-배달-주문-담당-c), [결정 기록 010](decisions/010-platform-service-count.md)(장애 주입은 `experiment-service` 모듈), [014](decisions/014-collaboration-rules.md) · [015](decisions/015-contract-first.md)(계약 변경은 PR + 알림)
> 함께 볼 파일: [`contract.yaml`](../../platform/scenario-contract/src/main/openapi/contract.yaml) (이 변경이 반영된 원본)

마일스톤 M1 C 항목 "장애 조건 설정 형식(종류, 대상, 값, 시작 시점, 지속 시간)이 계약 문서에 들어감"을 위한 문서다. `contract.yaml`에 이미 있던 초안 `FaultCondition`을 그 자리에서 고쳤고, 이름 규칙(`kind`, `startAtSecond`, `durationSeconds`, `latencyMillis` …)도 그대로 따랐다.

## 1. 정한 것

| # | 항목 | 결정 |
| --- | --- | --- |
| 1 | 1차 장애 대상 | 5.3의 모의 결제 API(`payment-api`) 하나. 대상은 시나리오가 `manifest.faultTargets`로 선언하므로 DB, Redis는 나중에 항목만 더하면 된다 |
| 2 | 장애 종류 | 지연(`LATENCY`), 실패율(`ERROR_RATE`), 연결 끊김(`DISCONNECT`) |
| 3 | 시작 시점 기준 | 부하 시작부터 센 초(`startAtSecond`, `MetricSample.second`와 같은 기준). 지속 시간(`durationSeconds`)을 비우면 VERIFYING에 들어갈 때까지 유지 |
| 4 | 한 실험의 장애 수 | 형식은 목록(`faults`)이지만 1차는 최대 1개(`maxItems: 1`) |

## 2. 원본 대비 바뀐 것

| 위치 | 원본 | 변경 |
| --- | --- | --- |
| `FaultCondition.kind` | 인라인 enum | `FaultKind` 스키마로 뺐다. manifest에서도 같은 enum을 쓰기 때문이다 |
| `FaultCondition.target` | 설명만 있는 문자열 | ID 패턴과 예(`payment-api`)를 붙였다. 값은 `manifest.faultTargets[].id` 중 하나 |
| `FaultCondition` 설명 | "초안" | 종류별 값 규칙(아래 §4), 400 응답 규칙 |
| `startAtSecond` | "0이면 PREPARING에서 적용" | 기준(부하 시작, `MetricSample.second`)을 적고, 0은 PREPARING 끝(워밍업 뒤)에 적용한다고 좁혔다. 기본 20 |
| `durationSeconds` | "비우면 실험이 끝날 때까지" | "VERIFYING 진입까지"로 바꾸고 회복 시간을 잴 수 없다는 점을 적었다. 기본 20 |
| `latencyMillis` | 최소 0 | 10 ~ 10,000 (초안) |
| `jitterMillis` | 최소 0 | 0 ~ 10,000, `latencyMillis` 이하 |
| `errorRatePercent` | 0 ~ 100 | 1 ~ 100 (0%는 장애가 아니다) |
| `CreateRunsRequest.faults` | 제한 없음 | `maxItems: 1`, `default: []` |
| `RunDetail.faults` | 설명 없음 | 실제 적용 시각은 `faultActive`로 본다고 적었다 |
| `MetricSample.faultActive` | 설명 없음 | 설정값이 아니라 실제 적용 · 해제 시각으로 정한다고 적었다 |
| `Manifest.faultTargets` | 없음 | 추가. `FaultTargetDefinition`(`id`, `name`, `description`, `kinds`) |
| `/internal/scenario/runs/{runId}/faults` | 없음 | 추가 (`PUT` 적용, `DELETE` 해제). ERROR_RATE를 넣는 시나리오만 구현 |
| `EndReason.code` | - | `FAULT_INJECTION_FAILED` 추가 |

처음 초안에 있던 `RunConfig`, `AppliedFault`, `supportedFaults`, `/internal/fault` 같은 별도 스키마는 쓰지 않는다. 실제 적용 시각은 이미 있는 `MetricSample.faultActive`로 충분하다.

## 3. 장애 종류별 동작

| 종류 | 만드는 곳 | 쓰는 값 | 적용 | 해제 |
| --- | --- | --- | --- | --- |
| `LATENCY` | Toxiproxy `latency` toxic | `latencyMillis`, `jitterMillis` | 대상 프록시에 toxic 추가 | toxic 삭제 |
| `DISCONNECT` | Toxiproxy 프록시 끄기 (`enabled: false`) | 없음 | 프록시를 끈다. 열린 연결이 닫히고 새 연결은 거절된다 | 프록시를 켠다 |
| `ERROR_RATE` | 시나리오 (5.3은 `delivery-service` → `external-mock`) | `errorRatePercent` | `PUT /internal/scenario/runs/{runId}/faults` | `DELETE` 같은 경로 |

- Toxiproxy는 TCP 계층이라 결제 거절 같은 업무 실패를 못 만든다. 그래서 실패율은 시나리오가 직접 만든다(§4.6).
- Toxiproxy의 `toxicity`는 연결 비율이라 커넥션을 재사용하는 결제 호출에서는 요청 실패율이 되지 않는다. 실패율에 쓰지 않는다(§4.6).
- 장애 주입 모듈은 ERROR_RATE를 `external-mock`이 아니라 시나리오 대상 서비스(`delivery-service`)에 보낸다. 플랫폼은 시나리오 계약만 부른다는 규칙(§7.1)을 지키기 위해서다. `delivery-service`가 `external-mock`에 실패율을 넘기는 것은 5.3 내부 일이다([데이터 모델 §4.3](data-model.md#43-모의-결제-승인-기록-external-mock)).
- 5.3에서 실패율은 승인 요청(`POST /payments`)에만 걸린다. 상태 확인과 무효 요청에는 걸지 않는다. 실패 응답은 503 `PAYMENT_UNAVAILABLE`(일시 장애, 재시도 대상)이다. 이유는 [§5.3 빈칸 점검](features-5.3-gaps.md) #3에 있다.

## 4. 값 규칙

| 필드 | 쓰는 종류 | 필수 | 기본값 | 허용 범위 (초안) |
| --- | --- | --- | --- | --- |
| `kind` | 전체 | 예 | - | `LATENCY`, `ERROR_RATE`, `DISCONNECT` |
| `target` | 전체 | 예 | - | `manifest.faultTargets[].id`, 그 대상의 `kinds`에 `kind`가 있어야 함 |
| `startAtSecond` | 전체 | 예 | 20 (화면이 채움) | 0 ~ (`rampSeconds + holdSeconds` - 1) |
| `durationSeconds` | 전체 | 아니오 | 20 (화면이 채움) | 1 ~ (`rampSeconds + holdSeconds` - `startAtSecond`), 비우면 끝까지 |
| `latencyMillis` | `LATENCY` | 예 | - | 10 ~ 10,000 |
| `jitterMillis` | `LATENCY` | 아니오 | 0 | 0 ~ `latencyMillis` |
| `errorRatePercent` | `ERROR_RATE` | 예 | - | 1 ~ 100 |

- 종류별 필수 · 금지 필드는 스키마의 `oneOf`나 `if/then`으로 쓰지 않고 서버가 검사한다. OpenAPI Generator(`spring`)와 `openapi-typescript` 모두 평평한 객체가 생성 결과가 단순하다.
- 어긋나면 400이며 `FieldError.field`에 `faults[0].latencyMillis` 같은 경로를 적는다. 종류에 맞지 않는 값이 오면 버리지 않고 거절한다. 저장된 설정과 실제 적용이 달라지기 때문이다.
- `faults`가 비었으면 장애 없는 실험이다(§4.1 기본값 "없음"). 20초 · 20초는 장애를 하나 넣을 때 화면이 미리 채우는 값이다.
- 지연 범위는 기준 측정으로 결제 호출 타임아웃이 정해지면 다시 본다. 지연이 타임아웃보다 짧으면 장애가 실패로 이어지지 않는다.

## 5. 시점

```
PREPARING ─┬─ 부하 시작(second 0) ─────────────────────────────┬─ VERIFYING
           │← startAtSecond →│←── durationSeconds ──→│          │
                             장애 적용                장애 해제     남은 장애 모두 해제
```

- `startAtSecond`는 부하 시작부터 센다. 증가 구간도 포함한다. 기본값 20초는 증가 10초 + 유지 10초 지점이다.
- `startAtSecond = 0`이면 PREPARING 끝(워밍업 뒤)에 적용한다. 워밍업 요청에는 장애를 걸지 않는다.
- VERIFYING에 들어갈 때 모든 장애(실패율 포함)를 해제한다. §4.2 표는 네트워크 장애만 적고 있어 함께 고친다([§5.3 빈칸 점검](features-5.3-gaps.md) #14).
- 취소 · 중단 · 실패와 킬 스위치에서는 Toxiproxy `POST /reset` 한 번과 `DELETE /internal/scenario/runs/{runId}/faults`로 모두 해제한다(§4.2, §4.6).
- 예약은 장애 주입 모듈 하나가 한다. 시나리오는 스스로 시간을 재지 않고 적용 · 해제 호출만 받는다.
- `MetricSample.faultActive`는 모듈이 실제로 적용 · 해제한 시각으로 채운다. 차트 장애 구간과 회복 시간은 이 값을 쓴다.
- 적용에 실패하면(Toxiproxy나 시나리오가 응답하지 않음) 실험을 FAILED로 끝내고 종료 사유는 `FAULT_INJECTION_FAILED`다. 장애 없이 돈 실험이 장애 실험으로 저장되는 것을 막는다.

## 6. 대상과 인프라

`target` ID를 Toxiproxy 프록시로 바꾸는 표는 장애 주입 모듈 설정(Config Server)에 둔다. 계약과 manifest에는 ID만 쓴다.

| 대상 ID | Toxiproxy 프록시 | 업무 실패 | 1차 |
| --- | --- | --- | --- |
| `payment-api` (5.3) | `payment-api` (`toxiproxy:8666` → `external-mock:8080`) | `delivery-service`의 `/faults` | 예 |

- `delivery-service`는 결제 API를 `toxiproxy:8666`으로 부른다. 그래야 모든 전략이 같은 경로를 지난다.
- 프록시 정의는 `infra/`의 Toxiproxy 설정에 들어가야 한다. `infra/`는 A 담당이라 계약 PR과 함께 요청한다.
- 5.1, 5.2의 manifest는 `faultTargets`를 비워 둔다(기본값 `[]`). 고칠 것은 없다.

## 7. PR 올릴 때

- 브랜치 예: `feat/fault-condition-contract`. 커밋 메시지 예: `feat(contract): 장애 조건 형식과 시나리오 장애 경로 추가`.
- 알릴 사람: A(실험 실행 API · `experiment-service`, `infra/` Toxiproxy 프록시), B(실험 설정 화면의 장애 입력, 결과 상세, 프런트 생성 타입 `contract.gen.ts` 갱신). 머지 전에 볼 시간을 둔다(결정 014).
- `frontend/src/api/contract.gen.ts`는 계약과 맞는지 CI가 검사하므로 같은 PR에서 다시 생성해 커밋한다(결정 015).
