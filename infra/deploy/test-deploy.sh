#!/usr/bin/env bash
# deploy.sh 를 임시 저장소와 가짜 docker 로 실제 실행해 본다. 서버와 이 저장소의 작업 폴더는 건드리지 않는다.
#   infra/deploy/test-deploy.sh                       이 저장소의 deploy.sh 를 시험한다
#   DEPLOY_SCRIPT=<파일> infra/deploy/test-deploy.sh  다른 버전을 시험한다
# 서비스별 태그를 쓰기 전의 deploy.sh 를 git 이력에서 꺼내므로 얕은 clone 에서는 돌지 않는다.
set -euo pipefail

SOURCE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEPLOY_SCRIPT="${DEPLOY_SCRIPT:-$SOURCE_DIR/infra/deploy/deploy.sh}"
# 서비스별 태그(807fcd1)를 쓰기 전 마지막 deploy.sh 가 든 커밋
LEGACY_COMMIT="b474840"
REGISTRY="registry.test/lab"
# 모든 시험 파일은 이 폴더 아래에 둔다. 시험마다 새 하위 폴더를 쓰고, 지우는 것은 끝날 때 이 폴더 하나뿐이다.
WORK="$(mktemp -d)" || { echo "cannot create a temporary directory" >&2; exit 1; }
[[ -n "$WORK" && -d "$WORK" ]] || { echo "cannot create a temporary directory" >&2; exit 1; }
trap 'rm -rf "${WORK:?}"' EXIT
export GIT_CONFIG_GLOBAL="$WORK/gitconfig" GIT_CONFIG_NOSYSTEM=1

git config --global user.name test
git config --global user.email test@example.invalid
git config --global init.defaultBranch main

# --- 가짜 명령 -------------------------------------------------------------
mkdir "$WORK/bin"
# 이미지 이름은 현재 폴더의 compose.yaml 에 있는 image 줄에 환경 변수를 넣어 만든다. 받은 태그를 그대로 확인할 수 있다.
cat >"$WORK/bin/docker" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
echo "$*" >>"$FAKE_STATE/calls"
expand() { sed -n "s/^ *$1: //p" compose.yaml | while read -r line; do eval "echo \"$line\""; done; }
case "$*" in
  "compose config --images")
    [[ ! -f "$FAKE_STATE/up" || ! -f "$FAKE_STATE/fail-config-after-up" ]] || exit 1
    expand image ;;
  "compose pull --quiet") ;;
  "compose up "*)
    [[ ! -f "$FAKE_STATE/fail-up" ]] || exit 1
    { expand image; expand lab.traffic.config; } >"$FAKE_STATE/up" ;;
  "compose ps "*) ;;
  "manifest inspect "*)
    grep -qxF "$3" "$FAKE_STATE/published" || { echo "manifest unknown" >&2; exit 1; } ;;
  "image inspect "*) grep -qxF "$3" "$FAKE_STATE/published" ;;
  "images --format {{.Repository}}") cut -d: -f1 "$FAKE_STATE/local" ;;
  "images "*" --format {{.Tag}}") sed -n "s|^$2:||p" "$FAKE_STATE/local" ;;
  "rmi "*) [[ ! -f "$FAKE_STATE/fail-rmi" ]] || exit 1; echo "$2" >>"$FAKE_STATE/removed" ;;
  *) echo "fake docker: unexpected: $*" >&2; exit 64 ;;
