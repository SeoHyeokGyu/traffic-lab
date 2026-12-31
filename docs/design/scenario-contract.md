# 시나리오 계약과 실험 API

> 상태: 확정. A가 1주차에 B · C 검토 없이 확정했다. 바꿀 때는 PR로 올리고 B와 C에게 알린다(결정 [014](../deliverables/decisions/014-collaboration-rules.md), [015](../deliverables/decisions/015-contract-first.md)).
> 원본: [`platform/scenario-contract/src/main/openapi/contract.yaml`](../../platform/scenario-contract/src/main/openapi/contract.yaml)
> 근거: [결정 기록 015](../deliverables/decisions/015-contract-first.md)(계약 먼저), [007](../deliverables/decisions/007-metrics-path.md)(지표 경로), [017](../deliverables/decisions/017-load-generator-virtual-threads.md)(부하 생성기), [018](../deliverables/decisions/018-load-runner-packaging.md)(부하 코드를 묶는 방식)

이 문서는 OpenAPI 파일로 표현하지 못하는 규칙과, 계약을 그렇게 정한 이유를 적는다. 요청 · 응답 형식은 OpenAPI 파일이 기준이다.

## 1. 파일과 생성 코드

| 태그 | 구현 | 부름 | 생성되는 Java 인터페이스 |
| --- | --- | --- | --- |
| `scenario` | 시나리오 대상 서비스 | `experiment-service` | `ScenarioApi` |
| `scenarios`, `runs`, `safety` | `experiment-service` | 프런트엔드 | `ScenariosApi`, `RunsApi`, `SafetyApi` |

- 파일은 하나다. 둘로 나누면 파일을 넘는 참조를 생성기가 풀어 같은 모델이 이름만 바뀐 채 두 번 생긴다.
- 생성기는 OpenAPI Generator 7.28.0의 `spring` 생성기(인터페이스만, Spring Boot 4, Jackson 3)다. 패키지는 `lab.traffic.contract.api`, `lab.traffic.contract.model`.
- 구현이 계약과 다르면 컴파일이 실패한다. 샘플 서비스의 `SampleScenarioController`가 `ScenarioApi`를 구현해 이를 확인한다.
- `./gradlew :platform:scenario-contract:check`가 OpenAPI 파일 자체도 검사한다.
- TypeScript 타입은 `openapi-typescript`로 같은 파일에서 만들어 `frontend/src/api/contract.gen.ts`에 커밋한다. 손으로 고치지 않는다.
  - 다시 만들기: `frontend/`에서 `pnpm run typegen:install`(처음 한 번) 후 `pnpm run gen:api`. 계약을 바꾸는 PR에 결과를 같이 넣는다.
  - 생성기는 TypeScript 5의 컴파일러 API가 필요하고 앱은 TypeScript 7이라 `frontend/tools/typegen/`에 따로 설치한다. edge 이미지 빌드에는 설치되지 않는다.
  - CI(`ci.yml`의 `frontend` job)는 계약이 바뀌어도 돌며, 다시 만든 결과가 커밋된 파일과 다르면 실패한다. 계약 변경으로 화면 코드가 깨지면 `pnpm run build`의 타입 검사가 실패한다.
  - SSE 이벤트 이름과 본문 스키마의 짝(§5), 주요 스키마 별칭은 `frontend/src/api/contract.ts`에 손으로 둔다. 화면 코드는 이 파일을 가져다 쓴다.

## 2. 시나리오 계약의 흐름

`experiment-service`는 대상 서비스를 Eureka로 찾아 바로 부른다. 부하용 Gateway는 측정 대상이라 거치지 않는다.

