#!/usr/bin/env bash
# run-experiments.sh, summarize.sh, record-host.sh 를 가짜 docker · curl · cgroup 으로 끝까지 실행해 본다. 서버와 이 저장소의 작업 폴더는 건드리지 않는다.
#   infra/measure/test-measure.sh                     이 저장소의 스크립트를 시험한다
#   MEASURE_DIR=<폴더> infra/measure/test-measure.sh  다른 버전(run-experiments.sh · summarize.sh 가 든 폴더)을 시험한다
#   BASH5=<경로> infra/measure/test-measure.sh        record-host.sh 를 돌릴 bash 5 이상. 기본은 PATH 의 bash 이고, 5 보다 낮으면 그 시험을 건너뛴다
set -euo pipefail

SOURCE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MEASURE_DIR="${MEASURE_DIR:-$SOURCE_DIR}"
# 모든 시험 파일은 이 폴더 아래에 둔다. 지우는 것은 끝날 때 이 폴더 하나뿐이다.
WORK="$(mktemp -d)" || { echo "cannot create a temporary directory" >&2; exit 1; }
[[ -n "$WORK" && -d "$WORK" ]] || { echo "cannot create a temporary directory" >&2; exit 1; }
trap 'rm -rf "${WORK:?}"' EXIT

# 실제 홈의 배포 기록과 잠금 파일을 쓰지 않는다.
export HOME="$WORK/home" FAKE_STATE="$WORK/state"
mkdir "$HOME" "$FAKE_STATE" "$WORK/bin"

REAL_SLEEP="$(command -v sleep)"
export REAL_SLEEP

# --- 가짜 명령 -------------------------------------------------------------
cat >"$WORK/bin/docker" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
# 배포 잠금(fd 9)을 자식에게 넘기면 실패한다.
if { : >&9; } 2>/dev/null; then echo "docker inherited fd 9" >>"$FAKE_STATE/leaks"; exit 70; fi
case "$*" in
  "compose config --no-interpolate") cat "$FAKE_STATE/compose" ;;
  "ps --filter label=com.docker.compose.project=traffic-lab "*)
    case "$*" in
      # 고치기 전 스크립트가 부르는 형식
      *'{{.Label "lab.traffic.commit"}}') cut -f2 "$FAKE_STATE/containers" | sed 's/.*://' ;;
      *'--filter label=com.docker.compose.oneoff=False '*) cat "$FAKE_STATE/containers" ;;
      *) echo "fake docker: unexpected: $*" >&2; exit 64 ;;
    esac ;;
  # 컨테이너별 "서비스 상태 헬스 재시작횟수". 파일이 없으면 docker 가 답하지 않는 것이다. health.after 는 실험을 만든 뒤의 값이다.
  "ps -aq --filter label=com.docker.compose.project=traffic-lab --filter label=com.docker.compose.oneoff=False")
    [[ ! -f "$FAKE_STATE/hang" ]] || exec "$REAL_SLEEP" 30
    [[ ! -s "$FAKE_STATE/health" ]] || echo id1
    [[ -f "$FAKE_STATE/health" ]] ;;
  # 형식이 틀리면 진짜 docker 는 실패하거나 다른 값을 낸다. 글자까지 같은지 본다.
  'inspect --format {{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.RestartCount}} id1')
    file="$FAKE_STATE/health"
    if [[ -f "$FAKE_STATE/health.after" ]] && grep -qx "POST runs" "$FAKE_STATE/calls" 2>/dev/null; then file="$FAKE_STATE/health.after"; fi
    cat "$file"
    # 목록을 받은 뒤 사라진 컨테이너가 있으면 나머지를 내고도 실패한다. 한 번만 그렇게 한다.
    if [[ -f "$FAKE_STATE/vanish" ]]; then rm "$FAKE_STATE/vanish"; exit 1; fi ;;
  *) echo "fake docker: unexpected: $*" >&2; exit 64 ;;
esac
FAKE
# 실행 API 대역. 상태는 $FAKE_STATE 의 state(고정값)가 있으면 그것, 없으면 두 번 RUNNING 뒤 COMPLETED 다.
cat >"$WORK/bin/curl" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
if { : >&9; } 2>/dev/null; then echo "curl inherited fd 9" >>"$FAKE_STATE/leaks"; exit 70; fi
method=GET out="" url=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    -o) out=$2; shift ;;
    -X) method=$2; shift ;;
    -H | --data-binary | --connect-timeout | --max-time | --retry | --retry-delay) shift ;;
    http*) url=$1 ;;
  esac
  shift