esac
FAKE
# macOS 에는 flock 이 없다. 잠금 자체는 이 시험의 대상이 아니다.
command -v flock >/dev/null || printf '#!/bin/sh\nexit 0\n' >"$WORK/bin/flock"
command -v timeout >/dev/null || printf '#!/bin/sh\nshift\nexec "$@"\n' >"$WORK/bin/timeout"
chmod +x "$WORK"/bin/*

# --- 시험 저장소 -----------------------------------------------------------
git init -q "$WORK/seed"
cd "$WORK/seed"
mkdir -p infra/deploy infra/config-repo infra/prometheus app web

commit() { git add -A; git commit -q -m "$1"; git rev-parse HEAD; }
image() { echo "$REGISTRY/$1:${2:0:12}"; }

# 태그 스크립트의 대역. $1: app 이미지의 태그를 정하는 경로 목록
write_tag_script() {
  cat >infra/deploy/service-image-tags.sh <<TAGS
#!/usr/bin/env bash
set -euo pipefail
root="\$(cd "\$(dirname "\${BASH_SOURCE[0]}")/../.." && pwd)"
app="\$(git -C "\$root" log -1 --format=%H "\$1" -- $1)"
web="\$(git -C "\$root" log -1 --format=%H "\$1" -- web)"
echo "export APP_IMAGE_TAG=\${app:0:12}"
echo "export WEB_IMAGE_TAG=\${web:0:12}"
TAGS
  chmod +x infra/deploy/service-image-tags.sh
}

echo 1 >app/code
echo 1 >app/extra
echo 1 >web/code
echo common >infra/config-repo/application.yml
echo app >infra/config-repo/app.yml
echo web >infra/config-repo/web.yml
echo x >infra/prometheus/prometheus.yml
cat >infra/compose.yaml <<'YAML'
services:
  app:
    image: ${IMAGE_REGISTRY}/app:${IMAGE_TAG:-dev}
  web:
    image: ${IMAGE_REGISTRY}/web:${IMAGE_TAG:-dev}
YAML
root="$(commit root)"
# FIRST_IMAGE_COMMIT 만 시험 저장소의 첫 커밋으로 바꾼다.
install_script() {
  sed "s/^FIRST_IMAGE_COMMIT=.*/FIRST_IMAGE_COMMIT=\"$root\"/" >infra/deploy/deploy.sh
  chmod +x infra/deploy/deploy.sh
}
git -C "$SOURCE_DIR" show "$LEGACY_COMMIT:infra/deploy/deploy.sh" | install_script
legacy="$(commit "one tag for all images")"
install_script <"$DEPLOY_SCRIPT"
cat >infra/compose.yaml <<'YAML'
services:
  app:
    image: ${IMAGE_REGISTRY}/app:${APP_IMAGE_TAG:-${IMAGE_TAG:-dev}}
    labels:
      lab.traffic.config: app=${APP_CONFIG_HASH:-dev}
  web:
    image: ${IMAGE_REGISTRY}/web:${WEB_IMAGE_TAG:-${IMAGE_TAG:-dev}}
    labels:
      lab.traffic.config: web=${WEB_CONFIG_HASH:-dev}
YAML
write_tag_script app/code
echo 2 >app/code
echo 2 >web/code
tagged="$(commit "per-service tags")"
# 이 커밋의 목록에는 app/extra 가 없어 CI 는 app:tagged 를 쓴다. 다음 커밋의 목록으로 계산하면 아무도 만들지 않은 app:extra 가 나온다.
echo 2 >app/extra
extra="$(commit "path missing from the list")"
write_tag_script "app/code app/extra"
echo 3 >app/code
echo 3 >web/code
listed="$(commit "extend the list")"
echo app2 >infra/config-repo/app.yml
service_config="$(commit "service config")"
echo common2 >infra/config-repo/application.yml
common_config="$(commit "common config")"
printf '#!/usr/bin/env bash\necho "export APP_IMAGE_TAG="\nexit 3\n' >infra/deploy/service-image-tags.sh
broken="$(commit "broken tag script")"
git clone -q --bare "$WORK/seed" "$WORK/origin.git"

# --- 도구 ------------------------------------------------------------------
# $1 커밋에 머물러 있는 새 서버를 새 폴더에 만든다. 있는 이미지는 CI 처럼 각 커밋의 목록으로 계산한 것이다.
new_server() {
  case_number=$((case_number + 1))
  CASE="$WORK/$group-$case_number"
  SERVER="$CASE/server"
  export FAKE_STATE="$CASE/state"
  mkdir -p "$FAKE_STATE" "$CASE/home"
  git clone -q "$WORK/origin.git" "$SERVER"
  git -C "$SERVER" reset -q --hard "$1"
  echo "$1" >"$CASE/home/.traffic-lab-deploy.last"
  : >"$FAKE_STATE/removed"
  {
    image app "$legacy"
    image web "$legacy"
    image app "$tagged"
    image web "$tagged"
    image app "$listed"
    image web "$listed"
  } | tee "$FAKE_STATE/published" >"$FAKE_STATE/local"
}
# 인자는 환경 변수다. 출력은 output, 종료 코드는 status 에 담는다.
deploy() {
  status=0
  : >"$FAKE_STATE/calls"
  output="$(env HOME="$CASE/home" PATH="$WORK/bin:$PATH" IMAGE_REGISTRY="$REGISTRY" "$@" \
    "$SERVER/infra/deploy/deploy.sh" 2>&1 </dev/null)" || status=$?
}
check() {
  local name="$1"
  shift
  if "$@"; then
    echo "ok   - $name"
  else
    echo "FAIL - $name (exit $status)"
    sed 's/^/       /' <<<"$output"
    failures=$((failures + 1))
  fi
}
exited() { [[ "$status" -eq "$1" ]]; }
failed() { [[ "$status" -ne 0 ]]; }
succeeded() { [[ "$status" -eq 0 && "$output" == *"deploy: done"* ]]; }
at() { [[ "$(git -C "$SERVER" rev-parse HEAD)" == "$1" ]]; }
recorded() { [[ "$(cat "$CASE/home/.traffic-lab-deploy.last" 2>/dev/null)" == "$1" ]]; }
started() { grep -qxF "$1" "$FAKE_STATE/up" 2>/dev/null; }
not_called() { ! grep -q "^$1" "$FAKE_STATE/calls"; }
removed() { grep -qxF "$1" "$FAKE_STATE/removed"; }
kept() { ! removed "$1"; }
says() { [[ "$output" == *"$1"* ]]; }
label() { grep "^$1=" "$FAKE_STATE/up" 2>/dev/null || true; }
same() { [[ -n "$1" && "$1" == "$2" ]]; }
differs() { [[ -n "$1" && -n "$2" && "$1" != "$2" ]]; }

