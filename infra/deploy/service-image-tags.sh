#!/usr/bin/env bash
# 각 서비스의 마지막 변경 커밋 앞 12자리를 계산해 서비스별 이미지 태그를 출력한다.
#   service-image-tags.sh [<git-ref>]        eval 용 `export <SERVICE>_IMAGE_TAG=<sha12>` 출력
#   service-image-tags.sh --json [<git-ref>] JSON 객체 `{"service":"<sha12>",...}` 출력
#   service-image-tags.sh --paths            서비스마다 이미지에 영향을 주는 경로를 `<service><탭><경로>`로 출력(CI 의 목록 검사용)
# 서비스 하나라도 계산하지 못하면 아무것도 출력하지 않고 실패한다. 틀린 태그를 내면 옛 이미지가 조용히 배포된다.
#
# 서비스를 Compose 에 더하면 SERVICES 와 service_paths 에도 더한다. 모듈 의존이나 Dockerfile 의 COPY 가 늘면 service_paths 를 고친다.
# 빠뜨리면 CI 의 .github/scripts/check_image_paths.py 가 무엇을 더할지 알려 주며 실패한다.
set -euo pipefail

MODE=export
case "${1:-}" in
  --json) MODE=json; shift ;;
  --paths) MODE=paths; shift ;;
esac

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

SERVICES=(
  discovery-server
  config-server
  gateway
  sample-service
  experiment-service
  load-runner
  ticketing-service
  subscription-service
  edge
)

spring_paths() {
  printf '%s\n' .dockerignore gradlew settings.gradle.kts build.gradle.kts gradle buildSrc \
    infra/docker/spring-service.Dockerfile "$@"
}

# 경로는 git pathspec 이다. 폴더 이름에 *를 쓰면 폴더 안의 파일과 맞지 않으므로 :(glob)과 /**를 쓴다.
service_paths() {
  case "$1" in
    discovery-server) spring_paths platform/discovery-server ;;
    config-server) spring_paths platform/config-server ;;
    gateway) spring_paths platform/gateway ;;
    sample-service) spring_paths platform/scenario-contract scenarios/sample/services/sample-service ;;
    experiment-service) spring_paths platform/scenario-contract platform/experiment-service ;;
    load-runner)
      spring_paths platform/scenario-contract platform/load-runner platform/load-runner-api ':(glob)scenarios/*/load/**' ;;
    ticketing-service) spring_paths platform/scenario-contract scenarios/ticketing/services/ticketing-service ;;
    subscription-service) spring_paths platform/scenario-contract scenarios/subscription/services/subscription-service ;;
    edge) printf '%s\n' .dockerignore frontend infra/edge/nginx.conf infra/docker/edge.Dockerfile ;;
    *)
      echo "service-image-tags: no path list for $1" >&2
      return 1 ;;
  esac
}

if [[ "$MODE" == paths ]]; then
  for svc in "${SERVICES[@]}"; do
    paths="$(service_paths "$svc")"
    while IFS= read -r path; do printf '%s\t%s\n' "$svc" "$path"; done <<<"$paths"
  done
  exit 0
fi

REF="${1:-HEAD}"
REF_SHA="$(git -C "$REPO_ROOT" rev-parse --verify "${REF}^{commit}")"
EMPTY_TREE="$(git -C "$REPO_ROOT" hash-object -t tree /dev/null)"

# 목록의 경로 가운데 그 커밋에 없는 것. 두면 이동하거나 지운 모듈의 태그가 옛 커밋에 고정된다.
all_paths="$(for svc in "${SERVICES[@]}"; do service_paths "$svc" || exit 1; done)"
missing=""
while IFS= read -r path; do
  status=0
  git -C "$REPO_ROOT" diff --quiet "$EMPTY_TREE" "$REF_SHA" -- "$path" || status=$?
  case "$status" in
    1) ;;
    0) missing+="$path"$'\n' ;;
    *) echo "service-image-tags: cannot read $path in ${REF_SHA:0:12}" >&2; exit 1 ;;
  esac
done <<<"$(sort -u <<<"$all_paths")"

# 이 목록은 이 스크립트가 든 커밋의 것이다. 스크립트가 다른 커밋(되돌릴 때의 과거 커밋)에는 아직 없던 서비스나 경로가 있을 수 있어,
# 그때만 없는 경로를 빼고 계산하고 알린다. 아직 없던 서비스의 태그는 그 커밋의 Compose 가 쓰지 않지만, 모듈을 옮기기 전 커밋이면
# 그 서비스의 태그가 틀릴 수 있다. 정확한 태그는 그 커밋에 든 스크립트로 계산한다.
if [[ -n "$missing" ]]; then
  own_blob="$(git hash-object --no-filters "${BASH_SOURCE[0]}")"
  if [[ "$(git -C "$REPO_ROOT" rev-parse --verify --quiet "$REF_SHA:infra/deploy/service-image-tags.sh" || true)" == "$own_blob" ]]; then
    echo "service-image-tags: these listed paths are not in ${REF_SHA:0:12}; fix service_paths in infra/deploy/service-image-tags.sh:" >&2
    printf '%s' "$missing" >&2
    exit 1
  fi
  echo "service-image-tags: warning: ${REF_SHA:0:12} has another path list; ignoring paths it does not have: ${missing//$'\n'/ }" >&2
fi

# $(...) 안에서는 set -e 가 꺼지므로 실패를 하나씩 돌려준다.
service_tag() {
  local paths path sha present=()
  paths="$(service_paths "$1")" || return 1
  while IFS= read -r path; do
    [[ $'\n'"$missing" == *$'\n'"$path"$'\n'* ]] || present+=("$path")
  done <<<"$paths"
  # 경로 없이 git log 를 부르면 아무 커밋이나 나온다.
  if [[ "${#present[@]}" -gt 0 ]]; then
    sha="$(git -C "$REPO_ROOT" log -1 --format=%H "$REF_SHA" -- "${present[@]}")" || return 1
  fi
  if [[ ! "${sha:-}" =~ ^[0-9a-f]{40}$ ]]; then
    echo "service-image-tags: no commit found for $1 in ${REF_SHA:0:12}" >&2
    return 1
  fi
  echo "${sha:0:12}"
}

output=""
for svc in "${SERVICES[@]}"; do
  tag="$(service_tag "$svc")"
  if [[ "$MODE" == json ]]; then
    output+="${output:+,}\"$svc\":\"$tag\""
  else
    output+="export $(tr '[:lower:]-' '[:upper:]_' <<<"$svc")_IMAGE_TAG=$tag"$'\n'
  fi
done
if [[ "$MODE" == json ]]; then
  printf '{%s}\n' "$output"
else
  printf '%s' "$output"
fi
