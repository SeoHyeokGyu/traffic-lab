# 요청 경로와 구간

> 상태: 초안 (팀 검토 후 확정)
> 결정 근거는 [결정 기록 003](../deliverables/decisions/003-platform-api-entry.md)(진입점), [004](../deliverables/decisions/004-platform-target-db.md)(DB 분리), [018](../deliverables/decisions/018-load-runner-packaging.md)(`load-runner` 배치)에 있다.
> 결정 기록에 없는 세부는 팀 검토 후 확정한다.

## 전체 그림

```
                   서버 밖 (인터넷)
                        │
                        ▼  공개 포트는 이것 하나
              ┌──────────────────┐
              │ edge             │  리버스 프록시
              └──────────────────┘
               │                │
         /     ▼          /api/**▼
   프런트엔드 정적 파일   experiment-service ── 플랫폼 DB
                                │
                                │ 실행 지시 (`control` 네트워크)
                                ▼
                           load-runner
                                │ 부하 (`load` 네트워크)
  ── 서버 안 (내부 전용) ────────┼────────────────────
                                ▼
                      gateway (부하용, gateway:8080)
                                │ lb://
                                ▼
                       대상 서비스 ── 대상 DB
```

| 경로 | 지나는 곳 | 공개 |
| --- | --- | --- |
| 화면, 플랫폼 API (실행, 취소, 킬 스위치, SSE) | 1 → 2, 1 → 3 → 4 | 공개 (출시 전에는 로그인 프록시 뒤) |
| 부하 | 5 → 6 → 7 → 8 | 서버 안에서만 |
| Eureka, Config, 관리 포트 9090 | 9 | SSH 터널로만 확인 |

## 1. 인터넷 → `edge`

