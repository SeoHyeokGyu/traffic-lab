# 실행 가이드

> 상태: 작성 중. 명령은 코드와 `docker-compose config`로 맞춰 봤고, **컨테이너를 띄워 확인하지는 않았다.** 작성자가 아닌 사람이 2 ~ 5절만 보고 `sample` 실험을 끝까지 돌리면 확인한 것으로 한다.

저장소를 처음 받아 로컬에서 띄우고 실험 하나를 돌리는 방법이다. 명령은 bash · zsh 기준이다.

## 1. 필요한 것

### 띄우는 데 필요한 것

| 도구 | 버전 | 쓰는 곳 |
| --- | --- | --- |
| Docker (BuildKit 포함) | - | 이미지 빌드와 실행. Java · Node 빌드는 컨테이너 안에서 한다 |
| Docker Compose | 2.20 이상 (`include` 지원) | 서버는 2.40.3 |
| `curl`, `jq`, `openssl` | - | 확인 명령, 비밀번호 만들기 |

메모리는 컨테이너 상한의 합계가 `sample`을 포함해 **7,808 MiB**(빼면 7,296 MiB)이고 CPU 상한 합계는 8.5개다. 상한의 합이지 실제 필요량이 아니다. Docker가 VM에서 도는 환경(macOS, Windows)에서는 VM에 준 메모리를 확인한다. 로컬에서 필요한 최소 메모리, 첫 빌드 시간, 디스크 용량은 **아직 재지 않았다.**

### 코드를 고칠 때 더 필요한 것

| 도구 | 버전 | 기준 파일 |
| --- | --- | --- |
| JDK | 25 (Gradle이 자동으로 내려받지 않으므로 직접 설치) | `gradle/libs.versions.toml` |
| Node | 26 | `frontend/.nvmrc` |
| pnpm | 12.26.0 | `frontend/package.json` |

## 2. 로컬에서 띄우기

저장소 루트에서 시작한다. 이후의 `docker compose` 명령은 모두 `infra/`에서 실행한다. 그래야 `infra/.env`가 적용된다.

```bash
cd infra
cp .env.example .env
```

`.env`의 비밀번호 다섯 개를 모두 채운다. 하나라도 비면 `infra/.env 에 ... 를 넣는다`는 오류로 멈춘다. 아직 쓰는 서비스가 없는 `DELIVERY_DB_PASSWORD`도 필요하다. 아래는 빈칸만 임의 값으로 채운다.

```bash
for k in PLATFORM_DB TARGET_DB_ADMIN TICKETING_DB SUBSCRIPTION_DB DELIVERY_DB; do
  sed -i.bak "s/^${k}_PASSWORD=$/${k}_PASSWORD=$(openssl rand -hex 24)/" .env
done
rm .env.bak
```

**비밀번호는 띄우기 전에 정한다.** DB 계정은 볼륨이 처음 만들어질 때 한 번만 만들어지므로, 나중에 `.env`만 바꾸면 접속에 실패한다(8절).

5절에서 쓰는 `sample-service`는 `sample` profile에 있어서 따로 켜야 한다. `.env.example`에는 "공유 서버에서만" 아래에 있지만 로컬에서도 넣는다. `COMPOSE_FILE`은 넣지 않는다(서버 전용).

```bash
echo 'COMPOSE_PROFILES=sample' >> .env
docker compose config --services   # sample-service 가 보이면 된다
docker compose up -d --build
docker compose ps
```

첫 실행은 이미지 9개를 빌드한다. 한꺼번에 빌드하다 실패하면 8절의 하나씩 빌드하는 명령을 쓴다.

### 뜨는 순서

`depends_on`에 따라 앞 단계가 healthy가 된 뒤 다음이 뜬다.

1. `discovery-server`, `config-server`, 데이터 저장소(`platform-db`, `target-db`, `redis`, `kafka`), `toxiproxy`, `prometheus`
2. `gateway`, `sample-service`, `ticketing-service`, `subscription-service`, `experiment-service` (각자 필요한 저장소를 기다린다)
3. `load-runner`(`gateway`, `experiment-service` 뒤), `edge`(`experiment-service` 뒤)

`docker compose ps`에서 모두 healthy가 될 때까지 기다린다. 로컬에서 걸리는 시간은 **아직 재지 않았다.** (서버 배포 스크립트는 최대 300초를 기다린다.)

### 화면

빌드된 화면은 `http://127.0.0.1:8000`(`edge`)에서 연다.

