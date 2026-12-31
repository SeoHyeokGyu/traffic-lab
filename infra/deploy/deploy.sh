#!/usr/bin/env bash
# 서버에서 지정한 커밋으로 저장소를 맞추고, CI 가 GHCR 에 올린 그 커밋의 이미지를 받아 띄운다 (결정 기록 013).
# 서버에서는 이미지를 빌드하지 않는다.
#
# GitHub Actions 는 배포 전용 키로 SSH 접속하고, 서버 authorized_keys 의
#   restrict,command="<저장소>/infra/deploy/deploy.sh" ssh-ed25519 ...
# 설정이 이 스크립트만 실행되게 한다. 접속한 쪽이 보낸 명령은 실행되지 않고 SSH_ORIGINAL_COMMAND 로 들어온다.
# Actions 는 여기에 배포할 커밋 해시(40자리)를 보낸다. 다른 값이거나 origin/main 에 없는 커밋이면 거절한다.
# 이미 배포한 커밋보다 오래된 커밋이면(이전 실행의 재실행, 늦게 끝난 이전 실행) 배포하지 않고 정상 종료한다.
# 비어 있으면(서버에서 손으로 실행) DEPLOY_REF 를, 그것도 없으면 이미지가 모두 있는 가장 최근 main 커밋을 배포한다.
# 이때 CI 통과 여부는 보지 않는다. 테스트가 실패한 커밋에도 이미지는 있을 수 있다.
#
# 이미지는 서비스마다 마지막으로 바뀐 커밋 해시 앞 12자리로 태그한다(service-image-tags.sh). 되돌릴 때는 서버에서 이 스크립트를 실행한다:
#   DEPLOY_REF=<이전 main 커밋 해시> infra/deploy/deploy.sh
# 이미지뿐 아니라 Compose 파일과 설정도 그 커밋으로 맞추고, 다른 배포와 같은 잠금을 쓴다. 다음 배포가 다시 앞으로 옮긴다.
# 한계:
#   - 이미지가 있는 커밋만 된다. CI 가 이미지를 올리기 시작한 19b3598 부터다. 서비스별 태그를 쓰기 전에는 문서만 바뀐 커밋에 이미지가 없다.
#   - 데이터베이스는 되돌리지 않는다. 그 뒤에 적용된 Flyway 마이그레이션이 있으면 이전 이미지가 그 스키마에서 도는지 먼저 확인한다.
#   - 되돌린 커밋의 이 스크립트가 다음 배포를 받는다. 그 커밋에 없는 확인(main 여부, 순서)은 다시 앞으로 배포할 때까지 하지 않는다.
#     서비스별 태그를 처음 쓴 807fcd1 은 태그를 잘못 계산하므로 되돌릴 수 없다(이미지 확인에서 거절된다).
#   - 서비스별 태그를 쓰기 전 커밋(807fcd1 보다 이전)으로 되돌리면, 그 커밋의 스크립트는 모든 이미지를 커밋 해시 태그로 찾는다.
#     그래서 DEPLOY_REF 로 새 커밋을 주면 이미지가 없다며 거절하고, 값 없이 실행하면 오래된 커밋을 고른다.
#     앞으로 올 때는 Actions 에서 최신 main 실행의 deploy job 을 다시 돌리거나, 서버에서 Actions 와 같은 입력을 준다(이미지 확인 없이 옮긴다):
#       SSH_ORIGINAL_COMMAND=<main 커밋 해시 40자리> infra/deploy/deploy.sh
# 띄울 profile 과 Compose 파일은 infra/.env 의 COMPOSE_PROFILES, COMPOSE_FILE 로 정한다.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
LOCK_FILE="${HOME}/.traffic-lab-deploy.lock"
# 마지막으로 정상 기동까지 확인한 커밋. 저장소의 HEAD 는 받기나 기동에 실패한 커밋일 수 있어 따로 적는다.
DEPLOYED_FILE="${HOME}/.traffic-lab-deploy.last"
MAIN_REF="refs/remotes/origin/main"
# CI 가 이미지를 올리기 시작한 커밋. 이보다 오래된 커밋의 배포 스크립트는 서버에서 빌드하므로 실행하지 않는다.
FIRST_IMAGE_COMMIT="19b35987180a2c70865669b7d481a75974f4b682"
IMAGE_REGISTRY="${IMAGE_REGISTRY:-ghcr.io/seohyeokgyu/traffic-lab}"
SEARCH_LIMIT=50
KEEP_TAGS=5