| 실험 상태 | 부르는 것 | 끝났다고 보는 때 |
| --- | --- | --- |
| 설정 저장 전 | `GET manifest`, `POST validate` | 바로 |
| PREPARING | `POST prepare` → `GET prepare`를 1초마다 | `SUCCEEDED`. `FAILED`면 실험 FAILED |
| 장애 시작 (`startAtSecond`) | `PUT faults` (ERROR_RATE를 선언한 시나리오만). `startAtSecond=0`이면 PREPARING 끝(워밍업 뒤)에 | 204. 실패하면 `FAULT_INJECTION_FAILED` |
| RUNNING | `GET status`를 1초마다 | `endConditionMet`가 참이거나 지속 시간이 끝남 |
| RUNNING (부하 종료 후) | `POST postprocess` → `GET postprocess`를 1초마다 | `SUCCEEDED`. 후처리 제한 시간을 넘거나 `FAILED`면 실험 FAILED |
| 장애 해제 | `DELETE faults`와 Toxiproxy `POST /reset`을 함께. VERIFYING 진입, 취소 · 중단 · 실패, 킬 스위치에서 | 204. 적용된 장애가 없어도 204 |
| VERIFYING | `POST verify` → `GET verify`를 1초마다 | `SUCCEEDED`이면 결과를 저장 |
| 종료 상태 진입 | `POST reset` → `GET reset` | `SUCCEEDED`. 실패하면 기록만 하고 다음 `prepare`가 한 번 더 지운다(§4.7) |

```mermaid
sequenceDiagram
    participant UI as lab-ui (브라우저)
    participant EXP as experiment-service
    participant LR as load-runner
    participant GW as gateway
    participant TGT as 대상 서비스

    UI->>EXP: POST /api/runs (전략·부하·장애)
    EXP->>TGT: POST /internal/scenario/validate
    TGT-->>EXP: ValidationResult
    EXP->>TGT: POST /internal/scenario/runs/{id}/prepare (202)
    loop 1초 폴링 (PREPARING)
        EXP->>TGT: GET /internal/scenario/runs/{id}/prepare
    end
    opt 장애 주입 시 (startAtSecond=0 또는 예약 시각)
        EXP->>TGT: PUT /internal/scenario/runs/{id}/faults (204)
    end
    EXP->>LR: POST /control/runs/{id}/start (RUNNING)
    loop 부하 구간
        LR->>GW: 부하 요청
        GW->>TGT: 대상 API 호출
        LR-->>EXP: POST /internal/load-runner/runs/{id}/metrics (1초마다)
        EXP-->>UI: SSE metrics · state
        EXP->>TGT: GET /internal/scenario/runs/{id}/status
    end
    LR-->>EXP: POST /internal/load-runner/runs/{id}/complete
    opt postprocess.supported == true (예: 5.2 배정 배치)
        EXP->>TGT: POST /internal/scenario/runs/{id}/postprocess (202)
        loop 완료 또는 timeoutSettingId 초과까지 폴링
            EXP->>TGT: GET /internal/scenario/runs/{id}/postprocess
        end
    end
    opt 장애 해제 (VERIFYING 진입·취소·중단·실패)
        EXP->>TGT: DELETE /internal/scenario/runs/{id}/faults (204)
    end
    EXP->>TGT: POST /internal/scenario/runs/{id}/verify (202)
    loop 1초 폴링 (VERIFYING)
        EXP->>TGT: GET /internal/scenario/runs/{id}/verify
    end
    EXP->>EXP: 요약 지표·검증 결과 저장 → SSE end
    EXP->>TGT: POST /internal/scenario/runs/{id}/reset (202)
    loop 완료 또는 timeout까지 폴링
        EXP->>TGT: GET /internal/scenario/runs/{id}/reset
    end
```

**오래 걸리는 일은 비동기로 한다.** `prepare`(데이터 채우기)와 `postprocess`(배정 배치)는 수십 초 넘게 걸릴 수 있다. 응답을 기다리며 연결을 붙잡으면 취소와 킬 스위치를 처리하기 어렵고, 타임아웃을 호출마다 따로 맞춰야 한다. 네 작업 모두 같은 모양(202 + 상태 조회)으로 둔다.

**다시 보내도 안전하다.** 같은 `runId`로 POST를 다시 보내면 새로 시작하지 않고 지금 상태를 돌려준다. `PUT faults`는 값을 덮어쓰고, `DELETE faults`는 몇 번 불러도 204다. 플랫폼은 네트워크 오류가 나면 그냥 다시 보낸다.

