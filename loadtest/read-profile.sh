#!/usr/bin/env bash
# 조회 API의 현재 상태를 한 요청씩 확인한다: 요청 1건의 SQL 수, 응답 항목 수와 크기, 순차 요청의 응답 시간.
# 동시 요청의 처리량은 재지 않는다.
#
# 사용법: loadtest/read-profile.sh          (먼저 loadtest/scale-seed.sh로 데이터를 만든다)
# 환경 변수: REPEAT(응답 시간을 잴 요청 수, 기본 30), JAR(실행할 jar), BUILD=0(jar 빌드 생략)
# 결과: build/loadtest/read-profile.md, 실행한 SQL은 build/loadtest/read-sql/
set -euo pipefail

cd "$(dirname "$0")/.."

DB_NAME=waitlist_scale
PORT=18080
OUT=build/loadtest
REPEAT=${REPEAT:-30}
BASE_URL=http://localhost:$PORT
export JWT_SECRET=${JWT_SECRET:-loadtest-only-secret-not-for-production-0123456789}
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

# 이름 | 사용자 id | 역할 | 경로
APIS=(
  "회차 목록|4|USER|/slots?limit=50"
  "회차 상세|4|USER|/slots/45002"
  "내 예약 (200건 사용자)|4|USER|/me/reservations"
  "내 예약 (일반 사용자)|50000|USER|/me/reservations"
  "내 대기 (200건 사용자)|4|USER|/me/waitlist"
  "내 알림 (200건대 사용자)|4|USER|/me/notifications"
  "운영자 회차 목록 (1,000개)|100001|OPERATOR|/operator/slots"
  "운영자 예약자 목록|100001|OPERATOR|/operator/slots/45000/reservations"
  "운영자 대기자 목록|100001|OPERATOR|/operator/slots/45050/waitlist"
  "운영자 승계 이력|100001|OPERATOR|/operator/slots/45000/offers"
)

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

# 로그인(BCrypt)을 거치지 않도록 서버와 같은 비밀키로 토큰을 만든다.
token() {
  local now header payload
  now=$(date +%s)
  header=$(printf '{"alg":"HS256"}' | b64url)
  payload=$(printf '{"sub":"%s","role":"%s","iat":%s,"exp":%s}' "$1" "$2" "$now" $((now + 3600)) | b64url)
  printf '%s.%s.%s' "$header" "$payload" \
    "$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -hmac "$JWT_SECRET" -binary | b64url)"
}

# 사용법: start_app <로그 파일> [앱 인자...]
start_app() {
  APP_LOG=$1
  shift
  DB_URL=jdbc:postgresql://localhost:5433/$DB_NAME SERVER_PORT=$PORT APP_SCHEDULER_ENABLED=false \
    "$JAVA_HOME/bin/java" -Xms1g -Xmx1g -jar "$JAR" "$@" >"$APP_LOG" 2>&1 &
  APP_PID=$!
  for _ in $(seq 1 90); do
    kill -0 $APP_PID 2>/dev/null || { echo "앱이 시작 중에 종료됐습니다. $APP_LOG를 확인하세요" >&2; exit 1; }
    curl -sf "$BASE_URL/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "앱이 90초 안에 준비되지 않았습니다" >&2
  exit 1
}

stop_app() {
  kill "$APP_PID" 2>/dev/null || true
  wait "$APP_PID" 2>/dev/null || true
}

if lsof -nP -iTCP:$PORT -sTCP:LISTEN >/dev/null 2>&1; then
  echo "포트 $PORT를 이미 사용 중입니다." >&2
  exit 1
fi

mkdir -p "$OUT/read-sql"
if [ "${BUILD:-1}" = 1 ]; then ./gradlew bootJar -q; fi
JAR=${JAR:-$(ls build/libs/*.jar | grep -v -- '-plain' | head -1)}
trap 'stop_app' EXIT

# 1) SQL 로그를 켜고 API마다 1건씩 요청해 SQL 수를 센다. 로그 비용이 섞이지 않게 시간은 따로 잰다
# 로거 이름의 대소문자를 지켜야 해서 환경 변수 대신 앱 인자로 넘긴다
start_app "$OUT/read-sql.log" --logging.level.org.hibernate.SQL=DEBUG --logging.level.org.springframework.jdbc.core=DEBUG
queries=()
for i in "${!APIS[@]}"; do
  IFS='|' read -r name user role path <<<"${APIS[$i]}"
  before=$(wc -l <"$APP_LOG")
  curl -sf -o /dev/null -H "Authorization: Bearer $(token "$user" "$role")" "$BASE_URL$path" ||
    { echo "요청 실패: $name $path" >&2; exit 1; }
  sleep 1
  tail -n +$((before + 1)) "$APP_LOG" |
    grep -E 'org\.hibernate\.SQL|Executing SQL query' |
    sed -E 's/^.* : //' >"$OUT/read-sql/$i.sql" || true
  [ -s "$OUT/read-sql/$i.sql" ] || { echo "SQL 로그를 찾지 못했습니다: $name. $APP_LOG를 확인하세요" >&2; exit 1; }
  queries[$i]=$(wc -l <"$OUT/read-sql/$i.sql" | tr -d ' ')
done
stop_app

# 2) 로그를 끄고 응답 시간을 잰다. API마다 REPEAT건을 워밍업으로 보낸 뒤 REPEAT건을 잰다
start_app "$OUT/read-app.log"
{
  echo "| API | 경로 | SQL 수 | 항목 수 | 응답 크기(KB) | p50(ms) | p95(ms) | max(ms) |"
  echo "|---|---|---|---|---|---|---|---|"
} >"$OUT/read-profile.md"
for i in "${!APIS[@]}"; do
  IFS='|' read -r name user role path <<<"${APIS[$i]}"
  auth="Authorization: Bearer $(token "$user" "$role")"
  for _ in $(seq 1 "$REPEAT"); do curl -sf -o /dev/null -H "$auth" "$BASE_URL$path"; done
  times=$(for _ in $(seq 1 "$REPEAT"); do curl -sf -o /dev/null -w '%{time_total}\n' -H "$auth" "$BASE_URL$path"; done | sort -n)
  body=$(curl -sf -H "$auth" "$BASE_URL$path")
  items=$(printf '%s' "$body" | grep -o '"id":' | wc -l | tr -d ' ')
  size=$(printf '%s' "$body" | wc -c | awk '{ printf "%.1f", $1 / 1024 }')
  stats=$(awk '{ v[NR] = $1 * 1000 } END {
      p50 = v[int(NR * 0.5 + 0.999)]; p95 = v[int(NR * 0.95 + 0.999)]
      printf "%.1f | %.1f | %.1f", p50, p95, v[NR] }' <<<"$times")
  echo "| $name | \`$path\` | ${queries[$i]} | $items | $size | $stats |" >>"$OUT/read-profile.md"
done
cat "$OUT/read-profile.md"