- 브라우저의 모든 요청이 들어오는 곳이며, 서버에서 유일하게 공개하는 포트다. 공개 전까지는 앞단의 Caddy와 로그인 프록시(VoidAuth)가 팀원만 들여보낸다([결정 기록 012](../deliverables/decisions/012-edge-domain-nginx.md)).
- 경로만 보고 정적 파일(2)이나 플랫폼 API(3)로 넘긴다. 비즈니스 로직은 두지 않는다.
- TLS는 공유 서버에서는 앞단 Caddy가 끝내고 인증서도 Caddy가 받는다. 전용 서버로 옮기면 `edge`가 끝낸다(결정 019에 따라 옮길 계획은 없다). 안쪽은 서버 내부 네트워크라 평문 HTTP로 둔다. 패스키 로그인(결정 011)은 HTTPS가 있어야 동작한다.
- `/` 정적 파일과 `/api/**` 외에는 넘기지 않는다. 이 길로는 부하용 Gateway, Eureka, Config에 닿지 않는다.
- 프록시는 nginx, 도메인은 sslip.io의 `<서브도메인>`으로 시작한다. certbot(Let's Encrypt)은 전용 서버로 옮기면 붙인다(결정 019에 따라 옮길 계획은 없다. [결정 기록 012](../deliverables/decisions/012-edge-domain-nginx.md)).

## 2. `edge` → 프런트엔드 정적 파일

- Vite가 빌드한 HTML, JS, CSS를 별도 서버 없이 `edge`(nginx)가 직접 내준다. 빌드 결과는 `edge` 이미지에 들어가므로 프런트엔드 배포는 CI가 `edge` 이미지를 다시 빌드해 GHCR에 올리고 서버가 받아 띄우는 것이다([결정 기록 013](../deliverables/decisions/013-deploy-build-on-server.md)).
- 화면 경로(S-01 ~ S-10)는 브라우저 라우팅이 처리한다. 모르는 경로는 `index.html`을 돌려줘야 새로고침해도 깨지지 않는다.

## 3. `edge` → `experiment-service`

- 실험 설정 · 실행 · 취소, 결과와 이력, 비교, 녹화, 관리자 기능(§4)이 지나간다.
- 킬 스위치와 취소는 과부하 중에도 이 구간이 살아 있어야 한다. 이 구간을 부하 경로와 나눈 핵심 이유다.
- 실시간 지표 SSE(§4.3)는 연결을 오래 유지한다. `edge`에서 응답 버퍼링을 끄고(`proxy_buffering off`) 유휴 타임아웃을 길게 잡아야 차트가 멈추지 않는다.
- 인증(§4.11)은 `experiment-service`가 세션 쿠키로 직접 검사한다. `edge`는 쿠키를 그대로 넘긴다.
- Eureka를 쓰지 않고 고정 주소로 찾는다. 플랫폼 서비스는 인스턴스가 하나라 디스커버리가 필요 없다.

## 4. `experiment-service` → 플랫폼 DB

- 실행 이력과 상태, 결과, 1초 단위 지표 시계열, 녹화 표시, 허용 목록, 프리셋, 이벤트 로그를 저장한다.
- 실험 중에도 1초마다 쓴다. 대상 DB와 인스턴스를 나눠, 대상이 포화돼도 저장이 밀리지 않고 측정값에도 섞이지 않는다(결정 004).
- 초기화하지 않는다. 결과 이력이 쌓이는 곳이다.

## 5. `experiment-service` → `load-runner`

- 실행, 일시 정지, 중단 지시와 부하 설정(부하 모양, 초당 요청 수, 시간)이 지나간다. `control` 네트워크로 가며, 이 네트워크에는 `experiment-service`와 `load-runner`만 있다.
- `load-runner`는 자기 컨테이너에 CPU · 메모리 상한을 두고, `control`과 `load` 네트워크에만 붙는다. 기본 네트워크에는 붙지 않는다(결정 018). 그래서 Config · Eureka를 쓰지 않고 설정은 환경 변수로 받는다.
- PREPARING에서 대상 서비스의 `prepare`를 부른 뒤, RUNNING에 들어가며 부하 생성을 시작한다.
- 취소, 킬 스위치, 자동 중단(메모리 90% 3초 지속)은 모두 이 구간으로 부하 생성을 멈춘다.
- `load-runner`가 집계한 요청 지표(TPS, 지연, 응답 분류별 건수)는 지표 수집으로 넘어간다. 수집 경로는 [결정 기록 007](../deliverables/decisions/007-metrics-path.md)에서 정했다.

## 6. `load-runner` → 부하용 `gateway`

- 시나리오가 흉내 내는 실제 사용자 요청(좌석 선택, 청약 접수, 주문 등)이 지나간다.
- Docker DNS 이름 `gateway:8080`으로 부른다. Eureka로 찾지 않는다. `load` 네트워크에는 `load-runner`와 부하용 `gateway`만 있다. `load-runner`는 플랫폼 DB, 대상 DB, Redis, Kafka, Toxiproxy, Eureka, Config, 대상 서비스(Gateway를 거치지 않는 직접 호출)에 닿지 않는다. `gateway`의 관리 포트 9090은 `load`에서도 닿지만 health, info, prometheus만 내보내므로 받아들인다(결정 018). `load`와 `control`은 `internal` 네트워크라 밖(인터넷)으로도 나가지 못한다.
- `127.0.0.1`과 내부 네트워크에서만 받는다. 부하는 서버 안의 `load-runner`만 보내므로, 실행 상한 · 대기열 · 킬 스위치를 건너뛴 부하가 들어올 수 없다.
- 입장 토큰 검증(5.1), 상관관계 ID와 `runId` 부착, rate limit(P1, 토큰 버킷)을 맡길 계획이며 **넷 다 아직 구현하지 않았다.** 지금은 라우팅과 `/internal/**` 차단만 한다. 5.1은 부하 시나리오가 `X-Run-Id` 헤더를 직접 보낸다.
- Gateway 설정 자체가 실험 조건이다. 플랫폼 요청이 섞이지 않아 측정값이 깨끗하다.

## 7. `gateway` → 대상 서비스

- 라우트는 Config(`gateway.yml`)에 두고 `lb://<서비스>`로 Eureka에서 인스턴스를 찾는다. 예: `/sample/**` → `lb://sample-service`.
- 인스턴스를 늘리면 Eureka 등록 후 나눠 보낸다. 기본 설정에서는 새 인스턴스가 보이기까지 수십 초 걸리며, 인스턴스 수 실험에서 문제가 되면 조정한다.
- 실험 중인 시나리오의 대상 서비스만 Compose profile로 띄운다.

## 8. 대상 서비스 → 대상 DB, 외부 호출

- 대상 DB는 시나리오마다 스키마(`ticketing`, `subscription`, `delivery`)를 나누고, 계정도 자기 스키마 권한만 준다(결정 004).
- 실험마다 `prepare` · `reset`으로 비우고 다시 채운다. 자원 상한을 바꾸면 재시작한다.
- 5.3은 `delivery-service` → Toxiproxy → `external-mock` 순서로 지나간다. 장애는 `experiment-service`가 Toxiproxy API로 켜고 끈다.
- Redis(5.1)와 Kafka(5.2)도 서버 안에서만 접근한다.

## 9. 옆길: Eureka, Config, 지표

| 구간 | 내용 |
| --- | --- |
| 서비스 → Config | 처음 뜰 때 `http://config-server:8888`에서 설정을 받는다. 못 받으면 종료하고 다시 뜬다 |
| 서비스 → Eureka | 등록과 갱신. Gateway는 여기서 인스턴스 목록을 받는다 |
| Prometheus → 각 서비스 9090 | `/actuator/prometheus`로 서버 쪽 지표(CPU, 커넥션 풀 등)를 수집한다. 9090은 어디에도 공개하지 않는다 |
| `load-runner` (예외) | Config · Eureka를 쓰지 않고 Prometheus도 수집하지 않는다. 설정은 환경 변수로 받고, 자기 CPU 등 지표는 1초 집계에 실어 `control`로 `experiment-service`에 보낸다 |
| 사람 → Eureka · Config · Grafana | SSH 터널로만 접근한다 |

## 남은 위험

구간은 네트워크로 나눴지만 같은 VM이라 CPU와 디스크는 같이 쓴다.
`edge`, `experiment-service`, 플랫폼 DB에도 상한을 두고, 부하용 쪽 상한이 이들을 굶기지 않는지 M2 기준 측정에서 확인한다([로드맵 §6](../roadmap.md#6-일정-위험)).
