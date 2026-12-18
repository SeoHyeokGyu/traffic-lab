#!/usr/bin/env bash
# 서버에서 지정한 커밋으로 저장소를 맞추고, CI 가 GHCR 에 올린 그 커밋의 이미지를 받아 띄운다 (결정 기록 013).
# 서버에서는 이미지를 빌드하지 않는다.
#
# GitHub Actions 는 배포 전용 키로 SSH 접속하고, 서버 authorized_keys 의
#   restrict,command="<저장소>/infra/deploy/deploy.sh" ssh-ed25519 ...
# 설정이 이 스크립트만 실행되게 한다. 접속한 쪽이 보낸 명령은 실행되지 않고 SSH_ORIGINAL_COMMAND 로 들어온다.
# Actions 는 여기에 배포할 커밋 해시(40자리)를 보낸다. 다른 값이면 거절한다.
# 비어 있으면(서버에서 손으로 실행) DEPLOY_REF(기본 origin/main)를 배포한다.
#
# 이미지는 커밋 해시 앞 12자리로 태그한다. 되돌릴 때(서버에서 빌드하지 않도록 --no-build):
#   cd infra && IMAGE_TAG=<이전 해시 12자리> docker compose pull && IMAGE_TAG=<같은 값> docker compose up -d --no-build
# 다음 배포가 저장소와 이미지를 다시 main 으로 맞춘다.
# 띄울 profile 과 Compose 파일은 infra/.env 의 COMPOSE_PROFILES, COMPOSE_FILE 로 정한다.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
LOCK_FILE="${HOME}/.traffic-lab-deploy.lock"
KEEP_TAGS=5

cd "$REPO_DIR"

# 1단계: 코드를 받은 뒤 새로 받은 스크립트로 다시 실행한다.
# 실행 중인 스크립트 파일이 바뀌어도 이전 내용으로 배포하지 않게 하려는 것이다.
# NOTE: 이전 스크립트는 DEPLOY_STAGE=build 로 다시 실행했다. 값이 무엇이든 비어 있지 않으면 2단계로 본다.
if [[ -z "${DEPLOY_STAGE:-}" ]]; then
  requested="${SSH_ORIGINAL_COMMAND:-}"
  if [[ -n "$requested" && ! "$requested" =~ ^[0-9a-f]{40}$ ]]; then
    echo "deploy: rejected command (expected a 40-character commit hash)" >&2
    exit 2
  fi

  exec 9>"$LOCK_FILE"
  flock -n 9 || { echo "deploy: another deploy is running" >&2; exit 1; }
  git fetch --quiet origin
  target="${requested:-${DEPLOY_REF:-origin/main}}"
  sha="$(git rev-parse --verify --quiet "${target}^{commit}")" \
    || { echo "deploy: unknown commit $target" >&2; exit 1; }
  git reset --hard --quiet "$sha"
  DEPLOY_STAGE=apply exec "$REPO_DIR/infra/deploy/deploy.sh"
fi

# NOTE: 실험 중 배포 금지 확인(결정 013)은 플랫폼 API가 생기면 여기에 넣는다.

# -f 를 주지 않아야 infra/.env 의 COMPOSE_FILE 이 적용된다.
cd "$REPO_DIR/infra"
COMPOSE=(docker compose)
HEAD_SHA="$(git rev-parse HEAD)"
IMAGE_TAG="${HEAD_SHA:0:12}"
IMAGE_REGISTRY="${IMAGE_REGISTRY:-ghcr.io/seohyeokgyu/traffic-lab}"
export IMAGE_TAG IMAGE_REGISTRY

echo "deploy: $(git log -1 --format='%h %s')"

# build 가 있는 서비스는 받기에 실패해도 Compose 가 경고만 하고 넘어갈 수 있어, 받은 뒤 이미지가 모두 있는지 따로 본다.
"${COMPOSE[@]}" pull --quiet
missing=0
for image in $("${COMPOSE[@]}" config --images); do
  docker image inspect "$image" >/dev/null 2>&1 || { echo "deploy: missing image $image" >&2; missing=1; }
done
[[ "$missing" -eq 0 ]] || exit 1

"${COMPOSE[@]}" up -d --no-build --pull never --remove-orphans --wait --wait-timeout 300
"${COMPOSE[@]}" ps --format '{{.Name}}\t{{.Image}}\t{{.Status}}'

# 서비스마다 최근 KEEP_TAGS 개 태그만 남긴다. dev 와 지금 쓰는 태그는 지우지 않는다.
for repository in $(docker images --format '{{.Repository}}' | grep "^${IMAGE_REGISTRY}/" | sort -u); do
  docker images "$repository" --format '{{.Tag}}' \
    | grep -vx -e dev -e "$IMAGE_TAG" \
    | tail -n +"$KEEP_TAGS" \
    | xargs -r -I{} docker rmi "$repository:{}" >/dev/null || true
done

echo "deploy: done $IMAGE_TAG"
