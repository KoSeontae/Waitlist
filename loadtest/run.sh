#!/usr/bin/env bash
# 부하 테스트 1회 실행: 앱 기동 → 시드 → 워밍업 → 측정 → 불변식 확인 → 앱 종료
#
# 사용법: loadtest/run.sh <reserve|cancel|mixed> <hot|spread> <동시 사용자 수> [perf|limit]
#   mixed  : 회차 1개에 예약이 몰리는 동안 다른 회차 100개의 예약 지연을 잰다. 분포는 hot,
#            동시 사용자 수는 몰리는 쪽(0이면 몰림 없음). DURATION(초, 30), RATE(다른 회차 초당 요청, 30)
#   hot    : 회차 1개에 집중
#   spread : 회차 100개에 분산
#   perf   : (reserve) 정원이 넉넉해 모든 요청이 성공. 처리 성능 측정용 (기본값)
#   limit  : (reserve) 정원이 작아 대부분 거절. 정원 초과 확인용
#
# 환경 변수: ITERATIONS(측정 요청 수), BUILD=0(jar 빌드 생략), JAR(실행할 jar), POOL(커넥션 풀 크기)
set -euo pipefail

cd "$(dirname "$0")/.."

SCENARIO=${1:?"시나리오(reserve|cancel|mixed)를 지정하세요"}
DIST=${2:?"분포(hot|spread)를 지정하세요"}
VUS=${3:?"동시 사용자 수를 지정하세요"}
PROFILE=${4:-perf}

DB_NAME=waitlist_load
DB_CONTAINER=waitlist-postgres
REDIS_CONTAINER=waitlist-redis
PORT=18080
OUT=build/loadtest
export JWT_SECRET=${JWT_SECRET:-loadtest-only-secret-not-for-production-0123456789}
export BASE_URL=http://localhost:$PORT

case "$DIST" in
  hot) SLOTS=1 ;;
  spread) SLOTS=100 ;;
  *) echo "분포는 hot 또는 spread입니다: $DIST" >&2; exit 2 ;;
esac

case "$SCENARIO" in
  reserve)
    R_PER=0; W_PER=0
    WARM_CAPACITY=1000000; WARM_R=0; WARM_W=0; WARM_ITERATIONS=3000; WARM_VUS=10
    case "$PROFILE" in
      perf) CAPACITY=1000000; ITERATIONS=${ITERATIONS:-5000} ;;
      limit) CAPACITY=$([ "$DIST" = hot ] && echo 100 || echo 10); ITERATIONS=${ITERATIONS:-3000} ;;
      *) echo "프로필은 perf 또는 limit입니다: $PROFILE" >&2; exit 2 ;;
    esac
    if [ "$ITERATIONS" -gt 10000 ]; then echo "reserve의 ITERATIONS는 10000 이하여야 합니다" >&2; exit 2; fi
    MEASURE_ENV=(-e SLOT_OFFSET=0 -e SLOTS=$SLOTS -e USER_OFFSET=0)
    WARM_ENV=(-e SLOT_OFFSET=$SLOTS -e SLOTS=10 -e USER_OFFSET=10000)
    ;;
  cancel)
    PROFILE=perf
    R_PER=$([ "$DIST" = hot ] && echo 1000 || echo 10); W_PER=$R_PER
    CAPACITY=$R_PER
    ITERATIONS=${ITERATIONS:-1000}
    # 워밍업은 커넥션 풀보다 적은 동시 사용자로 실행한다.
    WARM_CAPACITY=50; WARM_R=50; WARM_W=50; WARM_ITERATIONS=500; WARM_VUS=4
    if [ "$ITERATIONS" -gt $((SLOTS * R_PER)) ]; then echo "cancel의 ITERATIONS는 $((SLOTS * R_PER)) 이하여야 합니다" >&2; exit 2; fi
    MEASURE_ENV=(-e RESERVATION_OFFSET=0 -e USER_OFFSET=0)
    WARM_ENV=(-e RESERVATION_OFFSET=$((SLOTS * R_PER)) -e USER_OFFSET=10000)
    ;;
  mixed)
    [ "$DIST" = hot ] || { echo "mixed의 분포는 hot입니다" >&2; exit 2; }
    case "$PROFILE" in
      perf) HOT_CAPACITY=1000000 ;;
      limit) HOT_CAPACITY=100 ;;
      *) echo "프로필은 perf 또는 limit입니다: $PROFILE" >&2; exit 2 ;;
    esac
    OTHER_SLOTS=100; SLOTS=$((OTHER_SLOTS + 1)) # id 1은 몰리는 회차
    R_PER=0; W_PER=0; CAPACITY=1000000
    DURATION=${DURATION:-30}; RATE=${RATE:-30}
    if [ $((DURATION * RATE)) -gt 1000 ]; then echo "mixed의 DURATION x RATE는 1000 이하여야 합니다" >&2; exit 2; fi
    ITERATIONS=$DURATION # 결과 행에는 요청 수 대신 측정 시간(초)을 남긴다
    WARM_SCENARIO=reserve
    WARM_CAPACITY=1000000; WARM_R=0; WARM_W=0; WARM_ITERATIONS=3000; WARM_VUS=10
    MEASURE_ENV=(-e DURATION=$DURATION -e RATE=$RATE -e OTHER_SLOTS=$OTHER_SLOTS)
    WARM_ENV=(-e SLOT_OFFSET=$SLOTS -e SLOTS=10 -e USER_OFFSET=10000)
    ;;
  *) echo "시나리오는 reserve, cancel, mixed 중 하나입니다: $SCENARIO" >&2; exit 2 ;;
