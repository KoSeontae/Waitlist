#!/usr/bin/env bash
# 조회 성능 측정용 DB(waitlist_scale)를 만들고 대량 데이터를 넣는다. 약 6분 걸린다.
#
# 사용법: loadtest/scale-seed.sh
# 환경 변수: JAR(스키마를 만들 앱 jar), BUILD=0(jar 빌드 생략)
set -euo pipefail

cd "$(dirname "$0")/.."

DB_NAME=waitlist_scale
DB_CONTAINER=waitlist-postgres
PORT=18080
OUT=build/loadtest
export JAVA_HOME=${JAVA21_HOME:-$(/usr/libexec/java_home -v 21)}

if lsof -nP -iTCP:$PORT -sTCP:LISTEN >/dev/null 2>&1; then
  echo "포트 $PORT를 이미 사용 중입니다." >&2
  exit 1
fi

mkdir -p "$OUT"
docker compose up -d postgres >/dev/null 2>&1
until docker exec "$DB_CONTAINER" pg_isready -U slot -d waitlist >/dev/null 2>&1; do sleep 1; done
if [ "$(docker exec "$DB_CONTAINER" psql -U slot -d waitlist -Atc "SELECT 1 FROM pg_database WHERE datname = '$DB_NAME'")" != 1 ]; then
  docker exec "$DB_CONTAINER" createdb -U slot "$DB_NAME"
fi

# 스키마는 앱의 Flyway로 만든다
if [ "${BUILD:-1}" = 1 ]; then ./gradlew bootJar -q; fi
JAR=${JAR:-$(ls build/libs/*.jar | grep -v -- '-plain' | head -1)}
DB_URL=jdbc:postgresql://localhost:5433/$DB_NAME SERVER_PORT=$PORT APP_SCHEDULER_ENABLED=false \
  "$JAVA_HOME/bin/java" -Xmx512m -jar "$JAR" >"$OUT/scale-app.log" 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true' EXIT
for _ in $(seq 1 90); do
  kill -0 $APP_PID 2>/dev/null || { echo "앱이 시작 중에 종료됐습니다. $OUT/scale-app.log를 확인하세요" >&2; exit 1; }
  curl -sf "http://localhost:$PORT/actuator/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -sf "http://localhost:$PORT/actuator/health" >/dev/null || { echo "앱이 90초 안에 준비되지 않았습니다" >&2; exit 1; }
kill $APP_PID
wait $APP_PID 2>/dev/null || true

docker exec -i "$DB_CONTAINER" psql -U slot -d "$DB_NAME" -v ON_ERROR_STOP=1 -q <loadtest/seed-scale.sql

echo "불변식 위반 (정원 초과|미발급 빈자리|알림 누락|중복|수 불일치):"
docker exec -i "$DB_CONTAINER" psql -U slot -d "$DB_NAME" -v ON_ERROR_STOP=1 -At -F'|' -v m_slots=50000 <loadtest/check.sql