cd "$REPO_DIR"

is_ancestor() {
  git merge-base --is-ancestor "$1" "$2" 2>/dev/null
}

# 기록이 없거나 읽을 수 없으면 아무것도 출력하지 않는다. 그때는 순서를 비교하지 않고 배포한다.
last_deployed() {
  local sha=""
  [[ -f "$DEPLOYED_FILE" ]] && read -r sha <"$DEPLOYED_FILE"
  if [[ "$sha" =~ ^[0-9a-f]{40}$ ]] && git cat-file -e "${sha}^{commit}" 2>/dev/null; then
    echo "$sha"
  fi
}

# 커밋의 이미지가 레지스트리에 모두 있으면 0, 하나라도 없으면 1, 확인하지 못하면 2 로 끝난다.
# 서비스 목록은 커밋마다 다를 수 있어 그 커밋의 Compose 파일에서 읽는다. 저장소는 바꾸지 않는다.
images_published() (
  dir="$(mktemp -d)" || exit 2
  trap 'rm -rf "$dir"' EXIT
  git_dir="$(git rev-parse --absolute-git-dir)" || exit 2
  git archive "$1" infra | tar -x -C "$dir" || exit 2
  if [[ -f infra/.env ]]; then ln -s "$REPO_DIR/infra/.env" "$dir/infra/.env" || exit 2; fi
  cd "$dir/infra" || exit 2
  export IMAGE_REGISTRY IMAGE_TAG="${1:0:12}"
  # 태그를 계산하는 경로 목록도 커밋마다 다를 수 있어 그 커밋의 스크립트를 쓴다. 없으면 모든 이미지가 IMAGE_TAG 를 쓰던 커밋이다.
  # GIT_WORK_TREE 를 함께 줘야 git 이 이 폴더를 저장소의 infra 로 보고, 실제 배포와 같은 태그가 나온다.
  if [[ -f deploy/service-image-tags.sh ]]; then
    tags="$(GIT_DIR="$git_dir" GIT_WORK_TREE="$dir" bash "$dir/infra/deploy/service-image-tags.sh" "$1")" || exit 2
    eval "$tags" || exit 2
  fi
  images="$(docker compose config --images)" || exit 2
  images="$(grep "^${IMAGE_REGISTRY}/" <<<"$images" | sort -u)" \
    || { echo "deploy: no ${IMAGE_REGISTRY} images in the Compose files of ${1:0:12}" >&2; exit 2; }
  for image in $images; do
    error="$(timeout 30 docker manifest inspect "$image" 2>&1 >/dev/null </dev/null)" && continue
    # 레지스트리가 "없다"고 답한 것만 없는 것으로 본다. 연결 실패 · 권한 · 한도 초과는 확인하지 못한 것이다.
    case "$error" in
      *"manifest unknown"*) exit 1 ;;
      *) echo "deploy: cannot check $image: ${error:-timed out}" >&2; exit 2 ;;
    esac
  done
)

# 이미지가 모두 있는 가장 최근 main 커밋을 출력한다. 설명은 stderr 로 보낸다.
find_deployable_main() {
  local commits commit status skipped=0
  commits="$(git rev-list --first-parent --max-count="$SEARCH_LIMIT" "$MAIN_REF" "^${FIRST_IMAGE_COMMIT}^@")" || return 1
  for commit in $commits; do
    status=0
    images_published "$commit" || status=$?
    case "$status" in
      0)
        echo "deploy: chose ${commit:0:12}, the newest main commit with all images published ($skipped newer without images)" >&2
        echo "$commit"
        return 0
        ;;
      1) skipped=$((skipped + 1)) ;;
      *) echo "deploy: could not check the images of ${commit:0:12}; nothing deployed" >&2; return 1 ;;
    esac
  done
  echo "deploy: no commit with all images among the newest $skipped on main; set DEPLOY_REF" >&2
  return 1
}