**장애는 플랫폼이 예약한다.** `faults`는 장애 주입 모듈이 `startAtSecond`에 맞춰 부르고 바로 적용된다(202가 아니다). ERROR_RATE를 직접 만들지 않는 시나리오는 `PUT`에 404, `DELETE`에 204로 답한다. 형식과 규칙은 [장애 조건 설정 형식](../deliverables/fault-condition-contract.md)에 있다.

**한 번에 실험 하나.** 대상 서비스는 준비 중이거나 실행 중인 `runId`가 있을 때 다른 `runId`의 `prepare`를 409로 거절한다.

**설정 검사는 두 단계다.** 항목별 범위(`minimum`, `maximum`, `options`)는 플랫폼이 manifest로 검사한다. 항목끼리의 조건(예: 좌석 수 < 가상 사용자 수)은 manifest로 표현하지 않고 `validate`가 검사한다. 조건을 선언형으로 만들면 표현식 언어가 필요해져서다. 화면에는 `constraintNote`로 미리 보여준다.

`POST /api/runs`는 공통 범위와 항목별 범위의 오류를 모두 모아 400으로 답하고, 통과했을 때만 `validate`를 부른다. `errors[].field`는 공통 설정이면 `load.holdSeconds` 같은 경로, 시나리오 설정이면 ID 그대로다. `validate`에 닿지 못하거나 200이 아니면 503이다(계약 파일에는 없는 응답이다). 반복 묶음은 전체를 받거나 거절한다.

**알려진 빈틈.** 아래는 의도한 동작이 아니라 위 규칙과 어긋나 있는 지금 구현이다. 대상 서비스 쪽 설명은 5.1 기준이다.

- `POST /api/runs`는 실행자 한 명의 대기열 상한(3)을 검사하지 않는다. 계약은 넘으면 409라고 적는다.
- `experiment-service`는 실험 도중 종료되면(정상 · 강제 모두) 다시 뜰 때 그 실험을 FAILED로 끝내고 `reset`을 보낸다. 아래 경우에는 종료 상태가 먼저 저장돼 `reset`이 가지 않을 수 있다.
  - 종료 상태(완료 · 취소 · 중단 · 실패)를 저장한 뒤 `POST reset`이 받아들여지기 전에 종료될 때. 보통은 요청 한 번만큼 짧지만, 대상이 응답하지 않으면 `resetTimeout`(1분)까지 다시 보내므로 그만큼 길어진다.
  - 완료 · 취소 · 중단이 정해진 뒤 부하 중지 · 장애 해제를 하는 동안 종료될 때. 결과를 버리지 않고 저장하기 때문이다. 취소 · 중단은 `DELETE faults`도 닿지 않을 수 있다.
  - 다시 뜬 뒤 남은 실험을 정리하는 동안(대상을 찾는 데 최대 2분) 또 종료될 때.
  - PREPARING 저장이 DB 오류로 실패한 채(한 번만 시도한다) 준비 중에 종료될 때. DB에는 QUEUED로 남아 다시 뜰 때 정리하지 않는다.
- "실행 중이면 409"와 "`reset`이 실패하면 다음 `prepare`가 지운다"가 부딪친다. 앞 실험의 `reset`이 성공하지 않았어도 5.1이 다음 `prepare`를 받는 것은 `reset` 작업이 `FAILED`이거나, `reset` 없이 `prepare`가 `FAILED`일 때뿐이다. `reset`이 닿지 않았거나 아직 도는 중이면 409다. 닿지 않은 경우는 `ticketing-service`를 다시 띄우거나 그 `runId`로 `POST reset`을 직접 보내야 풀린다.
- 5.1은 정리를 시작한 `runId`의 `prepare`를 409로 거절한다. 늦게 도착한 요청이 끝난 실험을 되살리지 않게 한다. 정리가 끝나지 않았거나 실패한 현재 실험은 늘 기억하고, 정리에 성공했거나 다음 실험이 자리를 넘겨받은 뒤에는 최근 16개까지만 기억한다.

## 3. manifest

