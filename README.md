# Traffic Lab

> 대용량 트래픽이 몰리는 상황을 화면에서 골라 실행하고, 전략별 결과를 실시간 그래프로 비교하는 MSA 실험 플랫폼

![Status](https://img.shields.io/badge/Status-설계%20단계-lightgrey.svg)
![Java](https://img.shields.io/badge/Java-25-orange.svg)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen.svg)
![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-Gateway%20·%20Eureka%20·%20Config-6DB33F.svg)
![Kafka](https://img.shields.io/badge/Kafka-event--driven-black.svg)

**📄 기능 상세 명세**: [docs/features.md](docs/features.md)

**📋 시나리오 후보 (검토 중)**: [docs/scenario-candidates.md](docs/scenario-candidates.md)

**🧩 시나리오 모듈과 도메인 템플릿 (초안)**: [docs/scenario-modules.md](docs/scenario-modules.md)

---

## 왜 만드는가

"대기열을 넣었더니 빨라졌다", "낙관적 락이 더 낫다" 같은 말은 흔하지만, 같은 조건에서
직접 부하를 걸어 수치로 비교해 본 경험은 드물다. Traffic Lab은 실제 서비스를 운영하는 대신
**트래픽이 몰리는 상황 자체를 재현하는 실험실**이다.

1. 화면에서 시나리오(대기열, 재고 동시성, 분산 트랜잭션 등)를 고른다.
2. 전략과 부하 크기, 장애 조건을 정한다.
3. 실행하면 TPS, p99 지연, 에러율, 정합성 지표가 실시간으로 그려진다.
4. 실행 결과를 나란히 놓고 전략 간 차이를 비교한다.

## 화면 개요

```
┌─ Traffic Lab ─────────────────────────────────────────┐
│ 시나리오: [대기열] [재고 동시성] [Saga] [서킷브레이커] [캐시] │
├───────────────────────────────────────────────────────┤
│ 전략:  ○ 대기열 없음  ● Redis 대기열  ○ 토큰 버킷           │
│ 부하:  동시 사용자 [5000]  증가 속도 [10초]  지속 [60초]      │
│ 장애:  □ DB 지연 200ms  □ PG 50% 실패                     │
│                                   [▶ 실험 실행]          │
├───────────────────────────────────────────────────────┤
│  TPS ▁▃▅▇▇▆   p99 지연 ▁▁▂▅▇   에러율 0.2%               │
│  대기열 길이 ▇▆▅▃▂▁   DB 커넥션 사용률 ▃▃▄▃                │
├───────────────────────────────────────────────────────┤
│ 실행 비교:  #12 대기열 없음  vs  #13 Redis 대기열            │
│   p99 3.2s → 0.4s   DB 부하 -78%   실패 12% → 0%          │
└───────────────────────────────────────────────────────┘
```

> 위 수치는 화면 구성을 보여주기 위한 예시이며 측정값이 아니다.

## 시나리오

### MVP (1인 1시나리오)

| 시나리오 | 비교할 전략 | 핵심 지표 | 담당 |
| --- | --- | --- | --- |
| 대기열 | 대기열 없음 / Redis 대기열 / 토큰 버킷 | p99 지연, DB 부하, 실패율 | A |
| 재고 동시성 | 락 없음 / 비관적 락 / 낙관적 락 / Redis Lua | 초과 판매 수, TPS | B |
| 분산 트랜잭션 | Saga 오케스트레이션 / 코레오그래피 + 결제 실패 주입 | 정합성 불일치 건수, 보상 완료 시간 | C |

### 확장 (13주차 이후, 여유가 있을 때)

시나리오는 1인 1개가 원칙이다. 아래는 담당을 정하지 않은 후보이며, 여유가 생기면 팀 합의로 고른다.

| 시나리오 | 비교할 전략 | 핵심 지표 |
| --- | --- | --- |
| 장애 전파 | 서킷브레이커 켬 / 끔 + 외부 API 지연 주입 | 장애 전파 범위, 회복 시간 |
| 캐시 | 캐시 없음 / look-aside / 스탬피드 방지 | DB 요청 수, 캐시 적중률 |
| 중복 요청 | 멱등성 없음 / 멱등키 | 중복 처리 건수 |
| Rate limit | 토큰 버킷 / 슬라이딩 윈도우 | 허용·거절 분포, 공정성 |

## 아키텍처

```mermaid
flowchart LR
    UI[lab-ui<br>시나리오 선택 · 실시간 차트 · 비교]
    GW[gateway<br>Spring Cloud Gateway]
    EXP[experiment-service<br>실험 실행 · 결과 저장]
    RUN[load-runner<br>부하 생성]
    MET[metrics-pipeline<br>지표 수집 → SSE]
    FAULT[fault-injector<br>Toxiproxy]

    subgraph Targets[시나리오 대상 서비스]
        Q[queue-service]
        INV[inventory-service]
        ORD[order-service]
        PAY[payment-mock]
    end

    UI --> GW --> EXP
    EXP --> RUN --> Targets
    EXP --> FAULT --> Targets
    Targets -- 지표 --> MET
    RUN -- 지표 --> MET
    MET -- SSE --> UI
    ORD <-- Kafka --> INV
    ORD <-- Kafka --> PAY
```

공통 인프라: Eureka(서비스 디스커버리), Spring Cloud Config(설정), Kafka(이벤트), Redis, PostgreSQL,
Prometheus · Grafana · Zipkin(관측).

## 서비스 구성 (예정)

| 서비스 | 역할 |
| --- | --- |
| `gateway` | 라우팅, 인증, rate limit, 상관관계 ID |
| `discovery` | Eureka 서버 |
| `config` | Spring Cloud Config 서버 |
| `experiment-service` | 실험 정의·실행·종료, 실행 이력과 결과 저장, 동시 실행 제어 |
| `load-runner` | 시나리오별 부하 생성 (k6 또는 가상 스레드 기반 자체 구현) |
| `metrics-pipeline` | Prometheus · Kafka에서 지표를 모아 실행 단위로 SSE 전송 |
| `fault-injector` | Toxiproxy로 지연·실패 주입 |
| `queue-service` | 대기열 시나리오 대상 |
| `inventory-service` | 재고 동시성 시나리오 대상 |
| `order-service` | 분산 트랜잭션 시나리오 대상 (Saga) |
| `payment-mock` | 실패율·지연을 조절할 수 있는 모의 PG |
| `lab-ui` | React 기반 실험 화면 |

## 기술 스택 (예정)

| 영역 | 기술 | 사용 이유 |
| --- | --- | --- |
| 백엔드 | Java 25 | 가상 스레드로 부하 생성, 대기열 순번 확인 같은 대량 동시 I/O를 스레드 풀 튜닝 없이 처리한다. 최신 LTS |
| | Spring Boot 4.1 | 팀이 Carix에서 사용한 최신 GA 버전. Micrometer 기반 지표·추적이 기본으로 통합된다 |
| | Gradle 멀티모듈 | 서비스 여러 개를 한 저장소에서 관리하고, `runId` 전파·이벤트 스키마 같은 공통 모듈을 모든 서비스가 같이 쓴다 |
| Spring Cloud | Gateway | 인증, 대기열 입장 토큰 검증, rate limit(토큰 버킷 전략), 상관관계 ID를 요청이 몰리는 앞단 한 곳에서 처리한다 |
| | Eureka | 서비스 인스턴스를 늘리거나 줄여도 주소 수정 없이 라우팅된다. 인스턴스 수를 바꿔가며 실험할 때 필요하다 |
| | Config | 전략별 설정값과 실행 상한을 재배포 없이 바꾸고, 어떤 설정으로 실행했는지 기록으로 남긴다 |
| | OpenFeign | 서비스 간 동기 호출을 인터페이스 선언만으로 작성하고, Resilience4j를 붙이기 쉽다 |
| | Resilience4j | 모의 PG 호출에 서킷브레이커·재시도·타임아웃을 적용한다(분산 트랜잭션 시나리오). 지원이 끝난 Hystrix를 대체하는 표준 |
| 메시징 | Kafka | Saga 단계 사이의 이벤트를 전달한다. 주문 ID를 파티션 키로 써서 주문 단위로 순서를 보장한다 |
| | Outbox 패턴 | DB 저장과 이벤트 발행을 한 트랜잭션으로 묶어 이벤트 유실을 막는다. "Outbox 끔" 기준선과 비교해 효과를 보여준다 |
| 저장소 | PostgreSQL | `SELECT ... FOR UPDATE`, 버전 컬럼 기반 낙관적 락 등 재고 시나리오의 락 전략을 그대로 실험할 수 있다. 서비스별 스키마로 데이터 소유권을 나누면서 VM 한 대의 자원을 아낀다 |
| | Redis | Sorted Set으로 대기열 순번, Lua 스크립트로 원자적 재고 차감, 카운터로 rate limit을 구현한다. 명령이 하나씩 순서대로 실행돼 동시성 처리가 단순하다 |
| 관측 | Micrometer Tracing + Zipkin | `runId`와 상관관계 ID로 서비스를 넘나드는 요청 경로를 추적하고, Saga 단계별 지연을 확인한다. Sleuth의 후속 |
| | Prometheus | 커넥션 풀, CPU 같은 서버 쪽 지표를 수집해 실험 결과에 함께 남긴다 |
| | Grafana | 개발 중 상세 분석용 대시보드. 사용자용 화면은 lab-ui가 맡는다 |
| 부하·장애 | k6 | 증가·유지 구간 같은 부하 모양을 스크립트로 정의하고 결과를 표준 형식으로 출력한다. 자체 구현과의 선택은 [결정 필요 사항](docs/features.md#9-결정-필요-사항) |
| | Toxiproxy | 애플리케이션 코드를 고치지 않고 네트워크 계층에서 지연·실패를 넣어 장애 조건을 똑같이 재현한다 |
| 프런트엔드 | React, TypeScript, Vite | 1초마다 바뀌는 실시간 차트 상태를 컴포넌트로 관리하고, 지표 스키마를 타입으로 백엔드와 맞춘다. Vite로 개발 서버가 빠르다 |
| 배포 | Docker Compose | VM 한 대에서 전체 구성을 재현하고, 컨테이너마다 CPU·메모리 상한을 고정한다(측정 원칙) |
| | GitHub Actions, OCI | Carix에서 쓰던 ARM 러너 빌드·배포 흐름을 재사용한다 |

버전은 스캐폴드 시점에 Spring Boot 4.1과 호환되는 Spring Cloud 릴리스 트레인으로 확정한다.

## 측정 원칙

- **상대 비교가 목적이다.** 단일 VM에서 부하 생성기와 대상 서비스가 자원을 나눠 쓰므로 절대 수치는
  환경에 따라 달라진다. 화면에 "같은 조건에서의 상대 비교"임을 표시한다.
- **자원을 고정한다.** 대상 서비스 컨테이너마다 CPU·메모리 상한을 고정하고, 실행마다 설정값을 결과와 함께 저장한다.
- **같은 실험을 반복한다.** 전략별로 최소 3회 실행해 중앙값과 편차를 함께 보여준다.

## 안전장치

공개된 화면에서 누구나 부하를 걸 수 있으면 서버를 공격하는 도구가 된다. 다음을 지킨다.

- 비로그인 방문자는 **녹화된 실험 결과 재생**만 가능하다.
- 실제 실행은 인증된 사용자만 가능하며, **한 번에 하나의 실험만** 돈다(나머지는 실험 대기열).
- 동시 사용자 수, 실행 시간에 상한을 둔다.
- 부하는 Docker 내부 네트워크 안에서만 발생하며 외부 주소로는 보내지 않는다.

## 역할 분담

세 명 모두 플랫폼·공통 작업 하나, 어려운 시나리오 하나, 화면 하나를 맡는다.

| 담당 | 플랫폼·공통 | 시나리오 | 화면 |
| --- | --- | --- | --- |
| A (플랫폼) | Gateway, Config, Discovery, 실험 실행기, 부하 생성기, 지표 파이프라인 | 대기열 | 실시간 차트 공통 컴포넌트 |
| B | 실험 결과 저장·비교 API | 재고 동시성 | 메인 화면 구조, 시나리오 선택 |
| C | 장애 주입 모듈 | 분산 트랜잭션 (Saga) | 실행 비교 리포트 |

각 시나리오의 설정 패널과 결과 패널은 시나리오 담당자가 만든다. B · C 배정은 팀 합의 후 확정한다.

## 일정 (16주, 최소 완료 기준 13주)

| 주차 | 단계 | 완료 기준 |
| --- | --- | --- |
| 1~2 | 설계 | 시나리오 명세, 지표 정의, API · 이벤트 스키마 합의 |
| 3~4 | 기반 | Gateway · Eureka · Config, CI/CD, 서비스 뼈대 배포 |
| 5~7 | MVP | 시나리오 1개를 화면에서 실행하고 실시간 차트 확인 (**1차 데모**) |
| 8~10 | 시나리오 완성 | MVP 시나리오 3개 모두 화면에서 실행·비교 가능 |
| 11~12 | 관측·검증 | 분산 추적, 대시보드, 전략별 반복 측정 결과 확보 |
| 13 | 안정화 | 안전장치, 녹화 재생 모드 (**최소 완료 기준**) |
| 14~16 | 마무리 | 확장 시나리오(선택), 문서, 블로그, 시연 영상 |

5~7주차 데모가 늦어지면 마감을 미루지 않고 범위를 줄인다. 13주차부터는 새 기능을 추가하지 않는다.

## 디렉터리 구조 (예정)

```
traffic-lab/
├── backend/          # Gradle 멀티모듈 (gateway, discovery, config, 각 서비스)
├── frontend/         # lab-ui
├── load/             # k6 스크립트
├── deploy/           # Docker Compose, Prometheus · Grafana 설정
└── docs/             # 설계 문서, 시나리오 명세, 실험 결과
```
