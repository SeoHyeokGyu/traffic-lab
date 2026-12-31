#!/usr/bin/env bash
# 측정 파일을 요약해 baseline.md 에 붙일 표로 출력한다 (docs/design/m2-baseline-measurement.md §7). 파일을 만들지 않는다.
#
#   summarize.sh host <host.csv|->   호스트 기록을 시간대별로 요약한다 (단계 0 의 하루 관찰). - 면 표준 입력에서 읽는다
#   summarize.sh runs <폴더>         run-experiments.sh 의 실행 묶음을 요약한다. 같은 폴더의 host.csv · containers.csv 도 읽는다
#
# 중앙값과 최대는 기록 간격 하나의 평균값들에서 고른다. 1분 간격이면 "최대"는 가장 높은 1분 평균이지 순간 최대가 아니다.
# 다른 앱 CPU 는 traffic-lab 이 아닌 컨테이너의 합계다. 컨테이너 밖 CPU 는 호스트 전체에서 컨테이너를 뺀 값(OS 작업, Docker 자신)이다.
# NOTE: 서버의 jq 가 1.6 이라 그 뒤에 생긴 함수(pick, abs, have_decnum 등)를 쓰지 않는다.
set -euo pipefail

usage() {
  echo "usage: summarize.sh host <host.csv|-> | summarize.sh runs <dir>" >&2
  exit 2
}

