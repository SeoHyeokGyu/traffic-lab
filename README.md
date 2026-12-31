# Traffic Lab

> 대용량 트래픽이 몰리는 상황을 화면에서 골라 실행하고, 전략별 결과를 실시간 그래프로 비교하는 MSA 실험 플랫폼

![Status](https://img.shields.io/badge/Status-설계%20단계-lightgrey.svg)
![Java](https://img.shields.io/badge/Java-25-orange.svg)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-brightgreen.svg)
![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-Gateway%20·%20Eureka%20·%20Config-6DB33F.svg)
![Kafka](https://img.shields.io/badge/Kafka-event--driven-black.svg)
![Line Coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/SeoHyeokGyu/traffic-lab/badges/coverage-line.json)
![Branch Coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/SeoHyeokGyu/traffic-lab/badges/coverage-branch.json)

**📄 기능 상세 명세**: [docs/features.md](docs/features.md)

**📋 시나리오 후보와 평가**: [docs/scenario-candidates.md](docs/scenario-candidates.md)

**로드맵**: [docs/roadmap.md](docs/roadmap.md) · **마일스톤**: [docs/milestones.md](docs/milestones.md)

---

## 왜 만드는가

"대기열을 넣었더니 빨라졌다", "낙관적 락이 더 낫다" 같은 말은 흔하지만, 같은 조건에서
직접 부하를 걸어 수치로 비교해 본 경험은 드물다. Traffic Lab은 실제 서비스를 운영하는 대신
**트래픽이 몰리는 상황 자체를 재현하는 실험실**이다.

1. 화면에서 시나리오(티켓 예매, 공모주 청약, 배달 주문 장애 등)를 고른다.
2. 전략과 부하 크기, 장애 조건을 정한다.
3. 실행하면 TPS, p99 지연, 에러율, 정합성 지표가 실시간으로 그려진다.
4. 실행 결과를 나란히 놓고 전략 간 차이를 비교한다.

## 화면 개요

```
┌─ Traffic Lab ─────────────────────────────────────────┐
│ 시나리오: [티켓 예매] [공모주 청약] [배달 주문 장애]          │
├───────────────────────────────────────────────────────┤
│ 전략:  ○ 대기열 없음  ● Redis 대기열  ○ 토큰 버킷           │
│ 부하:  가상 사용자 [1000]  증가 시간 [10초]  지속 시간 [60초] │
│ 장애:  □ DB 지연 200ms  □ 결제 API 50% 실패               │
│                                   [▶ 실험 실행]          │
├───────────────────────────────────────────────────────┤
│  TPS ▁▃▅▇▇▆   p99 지연 ▁▁▂▅▇   에러율 0.2%               │
│  대기열 길이 ▇▆▅▃▂▁   DB 커넥션 사용률 ▃▃▄▃                │
├───────────────────────────────────────────────────────┤
│ 실행 비교:  #12 대기열 없음  vs  #13 Redis 대기열            │
│   p99 3.2s → 0.4s   DB 부하 -78%   실패 12% → 0%          │
└───────────────────────────────────────────────────────┘
```

> 위 시나리오와 수치는 화면 구성을 보여주기 위한 예시이며, 확정된 시나리오나 측정값이 아니다.

## 시나리오

> 1차 개발 시나리오는 [시나리오 후보](docs/scenario-candidates.md) §5.4의 조합 D로 정했다. 전략과 지표의 세부는 [기능 상세 명세 §5](docs/features.md#5-시나리오-상세)에 초안으로 있으며 팀 검토 후 확정한다.

### 1차 개발

| 시나리오 | 비교할 전략 | 핵심 지표 |
| --- | --- | --- |
| 좌석 지정 티켓 예매 | 진입: 대기열 없음 / Redis 대기열. 좌석 점유: 락 없음 / 비관적 락 / 낙관적 락 / Redis 분산 락 | 대기 시간, 좌석 점유 성공률, 중복 판매 수 |
| 공모주 청약 | 접수: DB에 바로 저장 / Kafka에 쌓아두고 저장. 마감 후 배정 배치 | 접수 확정까지 걸린 시간, 최고 접수 TPS, 배정 처리 시간 |
| 점심 피크 배달 주문 | 타임아웃만 / 즉시 재시도 / 대기 시간을 늘려가며 재시도 / 서킷브레이커 + 결제 API 장애 주입 | 재시도 증폭 배수, 번진 범위, 회복 시간 |

### 확장 (M6 이후, 여유가 있을 때)

아래는 담당을 정하지 않은 후보이며, 여유가 생기면 팀 합의로 고른다. [시나리오 후보](docs/scenario-candidates.md)에서 고르지 않은 것도 여기에 올 수 있다.

| 시나리오 | 비교할 전략 | 핵심 지표 |
| --- | --- | --- |
| 분산 트랜잭션 | Outbox 켬 / 끔 + 결제 실패 · 서비스 중단 주입 (Saga는 코레오그래피 먼저) | 정합성 불일치 건수, 보상 완료 시간 |
| 캐시 | 캐시 없음 / look-aside / 스탬피드 방지 | DB 요청 수, 캐시 적중률 |
| 중복 요청 | 멱등성 없음 / 멱등키 | 중복 처리 건수 |
| Rate limit | 토큰 버킷 / 슬라이딩 윈도우 | 허용·거절 분포, 공정성 |

## 아키텍처

```mermaid
flowchart TB
    UI[lab-ui<br>시나리오 선택 · 실시간 차트 · 비교]
    EDGE[edge<br>플랫폼 진입점 · 리버스 프록시]
    GW[gateway<br>부하용 Spring Cloud Gateway]
    EXP[experiment-service<br>실험 실행 · 결과 저장]
    RUN[load-runner<br>부하 생성]
    MET[지표 모듈<br>experiment-service 안 · 지표 수집 → SSE]
    FAULT[장애 주입 모듈<br>experiment-service 안 · Toxiproxy]

    subgraph Targets[시나리오 대상 서비스]
        TIC[ticketing-service<br>티켓 예매]
        SUB[subscription-service<br>공모주 청약]
        DLV[delivery-service<br>배달 주문]
        EXT[external-mock<br>모의 결제 · 가게 · 배달]
    end

    UI --> EDGE --> EXP
    EXP --> RUN
    RUN -- 부하 --> GW
    GW --> Targets
    EXP --> FAULT --> Targets
    UI -. SSE 구독 .-> MET
    MET -. 지표 수집 .-> RUN
    MET -. 지표 수집 .-> Targets
    DLV -- 외부 호출 --> EXT
```

실선은 요청과 제어의 흐름이다. 점선은 지표 경로이며 화살표는 호출하는 방향이다. 지표 데이터는 화살표 반대로, 대상 서비스와 부하 생성기에서 화면 쪽으로 흐른다.

플랫폼 서비스(edge, gateway, experiment-service, load-runner)는 시나리오와 무관하게 유지된다. 지표 수집과 장애 주입은 `experiment-service` 안의 모듈로 시작한다([결정 기록 010](docs/deliverables/decisions/010-platform-service-count.md)).
대상 서비스 묶음은 1차 개발 시나리오(조합 D) 기준이며 서비스 이름은 가칭이다. 실험이 도는 동안에는 그 시나리오의 대상 서비스만 띄운다.
대상 서비스는 시나리오마다 따로 두고 서로 공유하지 않는다([결정 기록 009](docs/deliverables/decisions/009-target-service-ownership.md)). `load-runner`는 빌드 때 각 시나리오의 `load` 모듈(가상 사용자 코드)을 묶어 싣는다([결정 기록 018](docs/deliverables/decisions/018-load-runner-packaging.md)).

화면과 플랫폼 API는 진입점(`edge`)으로 들어오고, 부하는 Gateway로 들어간다. 부하용 Gateway가 포화돼도 취소와 킬 스위치가 동작하게 하려는 것이다([결정 기록 003](docs/deliverables/decisions/003-platform-api-entry.md)).
서버 밖에 공개하는 것은 진입점뿐이다. 부하용 Gateway는 서버 안의 부하 생성기만 호출한다. 구간별 설명은 [요청 경로와 구간](docs/design/request-paths.md)에 있다.

부하는 실제 사용자 요청과 같은 경로로 Gateway를 거쳐 대상 서비스에 들어간다. 티켓 예매의 입장 토큰 검증을
Gateway에 둘 계획이기 때문이다(아직 구현 전). 장애 주입(Toxiproxy)은 `delivery-service`와 `external-mock` 사이에 넣는다.

공통 인프라: Eureka(서비스 디스커버리), Spring Cloud Config(설정), Kafka(청약 접수), Redis, PostgreSQL,
Prometheus · Grafana · Zipkin(관측).

### 실험 실행 흐름

```mermaid
sequenceDiagram
    participant UI as lab-ui (브라우저)
    participant EXP as experiment-service
    participant LR as load-runner
    participant GW as gateway
    participant TGT as 대상 서비스 (5.1 · 5.2 · 5.3)

    UI->>EXP: 1. POST /api/runs (전략·부하·장애 설정)
    EXP->>TGT: 2. POST /internal/scenario/runs/{id}/prepare
    Note over EXP,TGT: 초기 데이터 생성 · 버퍼 워커 준비 (PREPARING)
    EXP->>LR: 3. POST /control/runs/{id}/start (RUNNING)
    loop 부하 구간
        LR->>GW: 시나리오 부하 요청
        GW->>TGT: 라우팅 · 토큰 검증 · 상관관계 ID 전파
        LR-->>EXP: 1초마다 요청 지표 콜백
        EXP-->>UI: SSE (metrics · state) 실시간 푸시
    end
    opt 후처리 지원 시나리오 (예: 5.2 배정 배치)
        EXP->>TGT: 4. POST /internal/scenario/runs/{id}/postprocess
    end
    EXP->>TGT: 5. POST /internal/scenario/runs/{id}/verify
    TGT-->>EXP: 정합성 검증 결과 반환 (VERIFYING)
    EXP->>EXP: 요약 지표·검증 결과 저장 (COMPLETED)
    EXP->>TGT: 6. POST /internal/scenario/runs/{id}/reset
    Note over EXP,TGT: 해당 runId 데이터·상태 정리
```

## 서비스 구성 (예정)

`ticketing-service` 이하 대상 서비스 네 개는 1차 개발 시나리오 기준이며 이름은 가칭이다.

| 서비스 | 역할 |
| --- | --- |
| `edge` | 플랫폼 진입점. 화면 정적 파일과 플랫폼 API(`/api/**`)를 받는 리버스 프록시 |
| `gateway` | 부하 경로의 라우팅, `/internal/**` 차단. 입장 토큰 검증, rate limit, 상관관계 ID는 아직 구현 전 |
| `discovery-server` | Eureka 서버 |
| `config-server` | Spring Cloud Config 서버 |
| `experiment-service` | 실험 정의·실행·종료, 실행 이력과 결과 저장, 동시 실행 제어. 지표 모듈(요청 지표와 서버 지표를 모아 실행 단위로 SSE 전송)과 장애 주입 모듈(Toxiproxy로 지연·실패 주입)을 안에 둔다 |
| `load-runner` | 가상 스레드로 직접 부하를 만들고 멈추며, 요청 지표를 1초 단위로 집계해 넘긴다([결정 기록 017](docs/deliverables/decisions/017-load-generator-virtual-threads.md), [007](docs/deliverables/decisions/007-metrics-path.md)) |
| `ticketing-service` | 티켓 예매 시나리오 대상 (대기열, 좌석 점유, 결제) |
| `subscription-service` | 공모주 청약 시나리오 대상 (접수, 배정 배치) |
| `delivery-service` | 배달 주문 시나리오 대상 (외부 호출 보호 전략) |
| `external-mock` | 실패율·지연을 조절할 수 있는 모의 결제 API와 가게 접수 · 배달 요청 |
| `lab-ui` | React 기반 실험 화면 |

## 기술 스택 (예정)

| 영역 | 기술 | 사용 이유 |
| --- | --- | --- |
| 백엔드 | Java 25 | 가상 스레드로 부하 생성, 대기열 순번 확인 같은 대량 동시 I/O를 스레드 풀 튜닝 없이 처리한다. 최신 LTS |
| | Spring Boot 4.2 | Spring Cloud 2026.0과 짝을 맞춘다. Micrometer 기반 지표·추적이 기본으로 통합된다 |
| | Gradle 멀티모듈 | 서비스 여러 개를 한 저장소에서 관리하고, `runId` 전파·이벤트 스키마 같은 공통 모듈을 모든 서비스가 같이 쓴다 |
| Spring Cloud | Gateway | 대기열 입장 토큰 검증, 상관관계 ID를 부하가 몰리는 앞단 한 곳에서 처리할 계획이다(아직 구현 전). rate limit(토큰 버킷 전략)은 P1이다. Redis 토큰 버킷 rate limit이 있는 WebFlux 판을 쓴다([결정 기록 002](docs/deliverables/decisions/002-gateway-webflux.md)) |
| | Eureka | 서비스 인스턴스를 늘리거나 줄여도 주소 수정 없이 라우팅된다. 인스턴스 수를 바꿔가며 실험할 때 필요하다 |
| | Config | 전략별 설정값과 실행 상한을 재배포 없이 바꾸고, 어떤 설정으로 실행했는지 기록으로 남긴다 |
| | OpenFeign | 서비스 간 동기 호출을 인터페이스 선언만으로 작성하고, Resilience4j를 붙이기 쉽다 |
| | Resilience4j | 모의 결제 API 호출에 서킷브레이커·재시도·타임아웃을 적용한다(배달 주문 시나리오). 지원이 끝난 Hystrix를 대체하는 표준 |
| 메시징 | Kafka | 마감 직전에 몰리는 청약 접수를 쌓아두고 컨슈머가 저장한다. DB에 바로 저장하는 방식과 비교한다. Outbox 패턴과 Saga는 확장 시나리오(분산 트랜잭션)로 옮겼다 |
| 저장소 | PostgreSQL | `SELECT ... FOR UPDATE`, 버전 컬럼 기반 낙관적 락 등 좌석 점유의 락 전략을 그대로 실험할 수 있다. 서비스별 스키마로 데이터 소유권을 나누면서 VM 한 대의 자원을 아낀다 |
| | Redis | Sorted Set으로 대기열 순번, 좌석별 분산 락, 입장 토큰 만료를 구현한다. 명령이 하나씩 순서대로 실행돼 동시성 처리가 단순하다 |
| 관측 | Micrometer Tracing + Zipkin | `runId`와 상관관계 ID로 서비스를 넘나드는 요청 경로를 추적하고, 주문에서 외부 호출까지 구간별 지연을 확인한다. Sleuth의 후속 |
| | Prometheus | 커넥션 풀, CPU 같은 서버 쪽 지표를 수집해 실험 결과에 함께 남긴다 |
| | Grafana | 개발 중 상세 분석용 대시보드. 사용자용 화면은 lab-ui가 맡는다 |
| 부하·장애 | Java 가상 스레드 자체 구현 | 증가·유지, 마감 직전 몰림 같은 부하 모양을 Java 코드로 만들고 결과를 표준 형식으로 출력한다([결정 기록 017](docs/deliverables/decisions/017-load-generator-virtual-threads.md)) |
| | Toxiproxy | 애플리케이션 코드를 고치지 않고 네트워크 계층에서 지연·실패를 넣어 장애 조건을 똑같이 재현한다 |
| 프런트엔드 | React, TypeScript, Vite | 1초마다 바뀌는 실시간 차트 상태를 컴포넌트로 관리하고, 지표 스키마를 타입으로 백엔드와 맞춘다. Vite로 개발 서버가 빠르다 |
| 배포 | Docker Compose | VM 한 대에서 전체 구성을 재현하고, 컨테이너마다 CPU·메모리 상한을 고정한다(측정 원칙) |
| | GitHub Actions, OCI | 서버는 OCI 무료 ARM(Ampere A1) 한 대, 4 OCPU · 24GB다. Actions가 바뀐 백엔드 모듈을 테스트하고, ARM 러너에서 이미지를 빌드해 GHCR에 올리고, SSH로 서버의 배포 스크립트를 불러 그 이미지를 받아 띄운다([결정 기록 013](docs/deliverables/decisions/013-deploy-build-on-server.md)) |

버전은 Java 25, Spring Boot 4.2.x, Spring Cloud 2026.0.x로 정했다. 선택지와 이유는 [결정 기록 001](docs/deliverables/decisions/001-spring-versions.md)에 있다.

## 측정 원칙

- **상대 비교가 목적이다.** 단일 VM에서 부하 생성기와 대상 서비스가 자원을 나눠 쓰므로 절대 수치는
  환경에 따라 달라진다. 화면에 "같은 조건에서의 상대 비교"임을 표시한다.
- **자원을 고정한다.** 대상 서비스 컨테이너마다 CPU·메모리 상한을 고정하고, 실행마다 설정값을 결과와 함께 저장한다.
- **같은 실험을 반복한다.** 전략을 비교해 결론을 낼 때는 전략별로 최소 3회 실행한 결과를 쓴다. 실험 설정에서
  반복 횟수(기본 1회, 최대 5회)를 정할 수 있고, 중앙값·편차 자동 집계는 P1 기능이다([F-CMP-02](docs/features.md#3-기능-목록)).

## 안전장치

공개된 화면에서 누구나 부하를 걸 수 있으면 서버를 공격하는 도구가 된다. 다음을 지킨다.

- 비로그인 방문자는 **녹화된 실험 결과 재생**만 가능하다.
- 실제 실행은 인증된 사용자만 가능하며, **한 번에 하나의 실험만** 돈다(나머지는 실험 대기열).
- 동시 사용자 수, 실행 시간에 상한을 둔다.
- 부하는 Docker 내부 네트워크 안에서만 발생하며 외부 주소로는 보내지 않는다.

위 네 가지는 실험을 처음 실행할 수 있게 되는 M3 MVP(A 5~7주차, B · C 6~8주차)에 함께 넣는다. 그 전에는 실행 API를 외부에 노출하지 않는다.
자동 중단과 킬 스위치([명세 §4.9](docs/features.md#49-안전장치-f-safe-0103))는 M4(B 9~11주차)에 추가한다.

## 역할 분담

세 명 모두 플랫폼·공통 작업, 어려운 시나리오 1개 이상, 화면을 맡는다.

| 담당 | 플랫폼·공통 | 시나리오 | 화면 |
| --- | --- | --- | --- |
| A (플랫폼) | 인프라(Docker Compose, Prometheus, 배포, `edge`), Gateway, Config, Discovery, 인증, 실험 실행기(상태 흐름, 대기열), 지표 파이프라인, 실행 상한 | 좌석 지정 티켓 예매 | 실시간 차트 공통 컴포넌트, 실행 모니터, 로그인 |
| B | 부하 생성기(`load-runner`, `load-runner-api`), 자동 중단·킬 스위치, 실험 결과 저장·이력 API | 공모주 청약 | 화면 뼈대, 홈, 실험 설정, 결과 상세, 실행 이력 |
| C | 장애 주입 모듈, 비교·반복 집계 API, 녹화 | 점심 피크 배달 주문 | 실행 비교, 녹화 재생 |

각 시나리오의 설정 패널과 결과 패널, 부하 코드(`load` 모듈)는 시나리오 담당자가 만든다. 시나리오 배정은 [결정 기록 005](docs/deliverables/decisions/005-scenario-owners.md)에서 정했고, 이 표의 나머지는 초안이며 팀 합의 후 확정한다.
기능 · 화면 단위 담당은 [기능 상세 명세](docs/features.md) §3, §6에, 단계별 담당 작업은 [마일스톤](docs/milestones.md)에 있다.

## 일정 (A 16주 · B·C 17주, 최소 완료 점검 14주차 끝)

주차는 프로젝트를 시작한 시점부터 세는 상대 기준이며, 시작 날짜는 고정하지 않는다. 문서의 "N주차" 기한도 같은 기준이다.

| A 주차 | B · C 주차 | 단계 | 목표 |
| --- | --- | --- | --- |
| 1~2 | 2~3 | 설계 · 인프라 | 계약과 스키마를 합의하고, 인프라와 프런트엔드 뼈대를 배포한다 |
| 3~4 | 4~5 | 시나리오 시작 | 세 시나리오가 계약 위에서 돌기 시작하고, 실험 하나가 API로 끝까지 돈다 |
| 5~7 | 6~8 | MVP | 화면에서 시나리오 하나를 실행하고 실시간 차트를 본다 (**1차 데모**) |
| 8~10 | 9~11 | 시나리오 완성 | 세 시나리오를 화면에서 실행하고 비교한다 |
| 11~12 | 12~13 | 관측·검증 | 분산 추적과 반복 측정으로 비교 결과를 믿을 수 있게 한다 |
| 13 | 14 | 안정화 | 공개해도 되는 상태로 만든다. 새 기능은 넣지 않는다 (**최소 완료 기준**) |
| 14~16 | 15~17 | 마무리 | 결과를 정리해 보여준다. 확장 시나리오는 최소 완료 기준을 채운 경우만 |

B · C는 A보다 1주 늦게 시작한다. 공통 항목과 점검은 모두가 필요하므로 B · C 일정을 따라, 1차 데모는 8주차 끝에, 최소 완료 기준 점검은 14주차 끝에 한다.

단계별 담당 작업과 진행 상태는 [마일스톤](docs/milestones.md)에, 진행 방식과 선후 관계는 [로드맵](docs/roadmap.md)에 있다.
늦어지면 마감을 미루지 않고 [로드맵 §4](docs/roadmap.md#4-범위를-줄이는-순서)의 순서대로 범위를 줄인다.

## 디렉터리 구조 (예정)

```
traffic-lab/
├── platform/         # Gradle 멀티모듈 (gateway, discovery-server, config-server, 플랫폼 서비스, load-runner, load-runner-api, 시나리오 계약)
├── scenarios/        # 시나리오별 모듈 (대상 서비스, 부하 코드 `load` 모듈, 설정 정의)
├── frontend/         # lab-ui
├── infra/            # Docker Compose, Toxiproxy, Prometheus · Grafana 설정
└── docs/             # 계획 문서 (기능 상세 명세, 시나리오 후보, 로드맵, 마일스톤)
    └── deliverables/ # 산출물 (결정 기록, 실험 결과 보고서, 실행 가이드 등)
```

초안이다. 플랫폼과 시나리오를 나누는 기준과 시나리오 계약은 [기능 상세 명세 §7.1](docs/features.md#71-코드-구조와-배포-단위)에 있다.