# 1단계: 코드를 받은 뒤 새로 받은 스크립트로 다시 실행한다.
# 실행 중인 스크립트 파일이 바뀌어도 이전 내용으로 배포하지 않게 하려는 것이다.
if [[ "${DEPLOY_STAGE:-}" != "build" ]]; then
  requested="${SSH_ORIGINAL_COMMAND:-}"
  if [[ -n "$requested" && ! "$requested" =~ ^[0-9a-f]{40}$ ]]; then
    echo "deploy: rejected command (expected a 40-character commit hash)" >&2
    exit 2
  fi

  exec 9>"$LOCK_FILE"
  flock -n 9 || { echo "deploy: another deploy is running" >&2; exit 1; }
  git fetch --quiet origin
  target="${requested:-${DEPLOY_REF:-}}"
  [[ -n "$target" ]] || target="$(find_deployable_main)" || exit 1
  sha="$(git rev-parse --verify --quiet "${target}^{commit}")" \
    || { echo "deploy: unknown commit $target" >&2; exit 1; }

  # 다시 실행하면 그 커밋의 스크립트가 돌기 때문에 저장소를 바꾸기 전에 거른다.
  if [[ -n "$requested" ]] && ! is_ancestor "$sha" "$MAIN_REF"; then
    echo "deploy: rejected $sha (not on main)" >&2
    exit 1
  fi

  deployed="$(last_deployed)"
  if [[ -n "$requested" && -n "$deployed" && "$sha" != "$deployed" ]] \
    && is_ancestor "$sha" "$deployed" && is_ancestor "$deployed" "$MAIN_REF"; then
    echo "deploy: skipped ${sha:0:12}: newer commit ${deployed:0:12} is already deployed (to roll back, use DEPLOY_REF on the server)"
    exit 0
  fi
  is_ancestor "$FIRST_IMAGE_COMMIT" "$sha" \
    || { echo "deploy: rejected $sha (older than ${FIRST_IMAGE_COMMIT:0:12}, no published images)" >&2; exit 1; }
  # 이미지가 없는 커밋으로 되돌리려다 실패하면 지금 배포의 기록만 잃으므로 먼저 확인한다.
  if [[ -z "$requested" && -n "${DEPLOY_REF:-}" ]] && ! images_published "$sha"; then
    echo "deploy: images of ${sha:0:12} are missing or could not be checked; nothing changed" >&2
    exit 1
  fi
  # 뒤로 옮길 때는 기록을 먼저 지운다. 이전 커밋의 스크립트는 기록을 남기지 않아, 두면 되돌린 뒤의 배포를 잘못 건너뛴다.
  if [[ -n "$deployed" ]] && ! is_ancestor "$deployed" "$sha"; then
    rm -f "$DEPLOYED_FILE"
  fi

  git reset --hard --quiet "$sha"
  DEPLOY_STAGE=build exec "$REPO_DIR/infra/deploy/deploy.sh"
fi

# Config 를 읽는 서비스는 기동할 때만 설정을 읽는다. config-repo/<서비스>.yml 마다 <서비스>_CONFIG_HASH 를 내보내고,
# Compose 가 라벨에 넣어 그 파일이나 공통 application.yml 이 바뀐 서비스만 다시 만들게 한다.
# profile 별 파일(<서비스>-<profile>.yml)은 쓰지 않아 해시에 넣지 않는다. 쓰게 되면 여기도 고친다.
export_config_hashes() {
  local files file service common own
  common="$(git rev-parse HEAD:infra/config-repo/application.yml)" || return 1
  files="$(git -C "$REPO_DIR" ls-tree --name-only HEAD infra/config-repo/)" || return 1
  for file in $files; do
    [[ "$file" == *.yml ]] || continue
    service="$(basename "$file" .yml)"
    [[ "$service" != "application" ]] || continue
    own="$(git rev-parse "HEAD:${file}")" || return 1
    export "$(tr '[:lower:]-' '[:upper:]_' <<<"$service")_CONFIG_HASH=${common:0:12}-${own:0:12}" || return 1
  done
}