- **비교 축:** 5.1처럼 축이 둘이면 `axes`에 둘을 두고, 다른 축은 `fixedStrategyId`로 고정한다. 실험은 `{axisId, strategyId}` 하나를 고른다.
- **기준선:** `baseline`, `verificationExpectedToFail`로 화면의 "기준선", "기준선(실패 예상)" 표시를 정한다(§5.1).
- **시나리오 지표:** `source`가 `LOAD`면 가상 사용자 시나리오 코드가 요청마다 남기는 값(예: 대기 시간), `SERVER`면 대상 서비스가 `/actuator/prometheus`로 내보내는 값(예: 대기열 길이, 저장 대기 건수)이다. `SERVER` 지표에는 `run_id` 레이블을 단다.
- **버전:** 내용이 바뀌면 `version`을 바꾼다. 플랫폼은 서비스가 뜰 때마다 manifest를 받아 저장하고, 실험 설정에 그때의 버전을 남긴다(§4.12).

## 4. 응답 분류는 가상 사용자 시나리오 코드가 한다

manifest의 `responseClasses`는 화면용 설명일 뿐 규칙이 아니다. 분류는 셋이 나눠 맡는다. 응답을 받는 가상 사용자 시나리오 코드가 요청마다 분류를 정하고, `load-runner-api`의 호출기가 그 분류를 지연과 함께 기록하며, `load-runner`가 1초 단위로 센다. 초당 요청 수를 고정하면 가상 사용자의 첫 요청은 예정 시각부터, 같은 사용자의 이어지는 요청은 실제 전송 시각부터 잰다([결정 기록 017](../deliverables/decisions/017-load-generator-virtual-threads.md)).

- 시나리오 코드가 요청마다 두 값을 호출기에 넘긴다: 요청 종류(공통 지표 대상인 주 요청인지, 보조 요청인지)와 분류(`success`, `rejected`, `contention`, `failure`).
- 분류 근거(상태 코드, 응답 본문의 코드)는 대상 서비스와 가상 사용자 시나리오 코드를 같은 담당자가 만드므로 시나리오 안에서 맞춘다. 거절과 경합 실패를 상태 코드만으로 가르기 어려워(둘 다 409일 수 있다) 응답 본문에 코드 값을 두기를 권한다.
- 분류를 표시하는 이름과 형식은 `platform/load-runner-api/`(SPI)의 `Outcome`(SUCCESS, REJECTED, CONTENTION, FAILURE), `RequestKind`(PRIMARY, AUXILIARY), `ResponseClassifier`, `MeasuredHttpClient`, `ScenarioRunContext`, `LoadScenario`로 정의했다(결정 018).

## 5. 실시간 지표 SSE

`GET /api/runs/{runId}/stream`, `text/event-stream`.

| 이벤트 | 본문 | 보내는 때 |
| --- | --- | --- |
| `state` | `RunStateEvent` | 연결 직후 지금 상태 한 번, 이후 상태가 바뀔 때. QUEUED 중에는 앞에 남은 실험 수가 바뀔 때 |
| `metrics` | `MetricSample` | RUNNING 동안 1초마다. SSE `id`는 경과 초 |
| `alert` | `SafetyAlert` | 안전장치 경고와 발동 (§4.9) |
| `scenario-event` | `ScenarioEvent` | 시나리오 이벤트 (P1, §4.14) |
| `end` | `RunStateEvent` | 종료 상태가 확정되면. 보낸 뒤 서버가 연결을 닫는다 |

- **다시 붙기:** 브라우저가 `Last-Event-ID`(마지막 경과 초)를 보내면 그 다음 초부터 저장된 지표를 먼저 보내고 실시간으로 이어간다. 처음 붙을 때 실험이 이미 돌고 있었다면 0초부터 보낸다.
- **이미 끝난 실험:** `state` 하나와 `end`를 보내고 닫는다. 지표는 `GET /api/runs/{runId}/metrics`로 받는다.
- **서버 지표가 늦을 때:** 요청 지표가 준비되면 바로 보내고, 아직 오지 않은 서버 지표(`dbActiveConnections`, `targetCpu`, `SERVER` 시나리오 지표)는 null로 보낸다. 저장된 시계열에는 나중에 채운다. 결과 화면은 저장된 값을 쓴다.
- **구간:** `phase`는 WARMUP · RAMP · HOLD · SURGE · POSTPROCESS 중 하나이고, 장애 구간은 `faultActive`로 겹쳐 표시한다. WARMUP 구간은 결과 요약에서 뺀다(§4.1).
- **비율 값:** `errorRate` 등은 0 ~ 1이다. 화면이 %로 바꾼다.

