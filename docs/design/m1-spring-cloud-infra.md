# M1 Spring Cloud 인프라 설계

> 상태: 초안 (팀 검토 후 확정)
> 대상: [마일스톤 M1](../milestones.md#m1-설계--인프라-12주차) A의 첫 항목
> "Gateway · Eureka · Config가 서버에 배포됨. 샘플 서비스 하나가 Eureka에 등록되고 Config에서 설정을 받아 Gateway를 거쳐 응답함"

## 1. 목적

세 명이 M2부터 각자 시나리오 서비스를 붙일 수 있는 바탕을 만든다.
새 서비스는 Config 주소 하나만 알면 설정을 받고 Eureka에 등록되며, Gateway 라우트 한 줄로 부하 경로에 들어가야 한다.
샘플 서비스는 이 흐름이 서버에서 실제로 도는지 보여주는 확인용이자, 시나리오 서비스를 만들 때 복사해 쓰는 본보기다.
시나리오 대상 서비스를 붙이는 방법은 [대상 서비스를 붙이는 방법](target-services.md)에 있다.

## 2. 범위

**하는 것**
- Eureka 서버, Config 서버, Gateway, 샘플 서비스 네 개를 Gradle 멀티모듈로 만들고 서버에 Docker Compose로 띄운다.
- 샘플 서비스가 Config에서 받은 값을 Gateway 경유 응답에 담는다.
- 네 서비스 모두 Prometheus 형식 지표를 내부 포트로 노출한다 (M1 항목 "Prometheus가 샘플 서비스의 지표를 수집함"이 기대는 부분).

**하지 않는 것**
- CI/CD 자동 배포: A의 다음 항목이다. 이번에는 서버에서 직접 빌드해 띄운다. 이후 GitHub Actions가 SSH로 배포 스크립트를 부르는 자동 배포를 붙였고, 2026-12-19부터는 같은 Dockerfile로 CI에서 빌드해 GHCR에서 받는다([결정 기록 013](../deliverables/decisions/013-deploy-build-on-server.md)).
- 플랫폼 API 진입점: 별도 진입점으로 정했고([결정 기록 003](../deliverables/decisions/003-platform-api-entry.md)) 구성은 A의 별도 항목이다. 이 설계는 Gateway에 플랫폼 API 라우트를 넣지 않고, Gateway를 서버 밖에 열지 않는다.
- 설정 실시간 반영(`/actuator/refresh`, Bus): M1은 기동할 때 한 번 읽는다.
- DB, Redis, Kafka 등 데이터 저장소: M1의 별도 Compose 항목이다.
- 인증: §4.11은 M2 이후다.

**실패로 보는 것:** 서버 밖에서 Eureka 화면, Config 서버, 부하용 Gateway에 바로 접속할 수 있으면, 다른 항목을 모두 만족해도 완료로 보지 않는다. Config에는 이후 허용 목록(§4.11)이 들어간다.

## 3. 버전

**정함:** Java 25, Spring Boot 4.2.x, Spring Cloud 2026.0.x ([결정 기록 001](../deliverables/decisions/001-spring-versions.md)). 아래는 결정할 때 본 자료다.

2026-11 기준으로 확인한 사실:
- Spring Cloud 2025.1.x는 Boot 4.0.x, 그리고 2025.1.2부터 4.1.x를 지원한다 ([호환 표](https://spring.io/projects/spring-cloud)).
- Spring Cloud 2026.0.0은 2026-11-20에 GA가 됐고 Boot 4.2.0 기준이다. Config, Gateway, Eureka의 보안 수정이 함께 들어갔다. 2025.1.x에도 같은 수정이 나왔는지는 발표에 없다 ([발표](https://spring.io/blog/2026/11/20/spring-cloud-2026-0-0-has-been-released/)).

| 안 | 구성 | 판단 |
| --- | --- | --- |
| 1 (채택) | Java 25, Spring Boot 4.2.x, Spring Cloud 2026.0.x | 이 설계가 쓰는 Gateway, Eureka, Config의 보안 수정이 들어 있다. 16주 동안 지원이 이어지는 최신 트레인이다. 출시 직후라 서드파티 라이브러리 호환을 먼저 만날 수 있다 |
| 2 | Java 25, Spring Boot 4.1.x, Spring Cloud 2025.1.x 최신 패치 | README의 Boot 4.1(팀이 써 본 버전)과 맞는다. 위 보안 수정이 이 줄에 나왔는지 확인한 뒤에 고른다 |

정확한 패치 버전은 스캐폴드할 때 [Spring Cloud 릴리스 페이지](https://spring.io/projects/spring-cloud)에서 확인한다.

## 4. 모듈

[§7.1 코드 구조](../features.md#71-코드-구조와-배포-단위)를 따른다. 굵게 표시한 두 모듈은 §7.1 트리에 없던 것으로, 이 설계에서 추가한다.

```
traffic-lab/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle/libs.versions.toml        # Boot, Cloud 버전을 여기서만 정한다
├── buildSrc/                        # 공통 컨벤션 플러그인 (Java 25, Boot, Cloud BOM, actuator, prometheus)
├── platform/
│   ├── discovery-server/            # 추가. Eureka 서버
│   ├── config-server/               # 추가. Config 서버
│   └── gateway/                     # Spring Cloud Gateway (WebFlux)
├── scenarios/
│   └── sample/
│       └── services/sample-service/ # 샘플. 시나리오가 아니며 manifest가 없다
└── infra/
    ├── compose.yaml                 # include만 한다
    ├── compose.platform.yaml        # A 담당. 이 문서의 네 서비스
    ├── compose.datastores.yaml      # DB, Redis, Kafka, Toxiproxy, Prometheus
    ├── docker/spring-service.Dockerfile
    └── config-repo/                 # Config 서버가 읽는 설정 파일
```

- 샘플 서비스는 지우지 않고 둔다. 인프라 확인 대상이고, 시나리오 서비스의 본보기이며, Prometheus 수집 확인 대상이다.
  `scenarios/` 아래에 두어 모듈 의존 규칙(§7.1)을 그대로 따른다. `manifest`가 없으므로 시나리오 목록(§4.12)에는 나오지 않는다.
- Compose는 A의 산출물이다. 영역별로 파일을 나눠 `include`한다. 루트 `compose.yaml`은 `include`만 한다.

## 5. 서비스 구성

| Compose 서비스 | 모듈 | 포트 | 서버 밖 노출 | 설정 출처 |
| --- | --- | --- | --- | --- |
| `discovery-server` | `platform:discovery-server` | 8761 | 안 함. `127.0.0.1:8761`에만 바인딩 | 자기 `application.yml` |
| `config-server` | `platform:config-server` | 8888 | 안 함. `127.0.0.1:8888`에만 바인딩 | 자기 `application.yml` |
| `gateway` | `platform:gateway` | 8080 | 안 함. `127.0.0.1:8080`에만 바인딩. 부하는 서버 안의 `load-runner`만 보낸다 | Config |
| `sample-service` | `scenarios:sample:services:sample-service` | 8080 | 안 함. 호스트 포트 없음 | Config |

M1에서는 서버 밖에 여는 포트가 없다. 공개 포트는 이후 플랫폼 진입점(`edge`) 하나뿐이다.
모든 서비스는 관리 포트를 9090으로 분리한다(`management.server.port`). 9090은 어떤 서비스도 호스트에 열지 않는다.
이렇게 하면 Gateway 포트로 actuator가 노출되지 않는다.

### 5.1 Eureka 서버

- 한 대로 띄운다. 자기 자신은 등록하지 않고 레지스트리도 가져오지 않는다.
- Config 서버에 기대지 않는다(서로 기다리는 순환을 피한다).
- 임대 갱신 주기 같은 값은 기본값으로 둔다. 기본값에서는 새 인스턴스가 Gateway에 보이기까지 수십 초 걸린다.
  인스턴스 수를 바꿔 가며 하는 실험에서 이 시간이 문제가 되면 그때 조정한다.

### 5.2 Config 서버

- `native` 프로파일로 `infra/config-repo/`를 컨테이너에 마운트해 읽는다. 저장소가 이미 git이라 설정 변경 이력은 커밋으로 남는다.
  Git 백엔드는 서버가 GitHub에 접근할 자격 증명이 필요해 M1에서는 쓰지 않는다.
- Config 서버는 Eureka에 등록하지 않는다. 클라이언트는 고정 주소 `http://config-server:8888`로 찾는다(Config 우선 방식).
- 인증은 M1에서 두지 않고, 네트워크로 막는다(서버 밖 노출 안 함). 허용 목록(§4.11)을 넣을 때 인증 방식을 다시 정한다.

`config-repo/` 파일:

| 파일 | 내용 |
| --- | --- |
| `application.yml` | 모든 클라이언트 공통: Eureka 주소 `http://discovery-server:8761/eureka`, 관리 포트 9090, `health`·`info`·`prometheus` 노출 |
| `gateway.yml` | 라우트 |
| `sample-service.yml` | `sample.greeting` 값 |

### 5.3 Gateway

- WebFlux 판을 쓴다([결정 기록 002](../deliverables/decisions/002-gateway-webflux.md)). 이 결정에 기대는 것: 스타터 `spring-cloud-starter-gateway-server-webflux`, 설정 접두어 `spring.cloud.gateway.server.webflux.*`.
- 라우트는 Config(`gateway.yml`)에 둔다. `/sample/**` → `lb://sample-service`, 앞의 `/sample`을 떼고 넘긴다.
  예전 키 `spring.cloud.gateway.routes`가 아니라 `spring.cloud.gateway.server.webflux.routes` 아래에 적는다 ([Gateway WebFlux 설정](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/configuration.html)).

  ```yaml
  spring:
    cloud:
      gateway:
        server:
          webflux:
            routes:
              - id: sample
                uri: lb://sample-service
                predicates:
                  - Path=/sample/**
                filters:
                  - StripPrefix=1
  ```
- 디스커버리 자동 라우트는 끈다. 무엇이 부하 경로에 들어가는지 라우트 목록만 보면 알 수 있게 한다.
- 플랫폼 API 라우트는 넣지 않는다(§9 #10, 제어 경로와 부하 경로 분리).

### 5.4 샘플 서비스

- `GET /hello` → `{"greeting": "<sample.greeting>", "instance": "<호스트 이름>"}`
  - `greeting`으로 Config에서 값을 받았는지, `instance`로 Gateway가 여러 인스턴스에 나눠 보내는지 확인한다.
- `spring.config.import=configserver:http://config-server:8888`, `fail-fast` 켬. Config를 못 받으면 바로 종료하고 Compose가 다시 띄운다.
  `optional:`을 붙이지 않는다. 붙이면 Config 없이도 떠서 "Config에서 받음"을 확인할 수 없다.
- Compose profile `sample`로만 뜬다. 시나리오 서비스와 같은 방식(§7.1 대상 서비스 기동)이다.

## 6. 지표

- 네 서비스 모두 `micrometer-registry-prometheus`를 넣고 `http://<서비스>:9090/actuator/prometheus`로 노출한다. 컨벤션 플러그인에 넣어 이후 시나리오 서비스도 자동으로 갖게 한다.
- 지표에 `application` 태그(서비스 이름)를 붙인다.
- Prometheus는 수집 대상을 `eureka_sd_configs`로 찾고, 각 서비스가 Eureka 메타데이터 `management.port`로 관리 포트를 알린다(공통 설정). 인스턴스를 늘려도 설정을 바꾸지 않는다(`infra/prometheus/prometheus.yml`).

## 7. 빌드와 배포

- Dockerfile 하나(`infra/docker/spring-service.Dockerfile`)를 모든 서비스가 같이 쓴다. 빌드 인자로 모듈 경로를 받는다.
  JDK 이미지에서 Gradle로 빌드하고, JRE 이미지(Java 25, ARM 지원)로 실행한다.
- M1 배포: 서버에서 저장소를 받아 `docker compose --profile sample up -d --build`. ARM 서버에서 직접 빌드하므로 아키텍처 문제가 없다.
- 이후 CI/CD: 처음에는 서버에서 빌드했고, 2026-12-19부터 GitHub Actions가 ARM 러너에서 이미지를 빌드해 GHCR에 올리고 서버는 받기만 한다([결정 기록 013](../deliverables/decisions/013-deploy-build-on-server.md) 변경 기록). Compose 파일에 `build`와 `image`를 같이 적어 두어, 개발자는 같은 파일로 직접 빌드한다.
- 기동 순서: `discovery-server`와 `config-server`가 정상(health)이 된 뒤 `gateway`와 `sample-service`를 띄운다. 재시작 정책은 `on-failure`.
- 자원 상한: 측정 원칙(README)에 따라 네 컨테이너 모두 CPU · 메모리 상한을 둔다. JVM은 `-XX:MaxRAMPercentage`로 컨테이너 메모리에 맞춘다.
  컨테이너당 메모리 512MB, CPU 0.5개로 시작한다. **이 수치는 추측이며** M2 기준 측정에서 다시 정한다([로드맵 §6](../roadmap.md#6-일정-위험) 서버 메모리 위험, §9 #8).
- 서버 방화벽(OCI 보안 목록)은 M1에서 SSH만 연다. 진입점이 생기면 그 포트를 추가한다.

## 8. 확인 방법

[M1 점검 방법](../milestones.md#m1-설계--인프라-12주차)의 "서버에 접속해 Eureka 화면을 확인한다"는 SSH 터널로 한다.

| # | 확인할 것 | 방법 | 기대 결과 |
| --- | --- | --- | --- |
| 1 | Eureka 등록 | `ssh -L 8761:127.0.0.1:8761 <서버>` 후 브라우저로 `http://localhost:8761` | `GATEWAY`, `SAMPLE-SERVICE`가 UP |
| 2 | Config 제공 | 서버에서 `curl -s localhost:8888/sample-service/default` | `sample.greeting` 값이 보임 |
| 3 | Gateway 경유 응답 | 서버에서 `curl localhost:8080/sample/hello` | `greeting`이 2번 값과 같음 |
| 4 | 값이 Config에서 옴 | `config-repo/sample-service.yml`의 값을 바꾸고 `docker compose restart sample-service` 후 3번 반복 | 바뀐 값이 나옴 |
| 5 | 로드밸런싱 | `docker compose --profile sample up -d --scale sample-service=2` 후 3번을 여러 번 | `instance`가 번갈아 나옴 (Eureka 반영에 수십 초) |
| 6 | 지표 노출 | `docker compose exec gateway curl -s sample-service:9090/actuator/prometheus` | `jvm_`, `http_server_requests` 지표가 나옴. 이후 Prometheus 화면에서 대상이 UP |
| 7 | 외부 차단 | 서버 밖에서 `curl http://<서버>:8080`, `:8761`, `:8888`, `:9090` | 모두 연결 안 됨 |

1~4, 7번을 통과하면 M1 A 첫 항목을 체크한다. 5번은 이후 인스턴스 수 실험의 바탕이라 같이 확인한다. 6번은 Prometheus 항목과 함께 체크한다.

## 9. 구현하는 사람이 정할 것

- 패키지 이름, 컨벤션 플러그인의 세부 구성
- health 확인 방식 (JRE 이미지에 `curl`이 없으면 설치하거나 다른 방법을 쓴다)
- `sample.greeting`의 실제 문구, 로그 형식