esac

mkdir -p "$OUT"
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

psql_load() { docker exec -i "$DB_CONTAINER" psql -U slot -d "$DB_NAME" -v ON_ERROR_STOP=1 -q "$@"; }
container_cpu_usec() { docker exec "$1" awk '/^usage_usec/ {print $2}' /sys/fs/cgroup/cpu.stat; }
# DB의 누적 롤백 수와 교착 수. 롤백에는 409 거절도 포함되므로, 모든 요청이 성공하는 조건에서는 충돌로 인한 재시도 수에 해당한다.
db_stats() {
  psql_load -At -F' ' -c "SELECT xact_rollback, deadlocks FROM pg_stat_database WHERE datname = current_database()" </dev/null
}
app_cpu_sec() { ps -o cputime= -p "$APP_PID" | awk -F: '{ s = 0; for (i = 1; i <= NF; i++) s = s * 60 + $i; print s }'; }

if lsof -nP -iTCP:$PORT -sTCP:LISTEN >/dev/null 2>&1; then
  echo "포트 $PORT를 이미 사용 중입니다. 다른 앱을 측정하지 않도록 중단합니다." >&2
  exit 1
fi

docker compose up -d >/dev/null 2>&1
until docker exec "$DB_CONTAINER" pg_isready -U slot -d waitlist >/dev/null 2>&1; do sleep 1; done
until docker exec "$REDIS_CONTAINER" redis-cli ping >/dev/null 2>&1; do sleep 1; done
if [ "$(docker exec "$DB_CONTAINER" psql -U slot -d waitlist -Atc "SELECT 1 FROM pg_database WHERE datname = '$DB_NAME'")" != 1 ]; then
  docker exec "$DB_CONTAINER" createdb -U slot "$DB_NAME"
fi

# 이전 실행의 데이터에 만료된 기회가 남아 있으면 앱의 주기 작업이 시드(TRUNCATE)와 겹쳐 교착이 날 수 있어,
# 앱을 띄우기 전에 비운다. DB를 처음 만든 경우에는 테이블이 아직 없다.
if [ "$(psql_load -Atc "SELECT to_regclass('waitlist_entry') IS NOT NULL" </dev/null)" = t ]; then
  psql_load -c 'TRUNCATE notification, reservation, waitlist_entry, slot, users CASCADE' </dev/null
fi

if [ "${BUILD:-1}" = 1 ]; then
  ./gradlew bootJar -q