## 6. 담당자가 정할 부분

이 계약에는 다른 담당자의 M1 항목에 속하는 형식이 들어 있다. 자리만 잡아 둔 것이며 각 담당자가 고친다.

| 스키마 | 담당 | 관련 M1 항목 |
| --- | --- | --- |
| `LoadSettings`, `LoadMode`, `LoadShape` | B | 부하 생성기 설정 형식 (확정: `contract.yaml` + `platform/load-runner-api/`) |
| `FaultCondition`, `FaultKind`, `manifest.faultTargets` | C | 장애 조건 설정 형식 (확정: [`fault-condition-contract.md`](../deliverables/fault-condition-contract.md)) |
| `SummaryMetrics` | C | 비교 화면용 결과 요약 형식 |
| 응답 분류 표시 형식 (§4) | B | `platform/load-runner-api/` SPI (`Outcome`, `RequestKind`, `LoadScenario`) |

## 7. 바꾸는 방법

1. 계약을 바꾸는 변경은 PR로 올리고 B와 C에게 알려 머지 전에 볼 시간을 준다(결정 014). 이 문서와 OpenAPI 파일, 다시 만든 TypeScript 타입(§1)을 같이 올린다.
2. B와 C는 자기 시나리오의 manifest를 예시 JSON으로 써 본다. 표현되지 않는 것이 있으면 PR로 계약을 고친다. 예시는 `platform/scenario-contract/src/main/openapi/examples/`에 둔다.
3. B는 S-03 ~ S-05 목업에 필요한 응답이 다 있는지 본다.

## 8. 예시 manifest

5.1(A)의 예시는 A가 먼저 써서 형식을 보인다. 5.2, 5.3은 B, C가 쓴다.

## 9. 남은 것

- 클라이언트 쪽 생성(`experiment-service`가 `ScenarioApi`를 부르는 코드)은 `experiment-service`를 만들 때 붙인다.
- 비교, 녹화, 관리자, 로그인 API는 해당 마일스톤에서 더한다.
- **계약 버전 규칙(확정):** `ScenarioApi`나 스키마가 호환되지 않게 바뀌면(구현할 경로 · 필수 필드 추가, 범위 축소, 응답 코드 변경 등) `contractVersion`의 minor를 올린다(이번에 0.1 → 0.2). `info.version`도 같이 올린다. 설명만 바뀌거나 선택 필드를 더하면 올리지 않는다.
  - 올릴 때 예시 manifest(`examples/`), 샘플 서비스, `ExampleManifestTest`, 프런트엔드 목업(`mock.ts`)과 생성 타입을 같이 고친다. 시나리오 서비스는 예시 JSON을 그대로 읽으므로 따로 고칠 것이 없다.

## 변경 기록

- 3주차 (PR #25): 장애 경로 `PUT` · `DELETE /internal/scenario/runs/{runId}/faults`, `Manifest.faultTargets`, `FaultKind`, 오류 코드 `FAULT_INJECTION_FAILED`를 더함. 장애 값 범위를 좁히고 `faults`를 `maxItems: 1`로 둠. 근거는 [장애 조건 설정 형식](../deliverables/fault-condition-contract.md).
- 3주차 (PR #26): 5.2 예시 manifest(`subscription-manifest.json`)를 더함.
- 3주차: `contractVersion`을 0.2로 올림(§9). PR #25가 `ScenarioApi`에 구현할 경로를 더했기 때문이다. 세 서비스의 `DELETE faults`가 404를 돌려주던 것을 계약대로 204로 고침.
- 4주차: §2에 지금 구현의 알려진 빈틈(설정 검사, `reset`이 닿지 않을 때의 409)을 적음. 계약(`contract.yaml`)은 바꾸지 않음.
- 4주차: 정상 종료된 실험도 다시 뜰 때 `reset`한다. §2 "알려진 빈틈"을 고침.
- 4주차: `POST /api/runs`가 등록 전에 설정을 검사한다(§2). `validate`를 부르지 못했을 때의 503을 적음.