# --- 시험 ------------------------------------------------------------------
test_actions() {
  echo "# deploy from Actions"
  new_server "$tagged"
  deploy SSH_ORIGINAL_COMMAND="$listed"
  check "deploys the commit" succeeded
  check "starts the tag of that commit" started "$(image app "$listed")"
  check "records the commit" recorded "$listed"
  deploy SSH_ORIGINAL_COMMAND="$tagged"
  check "skips an older commit" says "skipped ${tagged:0:12}"
  check "skip exits 0" exited 0
  check "skip keeps the checkout" at "$listed"
  check "skip starts nothing" not_called "compose up"
  deploy SSH_ORIGINAL_COMMAND="not a hash"
  check "rejects other commands" exited 2
}

test_labels() {
  echo "# config labels"
  local app_label web_label changed_app_label
  new_server "$tagged"
  deploy SSH_ORIGINAL_COMMAND="$listed"
  app_label="$(label app)"
  web_label="$(label web)"
  check "labels have a hash" differs "$app_label" "app=dev"
  deploy SSH_ORIGINAL_COMMAND="$service_config"
  check "a service file changes that service" differs "$app_label" "$(label app)"
  check "a service file leaves the others" same "$web_label" "$(label web)"
  changed_app_label="$(label app)"
  deploy SSH_ORIGINAL_COMMAND="$common_config"
  check "the common file changes app" differs "$changed_app_label" "$(label app)"
  check "the common file changes web" differs "$web_label" "$(label web)"
  touch "$SERVER/infra/config-repo/untracked.yml"
  deploy DEPLOY_REF="$listed"
  check "rollback works with an untracked config file" succeeded
  check "rollback restores the app label" same "$app_label" "$(label app)"
  check "rollback restores the web label" same "$web_label" "$(label web)"
}

test_rollback() {
  echo "# the check before a rollback uses the script of the target commit"
  new_server "$listed"
  deploy DEPLOY_REF="$extra"
  check "rolls back across a list change" succeeded
  check "starts the tag CI built for that commit" started "$(image app "$tagged")"
  new_server "$listed"
  deploy DEPLOY_REF="$legacy"
  check "rolls back to a commit without the tag script" succeeded
  check "starts the commit tag" started "$(image app "$legacy")"
  # deploy.sh 의 한계에 적은 내용이다. 되돌린 뒤에는 옛 스크립트가 돈다.
  deploy DEPLOY_REF="$service_config"
  check "the old script refuses to go forward with DEPLOY_REF" exited 1
  check "that refusal keeps the checkout" at "$legacy"
  deploy SSH_ORIGINAL_COMMAND="$service_config"
  check "it goes forward with the input Actions sends" succeeded
  check "it starts the per-service tag" started "$(image app "$listed")"
  new_server "$listed"
  grep -vxF "$(image app "$tagged")" "$FAKE_STATE/local" >"$FAKE_STATE/published"
  deploy DEPLOY_REF="$extra"
  check "refuses when an image is missing" exited 1
  check "refusal keeps the checkout" at "$listed"
  check "refusal keeps the record" recorded "$listed"
}

test_tag_script() {
  echo "# failing tag script"
  new_server "$listed"
  deploy SSH_ORIGINAL_COMMAND="$broken"
  check "the deploy fails" failed
  check "stops before pull" not_called "compose pull"
  check "stops before up" not_called "compose up"
  check "keeps the record" recorded "$listed"
  new_server "$listed"
  deploy DEPLOY_REF="$broken"
  check "a manual deploy is refused first" exited 1
  check "refusal keeps the checkout" at "$listed"
}

