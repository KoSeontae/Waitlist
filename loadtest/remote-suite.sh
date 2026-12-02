#!/usr/bin/env bash
# 배포한 서버에서 대표 조건을 번갈아 반복 측정한다. 한 번(1회차)에 모든 조건을 돌고, 이를 REPEAT회 반복한다.
# 조건이 시간에 따라 쏠리지 않도록 회차마다 조건 순서를 바꾼다. 실패한 조건은 건너뛰고 끝에 목록을 보인다.
#
# 사용법: loadtest/remote-suite.sh            (먼저 loadtest/remote-run.sh seed-scale)
# 환경 변수: REPEAT(3), SUITES("standard mixed read")
# 결과: build/loadtest/remote-results*.md, 진행 기록: build/loadtest/remote-suite.log
set -uo pipefail

cd "$(dirname "$0")/.."

REPEAT=${REPEAT:-3}
SUITES=${SUITES:-"standard mixed read"}
LOG=build/loadtest/remote-suite.log
mkdir -p build/loadtest

# 조건은 local의 compare.sh와 같다. 형식은 "시나리오 분포 프로필 동시사용자"이고, 조회는 "read API 동시사용자"다
CONDITIONS=()
for suite in $SUITES; do
  case "$suite" in
    standard)
      CONDITIONS+=("reserve spread perf 10" "reserve spread perf 100" "reserve hot perf 10" "reserve hot perf 100"
        "reserve spread limit 100" "reserve hot limit 100" "cancel hot perf 5" "cancel hot perf 10" "cancel hot perf 20") ;;
    mixed)
      CONDITIONS+=("mixed hot perf 0" "mixed hot perf 100" "mixed hot limit 100") ;;
    read)
      CONDITIONS+=("read slots 10" "read slot 10" "read myReservations 10" "read myWaitlist 10" "read myNotifications 10" "read operatorSlots 2") ;;
    *) echo "알 수 없는 묶음: $suite" >&2; exit 2 ;;
  esac
done

failed=()
count=${#CONDITIONS[@]}
for rep in $(seq 1 "$REPEAT"); do
  # 회차마다 시작 위치를 옮겨 순서를 바꾼다
  shift_by=$(( (rep - 1) * count / REPEAT ))
  for i in $(seq 0 $((count - 1))); do
    condition=${CONDITIONS[$(( (i + shift_by) % count ))]}
    echo "$(date '+%m-%d %H:%M:%S') 시작 [$rep/$REPEAT] $condition" >>"$LOG"
    read -ra parts <<<"$condition"
    if [ "${parts[0]}" = read ]; then
      args=("${parts[@]}")
    else
      # remote-run.sh의 순서는 "시나리오 분포 동시사용자 프로필"이다
      args=("${parts[0]}" "${parts[1]}" "${parts[3]}" "${parts[2]}")
    fi
    if row=$(loadtest/remote-run.sh "${args[@]}" 2>>"$LOG"); then
      echo "$(date '+%m-%d %H:%M:%S') 완료 [$rep/$REPEAT] $condition" >>"$LOG"
    else
      echo "$(date '+%m-%d %H:%M:%S') 실패 [$rep/$REPEAT] $condition" >>"$LOG"
      failed+=("[$rep] $condition")
    fi
  done
done

echo "$(date '+%m-%d %H:%M:%S') 끝. 실패 ${#failed[@]}건" >>"$LOG"
printf '%s\n' "${failed[@]:-}" >>"$LOG"
[ ${#failed[@]} -eq 0 ]
