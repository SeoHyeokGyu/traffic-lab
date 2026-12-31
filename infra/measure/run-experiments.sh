#!/usr/bin/env bash
# 실행 API 로 실험을 하나씩 돌리고 결과를 파일로 받는다 (docs/design/m2-baseline-measurement.md §4.1, §7).
# 실행마다: 쉼(시작 전 유휴 구간) → POST /api/runs → 끝날 때까지 상태 조회 → 상세와 1초 지표 저장.
# 1초 지표는 experiment-service 메모리에만 있으므로 끝나자마자 받는다.
#
#   run-experiments.sh -c <설정.json> -o <폴더> [-s "50 100 200"] [-n 반복] [-w 쉼(초)] [-u 주소] [-L]
#     -c  POST /api/runs 본문. repeat 은 무시하고 늘 1로 보낸다
#     -s  계단 목록. FIXED_RATE 면 requestsPerSecond, FIXED_USERS 면 virtualUsers 를 바꿔 가며 돌린다. 없으면 설정 그대로 한 계단
#     -n  계단마다 반복 횟수(기본 1)      -w  실행 앞에 쉬는 시간(기본 30초)
#     -u  edge 주소(기본 http://127.0.0.1:8000. 서버에서 포트를 바꿨으면 그 값)
#     -L  배포 잠금을 잡지 않는다. flock 이 없는 로컬(macOS)에서만 쓴다
#
# 호스트 기록은 따로 켠다. 같은 폴더에 남겨야 summarize.sh 가 함께 읽는다.
#   record-host.sh start -i 1 -o <폴더> && run-experiments.sh -c sample.json -o <폴더> ; record-host.sh stop -o <폴더>
# 컨테이너를 (다시) 띄운 뒤의 웜업은 다른 폴더로 한 번 돌리고 버린다.
#
# 표준 프로필(sample, 초당 50건) 설정:
#   {"scenarioId":"sample","run":{"manifestVersion":"2026-12-05.1","strategy":{"axisId":"greeting","strategyId":"hello"},
#    "settings":{},"load":{"mode":"FIXED_RATE","shape":"RAMP_HOLD","requestsPerSecond":50,"virtualUsers":1000,
#    "rampSeconds":10,"holdSeconds":60}}}
#
# 폴더에 남는 파일: run-<번호>.meta.json(계단, 시각, 배포 커밋, 서비스별 이미지와 설정 해시, Compose 설정 해시), .detail.json, .metrics.json
#   deployedCommit 은 배포 스크립트가 남긴 ~/.traffic-lab-deploy.last 의 값이다. 손으로 띄워 기록이 없으면 비어 있다.
#   serviceImages · serviceConfigs 는 떠 있는 traffic-lab 컨테이너의 서비스 → 이미지 태그 · 설정 해시 라벨이다.
#   이미지 태그가 배포 커밋의 것과 다르면 경고한다.
#   restartCounts 는 gateway · ticketing-service · load-runner 의 실행 전(before) · 후(after) Docker 재시작 횟수다. 모르면 null 이다.
#   실행 중에 달라졌거나 끝난 뒤 떠 있지 않으면 경고한다. 손으로 다시 띄우면 횟수가 0부터라 달라지지 않을 수 있다. gateway 가 죽었다 떠도 실험은 COMPLETED 로 끝나므로 그 실행을 이 값으로 거른다.
# 실험을 만들기 직전에 이 세 컨테이너 중 healthy 가 아닌 것이 있으면 멈춘다. 컨테이너가 없거나 docker 가 답하지 않으면 알리고 계속한다.
# COMPLETED 가 아닌 상태로 끝나면 남은 계단을 돌리지 않는다. 나머지 중단 조건(설계 §4.2 단계 3)은 사람이 보고 Ctrl-C 로 멈춘다.
# 멈추거나 터미널이 끊기면 돌고 있던 실험을 취소 API 로 끝내고, 그때까지의 결과를 저장한 뒤 배포 잠금을 놓는다.
# Compose 덮어쓰기 파일을 쓰면 COMPOSE_FILE 로 넣는다. -f 로 준 파일은 Compose 설정 해시에 들어가지 않는다.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INFRA_DIR="$(dirname "$SCRIPT_DIR")"
LOCK_FILE="${HOME}/.traffic-lab-deploy.lock"
# deploy.sh 의 DEPLOYED_FILE 과 같은 파일이다.
DEPLOYED_FILE="${HOME}/.traffic-lab-deploy.last"
MEMORY_WARN_PERCENT=85
# 부하 시간에 더해 이만큼 지나도 끝나지 않으면 취소한다. experiment-service 의 제한 시간 합
# (앞 실험 reset 60 + prepare 120 + 실행 여유 30 + 후처리 120 + 검증 여유 30 + 검증 60 = 420초)보다 길어야 한다.
OVERHEAD_SECONDS=450
CANCEL_WAIT_SECONDS=120
MAX_POLL_FAILURES=10
# 과부하 때 죽었다 다시 뜰 수 있는 대상과 부하 생성기 (docs/design/overload-recovery.md §4.3).
WATCHED_SERVICES="gateway ticketing-service load-runner"
# 시험할 때만 바꾼다.
DOCKER_TIMEOUT_SECONDS="${MEASURE_DOCKER_TIMEOUT:-20}"

