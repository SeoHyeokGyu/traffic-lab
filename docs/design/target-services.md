# 대상 서비스를 붙이는 방법

> 대상: [마일스톤 M2](../milestones.md) A의 "시나리오 대상 서비스를 Compose에 붙이는 방식" 항목
> 본보기: `ticketing-service`(5.1). 바탕은 [M1 Spring Cloud 인프라 설계](m1-spring-cloud-infra.md)다.

시나리오 대상 서비스는 모두 같은 방식으로 붙인다. 서비스 하나를 붙일 때 고치는 곳은 아래 다섯 군데다.

| # | 어디 | 무엇 |
| --- | --- | --- |
| 1 | `scenarios/<시나리오>/services/<서비스>/` | Gradle 모듈. `settings.gradle.kts`에 넣는다 |
| 2 | `infra/config-repo/<서비스>.yml` | 서비스 설정. 비밀번호는 넣지 않는다 |
| 3 | `infra/compose.scenarios.yaml` | `*target-service` 앵커로 Compose 서비스를 더한다 |
| 4 | `infra/.env` | DB 비밀번호. 계정은 `target-db`가 처음 뜰 때 이미 만든다 |
| 5 | `infra/config-repo/gateway.yml` | 부하 경로 라우트 |

## 1. 모듈

- 플러그인 `traffic-lab.spring-service`, 의존은 `:platform:scenario-contract`만(§7.1 모듈 의존 규칙). Config · Eureka 클라이언트는 샘플 서비스와 같다.
- `application.yml`에는 이름, `spring.config.import: configserver:http://config-server:8888`(fail-fast), 코드 동작에 딸린 설정(가상 스레드, 오류 응답 형식 등)을 둔다. 환경에 따른 값은 Config에서 받는다.
- `ScenarioApi`(생성된 계약 인터페이스)를 `internal` 패키지에서 구현한다. 계약과 다르면 컴파일이 실패한다.
- manifest 원본은 계약 모듈의 예시 JSON(`platform/scenario-contract/src/main/openapi/examples/<시나리오>-manifest.json`) 하나다. 빌드할 때 `processResources`로 클래스패스에 복사해 읽는다. 계약 모듈의 테스트가 이 파일을 스키마로 검사한다.
- 테이블은 모듈의 Flyway(`src/main/resources/db/migration`)가 만든다(결정 016). 스키마와 계정은 `target-db` 초기화 스크립트가 이미 만들었으므로 `create-schemas: false`로 둔다. 슈퍼유저 권한은 필요 없다.

## 2. Config

`infra/config-repo/<서비스>.yml`에 데이터소스와 Flyway 스키마를 적는다. 공통 설정(Eureka 주소, 관리 포트 9090, 지표 노출)은 `application.yml`에서 받는다.

```yaml
spring:
  datasource:
    url: jdbc:postgresql://target-db:5432/target?currentSchema=<스키마>
    username: <스키마>
    password: ${<스키마>_DB_PASSWORD}   # 컨테이너 환경 변수에서 읽는다
  flyway:
    schemas: <스키마>
    default-schema: <스키마>
    create-schemas: false
```

## 3. Compose

`infra/compose.scenarios.yaml`에 앵커 `*target-service`로 더한다. 앵커에 들어 있는 것:

- 공통 Dockerfile 빌드, 커밋 레이블. 서비스에서는 `build: { <<: *target-build, args: { MODULE: <모듈 경로> } }`만 적는다.
- 자원 상한 512MB, CPU 0.5개. **추측이며** M2 기준 측정에서 서비스별로 다시 정한다.
- 관리 포트 health 확인, `on-failure` 재시작.
- `discovery-server`, `config-server`, `target-db`가 정상이 된 뒤 뜬다. 앵커의 `depends_on`을 덮어쓰면 셋이 빠지므로, Kafka 등을 더할 때는 앵커의 셋까지 모두 적는다(5.2는 Kafka · Redis를 더해 다섯).