# 서비스마다 최근 KEEP_TAGS 개 태그만 남긴다. dev 와 현재 활성 태그는 지우지 않는다.
# 지금 Compose 에 없는 서비스의 이미지도 정리한다. 활성 태그가 없어 하나 적게 남는다.
clean_old_images() {
  local active_images repositories repository active_tag
  # 활성 태그를 모르면 지우지 않는다.
  active_images="$("${COMPOSE[@]}" config --images)" && [[ -n "$active_images" ]] || return 1
  repositories="$(docker images --format '{{.Repository}}' | awk -v prefix="${IMAGE_REGISTRY}/" 'index($0, prefix) == 1' | sort -u)" \
    || return 1
  for repository in $repositories; do
    active_tag="$(awk -v prefix="${repository}:" 'index($0, prefix) == 1 { print substr($0, length(prefix) + 1) }' <<<"$active_images")"
    docker images "$repository" --format '{{.Tag}}' \
      | grep -vx -e dev -e "$IMAGE_TAG" ${active_tag:+-e "$active_tag"} \
      | tail -n +"$KEEP_TAGS" \
      | xargs -r -I{} docker rmi "$repository:{}" >/dev/null || true
  done
}

# NOTE: 실험 중 배포 금지 확인(결정 013)은 플랫폼 API가 생기면 여기에 넣는다.

# -f 를 주지 않아야 infra/.env 의 COMPOSE_FILE 이 적용된다.
cd "$REPO_DIR/infra"
COMPOSE=(docker compose)
HEAD_SHA="$(git rev-parse HEAD)"
IMAGE_TAG="${HEAD_SHA:0:12}"
# 파일 하나만 마운트한 설정은 내용이 바뀌어도 Compose 가 컨테이너를 다시 만들지 않는다. 내용의 해시를 라벨에 넣어 다시 만들게 한다.
PROMETHEUS_CONFIG_HASH="$(git rev-parse HEAD:infra/prometheus/prometheus.yml)"
export IMAGE_TAG IMAGE_REGISTRY PROMETHEUS_CONFIG_HASH
# eval "$(...)" 는 안쪽 실패를 무시하므로 변수에 받은 뒤 실행한다.
service_tags="$("$REPO_DIR/infra/deploy/service-image-tags.sh" HEAD)" \
  || { echo "deploy: cannot compute the service image tags; nothing started" >&2; exit 1; }
eval "$service_tags"
export_config_hashes || { echo "deploy: cannot read infra/config-repo at $IMAGE_TAG; nothing started" >&2; exit 1; }

echo "deploy: $(git log -1 --format='%h %s')"

# build 가 있는 서비스는 받기에 실패해도 Compose 가 경고만 하고 넘어갈 수 있어, 받은 뒤 이미지가 모두 있는지 따로 본다.
"${COMPOSE[@]}" pull --quiet
missing=0
for image in $("${COMPOSE[@]}" config --images); do
  docker image inspect "$image" >/dev/null 2>&1 || { echo "deploy: missing image $image" >&2; missing=1; }
done
[[ "$missing" -eq 0 ]] || exit 1

"${COMPOSE[@]}" up -d --no-build --pull never --remove-orphans --wait --wait-timeout 300
echo "$HEAD_SHA" >"${DEPLOYED_FILE}.tmp"
mv -f "${DEPLOYED_FILE}.tmp" "$DEPLOYED_FILE"
"${COMPOSE[@]}" ps --format '{{.Name}}\t{{.Image}}\t{{.Status}}'

# 여기까지 왔으면 배포는 끝났다. 정리에 실패해도 배포를 실패로 끝내지 않는다.
clean_old_images || echo "deploy: warning: could not clean up old images" >&2

echo "deploy: done $IMAGE_TAG"