usage() {
  echo "usage: run-experiments.sh -c <config.json> -o <dir> [-s \"steps\"] [-n repeat] [-w idle_s] [-u base_url] [-L]" >&2
  exit 2
}
# 내장 echo 를 쓰지 않는다. 터미널이 끊긴 뒤 쓰지 못한 내용이 bash 버퍼에 남아 뒤의 $(...) 결과에 섞인다.
log() { env printf '%s %s\n' "$(date +%H:%M:%S)" "$*" 9>&-; }
die() { env printf 'run-experiments: %s\n' "$*" >&2 || true; exit 1; }

# 잠금(fd 9)을 자식에게 넘기지 않는다. 이 스크립트가 죽었는데 자식이 남아 배포를 막는 일이 없게 한다.
api() { curl -sS --fail-with-body --connect-timeout 5 --max-time 30 "$@" 9>&-; }
# 결과를 받을 때만 다시 시도한다. POST 에 쓰면 실험이 두 번 만들어질 수 있다.
fetch() { curl -fsS --connect-timeout 5 --max-time 30 --retry 5 --retry-delay 1 --retry-all-errors "$@" 9>&-; }
pause() { sleep "$1" 9>&- & wait $!; }

config="" out="" steps="" repeat=1 idle=30 base_url=http://127.0.0.1:8000 use_lock=1
while getopts 'c:o:s:n:w:u:L' option; do
  case "$option" in
    c) config=$OPTARG ;;
    o) out=$OPTARG ;;
    s) steps=$OPTARG ;;
    n) repeat=$OPTARG ;;
    w) idle=$OPTARG ;;
    u) base_url=${OPTARG%/} ;;
    L) use_lock=0 ;;
    *) usage ;;
  esac
done
[[ -n "$config" && -n "$out" && "$repeat" =~ ^[1-9][0-9]*$ && "$idle" =~ ^[0-9]+$ ]] || usage
[[ "$steps" =~ ^[0-9\ ]*$ ]] || usage

base_request="$(jq -ce '.repeat = 1 | select(.scenarioId and .run.load.mode)' "$config")" \
  || die "$config is not a run request"
mode="$(jq -r .run.load.mode <<< "$base_request")"
case "$mode" in
  FIXED_RATE) step_field=requestsPerSecond ;;
  FIXED_USERS) step_field=virtualUsers ;;
  *) die "unknown load mode $mode" ;;
esac
[[ -n "${steps// /}" ]] || steps="$(jq -er ".run.load.$step_field" <<< "$base_request")" || die "$step_field is missing"
load_seconds="$(jq '.run.load | .rampSeconds + .holdSeconds' <<< "$base_request")"

mkdir -p "$out"
out="$(cd "$out" && pwd)"
[[ "$out/" != "$(dirname "$INFRA_DIR")/"* ]] || die "output must be outside the repository"

# 배포 스크립트가 같은 파일을 flock -n 으로 잡는다. 측정하는 동안 들어온 배포는 실패하고 컨테이너를 건드리지 않는다.
if [[ "$use_lock" -eq 1 ]]; then
  command -v flock >/dev/null || die "flock not found; use -L only where no deploy can happen"
  exec 9>"$LOCK_FILE"
  flock -n 9 || die "a deploy or another measurement holds $LOCK_FILE"