화면만 개발할 때는 백엔드 없이 목업 데이터로 띄운다.

```bash
cd ../frontend
npm install -g pnpm@12.26.0   # pnpm 이 없을 때
pnpm install
VITE_USE_MOCK=true pnpm dev
```

실제 백엔드에 붙일 때는 `VITE_USE_MOCK` 없이 `pnpm dev`만 실행한다. `/api`는 `edge`(8000), `/subscription`은 `gateway`(8080)로 넘어간다. `EDGE_HOST_PORT`를 바꿨으면 Vite가 `infra/.env`를 읽지 않으므로 `EDGE_HOST_PORT=18000 pnpm dev`처럼 같이 준다.

### 내리기

`infra/`에서 실행한다(위 화면 개발을 했으면 `cd ../infra`).

```bash
docker compose down      # DB · Prometheus 데이터(볼륨)는 남는다
docker compose down -v   # DB · Prometheus 데이터까지 지운다. 되돌릴 수 없다
```

Kafka 데이터(토픽 · 오프셋)는 `-v` 없이도 컨테이너를 지우면 사라진다.

## 3. Compose 파일과 profile

`infra/`의 파일은 다섯 개다. 프로젝트 이름은 `traffic-lab`으로 고정돼 있다.

| 파일 | 내용 |
| --- | --- |
| `compose.yaml` | 진입 파일. 아래 셋을 `include`한다 |
| `compose.platform.yaml` | `discovery-server`, `config-server`, `gateway`, `experiment-service`, `load-runner`, `edge`, `sample-service`, 네트워크 |
| `compose.datastores.yaml` | `platform-db`, `target-db`, `redis`, `kafka`, `toxiproxy`, `prometheus` |
| `compose.scenarios.yaml` | 시나리오 대상 서비스 (`ticketing-service`, `subscription-service`) |
| `compose.server.yaml` | 공유 서버 전용. `edge`를 서버의 외부 네트워크 `edge`에 붙인다. 로컬에는 이 네트워크가 없으므로 쓰지 않는다 |

| 설정 (`infra/.env`) | 뜻 |
| --- | --- |
| `COMPOSE_PROFILES=sample` | `sample-service`를 함께 띄운다. profile이 있는 서비스는 이것뿐이다 |
| `COMPOSE_FILE=compose.yaml:compose.server.yaml` | 서버에서만 |

시나리오별 profile은 **아직 없다.** `ticketing-service`와 `subscription-service`는 항상 뜬다.

호스트 포트는 모두 `127.0.0.1`에만 열린다.

| 포트 | 서비스 | 바꾸는 변수 |
| --- | --- | --- |
| 8000 | `edge` (화면, `/api/**`) | `EDGE_HOST_PORT` |
| 8080 | `gateway` (부하 경로 `/sample`, `/ticketing`, `/subscription`) | `GATEWAY_HOST_PORT` |
| 8761 | `discovery-server` | `DISCOVERY_HOST_PORT` |
| 8888 | `config-server` | `CONFIG_HOST_PORT` |
| 9095 | `prometheus` | `PROMETHEUS_HOST_PORT` |

## 4. 떴는지 확인

`infra/`에서 실행한다. 포트를 바꿨으면 바꾼 값을 쓴다.

| 확인할 것 | 명령 | 기대 |
| --- | --- | --- |
| 컨테이너 | `docker compose ps` | 모두 healthy |
| Eureka 등록 | `curl -s -H 'Accept: application/json' 127.0.0.1:8761/eureka/apps \| jq -r '.applications.application[].name'` | `GATEWAY`, `EXPERIMENT-SERVICE`, `SAMPLE-SERVICE`, `TICKETING-SERVICE`, `SUBSCRIPTION-SERVICE` |
| Config | `curl -s 127.0.0.1:8888/sample-service/default` | `sample.greeting` 값이 보임 |
| Gateway | `curl -s 127.0.0.1:8080/sample/hello` | `{"greeting":"hello from config",...}` |
| Prometheus 대상 | `curl -s 127.0.0.1:9095/api/v1/targets \| jq -r '.data.activeTargets[] \| "\(.labels.eureka_app // .labels.job) \(.health)"'` | 위 Eureka의 다섯과 `prometheus`가 `up` |
| 시나리오 목록 | `curl -s 127.0.0.1:8000/api/scenarios \| jq -r '.[].scenarioId'` | `sample`, `ticketing`, `subscription` |