done
echo "$method ${url#*/api/}" >>"$FAKE_STATE/calls"
run_json() {
  printf '{"runId":"r1","state":"%s","scenarioId":"sample","strategy":{"strategyId":"hello"},"settings":{"load":{"shape":"RAMP_HOLD","rampSeconds":1,"holdSeconds":2,"virtualUsers":10},"settings":{}},"faults":[],"summary":{"avgTps":10,"errorRate":0,"latencyMillis":{"p99":9}},"endReason":{}}' "$1"
}
case "$method ${url#*/api/}" in
  "GET runs") body='{"items":[]}' ;;
  "POST runs") body='{"runs":[{"runId":"r1"}]}'; echo 0 >"$FAKE_STATE/polls" ;;
  "POST runs/r1/cancel") echo CANCELLED >"$FAKE_STATE/state"; body='{}' ;;
  "GET runs/r1")
    if [[ -f "$FAKE_STATE/state" ]]; then state="$(cat "$FAKE_STATE/state")"; else
      polls=$(($(cat "$FAKE_STATE/polls") + 1)); echo "$polls" >"$FAKE_STATE/polls"
      if [[ "$polls" -le 2 ]]; then state=RUNNING; elif [[ -f "$FAKE_STATE/failed" ]]; then state=FAILED; else state=COMPLETED; fi
    fi
    body="$(run_json "$state")" ;;
  "GET runs/r1/metrics")
    body='[{"second":1,"tps":5,"outcomes":{"success":5,"rejected":0,"contention":0,"failure":0},"latencyMillis":{"p50":1,"p95":2,"p99":3}},{"second":2,"tps":10,"outcomes":{"success":10,"rejected":0,"contention":0,"failure":0},"latencyMillis":{"p50":1,"p95":2,"p99":3}},{"second":3,"tps":10,"outcomes":{"success":10,"rejected":0,"contention":0,"failure":0},"latencyMillis":{"p50":1,"p95":2,"p99":3}}]' ;;
  *) echo "fake curl: unexpected: $method $url" >&2; exit 22 ;;
