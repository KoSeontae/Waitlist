#!/usr/bin/env bash
# 여러 커밋의 앱을 번갈아 실행해 비교한다. 조건마다 커밋을 연달아 재서 시간대 편차가 고르게 들어가게 하고,
# 회차마다 먼저 실행하는 커밋을 바꾼다.
#
# 사용법: loadtest/compare.sh <커밋> <커밋> [<커밋>...]     (read는 커밋 1개도 가능: 기준값 측정)
# 환경 변수: SUITE(standard 기본 | mixed | read), REPEAT(기본 3), CANCEL_ITERATIONS(기본 1000),
#            MIN_IDLE(시작에 필요한 유휴 CPU %, 기본 70)
#   standard : 예약·정원 초과·취소 9개 조건. 커밋 2개, 3회면 54회로 약 1시간 40분
#   mixed    : 한 회차에 몰릴 때 다른 회차에 미치는 영향 3개 조건
#   read     : 조회 API 6개 조건. 커밋 1개, 3회면 약 25분. 먼저 loadtest/scale-seed.sh로 데이터를 만든다
#              APIS="slots slot"처럼 지정하면 그 API만 잰다
# 결과: build/loadtest/compare.md (mixed는 compare-mixed.md, read는 compare-read.md).
# 구분 열은 커밋이 2개면 전/후, 그 밖에는 지정한 순서의 A, B, C.
# 전원이 연결된 macOS를 전제로 한다.
set -uo pipefail

cd "$(dirname "$0")/.."

SUITE=${SUITE:-standard}
[ "$SUITE" = read ] && MIN_COMMITS=1 || MIN_COMMITS=2
[ $# -ge $MIN_COMMITS ] || { echo "비교할 커밋을 ${MIN_COMMITS}개 이상 지정하세요" >&2; exit 2; }
REPEAT=${REPEAT:-3}
CANCEL_ITERATIONS=${CANCEL_ITERATIONS:-1000}
MIN_IDLE=${MIN_IDLE:-70}
WORK=build/compare.noindex # 이름이 .noindex로 끝나는 폴더는 Spotlight가 색인하지 않는다
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

# 조건: 시나리오 분포 프로필 동시사용자
case "$SUITE" in
  standard)
    OUT=build/loadtest/compare.md
    RESULTS=build/loadtest/results.md
    CONDITIONS=(
      "reserve spread perf 10" "reserve spread perf 100"
      "reserve hot perf 10" "reserve hot perf 100"
      "reserve spread limit 100" "reserve hot limit 100"
      "cancel hot perf 5" "cancel hot perf 10" "cancel hot perf 20"
    )
    ;;
  mixed)
    OUT=build/loadtest/compare-mixed.md
    RESULTS=build/loadtest/results-mixed.md
    # 몰림 없음(기준) / 몰린 회차의 요청이 모두 성공 / 좌석이 차서 대부분 거절
    CONDITIONS=("mixed hot perf 0" "mixed hot perf 100" "mixed hot limit 100")
    ;;
  read)
    OUT=build/loadtest/compare-read.md
    RESULTS=build/loadtest/results-read.md
    # API 동시사용자. 운영자 회차 목록은 요청 1건이 수 초라 동시 사용자를 줄인다
    CONDITIONS=("slots 10" "slot 10" "myReservations 10" "myWaitlist 10" "myNotifications 10" "operatorSlots 2")
    if [ -n "${APIS:-}" ]; then
      read -ra wanted <<<"$APIS"
      selected=()
      for api in "${wanted[@]}"; do
        for condition in "${CONDITIONS[@]}"; do
          [ "${condition%% *}" = "$api" ] && selected+=("$condition")
        done
      done
      [ ${#selected[@]} -eq ${#wanted[@]} ] || { echo "알 수 없는 API가 있습니다: $APIS" >&2; exit 2; }
      CONDITIONS=("${selected[@]}")
    fi
    ;;
  *) echo "SUITE는 standard, mixed, read 중 하나입니다: $SUITE" >&2; exit 2 ;;
esac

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

SHAS=()
for ref in "$@"; do
  sha=$(build_jar "$ref") || exit 1
  SHAS+=("$sha")
done
if [ ${#SHAS[@]} = 2 ]; then LABELS=(전 후); else LABELS=(A B C D E F); fi
for i in "${!SHAS[@]}"; do echo "${LABELS[$i]} ${SHAS[$i]}"; done

echo "CPU 안정 대기 ($(date '+%H:%M'))"
wait_idle 3 150 || { echo "CPU가 안정되지 않아 측정하지 않고 중단 (유휴 ${IDLE}%)" >&2; exit 3; }

mkdir -p build/loadtest
[ -f "$RESULTS" ] && mv "$RESULTS" "build/loadtest/results-$(date '+%m%d-%H%M%S').md"
rm -f "$OUT"
failed=0

for rep in $(seq 1 "$REPEAT"); do
  echo "### 회차 $rep ($(date '+%H:%M'))"
  for condition in "${CONDITIONS[@]}"; do
    if [ "$SUITE" = read ]; then
      read -r api vus <<<"$condition"
      command=(loadtest/read-run.sh "$api" "$vus")
      iterations=""
    else
      read -r scenario dist profile vus <<<"$condition"
      command=(loadtest/run.sh "$scenario" "$dist" "$vus" "$profile")
      iterations=""
      [ "$scenario" = cancel ] && iterations=$CANCEL_ITERATIONS
    fi
    for ((n = 0; n < ${#SHAS[@]}; n++)); do
      pmset -g batt | grep -q 'AC Power' || { echo "전원이 분리되어 중단" >&2; exit 4; }
      i=$(((rep - 1 + n) % ${#SHAS[@]}))
      sha=${SHAS[$i]} label=${LABELS[$i]}
      wait_idle 1 20 || true # 최대 2분 기다리고, 값은 결과에 남긴다
      if JAR=$WORK/$sha.jar BUILD=0 ITERATIONS=$iterations "${command[@]}" >/dev/null; then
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
