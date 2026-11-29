#!/usr/bin/env bash
# 두 커밋의 앱을 번갈아 실행해 비교한다. 조건마다 전후를 연달아 재서 시간대 편차가 양쪽에 고르게 들어가게 하고,
# 회차마다 실행 순서를 뒤집는다. 3회 반복이면 54회, 약 1시간 이상 걸린다.
#
# 사용법: loadtest/compare.sh <전 커밋> <후 커밋>
# 환경 변수: REPEAT(기본 3), CANCEL_ITERATIONS(기본 1000), MIN_IDLE(시작에 필요한 유휴 CPU %, 기본 70)
# 결과: build/loadtest/compare.md. 전원이 연결된 macOS를 전제로 한다.
set -uo pipefail

cd "$(dirname "$0")/.."

BEFORE_REF=${1:?"비교 기준 커밋을 지정하세요"}
AFTER_REF=${2:?"비교 대상 커밋을 지정하세요"}
REPEAT=${REPEAT:-3}
CANCEL_ITERATIONS=${CANCEL_ITERATIONS:-1000}
MIN_IDLE=${MIN_IDLE:-70}
WORK=build/compare.noindex # 이름이 .noindex로 끝나는 폴더는 Spotlight가 색인하지 않는다
OUT=build/loadtest/compare.md
RESULTS=build/loadtest/results.md
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

# 조건: 시나리오 분포 프로필 동시사용자
CONDITIONS=(
  "reserve spread perf 10" "reserve spread perf 100"
  "reserve hot perf 10" "reserve hot perf 100"
  "reserve spread limit 100" "reserve hot limit 100"
  "cancel hot perf 5" "cancel hot perf 10" "cancel hot perf 20"
)

# 커밋의 jar를 만들고 짧은 커밋 해시를 출력한다.
build_jar() {
  local sha dir
  sha=$(git rev-parse --short "$1") || return 1
  dir=$WORK/src-$sha
  if [ ! -f "$WORK/$sha.jar" ]; then
    mkdir -p "$dir" && git archive "$sha" | tar -x -C "$dir" || return 1
    (cd "$dir" && ./gradlew bootJar -q && ./gradlew --stop -q) >&2 || return 1
    cp "$(ls "$dir"/build/libs/*.jar | grep -v -- '-plain' | head -1)" "$WORK/$sha.jar" || return 1
  fi
  echo "$sha"
}

idle_cpu() { top -l 2 -n 0 -s 5 | grep 'CPU usage' | tail -1 | sed -E 's/.* ([0-9.]+)% idle.*/\1/' | cut -d. -f1; }

# 유휴 CPU가 MIN_IDLE 이상인 표본이 $1번 연속 나올 때까지 최대 $2번 확인한다. 마지막 값은 IDLE에 남는다.
wait_idle() {
  local need=$1 max=$2 ok=0 i
  for ((i = 0; i < max; i++)); do
    IDLE=$(idle_cpu)
    if [ "$IDLE" -ge "$MIN_IDLE" ]; then ok=$((ok + 1)); else ok=0; fi
    [ "$ok" -ge "$need" ] && return 0
  done
  return 1
}

BEFORE=$(build_jar "$BEFORE_REF") || exit 1
AFTER=$(build_jar "$AFTER_REF") || exit 1
echo "전 $BEFORE / 후 $AFTER"

echo "CPU 안정 대기 ($(date '+%H:%M'))"
wait_idle 3 150 || { echo "CPU가 안정되지 않아 측정하지 않고 중단 (유휴 ${IDLE}%)" >&2; exit 3; }

mkdir -p build/loadtest
[ -f "$RESULTS" ] && mv "$RESULTS" "build/loadtest/results-$(date '+%m%d-%H%M%S').md"
rm -f "$OUT"
failed=0

for rep in $(seq 1 "$REPEAT"); do
  echo "### 회차 $rep ($(date '+%H:%M'))"
  if [ $((rep % 2)) = 1 ]; then order="before after"; else order="after before"; fi
  for condition in "${CONDITIONS[@]}"; do
    read -r scenario dist profile vus <<<"$condition"
    iterations=""
    [ "$scenario" = cancel ] && iterations=$CANCEL_ITERATIONS
    for side in $order; do
      pmset -g batt | grep -q 'AC Power' || { echo "전원이 분리되어 중단" >&2; exit 4; }
      if [ "$side" = before ]; then sha=$BEFORE label=전; else sha=$AFTER label=후; fi
      wait_idle 1 20 || true # 최대 2분 기다리고, 값은 결과에 남긴다
      if JAR=$WORK/$sha.jar BUILD=0 ITERATIONS=$iterations \
        loadtest/run.sh "$scenario" "$dist" "$vus" "$profile" >/dev/null; then
        [ -f "$OUT" ] || {
          echo "| 회차 | 구분 | 커밋 | 시작 전 유휴 CPU(%) $(sed -n 1p "$RESULTS")"
          echo "|---|---|---|---$(sed -n 2p "$RESULTS")"
        } >"$OUT"
        echo "| $rep | $label | $sha | $IDLE $(tail -1 "$RESULTS")" >>"$OUT"
        echo "완료 $(date '+%H:%M') $rep $label $condition"
      else
        failed=$((failed + 1))
        echo "실패: $rep $label $condition" >&2
      fi
    done
  done
done

echo "### 끝 ($(date '+%H:%M')), 실패 ${failed}건"
