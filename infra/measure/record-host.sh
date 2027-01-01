#!/usr/bin/env bash
# 호스트와 컨테이너의 자원 사용을 일정 간격으로 CSV 에 남긴다 (docs/design/m2-baseline-measurement.md §7).
# Linux, cgroup v2, Docker systemd 드라이버 전용이다. 읽기만 하고, traffic-lab 이 떠 있지 않아도 동작한다.
#
#   record-host.sh start  -o <폴더> [-i 초] [-d 초]   ssh 접속과 분리해 띄운다. 같은 폴더면 이어서 쓴다
#   record-host.sh status -o <폴더>                   도는지, 몇 줄 남겼는지 본다 (돌고 있으면 0, 아니면 1)
#   record-host.sh stop   -o <폴더>                   멈춘다. 이미 쓴 줄은 그대로 남는다
#   record-host.sh run    -o <폴더|-> [-i 초] [-d 초] 앞에서 돌린다. - 면 host.csv 내용만 표준 출력으로 보내고 파일을 만들지 않는다
# 간격 기본값은 1초, 시간 기본값은 0(멈출 때까지)이다. 단계 0 의 하루 관찰은 -i 60 -d 86400 이다.
# 간격이나 목적이 다르면 폴더를 나눈다.
#
# 폴더에 남는 파일 (저장소 밖에 둔다):
#   host.csv        호스트 전체와 "다른 앱" 합계. 다른 앱은 합계와 개수만 적고 이름 · ID 는 어디에도 적지 않는다
#   containers.csv  traffic-lab 컨테이너별 CPU · 스로틀 · 메모리. anon · kernel · sock 은 memory.stat 의 값이고 스왑과 페이지 캐시가 들어 있지 않다.
#                   커널에 없는 항목은 빈칸이다. 이 세 열이 없던 때의 폴더에 이어 쓰면 옛 열만 쓴다
#   record.log      시작 · 끝 · 경고
# CPU 단위는 코어다(1.000 = 코어 하나를 다 씀). 한 줄의 CPU 는 바로 앞 줄부터 그 줄까지의 평균이다.
# 시작한 직후의 첫 줄은 비교할 앞 값이 없어 CPU 칸이 비어 있다.
# 두 줄 사이에 생겼다가 사라진 컨테이너는 합계에 들어가지 않는다. host_cpu_cores 에는 들어가므로 둘을 견줘 본다.

# NOTE: -e 를 쓰지 않는다. 컨테이너가 사라져 읽기 하나가 실패해도 하루 기록이 끝나면 안 된다. 실패는 자리마다 처리한다.
set -uo pipefail
export LC_ALL=C

PROJECT=traffic-lab
MEMORY_WARN_PERCENT=85
# 시험할 때만 바꾼다.
PROC_DIR="${MEASURE_PROC_DIR:-/proc}"
CGROUP_DIR="${MEASURE_CGROUP_DIR:-/sys/fs/cgroup}"

HOST_HEADER=time,epoch,elapsed_s,host_cpu_cores,other_cpu_cores,lab_cpu_cores,other_containers,lab_containers,unclassified_containers,mem_total_mib,mem_available_mib,swap_used_mib,pswpin_pages,pswpout_pages
CONTAINER_HEADER=time,epoch,container,cpu_cores,nr_throttled,throttled_ms,memory_mib,memory_peak_mib
MEMORY_STAT_HEADER=anon_mib,kernel_mib,sock_mib

usage() {
  echo "usage: record-host.sh run|start|status|stop -o <dir> [-i interval_s] [-d duration_s]" >&2
  exit 2
}

log() { printf '%(%Y-%m-%dT%H:%M:%S%z)T record-host: %s\n' -1 "$*" >&2; }
die() { log "$*"; exit 1; }

# 천분의 일 단위 정수를 소수로 바꿔 REPLY 에 넣는다. 매 간격 여러 번 부르므로 하위 셸을 만들지 않는다.
milli() { printf -v REPLY '%d.%03d' "$(($1 / 1000))" "$(($1 % 1000))"; }

# ---- 읽기 ----

declare -A PREV_USAGE=() PREV_THROTTLED=() PREV_THROTTLED_US=() KIND=()
PREV_TIME=0 PREV_BUSY=0 PREV_SWAPIN='' PREV_SWAPOUT=''

