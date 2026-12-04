#!/usr/bin/env bash
# 서버에서 main 을 받아 이미지를 빌드하고 띄운다 (결정 기록 013).
#
# GitHub Actions 는 배포 전용 키로 SSH 접속하고, 서버 authorized_keys 의
#   restrict,command="<저장소>/infra/deploy/deploy.sh" ssh-ed25519 ...
# 설정이 이 스크립트만 실행되게 한다. 접속한 쪽이 보낸 명령은 무시된다.
#
# 이미지는 커밋 해시로 태그한다. 되돌릴 때:
#   cd infra && IMAGE_TAG=<이전 해시> docker compose up -d
# 띄울 profile 과 Compose 파일은 infra/.env 의 COMPOSE_PROFILES, COMPOSE_FILE 로 정한다.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REF="${DEPLOY_REF:-origin/main}"
LOCK_FILE="${HOME}/.traffic-lab-deploy.lock"
KEEP_TAGS=5

cd "$REPO_DIR"

# 1단계: 코드를 받은 뒤 새로 받은 스크립트로 다시 실행한다.
# 실행 중인 스크립트 파일이 바뀌어도 이전 내용으로 빌드하지 않게 하려는 것이다.
if [[ "${DEPLOY_STAGE:-}" != "build" ]]; then
  exec 9>"$LOCK_FILE"
  flock -n 9 || { echo "deploy: another deploy is running" >&2; exit 1; }
  git fetch --quiet origin
  git reset --hard --quiet "$REF"
  DEPLOY_STAGE=build exec "$REPO_DIR/infra/deploy/deploy.sh"
fi

# NOTE: 실험 중 배포 금지 확인(결정 013)은 플랫폼 API가 생기면 여기에 넣는다.

# -f 를 주지 않아야 infra/.env 의 COMPOSE_FILE 이 적용된다.
cd "$REPO_DIR/infra"
COMPOSE=(docker compose)
IMAGE_TAG="$(git rev-parse --short=12 HEAD)"
export IMAGE_TAG
export COMPOSE_BAKE=false

echo "deploy: $(git log -1 --format='%h %s')"

# 서비스를 하나씩 빌드해 같은 서버의 다른 서비스에 주는 부담을 줄인다.
for service in $("${COMPOSE[@]}" config --services); do
  echo "deploy: build $service"
  nice -n 10 "${COMPOSE[@]}" build --quiet "$service"
done

"${COMPOSE[@]}" up -d --remove-orphans --wait --wait-timeout 300
# edge 설정은 파일 마운트라 바뀌어도 컨테이너가 다시 만들어지지 않는다. 끊김 없이 다시 읽힌다.
"${COMPOSE[@]}" exec -T edge nginx -s reload
"${COMPOSE[@]}" ps --format '{{.Name}}\t{{.Image}}\t{{.Status}}'

# 서비스마다 최근 KEEP_TAGS 개 태그만 남긴다. dev 와 지금 쓰는 태그는 지우지 않는다.
for repository in $(docker images --format '{{.Repository}}' | grep '^traffic-lab/' | sort -u); do
  docker images "$repository" --format '{{.Tag}}' \
    | grep -vx -e dev -e "$IMAGE_TAG" \
    | tail -n +"$KEEP_TAGS" \
    | xargs -r -I{} docker rmi "$repository:{}" >/dev/null || true
done

echo "deploy: done $IMAGE_TAG"
