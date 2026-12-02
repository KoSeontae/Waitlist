#!/usr/bin/env bash
# 배포한 서버에 부하 테스트를 1회 실행한다. 부하는 같은 VPC의 k6 서버가 보내고, 이 스크립트는 Session Manager로
# 두 서버에 명령을 내린다(앱 서버: loadtest/remote/app.sh, k6 서버: k6와 loadtest/*.js).
# 매개변수와 순서는 run.sh, read-run.sh와 같다: 시드 → 워밍업 → 측정 → 불변식 확인.
#
# 사전 준비: loadtest_enabled=true로 만든 서버, AWS 프로필(AWS_PROFILE), session-manager-plugin 불필요(send-command 사용)
#
# 사용법:
#   loadtest/remote-run.sh <reserve|cancel|mixed> <hot|spread> <동시 사용자 수> [perf|limit]
#   loadtest/remote-run.sh read <API> <동시 사용자 수>     (먼저 loadtest/remote-run.sh seed-scale)
#   loadtest/remote-run.sh seed-scale                      조회 측정용 대량 데이터를 서버에 넣는다(약 6분)
#   loadtest/remote-run.sh sync [<브랜치|커밋>]            두 서버의 loadtest/ 스크립트를 최신으로 맞춘다(앱 이미지는 바꾸지 않는다)
#   loadtest/remote-run.sh monitoring <on|off>             Prometheus와 Grafana를 켜거나 끈다
# 환경 변수: ITERATIONS, DURATION, WARMUP, RATE (run.sh, read-run.sh와 같다)
# 결과: build/loadtest/remote-results.md, remote-results-mixed.md, remote-results-read.md
set -euo pipefail

cd "$(dirname "$0")/.."

INFRA="terraform -chdir=infra"
APP_ID=$($INFRA output -raw instance_id)
K6_ID=$($INFRA output -raw loadtest_instance_id 2>/dev/null) || { echo "k6 서버가 없습니다. loadtest_enabled=true로 apply하세요" >&2; exit 1; }
APP_IP=$($INFRA output -raw app_private_ip)
OUT=build/loadtest
mkdir -p "$OUT"

# 서버에서 스크립트를 실행하고 표준 출력을 돌려준다. 실패하면 서버의 출력을 보이고 종료한다
remote() {
  local id=$1 script=$2 params command_id status
  params=$(printf '%s' "set -euo pipefail
$script" | base64 | tr -d '\n' | python3 -c "
import json, sys
print(json.dumps({'commands': ['echo ' + sys.stdin.read() + ' | base64 -d >/tmp/remote-cmd.sh && bash /tmp/remote-cmd.sh </dev/null'], 'executionTimeout': ['3300']}))")
  command_id=$(aws ssm send-command --instance-ids "$id" --document-name AWS-RunShellScript \
    --parameters "$params" --query Command.CommandId --output text)
  sleep 2
  while :; do
    status=$(aws ssm get-command-invocation --command-id "$command_id" --instance-id "$id" --query Status --output text 2>/dev/null || echo Pending)
    case "$status" in
      Success) break ;;
      Failed | Cancelled | TimedOut)
        echo "서버 명령이 실패했습니다($status): $id" >&2
        aws ssm get-command-invocation --command-id "$command_id" --instance-id "$id" \
          --query '[StandardOutputContent, StandardErrorContent]' --output text >&2
        return 1 ;;
    esac
    sleep 2
  done
  aws ssm get-command-invocation --command-id "$command_id" --instance-id "$id" --query StandardOutputContent --output text
}
on_app() { remote "$APP_ID" "cd /opt/waitlist/src && $1"; }
on_k6() { remote "$K6_ID" "export APP_IP=$APP_IP; source /opt/waitlist/src/loadtest/remote/k6-env.sh; $1"; }

SYNC_REF_CMD='git fetch -q --depth 1 origin "$REF" && git checkout -q --force FETCH_HEAD && git rev-parse HEAD'

case "${1:?시나리오 또는 명령을 지정하세요}" in
  sync)
    REF=${2:-$(git rev-parse --abbrev-ref HEAD)}
    for id in "$APP_ID" "$K6_ID"; do
      remote "$id" "cd /opt/waitlist/src && REF=$REF && $SYNC_REF_CMD"
    done
    exit 0 ;;
  monitoring)
    on_app "loadtest/remote/app.sh monitoring ${2:?on 또는 off}"
    exit 0 ;;
  seed-scale)
    on_app "loadtest/remote/app.sh use-db waitlist_scale && loadtest/remote/app.sh seed-scale"
    exit 0 ;;
esac

# --- 조건 (run.sh와 같다) -----------------------------------------------------

SCENARIO=$1
if [ "$SCENARIO" = read ]; then
  API=${2:?"API를 지정하세요"}
  VUS=${3:?"동시 사용자 수를 지정하세요"}
  DURATION=${DURATION:-30}
  WARMUP=${WARMUP:-15}
  DB_NAME=waitlist_scale
