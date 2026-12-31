#!/usr/bin/env bash
# 레지스트리에 이미지가 있으면 0, 없으면 1, 확인하지 못하면 2 로 끝난다. 먼저 레지스트리에 로그인해야 한다:
# 로그인하지 않으면 GHCR 은 아직 없는 패키지(새 서비스)에 "없다"가 아니라 denied 로 답한다.
set -uo pipefail

ATTEMPTS=3
for ((attempt = 1; attempt <= ATTEMPTS; attempt++)); do
  error="$(timeout 20 docker manifest inspect "$1" 2>&1 >/dev/null </dev/null)" && exit 0
  # "없다"는 답만 없는 것으로 본다. 연결 실패 · 권한 · 한도 초과를 없는 것으로 보면 있는 태그를 덮어쓴다.
  [[ "$error" == *"manifest unknown"* ]] && exit 1
  echo "cannot check $1 (attempt $attempt/$ATTEMPTS): ${error:-timed out}" >&2
  ((attempt < ATTEMPTS)) && sleep $((attempt * 5))
done
exit 2
