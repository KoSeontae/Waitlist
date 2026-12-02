#!/usr/bin/env bash
# 배포한 앱 서버에서 실행하는 부하 측정 보조 스크립트. loadtest/remote-run.sh가 Session Manager로 호출한다.
#
# 사용법: app.sh <명령> [인자]
#   use-db <DB> [truncate]   측정용 DB로 앱을 다시 띄운다. 없으면 만들고, truncate면 이전 데이터를 비운다. 모니터링은 끈다
#   seed-reserve <회차 수> <정원> <회차당 예약> <회차당 대기> <워밍업 정원> <워밍업 예약> <워밍업 대기> [몰리는 회차 정원]
#   seed-scale               조회 측정용 대량 데이터(waitlist_scale)를 넣고 불변식을 점검한다
#   snap <DB>                CPU 누적(앱 / DB, μs), DB 롤백·교착 누적, 풀 타임아웃 로그 수를 한 줄로 출력한다
#   snap-end <DB>            snap과 같되 앱을 멈춘 뒤 DB 통계를 읽는다(앱이 닫혀야 통계가 모두 반영된다)
#   check <DB> <회차 수>     불변식 위반을 출력한다
#   monitoring <on|off>      Prometheus와 Grafana를 켜거나 끈다
set -euo pipefail

cd /opt/waitlist/src
COMPOSE=(docker compose -f deploy/docker-compose.prod.yml --env-file /opt/waitlist/.env)
PG=deploy-postgres-1
APP=deploy-app-1

psqlc() { docker exec -i "$PG" psql -U waitlist -v ON_ERROR_STOP=1 -q "$@"; }
cpu_usec() { docker exec "$1" awk '/^usage_usec/ {print $2}' /sys/fs/cgroup/cpu.stat; }
db_stats() {
  psqlc -d "$1" -At -F' ' -c "SELECT xact_rollback, deadlocks FROM pg_stat_database WHERE datname = current_database()" </dev/null
}
pool_errors() { docker logs "$APP" 2>&1 | grep -c 'Connection is not available' || true; }

case "${1:?명령이 필요합니다}" in
  use-db)
    db=${2:?DB 이름이 필요합니다}
    # 만료 처리가 시드(TRUNCATE)와 겹쳐 교착이 나지 않도록 앱을 먼저 멈추고 비운다
    "${COMPOSE[@]}" stop app >/dev/null 2>&1 || true
    if [ "$(psqlc -d postgres -Atc "SELECT 1 FROM pg_database WHERE datname = '$db'" </dev/null)" != 1 ]; then
      docker exec "$PG" createdb -U waitlist "$db"
    fi
    if [ "${3:-}" = truncate ] && [ "$(psqlc -d "$db" -Atc "SELECT to_regclass('waitlist_entry') IS NOT NULL" </dev/null)" = t ]; then
      psqlc -d "$db" -c 'TRUNCATE notification, reservation, waitlist_entry, slot, users CASCADE' </dev/null
    fi
    docker stop deploy-prometheus-1 deploy-grafana-1 >/dev/null 2>&1 || true
    APP_DB_NAME=$db "${COMPOSE[@]}" up -d --no-deps --force-recreate --wait --wait-timeout 180 app >/dev/null 2>&1
    echo "앱이 $db로 시작했습니다"
    ;;
  seed-reserve)
    shift
    psqlc -d waitlist_load -v m_slots="$1" -v m_capacity="$2" -v r_per="$3" -v w_per="$4" \
      -v warm_capacity="$5" -v warm_r="$6" -v warm_w="$7" <loadtest/seed.sql
    if [ -n "${8:-}" ]; then
      psqlc -d waitlist_load -c "UPDATE slot SET capacity = $8 WHERE id = 1" </dev/null
    fi
    echo "시드 완료"
    ;;
  seed-scale)
    psqlc -d waitlist_scale <loadtest/seed-scale.sql
    echo "불변식 위반 (정원 초과|미발급 빈자리|알림 누락|중복|수 불일치):"
    psqlc -d waitlist_scale -At -F'|' -v m_slots=50000 <loadtest/check.sql
    ;;
  snap)
    read -r rollback deadlock < <(db_stats "${2:?DB 이름이 필요합니다}")
    echo "$(cpu_usec "$APP") $(cpu_usec "$PG") $rollback $deadlock $(pool_errors)"
    ;;
  snap-end)
    db=${2:?DB 이름이 필요합니다}
    app_cpu=$(cpu_usec "$APP"); db_cpu=$(cpu_usec "$PG"); errors=$(pool_errors)
    docker stop "$APP" >/dev/null
    sleep 2
    read -r rollback deadlock < <(db_stats "$db")
    echo "$app_cpu $db_cpu $rollback $deadlock $errors"
    ;;
  check)
    psqlc -d "${2:?DB 이름이 필요합니다}" -At -F'|' -v m_slots="${3:?회차 수가 필요합니다}" <loadtest/check.sql
    ;;
  monitoring)
    case "${2:?on 또는 off}" in
      on) docker start deploy-prometheus-1 deploy-grafana-1 >/dev/null ;;
      off) docker stop deploy-prometheus-1 deploy-grafana-1 >/dev/null ;;
    esac
    echo "모니터링 ${2}"
    ;;
  *) echo "알 수 없는 명령입니다: $1" >&2; exit 2 ;;
esac