# 파일은 mapfile 로 한 번에 읽는다. while read 는 줄마다 파일을 되감아 커널이 내용을 다시 만들게 하므로,
# 느리고 그 사이 값이 바뀌면 줄이 어긋날 수 있다. 못 찾은 값은 0 이 아니라 빈칸으로 둔다.
read_host() {
  local line value a b c f g
  local -a lines=()
  # user nice system idle iowait irq softirq steal. idle · iowait · steal 은 쓴 CPU 가 아니다.
  read -r _ a b c _ _ f g _ < "$PROC_DIR/stat"
  BUSY=$((a + b + c + f + g))
  MEM_TOTAL='' MEM_AVAILABLE='' SWAP_TOTAL='' SWAP_FREE='' SWAPIN='' SWAPOUT=''
  mapfile -t lines < "$PROC_DIR/meminfo"
  for line in "${lines[@]}"; do
    value=${line% kB} value=${value##* }
    case "$line" in
      MemTotal:*) MEM_TOTAL=$value ;;
      MemAvailable:*) MEM_AVAILABLE=$value ;;
      SwapTotal:*) SWAP_TOTAL=$value ;;
      SwapFree:*) SWAP_FREE=$value; break ;;
    esac
  done
  mapfile -t lines < "$PROC_DIR/vmstat"
  for line in "${lines[@]}"; do
    case "$line" in
      'pswpin '*) SWAPIN=${line#* } ;;
      'pswpout '*) SWAPOUT=${line#* }; break ;;
    esac
  done
}

# 처음 보는 컨테이너가 있을 때만 Docker 에 묻는다. 막 만들어지는 중인 컨테이너도 라벨로 가르도록 -a 를 준다.
# Docker 가 답하지 않으면 분류하지 않고 다음 간격에 다시 묻는다. 다른 앱으로 넘겨짚지 않는다.
classify() {
  local listed id name
  listed="$(timeout 10 docker ps -a --no-trunc --filter "label=com.docker.compose.project=$PROJECT" \
    --format '{{.ID}} {{.Names}}' </dev/null 2>/dev/null)" || return 1
  local -A lab=()
  while read -r id name; do
    [[ -n "$id" ]] && lab[$id]=$name
  done <<< "$listed"
  for id in "$@"; do KIND[$id]="${lab[$id]:-other}"; done
}

# 컨테이너 하나를 읽어 이전 값과의 차이를 USED(마이크로초), THROTTLED(번), THROTTLED_US 에 넣는다. 모르면 비운다.
# 읽기에 실패하면 1 을 돌려주고 이전 값을 그대로 둔다. 지우면 다음 간격에 누적값 전체가 한 번에 더해진다.
read_container() {
  local id=$1 dir=$2 limit=$3 line usage='' throttled=0 throttled_us=0 previous
  local -a lines=()
  USED='' THROTTLED='' THROTTLED_US=''
  { mapfile -t lines < "$dir/cpu.stat"; } 2>/dev/null
  for line in "${lines[@]}"; do
    case "$line" in
      'usage_usec '*) usage=${line#* } ;;
      'nr_throttled '*) throttled=${line#* } ;;
      'throttled_usec '*) throttled_us=${line#* } ;;
    esac
  done
  if [[ -z "$usage" ]]; then
    # 앞 값도 없으면 다음에 읽은 값을 기준으로만 쓴다.
    [[ -d "$dir" && -z "${PREV_USAGE[$id]:-}" ]] && PREV_USAGE[$id]=unknown
    return 1
  fi

  previous="${PREV_USAGE[$id]:-}"
  if [[ -n "$previous" && "$previous" != unknown ]]; then
    # 값이 줄었으면 다시 시작해 0부터 센 것이다. 지금 값이 다시 시작한 뒤 쓴 양이다.
    USED=$((usage >= previous ? usage - previous : usage))
    if ((throttled >= ${PREV_THROTTLED[$id]:-0})); then
      THROTTLED=$((throttled - ${PREV_THROTTLED[$id]:-0}))
      THROTTLED_US=$((throttled_us - ${PREV_THROTTLED_US[$id]:-0}))
    else
      THROTTLED=$throttled THROTTLED_US=$throttled_us
    fi
  elif [[ -z "$previous" && "$limit" -gt 0 ]]; then
    # 앞 간격에 없던 컨테이너다. 생긴 뒤 쓴 양을 모두 센다.
    USED=$usage THROTTLED=$throttled THROTTLED_US=$throttled_us
  fi
  # 어떤 경우에도 그 사이 낼 수 있는 최대(코어 수 × 시간)를 넘기지 않는다.
  if [[ -n "$USED" ]] && ((USED > limit)); then USED=$limit; fi
  PREV_USAGE[$id]=$usage PREV_THROTTLED[$id]=$throttled PREV_THROTTLED_US[$id]=$throttled_us
}

