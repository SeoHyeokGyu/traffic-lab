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
# 폴더에 남는 파일: run-<번호>.meta.json(계단, 시각, 커밋, Compose 설정 해시), .detail.json, .metrics.json
# COMPLETED 가 아닌 상태로 끝나면 남은 계단을 돌리지 않는다. 나머지 중단 조건(설계 §4.2 단계 3)은 사람이 보고 Ctrl-C 로 멈춘다.
# 멈추면 돌고 있던 실험을 취소 API 로 끝낸다.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INFRA_DIR="$(dirname "$SCRIPT_DIR")"
LOCK_FILE="${HOME}/.traffic-lab-deploy.lock"
MEMORY_WARN_PERCENT=85
# 준비 · 검증 · 정리에 주는 시간. 부하 시간에 더해 이만큼 지나도 끝나지 않으면 취소한다.
OVERHEAD_SECONDS=300
MAX_POLL_FAILURES=10

usage() {
  echo "usage: run-experiments.sh -c <config.json> -o <dir> [-s \"steps\"] [-n repeat] [-w idle_s] [-u base_url] [-L]" >&2
  exit 2
}
log() { echo "$(date +%H:%M:%S) $*"; }
die() { echo "run-experiments: $*" >&2; exit 1; }

# 잠금(fd 9)을 자식에게 넘기지 않는다. 이 스크립트가 죽었는데 자식이 남아 배포를 막는 일이 없게 한다.
api() { curl -sS --fail-with-body --connect-timeout 5 --max-time 30 "$@" 9>&-; }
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

# 떠 있는 컨테이너가 실제로 어느 커밋의 이미지인지 라벨에서 읽는다. 로컬 빌드는 dev 다.
commit="$(docker ps --filter label=com.docker.compose.project=traffic-lab \
  --format '{{.Label "lab.traffic.commit"}}' 9>&- 2>/dev/null | sed '/^$/d' | sort -u | paste -sd, -)" || commit=""
# --no-interpolate: 비밀번호가 해시에도 들어가지 않고, 배포 태그만 바뀌어도 해시가 달라지는 일이 없다.
if config_text="$(cd "$INFRA_DIR" && docker compose config --no-interpolate 9>&- 2>/dev/null)"; then
  compose_hash="$({ sha256sum 2>/dev/null || shasum -a 256; } <<< "$config_text" | cut -c1-64)"
else
  compose_hash=""
  log "note: docker compose config failed in $INFRA_DIR; compose hash not recorded"
fi
unset config_text

active_run=""
state_of() { api "$base_url/api/runs/$1" | jq -er .state; }
is_terminal() { [[ "$1" == COMPLETED || "$1" == CANCELLED || "$1" == ABORTED || "$1" == FAILED ]]; }

cleanup() {
  local code=$? attempt state
  trap - EXIT
  trap '' INT TERM
  if [[ -n "$active_run" ]]; then
    log "cancelling run $active_run"
    api -o /dev/null -X POST "$base_url/api/runs/$active_run/cancel" || true
    # 부하가 멈춘 것을 보고 잠금을 놓는다.
    for ((attempt = 0; attempt < 60; attempt++)); do
      state="$(state_of "$active_run" 2>/dev/null)" || state=""
      if is_terminal "$state"; then log "run $active_run ended: $state"; exit "$code"; fi
      sleep 1 9>&-
    done
    log "WARNING run $active_run may still be running; check $base_url/api/runs/$active_run"
  fi
  exit "$code"
}
trap cleanup EXIT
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

run_once() {
  local step=$1 round=$2 request response state failures=0 deadline prefix
  local idle_start posted load_start="" load_end=""
  number=$((number + 1))
  prefix="$out/run-$(printf '%03d' "$number")"

  idle_start="$(date +%s)"
  pause "$idle"
  request="$(jq -c --argjson step "$step" ".run.load.$step_field = \$step" <<< "$base_request")"
  posted="$(date +%s)"
  response="$(api -X POST -H 'Content-Type: application/json' --data-binary "$request" "$base_url/api/runs")" \
    || die "POST /api/runs failed: $response"
  active_run="$(jq -er '.runs[0].runId' <<< "$response")"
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

  api "$base_url/api/runs/$active_run" > "$prefix.detail.json"
  api "$base_url/api/runs/$active_run/metrics" > "$prefix.metrics.json"
  jq -n --arg runId "$active_run" --arg mode "$mode" --argjson step "$step" --argjson round "$round" --arg state "$state" \
    --arg commit "$commit" --arg composeHash "$compose_hash" --argjson idleStart "$idle_start" --argjson posted "$posted" \
    --argjson loadStart "${load_start:-null}" --argjson loadEnd "${load_end:-null}" \
    '{runId: $runId, mode: $mode, step: $step, round: $round, state: $state, commit: $commit, composeConfigSha256: $composeHash,
      idleStartEpoch: $idleStart, postedEpoch: $posted, loadStartEpoch: $loadStart, loadEndEpoch: $loadEnd}' > "$prefix.meta.json"
  active_run=""

  jq -r --slurpfile detail "$prefix.detail.json" \
    '"  \($detail[0].state)  seconds \(length)  avgTps \($detail[0].summary.avgTps // 0 | . * 10 | round / 10)  errorRate \($detail[0].summary.errorRate // 0)  \($detail[0].endReason.message // "")"' \
    "$prefix.metrics.json"
  [[ "$state" == COMPLETED ]] || die "stopped: run $number ended as $state"
}

for step in $steps; do
  for ((round = 1; round <= repeat; round++)); do
    run_once "$step" "$round"
  done
done
log "done: $number run(s) in $out"