test_start() {
  echo "# failing start"
  new_server "$tagged"
  touch "$FAKE_STATE/fail-up"
  deploy SSH_ORIGINAL_COMMAND="$listed"
  check "the deploy fails" failed
  check "keeps the record" recorded "$tagged"
}

fill_local() {
  local i
  {
    for i in 1 2 3 4 5 6; do echo "$REGISTRY/aaa-gone:old$i"; done
    for i in 1 2 3 4 5 6; do echo "$REGISTRY/web:old$i"; done
    echo "$REGISTRY/aaa-gone:dev"
    echo "$REGISTRY/web:dev"
    image web "$listed"
    echo "other.test/x:1"
  } >"$FAKE_STATE/local"
}
test_cleanup() {
  echo "# image cleanup"
  new_server "$tagged"
  fill_local
  # 이미지가 바뀌지 않은 커밋이라 활성 태그가 IMAGE_TAG 와 다르다.
  deploy SSH_ORIGINAL_COMMAND="$service_config"
  check "a repository missing from Compose does not fail the deploy" succeeded
  check "its old tags are removed" removed "$REGISTRY/aaa-gone:old5"
  check "its recent tags are kept" kept "$REGISTRY/aaa-gone:old4"
  check "its dev tag is kept" kept "$REGISTRY/aaa-gone:dev"
  check "the next repository is cleaned" removed "$REGISTRY/web:old6"
  check "the active tag is kept" kept "$(image web "$listed")"
  check "dev is kept" kept "$REGISTRY/web:dev"
  check "other images are kept" kept "other.test/x:1"
  new_server "$tagged"
  fill_local
  touch "$FAKE_STATE/fail-rmi"
  deploy SSH_ORIGINAL_COMMAND="$listed"
  check "a failing rmi does not fail the deploy" succeeded
  new_server "$tagged"
  fill_local
  touch "$FAKE_STATE/fail-config-after-up"
  deploy SSH_ORIGINAL_COMMAND="$listed"
  check "unknown active tags do not fail the deploy" succeeded
  check "unknown active tags remove nothing" not_called rmi
  check "the log has a warning" says "warning"
}

# 서비스 정의 안(다음 서비스 전)에 그 서비스의 변수를 쓴 라벨이 있어야 한다.
has_label() {
  local var
  var="$(tr '[:lower:]-' '[:upper:]_' <<<"$1")_CONFIG_HASH"
  cat "$SOURCE_DIR"/infra/compose.*.yaml \
    | awk -v service="  $1:" -v label="      lab.traffic.config: \${$var:-dev}" \
      '/^  [^ #]/ { inside = ($0 == service) } inside && $0 == label { found = 1 } END { exit !found }'
}
test_real_compose() {
  echo "# every Config client has its file and its label"
  status=0
  output=""
  local file service clients
  for file in "$SOURCE_DIR"/infra/config-repo/*.yml; do
    service="$(basename "$file" .yml)"
    [[ "$service" != "application" ]] || continue
    check "$service has a label" has_label "$service"
  done
  # 해시는 config-repo 의 파일마다 만들므로, 공통 설정만 읽는 서비스도 자기 파일이 있어야 한다.
  clients="$(git -C "$SOURCE_DIR" grep -l 'configserver:' -- '*/src/main/resources/application.yml')"
  for file in $clients; do
    service="$(basename "${file%/src/main/resources/application.yml}")"
    check "$service has a config-repo file" test -f "$SOURCE_DIR/infra/config-repo/$service.yml"
  done
}

# 묶음끼리는 폴더를 나눠 쓰므로 함께 돌린다. 출력은 차례대로 보여 준다.
groups=(test_actions test_labels test_rollback test_tag_script test_start test_cleanup test_real_compose)
pids=()
for group in "${groups[@]}"; do
  (
    case_number=0
    failures=0
    "$group"
    [[ "$failures" -eq 0 ]]
  ) >"$WORK/$group.log" 2>&1 &
  pids+=("$!")
done
failed_groups=0
for i in "${!groups[@]}"; do
  wait "${pids[$i]}" || failed_groups=$((failed_groups + 1))
  cat "$WORK/${groups[$i]}.log"
done
if [[ "$failed_groups" -gt 0 ]]; then
  echo "$failed_groups of ${#groups[@]} groups failed"
  exit 1
fi
echo "all passed"