esac
if [[ -n "$out" ]]; then [[ "$out" == /dev/null ]] || printf '%s\n' "$body" >"$out"; else printf '%s\n' "$body"; fi
FAKE
# 상태 조회 사이의 1초를 줄인다. 진짜 sleep 은 아래 호스트 기록 시험만 쓴다.
printf '#!/bin/sh\nexec "%s" 0.05\n' "$REAL_SLEEP" >"$WORK/bin/sleep"
# macOS 에는 flock 이 없다. 잠금 자체는 flock 이 있는 곳에서만 확인한다.
has_flock=0
if command -v flock >/dev/null; then has_flock=1; fi
[[ "$has_flock" -eq 1 ]] || printf '#!/bin/sh\nexit 0\n' >"$WORK/bin/flock"
chmod +x "$WORK"/bin/*
export PATH="$WORK/bin:$PATH"

# --- 시험 대상 ---------------------------------------------------------------
# 태그 확인은 스크립트 옆의 ../deploy/service-image-tags.sh 를 부르므로, 임시 저장소의 infra 로 옮겨 대역을 둔다.
mkdir -p "$WORK/repo/infra/measure" "$WORK/repo/infra/deploy"
cp "$MEASURE_DIR/run-experiments.sh" "$MEASURE_DIR/summarize.sh" "$WORK/repo/infra/measure/"
cat >"$WORK/repo/infra/deploy/service-image-tags.sh" <<'FAKE'
#!/usr/bin/env bash
if { : >&9; } 2>/dev/null; then echo "tag script inherited fd 9" >>"$FAKE_STATE/leaks"; exit 70; fi
[[ "$1" == --json && -f "$FAKE_STATE/tags-$2" ]] || exit 1
cat "$FAKE_STATE/tags-$2"
FAKE
chmod +x "$WORK/repo/infra/deploy/service-image-tags.sh"
RUN="$WORK/repo/infra/measure/run-experiments.sh"
SUMMARIZE="$WORK/repo/infra/measure/summarize.sh"

COMMIT_A="$(printf 'a%.0s' {1..40})"
COMMIT_B="$(printf 'b%.0s' {1..40})"
REG=registry.test/lab
# docker ps 가 내는 "서비스<탭>이미지<탭>설정 라벨". 이름순이 아니게 둔다. $1: gateway 태그, $2: gateway 설정 라벨
containers() {
  printf 'gateway\t%s/gateway:%s\t%s\n' "$REG" "$1" "${2:-c1}"
  printf 'redis\tredis:8.12.1-alpine\t\n'
  printf 'edge\t%s/edge:222222222222\t\n' "$REG"
}
echo "services: {}" >"$FAKE_STATE/compose"
echo '{"mode":"x","run":{"load":{"mode":"FIXED_RATE","shape":"RAMP_HOLD","requestsPerSecond":10,"virtualUsers":10,"rampSeconds":1,"holdSeconds":2}},"scenarioId":"sample"}' >"$WORK/config.json"
echo '{"gateway":"111111111111","edge":"222222222222","sample-service":"333333333333"}' >"$FAKE_STATE/tags-$COMMIT_A"

# 재시작 횟수와 상태를 기록하는 세 서비스. $1: gateway 상태와 헬스, $2: gateway 재시작 횟수
health() { printf 'edge running healthy 5\nload-runner running healthy 0\nticketing-service running healthy 1\ngateway %s %s\n' "$1" "$2"; }
health "running healthy" 0 >"$FAKE_STATE/health"

failures=0
ok() { printf 'ok   %s\n' "$1"; }
bad() { printf 'FAIL %s\n' "$1"; failures=$((failures + 1)); }
check() { local name=$1; shift; if "$@"; then ok "$name"; else bad "$name"; fi; }
has() { grep -qF -- "$2" "$1"; }
lacks() { ! grep -qF -- "$2" "$1"; }
meta_is() { jq -e "$2" "$1" >/dev/null; }

# $1: 결과 폴더. 나머지는 run-experiments.sh 옵션
measure() {
  local out=$1; shift
  rm -f "$FAKE_STATE/state"
  : >"$FAKE_STATE/calls"
  "$RUN" -c "$WORK/config.json" -o "$out" -w 0 "$@" >"$out.log" 2>&1
}
deployed() { printf '%s\n' "$1" >"$HOME/.traffic-lab-deploy.last"; }

# 1. 정상 기록
containers 111111111111 >"$FAKE_STATE/containers"
deployed "$COMMIT_A"
check "a normal run succeeds" measure "$WORK/normal"
meta="$WORK/normal/run-001.meta.json"
check "meta has the deployed commit" meta_is "$meta" ".deployedCommit == \"$COMMIT_A\""
check "meta has the images by service in name order" meta_is "$meta" \
  '(.serviceImages | keys_unsorted) == ["edge","gateway","redis"] and .serviceImages.gateway == "111111111111" and .serviceImages.redis == "8.12.1-alpine"'
check "meta has only the config labels that exist" meta_is "$meta" '.serviceConfigs == {gateway: "c1"}'
check "meta drops the nameless hash list and keeps the compose hash" meta_is "$meta" \
  '(has("commit") | not) and (.composeConfigSha256 | length) == 64'
check "matching images give no warning" lacks "$WORK/normal.log" "WARNING"

# 2. 배포 기록이 없거나 틀림
rm -f "$HOME/.traffic-lab-deploy.last"
check "a run without the deploy record succeeds" measure "$WORK/nolast"
check "missing record leaves the commit empty" meta_is "$WORK/nolast/run-001.meta.json" '.deployedCommit == ""'
check "missing record leaves a note" has "$WORK/nolast.log" "deployed commit not recorded"
for value in abc123 "${COMMIT_A}0" "${COMMIT_A:0:39}Z" ""; do
  deployed "$value"
  out="$WORK/bad-${#value}"
  check "a run with a bad record (${#value} chars) succeeds" measure "$out"
  check "bad record (${#value} chars) leaves the commit empty" meta_is "$out/run-001.meta.json" '.deployedCommit == ""'
  check "bad record (${#value} chars) leaves a note" has "$out.log" "deployed commit not recorded"
done
printf '%s' "$COMMIT_A" >"$HOME/.traffic-lab-deploy.last"
check "a record without a newline succeeds" measure "$WORK/nonewline"
check "a record without a newline is read" meta_is "$WORK/nonewline/run-001.meta.json" ".deployedCommit == \"$COMMIT_A\""

# 3. 떠 있는 이미지가 배포 커밋과 다름, 비교할 수 없음, 태그가 없는 이미지
deployed "$COMMIT_A"
containers 999999999999 >"$FAKE_STATE/containers"
check "a run with a stale container succeeds" measure "$WORK/drift"
check "drift is warned with both tags" has "$WORK/drift.log" "gateway=999999999999 (expected 111111111111)"
check "drift warning names only the different service" lacks "$WORK/drift.log" "edge="
check "drift records what is running" meta_is "$WORK/drift/run-001.meta.json" '.serviceImages.gateway == "999999999999"'
deployed "$COMMIT_B"
check "a run that cannot compare succeeds" measure "$WORK/nocompare"
check "a failed comparison leaves a note" has "$WORK/nocompare.log" "cannot compare"
printf 'gateway\t0123456789ab\t\nredis\tregistry.test:5000/redis\t\n' >"$FAKE_STATE/containers"
check "a run with untagged images succeeds" measure "$WORK/untagged"
check "image ids and registry ports are read" meta_is "$WORK/untagged/run-001.meta.json" \
  '.serviceImages == {gateway: "0123456789ab", redis: "registry.test:5000/redis"}'
: >"$FAKE_STATE/containers"
check "a run with no containers succeeds" measure "$WORK/none"
check "no containers give an empty set and a note" meta_is "$WORK/none/run-001.meta.json" '.serviceImages == {}'
check "no containers leave a note" has "$WORK/none.log" "service images not recorded"
rm "$FAKE_STATE/containers"
check "a run where docker ps fails succeeds" measure "$WORK/psfail"
check "a failed docker ps gives an empty set" meta_is "$WORK/psfail/run-001.meta.json" '.serviceImages == {}'

# 4. 재시작 횟수와 시작 전 상태
containers 111111111111 >"$FAKE_STATE/containers"
deployed "$COMMIT_A"
check "restart counts are recorded before and after" meta_is "$meta" \
  '.restartCounts | .before == {gateway: 0, "load-runner": 0, "ticketing-service": 1} and .after == .before'
health "running starting" 1 >"$FAKE_STATE/health.after"
check "a run with a restart succeeds" measure "$WORK/restart"
check "the new restart count is recorded" meta_is "$WORK/restart/run-001.meta.json" \
  '.restartCounts | .before.gateway == 0 and .after.gateway == 1'
check "a restart is warned" has "$WORK/restart.log" "WARNING restarted during this run: gateway 0 -> 1"
check "a restart warning names only the restarted service" lacks "$WORK/restart.log" "ticketing-service"
: >"$FAKE_STATE/health.after"
check "a run whose last inspect is empty succeeds" measure "$WORK/noafter"
check "unknown counts are null, not zero" meta_is "$WORK/noafter/run-001.meta.json" \
  '.restartCounts.before.gateway == 0 and .restartCounts.after == null'
check "unknown counts leave a note" has "$WORK/noafter.log" "restart counts not recorded"
health "exited unhealthy" 0 >"$FAKE_STATE/health.after"
check "a run whose service stopped succeeds" measure "$WORK/stopped"
check "a stopped service is warned without a restart" has "$WORK/stopped.log" "WARNING not running after this run: gateway is exited"
no_gateway='load-runner running healthy 0\nticketing-service running healthy 1\n'
# shellcheck disable=SC2059  # 줄바꿈을 푼다
printf "$no_gateway" >"$FAKE_STATE/health.after"
check "a run whose container disappeared succeeds" measure "$WORK/gone"
check "a container that disappeared is warned" has "$WORK/gone.log" "gateway 0 -> none"
mv "$FAKE_STATE/health.after" "$FAKE_STATE/health"
health "running healthy" 0 >"$FAKE_STATE/health.after"
check "a run without one container succeeds" measure "$WORK/partial"
check "the missing container is named" has "$WORK/partial.log" "note: health not checked, no container: gateway"
check "a container that appeared is warned" has "$WORK/partial.log" "gateway none -> 0"
rm "$FAKE_STATE/health.after"
for state in "running starting" "running unhealthy" "exited unhealthy" "restarting unhealthy" "running none"; do
  health "$state" 0 >"$FAKE_STATE/health"
  out="$WORK/state-${state// /-}"
  refused() { ! measure "$out"; }
  check "a $state gateway stops the run" refused
  check "a $state gateway is named" has "$out.log" "gateway is ${state/ /, }"
  check "a $state gateway starts no experiment" lacks "$FAKE_STATE/calls" "POST runs"
done
health "running healthy" 0 | sed 's/^edge running healthy/edge running unhealthy/' >"$FAKE_STATE/health"
check "another service does not stop the run" measure "$WORK/otherservice"
: >"$FAKE_STATE/health"
check "a run without the containers succeeds" measure "$WORK/nohealth"
check "missing containers leave null counts" meta_is "$WORK/nohealth/run-001.meta.json" '.restartCounts == {before: null, after: null}'
check "missing containers are named" has "$WORK/nohealth.log" "no container: gateway ticketing-service load-runner"
health "running unhealthy" 0 >"$FAKE_STATE/health"
touch "$FAKE_STATE/vanish"
vanished() { ! measure "$WORK/vanish"; }
check "a container that vanished while listing does not hide an unhealthy one" vanished
if command -v timeout >/dev/null; then
  touch "$FAKE_STATE/hang"
  export MEASURE_DOCKER_TIMEOUT=1
  check "a run where docker hangs succeeds" measure "$WORK/hang"
  check "a hanging docker leaves null counts" meta_is "$WORK/hang/run-001.meta.json" '.restartCounts == {before: null, after: null}'
  unset MEASURE_DOCKER_TIMEOUT
  rm "$FAKE_STATE/hang"
fi
rm "$FAKE_STATE/health"
check "a run where docker does not answer succeeds" measure "$WORK/nodocker"
check "a silent docker leaves a note" has "$WORK/nodocker.log" "health not checked"
health "running healthy" 0 >"$FAKE_STATE/health"
echo FAILED >"$FAKE_STATE/failed"
health "running healthy" 2 >"$FAKE_STATE/health.after"
failed_run() { ! measure "$WORK/failed"; }
check "a failed run still stops the steps" failed_run
check "a failed run keeps the restart counts" meta_is "$WORK/failed/run-001.meta.json" '.state == "FAILED" and .restartCounts.after.gateway == 2'
check "a failed run still warns about the restart" has "$WORK/failed.log" "gateway 0 -> 2"
rm "$FAKE_STATE/failed" "$FAKE_STATE/health.after"

# 5. 도중에 취소
containers 111111111111 >"$FAKE_STATE/containers"
deployed "$COMMIT_A"
rm -f "$FAKE_STATE/calls" "$FAKE_STATE/state"
echo RUNNING >"$FAKE_STATE/state"
"$RUN" -c "$WORK/config.json" -o "$WORK/cancel" -w 0 >"$WORK/cancel.log" 2>&1 &
pid=$!
for ((i = 0; i < 100; i++)); do
  grep -qx "GET runs/r1" "$FAKE_STATE/calls" 2>/dev/null && break
  sleep 0.1
done
kill -TERM "$pid" || true
status=0
wait "$pid" || status=$?
check "cancel exits with 143" test "$status" -eq 143
check "cancel sends the cancel request" grep -qx "POST runs/r1/cancel" "$FAKE_STATE/calls"
check "cancel saves the meta with the new fields" meta_is "$WORK/cancel/run-001.meta.json" \
  ".state == \"CANCELLED\" and .deployedCommit == \"$COMMIT_A\" and (.serviceImages | length) == 3 and .restartCounts.after.gateway == 0"
if [[ "$has_flock" -eq 1 ]]; then
  check "the lock is free after a cancel" flock -n "$HOME/.traffic-lab-deploy.lock" true
fi

# 6. 요약의 조건 묶기. 한 폴더에 배포 상태를 바꿔 가며 쌓는다.
summary="$WORK/summary"
group() { deployed "$1"; containers "$2" "${3:-}" >"$FAKE_STATE/containers"; measure "$summary"; }
group "$COMMIT_A" 111111111111 # 1
group "$COMMIT_A" 111111111111 # 2: 같은 배포의 반복
group "$COMMIT_A" 444444444444 # 3: 서비스 하나만 다름
group "$COMMIT_B" 111111111111 # 4: 설정만 다른 배포(이미지는 같음)
jq 'del(.deployedCommit, .serviceImages) + {commit: "0ld000000000,0ld111111111"}' \
  "$summary/run-001.meta.json" >"$summary/run-005.meta.json"
cp "$summary/run-001.detail.json" "$summary/run-005.detail.json"
cp "$summary/run-001.metrics.json" "$summary/run-005.metrics.json"
group "$COMMIT_A" 111111111111 c2 # 6: 배포 기록과 이미지는 같고 떠 있는 설정만 다름(실패한 설정 배포)
"$SUMMARIZE" runs "$summary" >"$WORK/summary.md"
# 표의 "실행별" 행에서 그 실행의 조건 이름
label_of() { awk -F' *[|] *' -v run="$1" '$2 == run { print $3; exit }' "$WORK/summary.md"; }
check "repeats of one deployment share a condition" test "$(label_of run-001)" = "$(label_of run-002)"
check "one different service is another condition" test "$(label_of run-001)" != "$(label_of run-003)"
check "a config-only deployment is another condition" test "$(label_of run-001)" != "$(label_of run-004)"
for other in run-001 run-003 run-004 run-006; do
  check "an old meta is not merged with $other" test "$(label_of run-005)" != "$(label_of $other)"
done
check "a different running config is another condition" test "$(label_of run-001)" != "$(label_of run-006)"
check "config labels are shown only where they make the difference" test "$(grep -c '^설정 해시(조건 [0-9]*): ' "$WORK/summary.md")" -eq 2
check "the differing config label is shown" has "$WORK/summary.md" "gateway=c2"
check "there are five conditions" test "$(grep -c '^조건 [0-9]*: ' "$WORK/summary.md")" -eq 5
check "the condition line has the 12 character commit" has "$WORK/summary.md" "배포 aaaaaaaaaaaa, "
check "the condition line does not have the full commit" lacks "$WORK/summary.md" "$COMMIT_A"
check "images are listed once per new condition" test "$(grep -c '^이미지(조건 [0-9]*): ' "$WORK/summary.md")" -eq 4
check "images are listed by name" has "$WORK/summary.md" "edge=222222222222, gateway=444444444444, redis=8.12.1-alpine"
check "an old meta keeps its commit text" has "$WORK/summary.md" "커밋 0ld000000000,0ld111111111, "

check "no temporary meta file is left" test -z "$(find "$WORK" -name '*.meta.json.tmp')"
check "no child inherited the lock" test ! -e "$FAKE_STATE/leaks"

# 7. 호스트 기록. 가짜 /proc · cgroup 을 1초 간격으로 읽는다. record-host.sh 는 잠금을 가진 채 docker 를 부르므로 대역을 따로 둔다.
BASH5="${BASH5:-bash}"
if [[ ! -f "$MEASURE_DIR/record-host.sh" ]]; then
  echo "skip record-host.sh: not in $MEASURE_DIR"
elif ! "$BASH5" -c '((BASH_VERSINFO[0] >= 5))'; then
  echo "skip record-host.sh: $BASH5 is older than bash 5 (set BASH5)"
else
  mkdir -p "$WORK/recbin" "$WORK/proc" "$WORK/cgroup/system.slice/docker-aaa.scope" "$WORK/cgroup/system.slice/docker-bbb.scope"
  cat >"$WORK/recbin/docker" <<'FAKE'
#!/bin/sh
case "$*" in
  "ps -q") echo aaa ;;
  *) echo "aaa traffic-lab-gateway-1"; echo "bbb traffic-lab-redis-1" ;;
esac
FAKE
  ln -s "$REAL_SLEEP" "$WORK/recbin/sleep"
  # macOS 의 realpath 에는 -m 이 없다.
  # shellcheck disable=SC2016  # 대역 스크립트가 풀 $2 다
  realpath -m "$WORK/none/x" >/dev/null 2>&1 || printf '#!/bin/sh\nprintf "%%s\\n" "$2"\n' >"$WORK/recbin/realpath"
  chmod +x "$WORK"/recbin/*
  echo "cpu  100 0 100 800 0 0 0 0 0 0" >"$WORK/proc/stat"
  echo "cpu0 100 0 100 800 0 0 0 0 0 0" >>"$WORK/proc/stat"
  printf 'MemTotal: 1000 kB\nMemAvailable: 900 kB\nSwapTotal: 0 kB\nSwapFree: 0 kB\n' >"$WORK/proc/meminfo"
  printf 'pswpin 0\npswpout 0\n' >"$WORK/proc/vmstat"
  : >"$WORK/cgroup/cgroup.controllers"
  for id in aaa bbb; do
    dir="$WORK/cgroup/system.slice/docker-$id.scope"
    printf 'usage_usec 1000\nnr_throttled 0\nthrottled_usec 0\n' >"$dir/cpu.stat"
    echo 419430400 >"$dir/memory.current"
    echo 524288000 >"$dir/memory.peak"
  done
  # 이름이 비슷한 항목(kernel_stack, anon_thp)을 읽지 않는지 본다. bbb 는 kernel 항목이 없는 커널이다.
  printf 'anon 209715200\nfile 1048576\nkernel 31457280\nkernel_stack 9437184\npercpu 0\nsock 4194304\nanon_thp 104857600\n' \
    >"$WORK/cgroup/system.slice/docker-aaa.scope/memory.stat"
  printf 'anon 10485760\nfile 1048576\nkernel_stack 9437184\nsock 0\nanon_thp 0\n' >"$WORK/cgroup/system.slice/docker-bbb.scope/memory.stat"
  record() {
    PATH="$WORK/recbin:$PATH" MEASURE_PROC_DIR="$WORK/proc" MEASURE_CGROUP_DIR="$WORK/cgroup" \
      "$BASH5" "$MEASURE_DIR/record-host.sh" run -o "$1" -i 1 -d 1 >"$1.log" 2>&1
  }
  old_header=time,epoch,container,cpu_cores,nr_throttled,throttled_ms,memory_mib,memory_peak_mib
  check "recording into a new folder succeeds" record "$WORK/rec"
  check "new columns come after the old ones" grep -qx "$old_header,anon_mib,kernel_mib,sock_mib" "$WORK/rec/containers.csv"
  check "memory.stat values are in MiB" grep -q 'gateway-1,.*,400,500,200,30,4$' "$WORK/rec/containers.csv"
  check "a missing memory.stat item is blank" grep -q 'redis-1,.*,400,500,10,,0$' "$WORK/rec/containers.csv"
  rm "$WORK/cgroup/system.slice/docker-bbb.scope/memory.stat"
  check "recording without memory.stat succeeds" record "$WORK/rec-nostat"
  check "a missing memory.stat leaves blanks" grep -q 'redis-1,.*,400,500,,,$' "$WORK/rec-nostat/containers.csv"
  # 옛 머리글 뒤에 새 열을 붙이면 summarize.sh 가 칸 수가 다른 줄을 버린다.
  mkdir "$WORK/rec-old"
  printf '%s\n' "$old_header" >"$WORK/rec-old/containers.csv"
  check "recording into an old folder succeeds" record "$WORK/rec-old"
  check "an old folder keeps its columns" test "$(awk -F, 'NF != 8' "$WORK/rec-old/containers.csv" | wc -l)" -eq 0
  check "an old folder gets new rows" grep -q 'gateway-1,.*,400,500$' "$WORK/rec-old/containers.csv"
  check "an old folder leaves a note" has "$WORK/rec-old.log" "old columns"

  # 새 열이 있는 폴더와 없는 폴더의 요약이 같다.
  for file in run-001.meta.json run-001.detail.json run-001.metrics.json; do cp "$WORK/normal/$file" "$WORK/rec/"; done
  start="$(jq .loadStartEpoch "$WORK/rec/run-001.meta.json")"
  { head -n 1 "$WORK/rec/containers.csv"
    echo "t,$((start + 2)),gateway,0.100,0,0,400,500,200,30,4"; } >"$WORK/rec/new.csv"
  mv "$WORK/rec/new.csv" "$WORK/rec/containers.csv"
  "$SUMMARIZE" runs "$WORK/rec" >"$WORK/new.md"
  cut -d, -f1-8 "$WORK/rec/containers.csv" >"$WORK/rec/old.csv"
  mv "$WORK/rec/old.csv" "$WORK/rec/containers.csv"
  "$SUMMARIZE" runs "$WORK/rec" >"$WORK/old.md"
  check "the summary reads the container rows" has "$WORK/new.md" "| gateway | 0.100 |"
  check "the summary is the same with and without the new columns" cmp -s "$WORK/new.md" "$WORK/old.md"
fi

if [[ "$failures" -gt 0 ]]; then
  echo "$failures failed"
  if [[ -n "${KEEP_LOGS:-}" ]]; then cat "$WORK"/*.log "$WORK/summary.md"; fi
  exit 1
fi
echo "all passed"