else
  DIST=${2:?"분포(hot|spread)를 지정하세요"}
  VUS=${3:?"동시 사용자 수를 지정하세요"}
  PROFILE=${4:-perf}
  DB_NAME=waitlist_load
  case "$DIST" in
    hot) SLOTS=1 ;;
    spread) SLOTS=100 ;;
    *) echo "분포는 hot 또는 spread입니다: $DIST" >&2; exit 2 ;;
  esac
  HOT_CAPACITY=""
  case "$SCENARIO" in
    reserve)
      R_PER=0; W_PER=0
      WARM_CAPACITY=1000000; WARM_R=0; WARM_W=0; WARM_ITERATIONS=3000; WARM_VUS=10
      case "$PROFILE" in
        perf) CAPACITY=1000000; ITERATIONS=${ITERATIONS:-5000} ;;
        limit) CAPACITY=$([ "$DIST" = hot ] && echo 100 || echo 10); ITERATIONS=${ITERATIONS:-3000} ;;
        *) echo "프로필은 perf 또는 limit입니다: $PROFILE" >&2; exit 2 ;;
      esac
      MEASURE_ENV="-e SLOT_OFFSET=0 -e SLOTS=$SLOTS -e USER_OFFSET=0"
      WARM_ENV="-e SLOT_OFFSET=$SLOTS -e SLOTS=10 -e USER_OFFSET=10000"
      ;;
    cancel)
      PROFILE=perf
      R_PER=$([ "$DIST" = hot ] && echo 1000 || echo 10); W_PER=$R_PER
      CAPACITY=$R_PER
      ITERATIONS=${ITERATIONS:-1000}
      WARM_CAPACITY=50; WARM_R=50; WARM_W=50; WARM_ITERATIONS=500; WARM_VUS=4
      MEASURE_ENV="-e RESERVATION_OFFSET=0 -e USER_OFFSET=0"
      WARM_ENV="-e RESERVATION_OFFSET=$((SLOTS * R_PER)) -e USER_OFFSET=10000"
      ;;
    mixed)
      [ "$DIST" = hot ] || { echo "mixed의 분포는 hot입니다" >&2; exit 2; }
      case "$PROFILE" in
        perf) HOT_CAPACITY=1000000 ;;
        limit) HOT_CAPACITY=100 ;;
        *) echo "프로필은 perf 또는 limit입니다: $PROFILE" >&2; exit 2 ;;
      esac
      OTHER_SLOTS=100; SLOTS=$((OTHER_SLOTS + 1))
      R_PER=0; W_PER=0; CAPACITY=1000000
      DURATION=${DURATION:-30}; RATE=${RATE:-30}
      ITERATIONS=$DURATION
      WARM_SCENARIO=reserve
      WARM_CAPACITY=1000000; WARM_R=0; WARM_W=0; WARM_ITERATIONS=3000; WARM_VUS=10
      MEASURE_ENV="-e DURATION=$DURATION -e RATE=$RATE -e OTHER_SLOTS=$OTHER_SLOTS"
      WARM_ENV="-e SLOT_OFFSET=$SLOTS -e SLOTS=10 -e USER_OFFSET=10000"
      ;;
    *) echo "시나리오는 reserve, cancel, mixed, read 중 하나입니다: $SCENARIO" >&2; exit 2 ;;
  esac
fi

# --- 준비와 워밍업 ------------------------------------------------------------

if [ "$SCENARIO" = read ]; then
  on_app "loadtest/remote/app.sh use-db $DB_NAME" >/dev/null
  on_k6 "k6 run --quiet -e API=$API -e VUS=$VUS -e DURATION=$WARMUP loadtest/read.js >/tmp/warmup.log 2>&1 || { cat /tmp/warmup.log; exit 1; }; sleep 3" >/dev/null
  SCRIPT=read.js
  MEASURE_ARGS="-e API=$API -e VUS=$VUS -e DURATION=$DURATION"
else
  on_app "loadtest/remote/app.sh use-db $DB_NAME truncate && loadtest/remote/app.sh seed-reserve $SLOTS $CAPACITY $R_PER $W_PER $WARM_CAPACITY $WARM_R $WARM_W $HOT_CAPACITY" >/dev/null
  on_k6 "k6 run --quiet -e VUS=$WARM_VUS -e ITERATIONS=$WARM_ITERATIONS $WARM_ENV loadtest/${WARM_SCENARIO:-$SCENARIO}.js >/tmp/warmup.log 2>&1 || { cat /tmp/warmup.log; exit 1; }; sleep 11" >/dev/null
  SCRIPT=$SCENARIO.js
  MEASURE_ARGS="-e VUS=$VUS -e ITERATIONS=$ITERATIONS $MEASURE_ENV"
fi

# --- 측정 ---------------------------------------------------------------------