fi

[[ -f "$out/host.csv" ]] || log "note: no host.csv in $out; start record-host.sh there to get host and container numbers"

# 배포 스크립트가 마지막으로 기동까지 확인한 main 커밋. 없거나 형식이 틀리면 아무것도 출력하지 않는다.
deployed_commit() {
  local sha=""
  if [[ -f "$DEPLOYED_FILE" ]]; then read -r sha <"$DEPLOYED_FILE" || true; fi
  if [[ "$sha" =~ ^[0-9a-f]{40}$ ]]; then echo "$sha"; fi
}

# 실제로 떠 있는 컨테이너의 {images: {서비스: 이미지 태그}, configs: {서비스: 설정 해시 라벨}}. 이름순이라 같은 상태면 같은 값이다.
# 데이터 저장소처럼 밖에서 받은 이미지도 버전이 결과를 바꾸고, Compose 해시는 파일만 말할 뿐 떠 있는 것을 말하지 않아 함께 적는다.
# 설정 라벨(lab.traffic.config)은 설정만 바꾼 배포가 실패해 배포 기록이 옛 커밋에 남은 때도 떠 있는 설정을 구분한다.
# 태그를 옮겨 이름이 없어진 이미지는 ID 가 값이 된다.
service_state() {
  docker ps --filter label=com.docker.compose.project=traffic-lab --filter label=com.docker.compose.oneoff=False \
    --format '{{.Label "com.docker.compose.service"}}\t{{.Image}}\t{{.Label "lab.traffic.config"}}' \
    | jq -Rnc '
      def tag: if (split("/") | last | test(":")) then split(":") | last else . end;
      def by_service(value): group_by(.[0]) | reduce .[] as $group ({};
        ($group | map(value) | map(select(. != "")) | unique | join(",")) as $joined
        | if $joined == "" then . else .[$group[0][0]] = $joined end);
      [inputs | split("\t") | select(length == 3 and .[0] != "")]
      | {images: by_service(.[1] | tag), configs: by_service(.[2])}'
}

# 떠 있는 것이 배포 커밋의 태그와 다르면(손으로 다시 띄움, 실패한 배포) 알린다. 태그를 계산하지 않는 서비스는 비교하지 않는다.
# 설정만 다른 것은 이미지 태그로 알 수 없어 경고하지 않는다. 요약은 serviceConfigs 로 나눈다.
check_drift() {
  local sha=$1 images=$2 expected different
  if ! expected="$(bash "$INFRA_DIR/deploy/service-image-tags.sh" --json "$sha" 2>/dev/null)"; then
    log "note: cannot compare running images with ${sha:0:12}; service-image-tags.sh failed"
    return 0
  fi
  different="$(jq -rn --argjson expected "$expected" --argjson running "$images" \
    '[$running | to_entries[] | select($expected[.key] != null and .value != $expected[.key])
      | "\(.key)=\(.value) (expected \($expected[.key]))"] | join(", ")')" || return 0
  [[ -z "$different" ]] || log "WARNING running images differ from deployed commit ${sha:0:12}: $different"
}

# 과부하 직후에는 docker 가 늦게 답할 수 있다. 취소하는 중에도 부르므로 끝없이 기다리지 않는다. macOS 에는 timeout 이 없을 수 있다.
bounded_docker() {
  if command -v timeout >/dev/null; then timeout -k 5 "$DOCKER_TIMEOUT_SECONDS" docker "$@"; else docker "$@"; fi
}

# WATCHED_SERVICES 컨테이너의 {서비스: {state, health, restarts}}. 하나도 없으면 {} 이고, docker 에서 읽지 못하면 실패한다.
# 죽어 있는 것도 봐야 하므로 -a 를 준다. docker inspect 는 ps 와 달리 형식의 \t 를 탭으로 바꾸지 않아 빈칸으로 나눈다.
read_watched_state() {
  local ids listed
  ids="$(bounded_docker ps -aq --filter label=com.docker.compose.project=traffic-lab \
    --filter label=com.docker.compose.oneoff=False)" || return 1
  [[ -n "$ids" ]] || { echo '{}'; return 0; }
  # shellcheck disable=SC2086  # ID 를 하나씩 넘긴다
  listed="$(bounded_docker inspect --format \
    '{{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.RestartCount}}' \
    $ids)" || return 1
  jq -Rnc --arg watched "$WATCHED_SERVICES" '($watched | split(" ")) as $watched
    | [inputs | split(" ") | select(length == 4 and (.[0] | IN($watched[])))]
    | sort | map({(.[0]): {state: .[1], health: .[2], restarts: (.[3] | tonumber)}}) | add // {}' <<<"$listed"
}