# memory.stat 의 anon · kernel · sock 을 ",MiB,MiB,MiB" 로 REPLY 에 넣는다. 못 찾은 값은 빈칸이다.
read_memory_stat() {
  local line anon='' kernel='' sock=''
  local -a lines=()
  { mapfile -t lines < "$1/memory.stat"; } 2>/dev/null
  for line in "${lines[@]}"; do
    case "$line" in
      'anon '*) anon=${line#* } ;;
      'kernel '*) kernel=${line#* } ;;
      'sock '*) sock=${line#* } ;;
    esac
  done
  REPLY=",${anon:+$((anon / 1048576))},${kernel:+$((kernel / 1048576))},${sock:+$((sock / 1048576))}"
}

# 한 번 재어 한 줄을 쓴다. 첫 번째 호출은 기준값만 잡고 CPU 칸을 비운다.
sample() {
  local now elapsed=0 limit=0 stamp epoch dir id mib_current mib_peak name mem_total mem_available swap_used
  local other_us=0 lab_us=0 other_count=0 lab_count=0 unclassified=0 rows=''
  local host_cpu='' other_cpu='' lab_cpu='' swapin='' swapout='' seconds='' cpu throttled_ms
  local -a unknown=()
  local -A seen=()

  for dir in "$CGROUP_DIR"/system.slice/docker-*.scope; do
    [[ -d "$dir" ]] || continue
    id=${dir##*/docker-} id=${id%.scope}
    seen[$id]=$dir
    [[ -n "${KIND[$id]:-}" ]] || unknown+=("$id")
  done
  if ((${#unknown[@]} > 0)) && ! classify "${unknown[@]}"; then
    log "docker did not answer; ${#unknown[@]} container(s) left out of the totals for now"
  fi
  # 사라진 컨테이너는 잊는다. 같은 ID 로 다시 뜨면 새 컨테이너로 본다.
  for id in "${!KIND[@]}" "${!PREV_USAGE[@]}"; do
    [[ -n "${seen[$id]:-}" ]] || unset "KIND[$id]" "PREV_USAGE[$id]" "PREV_THROTTLED[$id]" "PREV_THROTTLED_US[$id]"
  done

  # Docker 의 답을 기다린 시간이 끼지 않게, 분류를 끝낸 뒤에 시각과 모든 값을 한꺼번에 읽는다.
  now=${EPOCHREALTIME/./}
  read_host
  if ((PREV_TIME > 0 && now > PREV_TIME)); then
    elapsed=$((now - PREV_TIME))
    limit=$((elapsed * CORES))
  fi
  epoch=$((now / 1000000))
  printf -v stamp '%(%Y-%m-%dT%H:%M:%S%z)T' "$epoch"

  for id in "${!seen[@]}"; do
    dir=${seen[$id]}
    read_container "$id" "$dir" "$limit" || { [[ -d "$dir" ]] || continue; }
    case "${KIND[$id]:-}" in
      '') unclassified=$((unclassified + 1)) ;;
      other) other_count=$((other_count + 1)) other_us=$((other_us + ${USED:-0})) ;;
      *)
        lab_count=$((lab_count + 1)) lab_us=$((lab_us + ${USED:-0}))
        [[ "$OUT" == - ]] && continue
        name=${KIND[$id]} mib_current='' mib_peak='' cpu='' throttled_ms=''
        { read -r mib_current < "$dir/memory.current"; read -r mib_peak < "$dir/memory.peak"; } 2>/dev/null
        if [[ -n "$USED" ]] && ((elapsed > 0)); then
          milli $((USED * 1000 / elapsed)); cpu=$REPLY
          throttled_ms=$((THROTTLED_US / 1000))
        fi
        REPLY=''
        ((MEMORY_STAT == 0)) || read_memory_stat "$dir"
        rows+="$stamp,$epoch,$name,$cpu,$THROTTLED,$throttled_ms,${mib_current:+$((mib_current / 1048576))},${mib_peak:+$((mib_peak / 1048576))}$REPLY"$'\n'
        ;;
    esac
  done

  if ((elapsed > 0)); then
    milli $((elapsed / 1000)); seconds=$REPLY
    milli $(((BUSY > PREV_BUSY ? BUSY - PREV_BUSY : 0) * 1000000000 / CLOCK_TICKS / elapsed)); host_cpu=$REPLY
    milli $((other_us * 1000 / elapsed)); other_cpu=$REPLY
    milli $((lab_us * 1000 / elapsed)); lab_cpu=$REPLY
    # 이 값은 호스트가 다시 뜰 때만 0 이 된다. 그러면 이 스크립트도 다시 시작하므로 줄어든 값은 잘못 읽은 것이다.
    # 빈칸으로 두고 기준값도 바꾸지 않는다. 바꾸면 다음 줄에 누적값이 한꺼번에 나온다.
    if [[ -n "$PREV_SWAPIN" ]] && ((${SWAPIN:-0} < PREV_SWAPIN)); then SWAPIN=''; fi
    if [[ -n "$PREV_SWAPOUT" ]] && ((${SWAPOUT:-0} < PREV_SWAPOUT)); then SWAPOUT=''; fi
    [[ -z "$SWAPIN" || -z "$PREV_SWAPIN" ]] || swapin=$((SWAPIN - PREV_SWAPIN))
    [[ -z "$SWAPOUT" || -z "$PREV_SWAPOUT" ]] || swapout=$((SWAPOUT - PREV_SWAPOUT))
  fi
  PREV_TIME=$now PREV_BUSY=$BUSY PREV_SWAPIN=${SWAPIN:-$PREV_SWAPIN} PREV_SWAPOUT=${SWAPOUT:-$PREV_SWAPOUT}
  mem_total=${MEM_TOTAL:+$((MEM_TOTAL / 1024))} mem_available=${MEM_AVAILABLE:+$((MEM_AVAILABLE / 1024))} swap_used=''
  [[ -z "$SWAP_TOTAL" || -z "$SWAP_FREE" ]] || swap_used=$(((SWAP_TOTAL - SWAP_FREE) / 1024))

  write host.csv "$stamp,$epoch,$seconds,$host_cpu,$other_cpu,$lab_cpu,$other_count,$lab_count,$unclassified,$mem_total,$mem_available,$swap_used,$swapin,$swapout"$'\n'
  [[ -z "$rows" ]] || write containers.csv "$rows"
  warn_memory
}

# 85% 를 넘을 때와 다시 내려올 때 한 번씩 알린다. 멈추는 것은 사람이 한다(설계 §4.1).
MEMORY_WARNED=0
warn_memory() {
  [[ -n "$MEM_TOTAL" && -n "$MEM_AVAILABLE" ]] || return 0
  local used=$(((MEM_TOTAL - MEM_AVAILABLE) * 100 / MEM_TOTAL))
  if ((used >= MEMORY_WARN_PERCENT && MEMORY_WARNED == 0)); then
    log "WARNING host memory ${used}% used (limit ${MEMORY_WARN_PERCENT}%)"; MEMORY_WARNED=1
  elif ((used < MEMORY_WARN_PERCENT && MEMORY_WARNED == 1)); then
    log "host memory back to ${used}%"; MEMORY_WARNED=0
  fi
}

# ---- 쓰기 ----

# 줄마다 파일을 열어 덧붙인다. 중간에 죽어도 이미 쓴 줄은 남는다.
declare -A TORN=()
write() {
  if [[ "$OUT" == - ]]; then
    printf '%s' "$2" || exit 1
    return
  fi
  [[ -z "${TORN[$1]:-}" ]] || end_line "$OUT/$1"
  if printf '%s' "$2" >> "$OUT/$1"; then
    TORN[$1]=''
  else
    # 디스크가 차면 줄이 중간에 끊길 수 있다. 다음에 쓸 때 줄부터 바꾼다.
    TORN[$1]=1
    log "could not write $1"
  fi
}

# 줄 중간에 끊긴 파일이면 줄을 바꾼다. 새 줄이 그 뒤에 붙지 않게 한다.
end_line() { [[ -z "$(tail -c 1 "$1")" ]] || printf '\n' >> "$1"; }

prepare_file() {
  local path="$OUT/$1"
  if [[ ! -s "$path" ]]; then
    printf '%s\n' "$2" > "$path" || die "cannot write $path"
  else
    end_line "$path"
  fi
}

# ---- 명령 ----

# 0 이면 memory.stat 열을 쓰지 않는다.
MEMORY_STAT=1

STOP=0 SLEEP_PID=''
# shellcheck disable=SC2329  # trap 이 부른다
on_stop() { STOP=1; [[ -z "$SLEEP_PID" ]] || kill "$SLEEP_PID" 2>/dev/null; }

run() {
  [[ -r "$CGROUP_DIR/cgroup.controllers" ]] || die "cgroup v2 not found at $CGROUP_DIR"
  CORES="$(grep -c '^cpu[0-9]' "$PROC_DIR/stat")"
  CLOCK_TICKS="$(getconf CLK_TCK)"
  local running dirs
  running="$(timeout 10 docker ps -q </dev/null)" || die "docker does not answer"
  dirs=("$CGROUP_DIR"/system.slice/docker-*.scope)
  [[ -z "$running" || -d "${dirs[0]}" ]] || die "containers are running but none under system.slice (not the systemd cgroup driver?)"

  if [[ "$OUT" == - ]]; then
    printf '%s\n' "$HOST_HEADER"
  else
    exec 9>>"$OUT/record.lock"
    # 상태를 보는 쪽이 잠금을 잠깐 잡아 볼 수 있어 조금 기다린다.
    flock -w 5 9 || die "already recording into $OUT"
    echo "$$" > "$OUT/record.lock"
    prepare_file host.csv "$HOST_HEADER"
    prepare_file containers.csv "$CONTAINER_HEADER,$MEMORY_STAT_HEADER"
    # 머리글보다 칸이 많은 줄은 summarize.sh 가 버린다. 옛 폴더에는 옛 열만 쓴다.
    if [[ "$(head -n 1 "$OUT/containers.csv")" == "$CONTAINER_HEADER" ]]; then
      MEMORY_STAT=0
      log "containers.csv has the old columns; memory.stat not recorded (use a new folder)"
    fi
  fi
  trap on_stop TERM INT HUP
  log "started: interval ${INTERVAL}s, duration ${DURATION}s, pid $$"

  local start=${EPOCHREALTIME/./} next now wait_us step=$((INTERVAL * 1000000)) wait_s
  next=$start
  sample
  while ((STOP == 0)); do
    next=$((next + step)) now=${EPOCHREALTIME/./}
    ((DURATION == 0 || next <= start + DURATION * 1000000)) || break
    # 늦었으면 밀린 만큼 몰아서 재지 않고 다음 차례로 건너뛴다. CPU 는 실제 지난 시간으로 나누므로 틀리지 않는다.
    while ((next <= now)); do next=$((next + step)); done
    # 시계가 뒤로 맞춰졌으면 그만큼 오래 자지 않게 다음 차례를 다시 잡는다.
    ((next - now <= step)) || next=$((now + step))
    wait_us=$((next - now))
    printf -v wait_s '%d.%06d' $((wait_us / 1000000)) $((wait_us % 1000000))
    # 앞에서 sleep 하면 끝날 때까지 종료 신호를 받지 못한다. 잠금은 넘겨주지 않는다.
    sleep "$wait_s" 9>&- &
    SLEEP_PID=$!
    # sleep 을 띄우기 직전에 온 신호는 on_stop 이 아직 PID 를 몰라 놓친다.
    ((STOP == 0)) || kill "$SLEEP_PID" 2>/dev/null
    wait "$SLEEP_PID"
    SLEEP_PID=''
    ((STOP == 1)) || sample
  done
  # 도구 자신이 쓴 CPU 를 남긴다. $(...) 안에서 부르면 0 으로 나오므로 바로 출력한다.
  log "finished; own CPU time below (user system, shell first, then its children)"
  times >&2
}

is_running() {
  [[ -f "$OUT/record.lock" ]] || return 1
  ! flock -n "$OUT/record.lock" true
}

row_count() { if [[ -f "$OUT/host.csv" ]]; then wc -l < "$OUT/host.csv"; else echo 0; fi; }

start() {
  [[ -f "${BASH_SOURCE[0]:-}" ]] || die "start needs the script as a file"
  mkdir -p "$OUT" || die "cannot create $OUT"
  if is_running; then die "already recording into $OUT"; fi
  local before attempt
  before="$(row_count)"
  setsid "$BASH" "${BASH_SOURCE[0]}" run -o "$OUT" -i "$INTERVAL" -d "$DURATION" \
    </dev/null >>"$OUT/record.log" 2>&1 &
  # 첫 줄(CPU 칸이 빈 기준값)이 쓰인 것까지 보고 끝낸다. 새 파일은 머리글 한 줄이 더 있다.
  for ((attempt = 0; attempt < 40; attempt++)); do
    sleep 0.5
    if is_running && (($(row_count) > (before == 0 ? 1 : before))); then
      status
      return
    fi
  done
  tail -n 5 "$OUT/record.log" >&2
  die "recorder did not start"
}

status() {
  local state=1 pid=''
  if is_running; then
    state=0 pid="$(cat "$OUT/record.lock")"
    echo "running (pid $pid)"
  else
    echo "not running"
  fi
  if [[ -f "$OUT/host.csv" ]]; then
    echo "rows: $(($(row_count) - 1)) in $OUT/host.csv"
    echo "last row:"
    { head -n 1 "$OUT/host.csv"; tail -n 1 "$OUT/host.csv"; } | sed 's/^/  /'
  fi
  if [[ -f "$OUT/record.log" ]]; then
    echo "log:"
    tail -n 3 "$OUT/record.log" | sed 's/^/  /'
  fi
  return "$state"
}

stop() {
  is_running || { echo "not running"; return 0; }
  local pid attempt
  pid="$(cat "$OUT/record.lock")"
  kill -TERM "$pid" || die "cannot stop pid $pid"
  for ((attempt = 0; attempt < 40; attempt++)); do
    is_running || { echo "stopped; $(($(row_count) - 1)) rows kept in $OUT/host.csv"; return 0; }
    sleep 0.5
  done
  die "pid $pid did not stop"
}

main() {
  local command="${1:-}" option repo
  [[ $# -gt 0 ]] && shift
  OUT='' INTERVAL=1 DURATION=0
  while getopts 'o:i:d:' option; do
    case "$option" in
      o) OUT=$OPTARG ;;
      i) INTERVAL=$OPTARG ;;
      d) DURATION=$OPTARG ;;
      *) usage ;;
    esac
  done
  [[ -n "$OUT" && "$INTERVAL" =~ ^[1-9][0-9]*$ && "$DURATION" =~ ^(0|[1-9][0-9]*)$ ]] || usage
  ((BASH_VERSINFO[0] >= 5)) || die "bash 5 or newer is required"

  if [[ "$OUT" != - ]]; then
    OUT="$(realpath -m "$OUT")"
    # 측정 원본은 저장소에 넣지 않는다(설계 §7). 배포가 저장소를 되돌리므로 그 안에 두면 위험하기도 하다.
    repo="$(cd "$(dirname "${BASH_SOURCE[0]:-/}")/../.." 2>/dev/null && pwd)"
    if [[ -f "$repo/infra/measure/record-host.sh" && "$OUT/" == "$repo/"* ]]; then
      die "output must be outside the repository"
    fi
  fi

  case "$command" in
    run) [[ "$OUT" == - ]] || mkdir -p "$OUT" || exit 1; run ;;
    start) [[ "$OUT" != - ]] || usage; start ;;
    status) [[ "$OUT" != - ]] || usage; status ;;
    stop) [[ "$OUT" != - ]] || usage; stop ;;
    *) usage ;;
  esac
}

main "$@"; exit
