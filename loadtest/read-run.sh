#!/usr/bin/env bash
# 조회 부하 테스트 1회 실행: 앱 기동 → 워밍업 → 측정 → 앱 종료. 데이터는 바꾸지 않는다.
#
# 사용법: loadtest/read-run.sh <API> <동시 사용자 수>     (먼저 loadtest/scale-seed.sh로 데이터를 만든다)
#   API: slots | slot | myReservations | myWaitlist | myNotifications | operatorSlots
# 환경 변수: DURATION(측정 초, 30), WARMUP(워밍업 초, 15), BUILD=0(jar 빌드 생략), JAR(실행할 jar), POOL(커넥션 풀 크기)
# 결과: build/loadtest/results-read.md
set -euo pipefail

cd "$(dirname "$0")/.."

API=${1:?"API를 지정하세요"}
VUS=${2:?"동시 사용자 수를 지정하세요"}
DURATION=${DURATION:-30}
WARMUP=${WARMUP:-15}

DB_NAME=waitlist_scale
DB_CONTAINER=waitlist-postgres
PORT=18080
OUT=build/loadtest
export JWT_SECRET=${JWT_SECRET:-loadtest-only-secret-not-for-production-0123456789}
export BASE_URL=http://localhost:$PORT
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

container_cpu_usec() { docker exec "$DB_CONTAINER" awk '/^usage_usec/ {print $2}' /sys/fs/cgroup/cpu.stat; }
app_cpu_sec() { ps -o cputime= -p "$APP_PID" | awk -F: '{ s = 0; for (i = 1; i <= NF; i++) s = s * 60 + $i; print s }'; }

if lsof -nP -iTCP:$PORT -sTCP:LISTEN >/dev/null 2>&1; then
  echo "포트 $PORT를 이미 사용 중입니다. 다른 앱을 측정하지 않도록 중단합니다." >&2
  exit 1
fi

mkdir -p "$OUT"
docker compose up -d postgres >/dev/null 2>&1
until docker exec "$DB_CONTAINER" pg_isready -U slot -d waitlist >/dev/null 2>&1; do sleep 1; done
if [ "$(docker exec "$DB_CONTAINER" psql -U slot -d "$DB_NAME" -Atc 'SELECT count(*) FROM slot' 2>/dev/null)" != 50000 ]; then
  echo "$DB_NAME에 시드 데이터가 없습니다. loadtest/scale-seed.sh를 먼저 실행하세요" >&2
  exit 1
fi

if [ "${BUILD:-1}" = 1 ]; then
  ./gradlew bootJar -q
fi
JAR=${JAR:-$(ls build/libs/*.jar | grep -v -- '-plain' | head -1)}

DB_URL=jdbc:postgresql://localhost:5433/$DB_NAME \
  SERVER_PORT=$PORT \
  SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=${POOL:-10} \
  "$JAVA_HOME/bin/java" -Xms1g -Xmx1g -jar "$JAR" >"$OUT/read-app.log" 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true; wait $APP_PID 2>/dev/null || true' EXIT

for _ in $(seq 1 90); do
  kill -0 $APP_PID 2>/dev/null || { echo "앱이 시작 중에 종료됐습니다. $OUT/read-app.log를 확인하세요" >&2; exit 1; }
  curl -sf "$BASE_URL/actuator/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -sf "$BASE_URL/actuator/health" >/dev/null || { echo "앱이 90초 안에 준비되지 않았습니다" >&2; exit 1; }

k6 run --quiet -e API="$API" -e VUS="$VUS" -e DURATION="$WARMUP" loadtest/read.js >"$OUT/read-warmup.log" 2>&1
sleep 3

rm -f "$OUT/read-summary.txt"
APP_CPU_START=$(app_cpu_sec)
DB_CPU_START=$(container_cpu_usec)
TIMEFORMAT='%R %U %S'
{ time k6 run --quiet -e API="$API" -e VUS="$VUS" -e DURATION="$DURATION" -e SUMMARY="$OUT/read-summary.txt" \
    loadtest/read.js >"$OUT/read-k6.log" 2>&1; } 2>"$OUT/read-k6.time"
APP_CPU_END=$(app_cpu_sec)
DB_CPU_END=$(container_cpu_usec)

read -r WALL K6_USER K6_SYS <"$OUT/read-k6.time"
CPU=$(awk -v w="$WALL" -v a0="$APP_CPU_START" -v a1="$APP_CPU_END" -v d0="$DB_CPU_START" -v d1="$DB_CPU_END" \
  -v ku="$K6_USER" -v ks="$K6_SYS" \
  'BEGIN { printf "%.2f / %.2f / %.2f", (a1 - a0) / w, (d1 - d0) / 1000000 / w, (ku + ks) / w }')
SUMMARY=$(cat "$OUT/read-summary.txt")
POOL_TIMEOUTS=$(grep -c 'Connection is not available' "$OUT/read-app.log" || true)

RESULTS=$OUT/results-read.md
if [ ! -f "$RESULTS" ]; then
  HEADER="| 시각 | API | 풀 | VU | 시간(s) | 완료 | 처리량(req/s) | p50(ms) | p95(ms) | p99(ms) | max(ms) | 응답 크기(KB) | 오류 | 풀 타임아웃 로그 | CPU 코어 app / db / k6 |"
  echo "$HEADER" >"$RESULTS"
  echo "$HEADER" | sed -E 's/[^|]+/---/g' >>"$RESULTS"
fi
ROW="| $(date '+%m-%d %H:%M') | $API | ${POOL:-10} | $VUS | $DURATION | ${SUMMARY//|/ | } | $POOL_TIMEOUTS | $CPU |"
echo "$ROW" >>"$RESULTS"
echo "$ROW"