- Prometheus 대상에 `discovery-server`, `config-server`, `load-runner`가 없는 것은 정상이다. Eureka에 등록된 서비스만 수집한다.
- 방금 띄웠으면 Eureka에 반영되기까지 늦을 수 있다. 빠진 것이 있으면 잠시 뒤에 다시 확인한다.
- `/api/scenarios`의 `available`은 조회할 때마다 다시 계산하지만, 응답이 없어도 Eureka에 등록이 남아 있으면 첫 실패에서 60초가 지난 뒤의 조회부터 `false`가 된다. 서비스가 지금 떠 있는지는 `docker compose ps`로 본다.

대상 서비스 확인([대상 서비스를 붙이는 방법](../design/target-services.md) §6). 아래 `<서비스>`, `<시나리오>`, `<스키마>`는 `ticketing-service` · `ticketing` · `ticketing` 또는 `subscription-service` · `subscription` · `subscription`이다.

| 확인할 것 | 명령 | 기대 |
| --- | --- | --- |
| 테이블 | `docker compose exec -T target-db psql -U target_admin -d target -c '\dt <스키마>.*'` | 테이블이 있고 소유자가 시나리오 계정 |
| 계약 | `docker compose exec -T gateway curl -s <서비스>:8080/internal/scenario/manifest` | manifest JSON |
| 계약이 Gateway로 안 열림 | `curl -s -o /dev/null -w '%{http_code}\n' 127.0.0.1:8080/<시나리오>/internal/scenario/manifest` | `404` |
| Kafka 토픽 (`subscription-service`) | `docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list` | `subscription-orders` |

## 5. 실험 하나 돌려 보기

`sample`은 계약과 배포를 확인하는 스텁 시나리오다. 가상 사용자가 `GET /sample/hello`를 부른다. 실행 API는 `edge`(8000)로 부른다. 로그인은 아직 없다.

```bash
RUN_ID=$(curl -sS -X POST 127.0.0.1:8000/api/runs \
  -H 'Content-Type: application/json' \
  --data-binary '{
    "scenarioId": "sample",
    "repeat": 1,
    "run": {
      "manifestVersion": "2026-12-05.1",
      "strategy": {"axisId": "greeting", "strategyId": "hello"},
      "settings": {},
      "load": {"mode": "FIXED_RATE", "shape": "RAMP_HOLD", "requestsPerSecond": 10,
               "virtualUsers": 100, "rampSeconds": 5, "holdSeconds": 30}
    }
  }' | jq -r '.runs[0].runId')
echo "$RUN_ID"
```

`null`이 나오면 `| jq -r ...`를 빼고 다시 보내 오류 본문을 읽는다.

상태를 확인한다. `QUEUED` → `PREPARING` → `RUNNING` → `VERIFYING`을 거쳐 `COMPLETED`가 되면 끝이다. `CANCELLED`, `ABORTED`, `FAILED`로 끝났으면 `endReason`을 본다.

```bash
curl -s 127.0.0.1:8000/api/runs/$RUN_ID | jq '{state, endReason, verification}'
```

부하 시간은 35초(증가 5초 + 유지 30초)다. `COMPLETED`이고 `verification.passed`가 `true`면 성공이다.

1초 단위 지표를 조회한다. **지표는 `experiment-service` 메모리에만 있다.** 이 서비스가 다시 뜨면 사라지므로 필요하면 바로 저장한다.

```bash
curl -s 127.0.0.1:8000/api/runs/$RUN_ID/metrics \
  | jq -c '.[] | {second, tps, errorRate, p99: .latencyMillis.p99}'
```

실행 중인 실험을 멈추려면 `curl -s -X POST 127.0.0.1:8000/api/runs/$RUN_ID/cancel`을 보낸다. 같은 실행은 화면(`http://127.0.0.1:8000`)에서도 볼 수 있다.

## 6. 시나리오 서비스

대상 서비스를 새로 붙이는 방법은 [대상 서비스를 붙이는 방법](../design/target-services.md)에 있다.

### 6.1 5.1 좌석 지정 티켓 예매 (`ticketing-service`, 담당 A)

**필요한 저장소:** `target-db`(스키마 · 계정 `ticketing`). 테이블은 서비스의 Flyway가 만든다. Config에 Redis 주소가 있지만 지금 코드는 Redis를 쓰지 않는다.

**설정:** `infra/config-repo/ticketing-service.yml`, 비밀번호는 `.env`의 `TICKETING_DB_PASSWORD`. 부하 경로는 `gateway`의 `/ticketing/**`다.