fi
JAR=${JAR:-$(ls build/libs/*.jar | grep -v -- '-plain' | head -1)}

DB_URL=jdbc:postgresql://localhost:5433/$DB_NAME \
  SERVER_PORT=$PORT \
  SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=${POOL:-10} \
  "$JAVA_HOME/bin/java" -Xms1g -Xmx1g -jar "$JAR" >"$OUT/app.log" 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true; wait $APP_PID 2>/dev/null || true' EXIT

for _ in $(seq 1 90); do
  kill -0 $APP_PID 2>/dev/null || { echo "앱이 시작 중에 종료됐습니다. $OUT/app.log를 확인하세요" >&2; exit 1; }
  curl -sf "$BASE_URL/actuator/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -sf "$BASE_URL/actuator/health" >/dev/null || { echo "앱이 90초 안에 준비되지 않았습니다" >&2; exit 1; }

psql_load -v m_slots=$SLOTS -v m_capacity=$CAPACITY -v r_per=$R_PER -v w_per=$W_PER \
  -v warm_capacity=$WARM_CAPACITY -v warm_r=$WARM_R -v warm_w=$WARM_W <loadtest/seed.sql
if [ -n "${HOT_CAPACITY:-}" ]; then
  psql_load -c "UPDATE slot SET capacity = $HOT_CAPACITY WHERE id = 1" </dev/null
fi

k6 run --quiet -e VUS=$WARM_VUS -e ITERATIONS=$WARM_ITERATIONS "${WARM_ENV[@]}" \
  "loadtest/${WARM_SCENARIO:-$SCENARIO}.js" >"$OUT/warmup.log" 2>&1
sleep 11 # 유휴 커넥션의 DB 통계는 최대 10초 뒤에 반영된다

ERRORS_BEFORE=$(grep -c 'Connection is not available' "$OUT/app.log" || true)
rm -f "$OUT/summary.txt"
read -r ROLLBACK_START DEADLOCK_START < <(db_stats)
APP_CPU_START=$(app_cpu_sec)
DB_CPU_START=$(container_cpu_usec "$DB_CONTAINER")
REDIS_CPU_START=$(container_cpu_usec "$REDIS_CONTAINER")

TIMEFORMAT='%R %U %S'
{ time k6 run --quiet -e VUS="$VUS" -e ITERATIONS="$ITERATIONS" -e SUMMARY="$OUT/summary.txt" "${MEASURE_ENV[@]}" \
    "loadtest/$SCENARIO.js" >"$OUT/k6.log" 2>&1; } 2>"$OUT/k6.time"

APP_CPU_END=$(app_cpu_sec)
DB_CPU_END=$(container_cpu_usec "$DB_CONTAINER")
REDIS_CPU_END=$(container_cpu_usec "$REDIS_CONTAINER")
sleep 3

read -r WALL K6_USER K6_SYS <"$OUT/k6.time"
CPU=$(awk -v w="$WALL" -v a0="$APP_CPU_START" -v a1="$APP_CPU_END" -v d0="$DB_CPU_START" -v d1="$DB_CPU_END" \
  -v ku="$K6_USER" -v ks="$K6_SYS" -v r0="$REDIS_CPU_START" -v r1="$REDIS_CPU_END" \
  'BEGIN { printf "%.2f / %.2f / %.2f / %.2f", (a1 - a0) / w, (d1 - d0) / 1000000 / w, (ku + ks) / w, (r1 - r0) / 1000000 / w }')

CHECK=$(psql_load -At -F'|' -v m_slots=$SLOTS <loadtest/check.sql)
SUMMARY=$(cat "$OUT/summary.txt")
POOL_TIMEOUTS=$(( $(grep -c 'Connection is not available' "$OUT/app.log" || true) - ERRORS_BEFORE ))

# 앱을 종료하면 커넥션이 닫히면서 DB 통계가 모두 반영된다.
kill "$APP_PID" 2>/dev/null || true
wait "$APP_PID" 2>/dev/null || true
sleep 1
read -r ROLLBACK_END DEADLOCK_END < <(db_stats)
DB_STATS="$((ROLLBACK_END - ROLLBACK_START)) | $((DEADLOCK_END - DEADLOCK_START))"

# mixed는 결과 열이 달라 다른 파일에 쌓는다
CHECK_COLUMNS='정원 초과 | 미발급 빈자리 | 알림 누락 | 중복 | 수 불일치 | 풀 타임아웃 로그 | CPU 코어 app / db / k6 / redis | DB 롤백 | DB 교착'
if [ "$SCENARIO" = mixed ]; then
  RESULTS=$OUT/results-mixed.md
  HEADER="| 시각 | 시나리오 | 분포 | 프로필 | 풀 | 몰림 VU | 시간(s) | 타 회차 완료 | 타 p50(ms) | 타 p95(ms) | 타 p99(ms) | 타 max(ms) | 타 성공 | 타 409 | 타 오류 | 타 미전송 | 몰림 완료 | 몰림 처리량(req/s) | 몰림 p50(ms) | 몰림 p95(ms) | 몰림 p99(ms) | 몰림 성공 | 몰림 409 | 몰림 오류 | $CHECK_COLUMNS |"
else
  RESULTS=$OUT/results.md
  HEADER="| 시각 | 시나리오 | 분포 | 프로필 | 풀 | VU | 요청 | 완료 | 처리량(req/s) | p50(ms) | p95(ms) | p99(ms) | max(ms) | 성공 | 409 | 오류 | $CHECK_COLUMNS |"
fi
if [ ! -f "$RESULTS" ]; then
  echo "$HEADER" >"$RESULTS"
  echo "$HEADER" | sed -E 's/[^|]+/---/g' >>"$RESULTS"
fi
ROW="| $(date '+%m-%d %H:%M') | $SCENARIO | $DIST | $PROFILE | ${POOL:-10} | $VUS | $ITERATIONS | ${SUMMARY//|/ | } | ${CHECK//|/ | } | $POOL_TIMEOUTS | $CPU | $DB_STATS |"
echo "$ROW" >>"$RESULTS"
echo "$ROW"