# 목록을 받은 뒤 다른 컨테이너가 하나라도 사라지면 inspect 가 실패하므로 한 번 더 읽는다.
watched_state() { read_watched_state || read_watched_state; }

# 재시작 횟수만 남긴다. 모르면 null 이다.
restart_counts() { jq -c 'if . == {} then null else map_values(.restarts) end' <<< "$1"; }

# 9>&- 는 함수 안의 모든 자식에게 적용된다.
deployed="$(deployed_commit 9>&-)"
[[ -n "$deployed" ]] || log "note: deployed commit not recorded; no valid commit in $DEPLOYED_FILE"
running="$(service_state 9>&- 2>/dev/null)" || running=""
[[ -n "$running" ]] || running='{"images":{},"configs":{}}'
images="$(jq -c .images <<< "$running" 9>&-)"
[[ "$images" != "{}" ]] || log "note: service images not recorded; docker ps listed no traffic-lab containers or failed"
if [[ -n "$deployed" && "$images" != "{}" ]]; then check_drift "$deployed" "$images" 9>&-; fi
# --no-interpolate: 비밀번호가 해시에도 들어가지 않고, 배포 태그만 바뀌어도 해시가 달라지는 일이 없다.
if config_text="$(cd "$INFRA_DIR" && docker compose config --no-interpolate 9>&- 2>/dev/null)"; then
  compose_hash="$({ sha256sum 2>/dev/null || shasum -a 256; } <<< "$config_text" | cut -c1-64)"
else
  compose_hash=""
  log "note: docker compose config failed in $INFRA_DIR; compose hash not recorded"
fi
unset config_text

active_run="" run_prefix="" run_meta=""
state_of() { api "$base_url/api/runs/$1" | jq -er .state; }
is_terminal() { [[ "$1" == COMPLETED || "$1" == CANCELLED || "$1" == ABORTED || "$1" == FAILED ]]; }

# 상세 · 지표 · 메타를 저장한다. summarize.sh 는 메타가 있는 실행만 읽으므로 메타를 마지막에 쓴다.
save_run() {
  fetch -o "$run_prefix.detail.json" "$base_url/api/runs/$active_run" || return 1
  fetch -o "$run_prefix.metrics.json" "$base_url/api/runs/$active_run/metrics" || return 1
  jq --arg runId "$active_run" --arg state "$1" --argjson loadStart "${load_start:-null}" --argjson loadEnd "${load_end:-null}" \
    '. + {runId: $runId, state: $state, loadStartEpoch: $loadStart, loadEndEpoch: $loadEnd}' <<< "$run_meta" > "$run_prefix.meta.json" \
    || return 1
  # 결과를 다 남긴 뒤에 본다. docker 가 늦거나 답하지 않아도 이 실행은 요약에 들어간다.
  save_restarts || log "note: restart counts not recorded for this run" || true
}

