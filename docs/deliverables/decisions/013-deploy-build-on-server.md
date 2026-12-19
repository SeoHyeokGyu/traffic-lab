# 013. 배포 방식

- 상태: 결정. 2026-12-19 빌드를 CI(GHCR)로 옮김 — 아래 [변경 기록](#변경-기록)이 앞선 내용보다 우선한다
- 관련: [마일스톤 M1](../../milestones.md#m1-설계--인프라-12주차) A "백엔드 이미지 자동 배포", [M1 인프라 설계](../../design/m1-spring-cloud-infra.md) §7

## 결정

레지스트리를 쓰지 않고 서버에서 빌드한다. `main`에 반영되면 GitHub Actions가 SSH로 서버의 배포 스크립트를 부르고, 스크립트가 `git fetch`와 `git reset --hard`로 저장소를 맞춘 뒤 `docker compose build`, `up`을 한다.

## 규칙

- **실험 중 배포 금지:** 배포 스크립트는 먼저 플랫폼 API로 실행 상태를 확인하고, 실험이 PREPARING · RUNNING · VERIFYING이면 배포하지 않고 실패로 끝낸다. 플랫폼 API가 생기기 전(M1)에는 이 확인을 건너뛴다.
- **빌드 자원:** 빌드는 낮은 우선순위(`nice`)로 돌리고, Gradle 캐시를 서버에 유지해 바뀐 모듈만 다시 빌드한다.
- **기록:** 이미지에 커밋 해시를 태그와 라벨로 넣는다. 실험 결과에 대상 서비스의 커밋 해시를 함께 저장한다.
- **되돌리기:** 서비스마다 이전 이미지 몇 개를 커밋 해시 태그로 남기고, 되돌릴 때는 태그만 바꿔 다시 띄운다.
- **SSH 키:** 배포 전용 키를 GitHub 비밀값에 둔다. 서버의 `authorized_keys`에서 이 키에 `command="<배포 스크립트>"`를 걸어 배포 스크립트만 실행되게 한다.
- **저장소 접근:** 서버는 읽기 전용 deploy key로 비공개 저장소를 받는다.
- **바꿀 곳 한 곳:** 빌드와 띄우기는 배포 스크립트 한 곳에 둔다. 레지스트리로 옮길 때 이 스크립트만 바꾼다.

## 프런트엔드

- 프런트엔드도 서버에서 빌드한다. `edge` 이미지(`infra/docker/edge.Dockerfile`)가 Node 단계에서 `frontend/`를 `pnpm install --frozen-lockfile && pnpm run build`하고, nginx 단계에 빌드 결과와 `infra/edge/nginx.conf`를 넣는다. 파일 마운트는 쓰지 않는다.
- 배포 스크립트는 그대로다. `edge`도 `build`가 있는 서비스라 다른 서비스와 같이 차례로 빌드되고, 커밋 해시 태그로 남아 같은 방법으로 되돌린다.
- `frontend/**`가 바뀌면 `.github/workflows/frontend.yml`이 PR에서 빌드하고, `main`에서는 같은 배포 스크립트를 부른다. 백엔드와 같은 concurrency 그룹 `deploy`를 써서 배포가 겹치지 않는다. 두 쪽이 함께 바뀐 커밋은 차례로 두 번 배포되며, 두 번째는 캐시로 빌드돼 바뀌는 것이 없다.
- Node 버전은 `frontend/.nvmrc`, `package.json`의 `engines`, Dockerfile의 Node 이미지를 같이 바꾼다.

## 고려한 선택지

| 선택지 | 장점 | 단점 |
| --- | --- | --- |
| 서버에서 빌드 (채택) | 서버가 ARM이라 그대로 ARM 이미지가 나온다. 레지스트리 한도와 ARM 러너 비용을 신경 쓰지 않는다. Actions 시간이 거의 안 든다 | 빌드가 측정 서버의 CPU와 메모리를 쓴다. 되돌릴 때 이전 이미지를 남겨 둬야 한다 |
| GHCR | 빌드를 서버 밖에서 하고 서버는 받기만 한다 | ARM 이미지를 빌드할 러너가 필요하다(비공개 저장소의 GitHub 제공 ARM 러너 비용은 확인하지 않았다). 컨테이너 이미지 무료 정책이 바뀌면 비공개 패키지 할당량(Free 플랜 기준 500MB, 월 1GB)에 걸린다 |
| OCI 레지스트리 | 서버와 같은 클라우드다 | Actions에 OCI 인증을 따로 넣어야 한다 |

## 공유 서버에서 시작할 때

처음에는 다른 서비스가 함께 도는 기존 서버(4코어, 메모리 여유 약 11GB, 디스크 여유 약 35GB)에 올린다.

- 서버에서 이미 쓰는 호스트 포트와 겹치면 `infra/.env`로 호스트 포트만 바꾼다(예: `CONFIG_HOST_PORT=18888`). 컨테이너 안 포트는 그대로 둔다.
- 빌드는 이미지 하나씩 차례로 해서 다른 서비스에 주는 영향을 줄인다.
- 전용 서버로 옮기지 않고 공유 서버에서 계속 운영한다([결정 기록 019](019-stay-on-shared-server.md), [012](012-edge-domain-nginx.md)).

## 다시 볼 조건

빌드 때문에 실험 일정이 자주 밀리거나, 빌드가 서버 메모리를 넘기면 레지스트리 방식으로 옮긴다.

## 근거

- [How use of GitHub Packages is measured](https://docs.github.com/en/billing/concepts/product-billing/github-packages)

## 변경 기록

### 2026-12-19: 이미지 빌드를 CI로 옮기고 GHCR에서 받는다

- **이유:** 서버(4코어, 다른 앱과 공유)에서 이미지를 하나씩 빌드해 배포가 느리고 서버에 부하를 줬다. 저장소가 공개로 바뀌어 GitHub 제공 ARM 러너(`ubuntu-24.04-arm`)와 공개 패키지가 무료라, 위 표에서 GHCR의 단점(ARM 러너 비용, 비공개 패키지 할당량)이 없어졌다.
- **빌드:** `main`에 배포 대상 경로가 바뀐 커밋이 반영되면 `.github/workflows/ci.yml`이 ARM 러너에서 `linux/arm64` 이미지를 서비스마다 병렬로 빌드해 `ghcr.io/seohyeokgyu/traffic-lab/<서비스>:<커밋 해시 12자리>`로 올린다. 빌드할 서비스 목록은 Compose(`build`가 있는 서비스, 모든 profile)에서 읽는다. 레이어 캐시는 GitHub Actions 캐시를 쓴다. 배포할 때는 바뀐 서비스만 고르지 않고 모두 빌드해, 배포마다 모든 서비스가 같은 커밋의 이미지로 뜬다.
- **배포:** Actions가 SSH로 커밋 해시를 보낸다. 서버의 강제 명령(`command=`)이 그 값을 `SSH_ORIGINAL_COMMAND`로 배포 스크립트에 넘기고, 스크립트는 40자리 해시만 받아 그 커밋으로 `git reset --hard`한 뒤 `docker compose pull`, `up -d --no-build`를 한다. 서버에서는 빌드하지 않는다. 손으로 실행하면(값 없음) `origin/main`을 배포한다.
- **워크플로 하나:** `backend.yml`과 `frontend.yml`을 `ci.yml` 하나로 합쳤다. 두 쪽이 함께 바뀐 커밋이 두 번 배포되던 문제가 없어진다. PR과 `main` 모두 바뀐 경로에 맞는 테스트만 돌리고, 마지막 job `build`가 결과를 모아 항상 보고한다(필수 상태 검사, 문서만 바꾼 PR 포함). 이미지 빌드와 배포는 `main`에서 배포 대상 경로(백엔드 · `infra/**` · 프런트엔드 · 계약 · `ci.yml`, 이전 두 워크플로의 경로 필터를 합친 것)가 바뀌었을 때만 한다. 문서만 바뀐 커밋은 이전처럼 배포하지 않아 서비스가 다시 뜨지 않는다. 수동 실행(`workflow_dispatch`)은 경로와 상관없이 테스트와 이미지 빌드를 하고, `main`이면 배포한다.
- **Compose:** 서비스의 `image`가 `${IMAGE_REGISTRY:-ghcr.io/seohyeokgyu/traffic-lab}/<서비스>:${IMAGE_TAG:-dev}`로 바뀌었다. `build`는 남겨 개발자는 그대로 `docker compose build`, `up --build`를 쓴다.
- **바뀌지 않은 것:** 커밋 해시 태그와 라벨(`lab.traffic.commit`), 이전 태그 몇 개를 서버에 남기는 되돌리기 방식, 배포 동시 실행 금지(`deploy` concurrency 그룹과 서버 잠금), 실험 중 배포 금지 규칙.
- **위 규칙 중 바뀐 것:** "빌드 자원"(서버에서 빌드하지 않으므로 해당 없음), "저장소 접근"(공개 저장소라 deploy key 없이도 받을 수 있으나 기존 설정을 그대로 둔다), 프런트엔드 절의 "서버에서 빌드"와 "두 번 배포"(`edge` 이미지도 CI에서 빌드한다).

