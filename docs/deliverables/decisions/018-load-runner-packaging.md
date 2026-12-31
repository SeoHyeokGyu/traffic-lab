# 018. 부하 코드를 묶는 방식과 `load-runner` 배치

- 상태: 결정
- 관련: [결정 기록 017](017-load-generator-virtual-threads.md), [004](004-platform-target-db.md), [기능 상세 명세 §7.1](../../features.md#71-코드-구조와-배포-단위)(모듈 규칙), [마일스톤 M2](../../milestones.md) B, [M3](../../milestones.md) A

## 결정

시나리오의 가상 사용자 코드를 `load-runner`에 어떻게 싣고, `load-runner`를 어디에 두는지 정한다.

**모듈**

| 모듈 | 하는 일 | 담당 |
| --- | --- | --- |
| `platform/load-runner-api/` | 작은 SPI. 가상 사용자 하나가 하는 일을 쓰는 시나리오 인터페이스, 계측되는 HTTP 호출기, 실행 컨텍스트(`runId`, 설정) | B |
| `platform/load-runner/` | 실행 앱. 열린 · 닫힌 모델 스케줄링, 1초 단위 집계, 제어 API(시작 · 일시 정지 · 중단) | B |
| `scenarios/<시나리오>/load/` | 가상 사용자 시나리오 코드. Gradle 모듈이며 `load-runner-api`만 참조한다 | 시나리오 담당(5.1 A, 5.2 B, 5.3 C) |

측정 정확도(지연의 시작 시각, 분류 기록, 집계)는 한 사람이 책임져야 해서 SPI와 실행 앱을 모두 B가 맡는다. 시나리오 `load` 모듈은 그 시나리오의 대상 서비스와 같은 담당이 쓴다.

**싣는 방식**

- `load-runner`는 빌드할 때 각 시나리오의 `load` 모듈을 `runtimeOnly`로 묶는다.
- 실행할 때는 시나리오 id(manifest의 id와 같다)로 `ServiceLoader`가 구현을 찾는다. 실행 중에 jar를 따로 불러오지 않는다.
- 시나리오 코드는 HTTP 호출을 SPI의 호출기로만 한다. 응답 분류는 시나리오 코드가 정하고, 호출기가 그 분류를 지연과 함께 기록하며(초당 요청 수를 고정하면 가상 사용자의 첫 요청은 예정 시각부터, 이어지는 요청은 실제 전송 시각부터 잰다. 결정 017), `load-runner`가 1초 단위 히스토그램으로 집계한다. 분류 표시 형식은 SPI의 일부이며 B가 정한다.
- 모듈 규칙은 "시나리오 모듈은 `scenario-contract`와 `load-runner-api`만 참조한다"로 바뀐다. `load-runner`는 대상 서비스 모듈을 참조하지 않는다.
- "플랫폼 모듈은 시나리오 모듈을 참조하지 않는다"는 규칙의 예외는 하나뿐이다. `load-runner`가 `scenarios/*/load`를 `runtimeOnly`로 묶는다.

**배치**

- `load-runner`는 대상 서비스와 따로 자기 컨테이너를 쓰고 CPU · 메모리 상한을 고정한다. 부하 생성기 포화 확인(CPU 80%)은 이 상한을 기준으로 한다.
- Docker 네트워크 `load`와 `control`을 따로 둔다. `load`에는 `load-runner`와 부하용 `gateway`만, `control`에는 `experiment-service`와 `load-runner`만 넣는다.
- `load-runner`는 `load`와 `control`에만 붙고 기본 네트워크에는 붙지 않는다. 그래서 플랫폼 DB, 대상 DB, Redis, Kafka, Toxiproxy, Eureka, Config, 대상 서비스(부하용 Gateway를 거치지 않는 직접 호출)에는 닿지 않는다. 마일스톤 M3 A의 "부하 생성기는 `load` 네트워크의 부하용 Gateway(`gateway:8080`)만 호출할 수 있고, 다른 컨테이너에는 닿지 않음"을 이렇게 만족한다.
- 기본 네트워크에 없으므로 `load-runner`는 Config Server와 Eureka를 쓰지 않는다. 설정은 환경 변수로 받고(이름은 아래 확정 목록) Eureka에 등록하지 않는다. Prometheus도 `load-runner`를 수집하지 않는다. 자기 지표(CPU 등, 생성기 포화 판단용)는 1초 집계에 실어 `control`로 `experiment-service`에 보낸다.
- 부하용 `gateway`는 `load`와 기본 네트워크에 모두 붙는다(Eureka로 대상 서비스를 찾아야 한다). 그래서 `gateway`의 관리 포트 9090도 `load`에서 닿는다. 이 포트는 health, info, prometheus만 내보내므로 받아들인다.
- 부하 대상은 Gateway뿐이다. Docker DNS의 `gateway:8080`으로 부르고 Eureka로 찾지 않는다.
- `experiment-service` → `load-runner` 제어는 `control` 네트워크로 간다.
- 배포: Compose 서비스 하나를 더하면 된다. 배포 스크립트가 `compose config --services`로 서비스 목록을 구해 빌드한다. 이미지는 `traffic-lab/load-runner:<커밋>`이다.

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| 빌드 때 묶고 `ServiceLoader`로 찾기 (채택) | 컨테이너 하나, 클래스로더 하나로 끝난다. 시나리오 코드가 컴파일 때 SPI 계약을 검사받는다 | 시나리오 부하 코드를 바꾸면 `load-runner` 이미지를 다시 빌드한다 |
| 시나리오마다 부하 이미지를 따로 | 시나리오끼리 완전히 갈라진다 | 실행마다 컨테이너를 띄우고 내려야 해 Docker 소켓 권한이 필요하다. [§9 #11](../../features.md#9-결정-필요-사항)과 같은 문제다 |
| 실행 중에 jar를 불러오기 | 이미지를 다시 빌드하지 않아도 된다 | 클래스로더 격리와 버전 맞추기가 필요한데, 시나리오는 셋뿐이라 값어치가 없다 |
| `experiment-service` 안에서 부하 생성 | 서비스가 하나 줄어든다 | 부하 CPU가 플랫폼의 SSE · 저장과 섞인다 (결정 010) |

## 이유

- 시나리오가 셋뿐이라 빌드 때 묶는 비용(이미지 재빌드)이 작다.
- 호출기를 한 곳에 두어야 시나리오마다 지연 측정이나 분류 기록 방식이 달라지지 않는다(결정 017의 지연 시작 시각 규칙). 분류를 정하는 것만 시나리오 코드의 몫이다.
- 측정 정확도를 B 한 사람이 맡아야 어긋났을 때 책임과 고칠 곳이 하나다.
- 부하 생성기가 자기 상한 안에서 돌아야 생성기 포화를 지표로 판단할 수 있다.
- `load`와 `control` 네트워크로 `load-runner`가 닿는 곳이 Gateway(부하)와 `experiment-service`(제어) 둘로 좁아져, 부하가 플랫폼 DB, Redis, Eureka, Config를 건드릴 수 없다.

## 덧붙임: Compose 구성

- 부하용 Gateway는 따로 띄우지 않고 기존 `gateway`를 `load`에도 붙인다. 따로 띄워도 Eureka 때문에 기본 네트워크에 붙어 관리 포트 9090이 `load`에서 닿는 것은 같고, 메모리만 더 든다(결정 019).
- `load`와 `control`은 `internal` 네트워크다. 밖(인터넷)으로 나가지 못한다.
- `gateway`와 `experiment-service`는 IP 두 개를 가진다. Eureka에 `load` · `control` 쪽 IP가 등록되면 Prometheus가 수집하지 못하고 Gateway 라우팅도 깨진다. 기본 네트워크의 서브넷을 Compose에 고정하고(`10.201.0.0/24`), Config의 공통 설정 `spring.cloud.inetutils.preferred-networks`로 그 서브넷의 IP를 고른다.
- `load-runner` 서비스는 기본으로 뜬다(아래 변경 기록). 환경 변수 이름은 아래처럼 확정했고, `load-runner`는 이 이름으로 설정을 읽는다.
- 환경 변수: `LOAD_TARGET_BASE_URL`(부하 대상, `http://gateway:8080`), `CONTROL_PORT`(`experiment-service`가 제어 API를 부르는 포트), `EXPERIMENT_SERVICE_URL`(1초 집계를 보낼 곳).

## 다시 볼 조건

시나리오가 늘어 이미지 재빌드가 부담이 되거나, 시나리오 코드를 서버에서 바로 바꿔야 할 일이 생기면 다시 본다.

## 변경 기록

- 3주차 (PR #27): `load-runner` 모듈이 생겨 profile을 빼고 기본으로 띄운다. 처음에는 모듈이 생길 때까지 profile `load-runner`로 꺼 두었다.
- 3주차 (2026-12-19): 네트워크가 둘인 컨테이너가 기본 네트워크 IP로 등록되게 하던 Compose `priority`가 듣지 않았다. `experiment-service`가 `control` 쪽 IP로 등록돼 Prometheus 수집이 시간 초과로 실패했다. 기본 네트워크 서브넷을 고정하고 `preferred-networks`로 고르는 방식으로 바꿨다.
- 2026-12-28 (PR #65): `platform/load-runner`가 `:platform:scenario-contract`의 `LoadMode`, `LoadShape`, `Phase` enum을 직접 참조하도록 변경했다(`load-runner-api` 및 `scenarios/*/load`는 기존대로 `load-runner-api`만 참조).