# 실행 뒤의 재시작 횟수를 메타에 넣고, 실행 전과 다르거나 떠 있지 않은 서비스를 알린다. 실행 전이나 후를 모르면 실패한다.
save_restarts() {
  local watched after different stopped
  watched="$(watched_state 9>&- 2>/dev/null)" || return 1
  after="$(restart_counts "$watched" 9>&-)" || return 1
  [[ "$after" != null ]] || return 1
  jq --argjson after "$after" '.restartCounts.after = $after' "$run_prefix.meta.json" > "$run_prefix.meta.json.tmp" \
    && mv -f "$run_prefix.meta.json.tmp" "$run_prefix.meta.json" || return 1
  stopped="$(jq -r 'to_entries | map(select(.value.state != "running") | "\(.key) is \(.value.state)") | join("; ")' <<< "$watched")" || return 1
  [[ -z "$stopped" ]] || log "WARNING not running after this run: $stopped" || true
  [[ "$restarts_before" != null ]] || return 1
  different="$(jq -rn --argjson before "$restarts_before" --argjson after "$after" \
    '[$before + $after | keys[] | select($before[.] != $after[.]) | "\(.) \($before[.] // "none") -> \($after[.] // "none")"] | join(", ")')" || return 1
  [[ -z "$different" ]] || log "WARNING restarted during this run: $different" || true
}

cleanup() {
  local code=$? attempt state
  # 터미널이 사라졌어도 취소는 끝까지 한다. 출력 실패나 신호로 여기서 멈추면 부하가 남는다.
  trap - EXIT
  trap '' INT TERM HUP PIPE
  set +e
  if [[ -n "$active_run" ]]; then
    log "cancelling run $active_run" 2>/dev/null
    for ((attempt = 0; attempt < CANCEL_WAIT_SECONDS; attempt++)); do
      state="$(state_of "$active_run" 2>/dev/null)" || state=""
      if is_terminal "$state"; then
        # 부하가 멈춘 것을 보고 저장한 뒤 잠금을 놓는다.
        [[ -n "$load_end" || -z "$load_start" ]] || load_end="$(date +%s)"
        save_run "$state" 2>/dev/null || log "WARNING could not save run $active_run" 2>/dev/null
        log "run $active_run ended: $state" 2>/dev/null
        exit "$code"
      fi
      # 요청이 실패했을 수 있으므로 끝날 때까지 다시 보낸다. 검증 중이면 409 를 받고 스스로 끝나기를 기다린다.
      api -o /dev/null -X POST "$base_url/api/runs/$active_run/cancel" 2>/dev/null
      sleep 1 9>&-
    done
    log "WARNING run $active_run may still be running; check $base_url/api/runs/$active_run" 2>/dev/null
  fi
  exit "$code"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

memory_warned=0
warn_memory() {
  local used
  [[ -r /proc/meminfo ]] || return 0
  used="$(awk '/^MemTotal:/{t=$2} /^MemAvailable:/{a=$2} END{print int((t-a)*100/t)}' /proc/meminfo)"
  if [[ "$used" -lt "$MEMORY_WARN_PERCENT" ]]; then memory_warned=0; return 0; fi
  [[ "$memory_warned" -eq 1 ]] || log "WARNING host memory ${used}% used (limit ${MEMORY_WARN_PERCENT}%). Press Ctrl-C to cancel this run"
  memory_warned=1
}

# 앞 실행이 있는 폴더면 번호를 이어 간다.
number=0
for file in "$out"/run-*.meta.json; do
  [[ -e "$file" ]] || continue
  last="${file##*/run-}"; last=$((10#${last%.meta.json}))
  if ((last > number)); then number=$last; fi
done

# 끝나지 않은 실험의 ID. 인자로 준 ID 목록에 있는 것은 뺀다.
unfinished_runs() {
  jq -r --arg known "${1:-}" '.items[] | select(.state | IN("COMPLETED", "CANCELLED", "ABORTED", "FAILED") | not)
    | .runId | select(. as $id | $known | contains($id) | not)'
}

# 실험을 만들고 ID 를 active_run 에 넣는다. 서버가 만든 뒤 ID 를 알기 전에 신호를 받으면 취소할 수 없으므로,
# 그 사이에 온 신호는 미뤄 두었다가 처리한다. curl 도 터미널의 Ctrl-C 를 받지 않게 한다.
create_run() {
  local request=$1 list unfinished response pending=""
  list="$(fetch "$base_url/api/runs")" || die "GET /api/runs failed"
  unfinished="$(unfinished_runs <<< "$list")" || die "cannot read the run list"
  [[ -z "$unfinished" ]] || die "another run is not finished; wait for it or cancel it first"

  trap 'pending=129' HUP
  trap 'pending=130' INT
  trap 'pending=143' TERM
  if response="$(trap '' HUP INT TERM
    api -X POST -H 'Content-Type: application/json' --data-binary "$request" "$base_url/api/runs")"; then
    active_run="$(jq -er '.runs[0].runId' <<< "$response")" || active_run=""
  fi
  if [[ -z "$active_run" ]]; then
    # 응답만 잃고 실험은 만들어졌을 수 있다. 그 사이 새로 생긴 실험이 있으면 그것을 취소한다.
    active_run="$(fetch "$base_url/api/runs" | unfinished_runs "$list" | head -n 1)" || active_run=""
    die "POST /api/runs failed: $response"
  fi
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  [[ -z "$pending" ]] || exit "$pending"
}

# 세 컨테이너가 healthy 인지 보고 재시작 횟수를 restarts_before 에 넣는다.
check_health() {
  local watched service missing="" unhealthy
  if ! watched="$(watched_state 9>&- 2>/dev/null)"; then
    restarts_before=null
    log "note: health not checked; docker did not answer"
    return 0
  fi
  restarts_before="$(restart_counts "$watched" 9>&-)"
  for service in $WATCHED_SERVICES; do
    [[ "$watched" == *"\"$service\":"* ]] || missing+=" $service"
  done
  [[ -z "$missing" ]] || log "note: health not checked, no container:$missing"
  unhealthy="$(jq -r 'to_entries | map(select(.value.state != "running" or .value.health != "healthy")
    | "\(.key) is \(.value.state), \(.value.health)") | join("; ")' <<< "$watched" 9>&-)"
  [[ -z "$unhealthy" ]] || die "not started: $unhealthy"
}

load_start="" load_end="" restarts_before=null
run_once() {
  local step=$1 round=$2 request state failures=0 deadline idle_start posted
  number=$((number + 1))
  run_prefix="$out/run-$(printf '%03d' "$number")"
  load_start="" load_end=""

  idle_start="$(date +%s)"
  pause "$idle"
  check_health
  request="$(jq -c --argjson step "$step" ".run.load.$step_field = \$step" <<< "$base_request")"
  posted="$(date +%s)"
  run_meta="$(jq -n --arg mode "$mode" --argjson step "$step" --argjson round "$round" --arg deployed "$deployed" \
    --argjson running "$running" --arg composeHash "$compose_hash" --argjson idleStart "$idle_start" --argjson posted "$posted" --argjson restarts "$restarts_before" \
    '{mode: $mode, step: $step, round: $round, deployedCommit: $deployed, serviceImages: $running.images, serviceConfigs: $running.configs,
      composeConfigSha256: $composeHash, idleStartEpoch: $idleStart, postedEpoch: $posted,
      restartCounts: {before: $restarts, after: null}}')"
  create_run "$request"
  log "run $number: $step_field=$step, round $round/$repeat, id $active_run"

  deadline=$((posted + load_seconds + OVERHEAD_SECONDS))
  while :; do
    if state="$(state_of "$active_run" 2>/dev/null)"; then
      failures=0
    else
      failures=$((failures + 1)) state=""
      [[ "$failures" -lt "$MAX_POLL_FAILURES" ]] || die "run API stopped answering"
    fi
    # 부하 구간의 시작과 끝을 1초 오차로 남긴다. 호스트 기록과 맞춰 볼 때 쓴다.
    if [[ "$state" == RUNNING && -z "$load_start" ]]; then load_start="$(date +%s)"; fi
    if [[ -n "$load_start" && -z "$load_end" && -n "$state" && "$state" != RUNNING ]]; then load_end="$(date +%s)"; fi
    if is_terminal "$state"; then break; fi
    [[ "$(date +%s)" -lt "$deadline" ]] || die "run $active_run did not finish in time"
    warn_memory
    pause 1
  done

  save_run "$state" || die "could not save run $active_run"
  active_run=""

  jq -r --slurpfile detail "$run_prefix.detail.json" \
    '"  \($detail[0].state)  seconds \(length)  avgTps \($detail[0].summary.avgTps // 0 | . * 10 | round / 10)  errorRate \($detail[0].summary.errorRate // 0)  \($detail[0].endReason.message // "")"' \
    "$run_prefix.metrics.json"
  [[ "$state" == COMPLETED ]] || die "stopped: run $number ended as $state"
}

for step in $steps; do
  for ((round = 1; round <= repeat; round++)); do
    run_once "$step" "$round"
  done
done
log "done: $number run(s) in $out"