# 공통 함수. 줄 중간에 끊긴 줄은 칸 수가 맞지 않으므로 뺀다.
# shellcheck disable=SC2016  # $ 는 jq 변수다
JQ_COMMON='
def csv_rows:
  split("\n") | map(select(length > 0) | split(",")) | .[0] as $header
  | .[1:] | map(select(length == ($header | length)) | . as $row
      | reduce range($header | length) as $i ({};
          .[$header[$i]] = ($row[$i] | if . == "" then null else (tonumber? // .) end)));
def median: map(select(. != null)) | sort | length as $n
  | if $n == 0 then null elif $n % 2 == 1 then .[($n - 1) / 2] else (.[$n / 2 - 1] + .[$n / 2]) / 2 end;
def mean: map(select(. != null)) | if length == 0 then null else add / length end;
def total: map(. // 0) | add // 0;
# 간격이 고르지 않아도 맞도록 시간으로 무게를 준 평균
def rate($key): map(select(.[$key] != null and .elapsed_s != null))
  | if length == 0 then null else (map(.[$key] * .elapsed_s) | add) / (map(.elapsed_s) | add) end;
def fixed($digits): if . == null then "-" else
  (pow(10; $digits)) as $scale | (. * $scale | round) as $n | (if $n < 0 then "-" else "" end) as $sign
  | (if $n < 0 then -$n else $n end) as $n
  | if $digits == 0 then "\($sign)\($n)" else
      "\($sign)\($n / $scale | floor).\("000000\($n % $scale)" | .[-$digits:])" end end;
def percent: if . == null then "-" else (. * 100 | fixed(1)) + "%" end;
def line: "| " + (map(tostring) | join(" | ")) + " |";
def table($head): ($head | line), ($head | map("---") | line), (.[] | line);
'

summarize_host() {
  jq -Rrs "$JQ_COMMON"'
def outside: if .host_cpu_cores == null then null
  else .host_cpu_cores - .other_cpu_cores - .lab_cpu_cores | if . < 0 then 0 else . end end;
def cells: [length,
  (map(.other_cpu_cores) | median | fixed(2)), (map(.other_cpu_cores) | max | fixed(2)),
  (map(.host_cpu_cores) | median | fixed(2)), (map(.host_cpu_cores) | max | fixed(2)),
  (map(outside) | median | fixed(2)),
  (map(.mem_available_mib | select(. != null)) | min), (map(.swap_used_mib | select(. != null)) | min), (map(.swap_used_mib) | max),
  (map(.pswpin_pages) | total), (map(.pswpout_pages) | total)];
csv_rows
| if length == 0 then "no rows" | halt_error(1) else . end
| (map(select(.mem_available_mib != null)) | min_by(.mem_available_mib)) as $lowest
| (map(.time[19:]) | unique | join(", ")) as $offset
| "기간: \(.[0].time) ~ \(.[-1].time)",
  "기록한 시간: \(map(.elapsed_s) | total / 60 | fixed(1))분 / \((.[-1].epoch - .[0].epoch) / 60 | fixed(1))분, 표본 \(length)개",
  "MemAvailable 최솟값: \($lowest.mem_available_mib) MiB (\($lowest.time)), 전체 \($lowest.mem_total_mib) MiB",
  "스왑 사용량: \(map(.swap_used_mib | select(. != null)) | min) ~ \(map(.swap_used_mib) | max) MiB",
  "traffic-lab 컨테이너가 떠 있던 표본: \(map(select(.lab_containers > 0)) | length)개, 분류하지 못한 컨테이너가 있던 표본: \(map(select(.unclassified_containers > 0)) | length)개",
  "",
  ((group_by(.time[0:13]) | map([.[0].time[0:13] | sub("T"; " ")] + cells)) + [["전체"] + cells]
   | table(["시간대(\($offset))", "표본", "다른 앱 CPU 중앙값(코어)", "다른 앱 CPU 최대", "호스트 CPU 중앙값", "호스트 CPU 최대", "컨테이너 밖 CPU 중앙값",
            "MemAvailable 최소(MiB)", "스왑 최소(MiB)", "스왑 최대(MiB)", "스왑 인(페이지)", "스왑 아웃(페이지)"]))
' "$1"
}

summarize_runs() {
  local dir=$1 host=/dev/null containers=/dev/null meta prefix
  if [[ -f "$dir/host.csv" ]]; then host="$dir/host.csv"; fi
  if [[ -f "$dir/containers.csv" ]]; then containers="$dir/containers.csv"; fi
  for meta in "$dir"/run-*.meta.json; do
    [[ -f "$meta" ]] || { echo "summarize: no runs in $dir" >&2; exit 1; }
    prefix="${meta%.meta.json}"
    jq -c --arg name "$(basename "$prefix")" --slurpfile detail "$prefix.detail.json" --slurpfile metrics "$prefix.metrics.json" \
      '. + {name: $name, detail: $detail[0], metrics: $metrics[0]}' "$meta"
  done | jq -rs --rawfile host "$host" --rawfile containers "$containers" "$JQ_COMMON"'
def between($from; $to): map(select(.epoch - (.elapsed_s // 0) >= $from and .epoch <= $to));
# 스왑 인 + 아웃, 초당 페이지. 유휴 구간과 유지 구간의 길이가 달라 초당으로 견준다.
def swap_rate: map(select(.elapsed_s != null)) | if length == 0 then null
  else (map((.pswpin_pages // 0) + (.pswpout_pages // 0)) | add) / (map(.elapsed_s) | add) end;
# (최대 - 최소) / 중앙값 (설계 §4.1 "편차")
def spread: map(select(. != null)) | median as $m | if $m == null or $m == 0 then null else (max - min) / $m end;
def range_text($digits): map(select(. != null)) | if length == 0 then "-"
  else "\(median | fixed($digits)) (\(min | fixed($digits)) ~ \(max | fixed($digits)))" end;
($host | if . == "" then [] else csv_rows end) as $host
| ($containers | if . == "" then [] else csv_rows end) as $containers
| map(. as $run | .detail.settings.load as $load
    # 유지 구간만 본다. 마지막에 남은 요청을 실은 덤 초(ramp + hold + 1)는 뺀다.
    | (.metrics | map(select(.second > $load.rampSeconds and .second <= $load.rampSeconds + $load.holdSeconds))) as $hold
    | (if .loadStartEpoch then .loadStartEpoch + $load.rampSeconds else null end) as $from
    | (if $from then $from + $load.holdSeconds else null end) as $to
    # 끝난 요청이 없는 초는 load-runner 가 지연을 0 으로 보낸다. 지연에서 빼고 개수를 따로 적는다.
    | ($hold | map(select(.outcomes | .success + .rejected + .contention + .failure > 0))) as $busy
    | ($load.rampSeconds + $load.holdSeconds) as $expected
    | ([range(1; $expected + 1)] - (.metrics | map(.second))) as $missing
    # 옛 메타는 commit 만 있다. 조건 문자열을 그대로 둔다.
    | (if has("deployedCommit") then "배포 " + (if .deployedCommit == "" then "미기록" else .deployedCommit[0:12] end)
       else "커밋 " + .commit end) as $version
    | (if has("serviceImages") then .serviceImages | to_entries | sort_by(.key)
         | if . == [] then "미기록" else map("\(.key)=\(.value)") | join(", ") end
       else null end) as $images
    | (.serviceConfigs // {} | to_entries | sort_by(.key) | map("\(.key)=\(.value)") | join(", ")) as $configs
    | {name, step, state, $images, $configs, $from, $to, $missing, empty: (($hold | length) - ($busy | length)), $expected,
       # 조건이 다른 실행을 한 줄로 합치지 않는다.
       condition: ([.detail.scenarioId + "/" + .detail.strategy.strategyId, .mode, $load.shape,
                    "증가 \($load.rampSeconds)초 유지 \($load.holdSeconds)초",
                    (if .mode == "FIXED_USERS" then "요청 간격 \($load.thinkTimeMillis // 0)ms" else "가상 사용자 상한 \($load.virtualUsers)" end),
                    (.detail.settings.settings // {} | if . == {} then empty else "설정 " + tojson end),
                    (.detail.faults // [] | if . == [] then empty else "장애 " + tojson end),
                    $version, "Compose " + .composeConfigSha256[0:12]] | join(", ")),
       tps: ($hold | map(.tps) | mean),
       p50: ($busy | map(.latencyMillis.p50) | median), p95: ($busy | map(.latencyMillis.p95) | median),
       p99: ($busy | map(.latencyMillis.p99) | median), wholeP99: .detail.summary.latencyMillis.p99,
       errors: ($hold | (map(.outcomes.failure) | total) as $failed
                | (map(.outcomes | .success + .rejected + .contention + .failure) | total) as $all
                | if $all == 0 then null else $failed / $all end),
       idleOther: ($host | between($run.idleStartEpoch; $run.postedEpoch) | rate("other_cpu_cores")),
       other: (if $from then $host | between($from; $to) | rate("other_cpu_cores") else null end),
       idleSwap: ($host | between($run.idleStartEpoch; $run.postedEpoch) | swap_rate),
       swap: (if $from then $host | between($from; $to) | swap_rate else null end),
       hostCpu: (if $from then $host | between($from; $to) | rate("host_cpu_cores") else null end),
       memUsed: (if $from then $host | between($from; $to) | map(select(.mem_available_mib != null and .mem_total_mib != null) | 1 - .mem_available_mib / .mem_total_mib) | max else null end)})
# 서비스별 이미지와 설정 해시까지 같아야 같은 조건이다. 배열이 아니라 문자열 키를 쓴다(index 는 배열을 부분열로 찾는다).
| map(. + {shown: (.condition + if .images then "\n" + .images else "" end)})
| map(. + {key: (.shown + if .configs == "" then "" else "\n" + .configs end)})
| (map(.key) | unique) as $conditions
| (INDEX(.key)) as $first
# 설정 해시는 길어서, 그것만 다른 조건이 있을 때만 적는다.
| ([$first[]] | group_by(.shown) | map(select(length > 1) | .[0].shown)) as $configOnly
| map(.key as $k | . + {label: ("조건 " + ($conditions | index($k) + 1 | tostring))}) as $runs
| ($conditions | to_entries[] | $first[.value] as $c | "조건 \(.key + 1): \($c.condition)",
    (if $c.images then "이미지(조건 \(.key + 1)): \($c.images)" else empty end),
    (if $c.shown | IN($configOnly[]) then "설정 해시(조건 \(.key + 1)): \(if $c.configs == "" then "없음" else $c.configs end)" else empty end)),
  "지연은 유지 구간 초당 백분위의 중앙값(ms), TPS · 실패율 · CPU 는 유지 구간 평균이다. CPU 단위는 코어다.",
  "",
  "### 실행별", "",
  ($runs | map([.name, .label, .step, .state,
      "\(.expected - (.missing | length))/\(.expected)" + (if (.missing | length) == 0 then "" else " (빠짐: \(.missing[0:5] | map(tostring) | join(", "))\(if (.missing | length) > 5 then " …" else "" end))" end), .empty, (.tps | fixed(1)), (.p50 | fixed(1)), (.p95 | fixed(1)), (.p99 | fixed(1)),
      (.wholeP99 | fixed(1)), (.errors | percent), (.idleOther | fixed(2)), (.other | fixed(2)), (.hostCpu | fixed(2)), (.memUsed | percent), (.idleSwap | fixed(1)), (.swap | fixed(1))])
   | table(["실행", "조건", "계단", "상태", "받은 초", "빈 초", "평균 TPS", "p50", "p95", "p99", "전체 p99(근사)", "실패율",
            "다른 앱 CPU(유휴)", "다른 앱 CPU(실행 중)", "호스트 CPU", "호스트 메모리 최대", "스왑 페이지/초(유휴)", "스왑 페이지/초(실행 중)"])),
  "", "### 계단별: 중앙값 (최소 ~ 최대)", "",
  # 중단된 실행은 중앙값에 넣지 않는다.
  ($runs | map(select(.state == "COMPLETED")) | group_by([.label, .step])
   | map([.[0].label, .[0].step, length, (map(.tps) | range_text(1)), (map(.tps) | spread | percent),
          (map(.p50) | range_text(1)), (map(.p95) | range_text(1)), (map(.p99) | range_text(1)), (map(.p99) | spread | percent)])
   | table(["조건", "계단", "실행 수", "평균 TPS", "TPS 편차", "p50", "p95", "p99", "p99 편차"])),
  (if ($containers | length) == 0 then empty else
    "", "### 계단별 컨테이너 (유지 구간)", "",
    ([$runs[] | select(.state == "COMPLETED" and .from != null) | . as $run
      | $containers[] | select(.epoch > $run.from and .epoch <= $run.to) | . + {step: $run.step, label: $run.label}]
     | group_by([.label, .step, .container])
     | map([.[0].label, .[0].step, .[0].container, (map(.cpu_cores) | mean | fixed(3)), (map(.cpu_cores) | max | fixed(3)),
            (map(.nr_throttled) | total), (map(.throttled_ms) | total), (map(.memory_mib) | max), (.[-1].memory_peak_mib // "-")])
     | table(["조건", "계단", "컨테이너", "CPU 평균", "CPU 최대", "스로틀 횟수", "스로틀 시간(ms)", "메모리 최대(MiB)", "memory.peak(MiB)"]))
  end)
'
}

[[ $# -eq 2 ]] || usage
case "$1" in
  host) summarize_host "$2" ;;
  runs) summarize_runs "$2" ;;
  *) usage ;;
esac