read -r _ _ ROLLBACK0 DEADLOCK0 ERRORS0 < <(on_app "loadtest/remote/app.sh snap $DB_NAME")
MEASURED=$(on_k6 "rm -f /tmp/summary.txt; TIMEFORMAT='%R %U %S'
echo \"START=\$(date +%s%3N)\"
{ time k6 run --quiet $MEASURE_ARGS -e SUMMARY=/tmp/summary.txt loadtest/$SCRIPT >/tmp/k6.log 2>&1; } 2>/tmp/k6.time || { cat /tmp/k6.log; exit 1; }
echo \"END=\$(date +%s%3N)\"; echo \"TIME=\$(cat /tmp/k6.time)\"; echo \"SUMMARY=\$(cat /tmp/summary.txt)\"")
read -r WALL K6_USER K6_SYS < <(sed -n 's/^TIME=//p' <<<"$MEASURED")
SUMMARY=$(sed -n 's/^SUMMARY=//p' <<<"$MEASURED")
START_MS=$(sed -n 's/^START=//p' <<<"$MEASURED"); END_MS=$(sed -n 's/^END=//p' <<<"$MEASURED")
sleep 1
read -r APP_CORES DB_CORES < <(on_app "loadtest/remote/app.sh cpu-between $START_MS $END_MS")
sleep 2
if [ "$SCENARIO" != read ]; then
  CHECK=$(on_app "loadtest/remote/app.sh check $DB_NAME $SLOTS")
fi
read -r _ _ ROLLBACK1 DEADLOCK1 ERRORS1 < <(on_app "loadtest/remote/app.sh snap-end $DB_NAME")

# CPU 열은 앱 / DB / k6 서버의 코어 수다. 앱과 DB는 측정 구간(k6의 시작과 끝 시각)의 컨테이너 CPU 시간 차이를
# 구간 길이로 나눈 값이고, k6는 k6가 쓴 사용자·시스템 CPU 시간을 걸린 시간으로 나눈 값이다.
CPU=$(awk -v w="$WALL" -v a="$APP_CORES" -v d="$DB_CORES" -v ku="$K6_USER" -v ks="$K6_SYS" \
  'BEGIN { printf "%.2f / %.2f / %.2f", a, d, (ku + ks) / w }')
POOL_TIMEOUTS=$((ERRORS1 - ERRORS0))

if [ "$SCENARIO" = read ]; then
  RESULTS=$OUT/remote-results-read.md
  HEADER="| 시각 | API | 풀 | VU | 시간(s) | 완료 | 처리량(req/s) | p50(ms) | p95(ms) | p99(ms) | max(ms) | 응답 크기(KB) | 오류 | 풀 타임아웃 로그 | CPU 코어 app / db / k6 |"
  ROW="| $(date '+%m-%d %H:%M') | $API | 10 | $VUS | $DURATION | ${SUMMARY//|/ | } | $POOL_TIMEOUTS | $CPU |"
else
  CHECK_COLUMNS='정원 초과 | 미발급 빈자리 | 알림 누락 | 중복 | 수 불일치 | 풀 타임아웃 로그 | CPU 코어 app / db / k6 | DB 롤백 | DB 교착'
  if [ "$SCENARIO" = mixed ]; then
    RESULTS=$OUT/remote-results-mixed.md
    HEADER="| 시각 | 시나리오 | 분포 | 프로필 | 풀 | 몰림 VU | 시간(s) | 타 회차 완료 | 타 p50(ms) | 타 p95(ms) | 타 p99(ms) | 타 max(ms) | 타 성공 | 타 409 | 타 오류 | 타 미전송 | 몰림 완료 | 몰림 처리량(req/s) | 몰림 p50(ms) | 몰림 p95(ms) | 몰림 p99(ms) | 몰림 성공 | 몰림 409 | 몰림 오류 | $CHECK_COLUMNS |"
  else
    RESULTS=$OUT/remote-results.md
    HEADER="| 시각 | 시나리오 | 분포 | 프로필 | 풀 | VU | 요청 | 완료 | 처리량(req/s) | p50(ms) | p95(ms) | p99(ms) | max(ms) | 성공 | 409 | 오류 | $CHECK_COLUMNS |"
  fi
  ROW="| $(date '+%m-%d %H:%M') | $SCENARIO | $DIST | $PROFILE | 10 | $VUS | $ITERATIONS | ${SUMMARY//|/ | } | ${CHECK//|/ | } | $POOL_TIMEOUTS | $CPU | $((ROLLBACK1 - ROLLBACK0)) | $((DEADLOCK1 - DEADLOCK0)) |"
fi
if [ ! -f "$RESULTS" ]; then
  echo "$HEADER" >"$RESULTS"
  echo "$HEADER" | sed -E 's/[^|]+/---/g' >>"$RESULTS"
fi
echo "$ROW" >>"$RESULTS"
echo "$ROW"
