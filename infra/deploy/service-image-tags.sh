#!/usr/bin/env bash
# 각 서비스의 마지막 변경 커밋 앞 12자리를 계산해 서비스별 이미지 태그를 출력한다.
#   service-image-tags.sh [<git-ref>]        eval 용 `export <SERVICE>_IMAGE_TAG=<sha12>` 출력
#   service-image-tags.sh --json [<git-ref>] JSON 객체 `{"service":"<sha12>",...}` 출력
set -euo pipefail

JSON_MODE=false
if [[ "${1:-}" == "--json" ]]; then
  JSON_MODE=true
  shift
fi

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REF="${1:-HEAD}"
REF_SHA="$(git -C "$REPO_ROOT" rev-parse --verify "${REF}^{commit}")"
FALLBACK_TAG="${REF_SHA:0:12}"

COMMON_SPRING_PATHS=(
  gradlew
  settings.gradle.kts
  build.gradle.kts
  gradle
  buildSrc
  infra/docker/spring-service.Dockerfile
)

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

tag_for_paths() {
  local sha
  sha="$(git -C "$REPO_ROOT" log -1 --format=%H "$REF_SHA" -- "$@" 2>/dev/null || true)"
  if [[ -n "$sha" ]]; then
    echo "${sha:0:12}"
  else
    echo "$FALLBACK_TAG"
  fi
}

service_tag() {
  case "$1" in
    discovery-server)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/discovery-server ;;
    config-server)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/config-server ;;
    gateway)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/gateway ;;
    sample-service)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/scenario-contract scenarios/sample/services/sample-service ;;
    experiment-service)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/scenario-contract platform/experiment-service ;;
    load-runner)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/scenario-contract platform/load-runner platform/load-runner-api scenarios/sample/load scenarios/subscription/load scenarios/ticketing/load ;;
    ticketing-service)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/scenario-contract scenarios/ticketing/services/ticketing-service ;;
    subscription-service)
      tag_for_paths "${COMMON_SPRING_PATHS[@]}" platform/scenario-contract scenarios/subscription/services/subscription-service ;;
    edge)
      tag_for_paths frontend infra/edge/nginx.conf infra/docker/edge.Dockerfile ;;
    *)
      echo "unknown service: $1" >&2
      return 1 ;;
  esac
}

if [[ "$JSON_MODE" == "true" ]]; then
  printf '{'
  for i in "${!SERVICES[@]}"; do
    svc="${SERVICES[$i]}"
    tag="$(service_tag "$svc")"
    [[ "$i" -gt 0 ]] && printf ','
    printf '"%s":"%s"' "$svc" "$tag"
  done
  printf '}\n'
else
  for svc in "${SERVICES[@]}"; do
    var="$(echo "$svc" | tr '[:lower:]-' '[:upper:]_')_IMAGE_TAG"
    printf 'export %s=%s\n' "$var" "$(service_tag "$svc")"
  done
fi
