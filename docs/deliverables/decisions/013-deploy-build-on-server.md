# 013. 배포 방식

- 상태: 결정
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