**구현한 전략:** 진입은 `no-queue`, 좌석 점유는 `no-lock`, `pessimistic-lock`. manifest에 있는 나머지 전략(`redis-queue`, `token-bucket`, `optimistic-lock`, `redis-lock`)을 고르면 400이다. 한 축을 고르면 다른 축은 고정 전략(`no-queue`, `pessimistic-lock`)을 쓴다.

**지켜야 하는 조건**

- `settings.holdSeconds`(점유 유지, 기본 20초)는 `load.holdSeconds`보다 짧아야 한다.
- `FIXED_USERS`에서는 `seatCount`(기본 500)가 `virtualUsers`보다 작아야 한다.
- `lockWaitSeconds`는 5 이하여야 한다(커넥션 대기 2초와 더해 7초 이내).

**확인:** 4절의 대상 서비스 표를 확인한 뒤 작은 실험을 돌린다. 5절의 명령에서 `--data-binary` 본문만 아래로 바꾼다. `manifestVersion`은 `curl -s 127.0.0.1:8000/api/scenarios/ticketing | jq -r .manifest.version`의 값을 쓴다.

```json
{
  "scenarioId": "ticketing",
  "repeat": 1,
  "run": {
    "manifestVersion": "2026-12-05.2",
    "strategy": {"axisId": "seat-hold", "strategyId": "pessimistic-lock"},
    "settings": {"seatCount": 100, "holdSeconds": 10},
    "load": {"mode": "FIXED_RATE", "shape": "RAMP_HOLD", "requestsPerSecond": 20,
             "virtualUsers": 200, "rampSeconds": 5, "holdSeconds": 30}
  }
}
```

- `no-lock`은 중복 판매를 보여 주는 기준선이라 정합성 검증이 실패할 수 있다(manifest `verificationExpectedToFail`). 띄우기가 잘못된 것이 아니다.
- 과부하를 건 뒤에는 다음 실험 전에 `docker compose restart gateway ticketing-service`로 다시 띄운다. 서버 측정에서 메모리가 상한에 닿은 뒤 회복되지 않았다([기준 측정 결과](baseline.md)).

### 6.2 5.2 공모주 청약 (`subscription-service`, 담당 B)

코드로 확인한 것만 적는다.

- **필요한 저장소:** `target-db`(스키마 · 계정 `subscription`), `kafka`, `redis`. 셋이 healthy가 된 뒤 뜬다.
- **설정:** `infra/config-repo/subscription-service.yml`, 비밀번호는 `SUBSCRIPTION_DB_PASSWORD`. 부하 경로는 `gateway`의 `/subscription/**`(신청 API `POST /subscriptions`).
- **Kafka 토픽:** `subscription-orders`(파티션 3). 서비스가 기동할 때 만든다.
- **부하 모양:** manifest는 `DEADLINE_SURGE`만 허용하고, 이 모양은 `FIXED_RATE`에서만 쓸 수 있다.
- **후처리:** 마감 뒤 배정 배치가 있다.
- 진행 중인 실험이 없을 때 신청하면 503이다.

> **B가 확인할 곳:** 실행 요청 본문 예시(부하 설정과 `deadlineSeconds` · `surgeStartBeforeDeadlineSeconds`의 관계 포함), 돌려 볼 수 있는 전략, 성공 확인 방법, 전략별로 주의할 점.

### 6.3 5.3 점심 피크 배달 주문 (담당 C)

> **C가 작성:** 필요한 저장소, 설정, 확인 방법. 아직 `main`에 서비스가 없다.

## 7. 서버 배포

서버 주소와 계정은 이 문서에 적지 않는다. 배포 방식의 배경은 [결정 기록 013](decisions/013-deploy-build-on-server.md)에 있다.

### 자동 배포

`main`에 반영되면 `.github/workflows/ci.yml`이 다음을 한다.

1. 바뀐 모듈을 테스트한다.
2. GHCR에 없는 서비스 이미지만 ARM 러너에서 빌드해 올린다.
3. SSH로 서버의 `infra/deploy/deploy.sh`를 부른다. 스크립트는 그 커밋으로 맞추고 이미지를 받아 띄운다. 서버에서는 빌드하지 않는다.

문서만 바뀐 커밋은 배포하지 않는다.