서비스에는 `image: ${IMAGE_REGISTRY:-ghcr.io/seohyeokgyu/traffic-lab}/<서비스>:${<서비스>_IMAGE_TAG:-${IMAGE_TAG:-dev}}`(변수 이름은 대문자와 `_`, 예: `DELIVERY_SERVICE_IMAGE_TAG`)와 DB 비밀번호 환경 변수(`TICKETING_DB_PASSWORD`, `SUBSCRIPTION_DB_PASSWORD`, `DELIVERY_DB_PASSWORD` 중 자기 것)를 더한다. 호스트 포트는 열지 않는다.
CI는 Compose에서 `build`가 있는 서비스를 읽어 바뀐 서비스의 이미지만 빌드하고, 배포 스크립트는 Compose로 받아 띄운다. 이미지 태그는 서비스에 영향을 주는 경로가 마지막으로 바뀐 커밋이라, `infra/deploy/service-image-tags.sh`의 `SERVICES`와 `service_paths`에 서비스와 경로(모듈, 의존하는 모듈)를 더해야 한다. 빠뜨리면 PR의 CI가 무엇을 더할지 알려 주며 실패한다. 새 서비스의 GHCR 패키지는 기본이 비공개일 수 있다. 첫 이미지가 올라간 뒤 공개인지 확인하고, 아니면 공개로 바꾼 다음 배포를 다시 돌린다. 서버는 로그인하지 않고 받으므로 비공개면 배포 전체가 이미지를 받는 단계에서 실패한다. Prometheus는 Eureka로 대상을 찾으므로 역시 고칠 것이 없다.

지금은 profile 없이 항상 띄운다. 시나리오별 profile로 나누는 것은 대상 서비스 기동 방식(§9 #11)을 정할 때 한다.

## 4. DB 계정

`target-db`는 데이터 디렉터리가 비어 있을 때 `ticketing`, `subscription`, `delivery` 계정과 같은 이름의 스키마를 만든다(`infra/target-db/init/`). 비밀번호는 `infra/.env`에 이미 있다. 새 시나리오 스키마를 더할 때만 초기화 스크립트와 `.env.example`을 고치고, 서버에서는 계정을 손으로 만들거나 `target-db` 볼륨을 지운다.

## 5. Gateway 라우트

`gateway.yml`에 `/<시나리오>/**` → `lb://<서비스>`, `StripPrefix=1`을 더한다. 샘플과 같은 모양이다.

시나리오 계약(`/internal/**`)은 Gateway로 넘기지 않는다. `experiment-service`가 Eureka로 서비스를 찾아 바로 부른다(계약 문서 §2).
`StripPrefix` 때문에 `/ticketing/internal/...`이 서비스의 `/internal/...`이 되므로, Gateway의 `InternalPathBlockingFilter`가 디코드한 경로에 `internal` 조각이 있으면 모든 라우트에서 404로 막는다. `Path` 조건으로 막으면 `/ticketing//internal/...` 같은 경로로 빠져나간다.

## 6. 확인

| 확인할 것 | 방법 |
| --- | --- |
| 기동 · 등록 | `docker compose ps`가 healthy, `curl -s -H 'Accept: application/json' 127.0.0.1:8761/eureka/apps`에 서비스가 있음 |
| 테이블 | `docker compose exec -T target-db psql -U target_admin -d target -c '\dt <스키마>.*'`, 소유자가 시나리오 계정 |
| 계약 | `docker compose exec -T gateway curl -s <서비스>:8080/internal/scenario/manifest` |
| 계약이 Gateway로 안 열림 | `curl -s -o /dev/null -w '%{http_code}' 127.0.0.1:8080/<시나리오>/internal/scenario/manifest`가 404 |
| 지표 | `curl -s 127.0.0.1:9095/api/v1/targets`에서 서비스가 `up` |
| Kafka 토픽 (쓰는 서비스만) | `docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list`에 토픽이 있음. 브로커 자동 생성이 꺼져 있어 서비스의 `NewTopic` 빈을 `KafkaAdmin`이 기동할 때 만든다. 그러려면 `spring-kafka`가 아니라 `spring-boot-starter-kafka`(자동 구성 포함)에 의존한다 |