> **주의:** 배포 스크립트는 **실험이 도는 중인지 확인하지 않는다.** 결정 013에는 있는 규칙이지만 아직 구현 전이다. 실험 중에는 배포를 일으키는 변경(문서만 바꾼 것이 아닌 변경)을 `main`에 머지하지 않는다. 측정 도구(`infra/measure/run-experiments.sh`, `-L` 없이)는 배포 잠금을 잡아 그동안의 배포가 실패하게 한다.

### 손으로 배포

- GitHub에서: `gh workflow run ci.yml --ref main` (전부 테스트하고 배포한다). 이미지를 다시 만들어야 하면 `-f rebuild_images=true`를 붙인다.
- 서버에서: 저장소 폴더에서 `infra/deploy/deploy.sh`. 이미지가 모두 있는 가장 최근 `main` 커밋을 배포한다. 이때는 CI 통과 여부를 보지 않는다.

**`deploy.sh`는 서버에서만 실행한다.** `git reset --hard`를 하므로 개발 중인 저장소에서 실행하면 커밋하지 않은 변경이 사라진다.

서버의 `infra/.env`에는 비밀번호와 함께 `COMPOSE_FILE=compose.yaml:compose.server.yaml`, `COMPOSE_PROFILES=sample`, 필요하면 포트 변수를 둔다.

### 되돌리기

서버에서 실행한다.

```bash
DEPLOY_REF=<이전 main 커밋 해시> infra/deploy/deploy.sh
```

- 이미지, Compose 파일, 설정이 함께 그 커밋으로 돌아간다. 다음 배포가 다시 앞으로 옮긴다.
- **DB는 되돌리지 않는다.** 그 뒤에 Flyway 마이그레이션이 있었으면 이전 이미지가 그 스키마에서 도는지 먼저 확인한다.
- 이미지가 있는 커밋만 된다. `807fcd1`로는 되돌릴 수 없다.
- 서비스별 이미지 태그를 쓰기 전(`807fcd1`보다 이전)으로 되돌렸다가 앞으로 올 때는 `DEPLOY_REF`가 동작하지 않는다. Actions에서 최신 `main` 실행의 `deploy` job을 다시 돌리거나 `SSH_ORIGINAL_COMMAND=<main 커밋 해시 40자리> infra/deploy/deploy.sh`를 실행한다.

## 8. 자주 막히는 곳

| 증상 | 원인과 해결 |
| --- | --- |
| `port is already allocated` | 호스트 포트가 겹친다. `.env`에서 3절의 포트 변수를 바꾼다 |
| `Pool overlaps with other one on this address space` | 서브넷 `10.201.0.0/24`가 다른 네트워크와 겹친다. `compose.platform.yaml`의 `networks.default`와 `config-repo/application.yml`의 `preferred-networks`를 **함께** 바꾼 뒤 `docker compose down`, `docker compose up -d`로 네트워크를 다시 만든다 |
| 서비스가 뜨다가 계속 다시 뜬다 | Config를 못 받으면 바로 종료하고 다시 뜬다(fail-fast). `docker compose logs config-server <서비스>`를 본다 |
| Gateway가 503, Prometheus 대상이 `down` | Eureka에 다른 네트워크의 IP가 등록됐을 수 있다. 8761의 등록 IP가 `10.201.0.`으로 시작하는지 본다 |
| DB `password authentication failed` | 볼륨을 만든 뒤 `.env`의 비밀번호를 바꿨다. 원래 값으로 되돌리거나, 로컬 데이터를 버려도 되면 `docker compose down -v` 뒤 다시 띄운다 |
| 설정을 고쳤는데 반영되지 않는다 | 서비스는 기동할 때만 Config를 읽는다. `docker compose restart <서비스>`. 공통 `application.yml`이면 `gateway`, `experiment-service`, 대상 서비스를 모두 다시 띄운다. `prometheus.yml`은 `docker compose restart prometheus` |
| 코드를 고쳤는데 반영되지 않는다 | `docker compose up -d --build <서비스>` |
| `POST /api/runs`가 "실행 가능한 시나리오가 아닙니다" | 대상 서비스가 아직 안 떴거나, `sample`이면 `COMPOSE_PROFILES=sample`이 빠졌다 |
| 첫 빌드가 실패한다 (동시 빌드의 메모리 부족 · Gradle 잠금 대기가 의심될 때. 실제로 겪어 확인한 증상은 아니다) | 하나씩 빌드한다: `for s in discovery-server config-server gateway experiment-service sample-service load-runner ticketing-service subscription-service edge; do docker compose build $s \|\| break; done` 다음 `docker compose up -d` |
