# 부하 테스트

같은 조건에서 동시성 제어와 성능 개선의 전후를 비교하기 위한 k6 스크립트다. 앱, DB, k6가 한 머신에서 CPU를 나눠 쓰므로 절대 수치가 아니라 상대 비교에 사용한다.

## 준비

- JDK 21, Docker, k6 (`brew install k6`)
- 측정할 때는 IDE, 브라우저, 다른 컨테이너를 종료하고 전원을 연결한다

## 실행

```bash
loadtest/run.sh reserve spread 10
```

```bash
loadtest/explore.sh reserve hot
```

기준선 측정(13개 조건을 3번 반복, 약 70분)은 다음 스크립트로 실행한다. 반복 횟수는 `REPEAT`로 바꾼다.

```bash
loadtest/baseline.sh
```

변경 전후는 커밋을 번갈아 실행해 비교한다. 따로 잰 값은 시간대에 따라 달라지므로 비교에는 이 방법을 쓴다. 커밋 2개면 약 1시간 40분 걸리고, 결과는 `build/loadtest/compare.md`에 쌓인다.

```bash
loadtest/compare.sh <전 커밋> <후 커밋>
```

한 회차에 몰릴 때 다른 회차에 미치는 영향은 다음처럼 비교한다. 커밋은 3개 이상도 지정할 수 있고, 결과는 `build/loadtest/compare-mixed.md`에 쌓인다.

```bash
SUITE=mixed loadtest/compare.sh <커밋> <커밋> [<커밋>...]
```

## 배포한 서버에서 측정

같은 VPC의 k6 서버가 앱 서버에 부하를 보낸다. 로컬 측정과 같은 시나리오와 조건(`run.sh`, `read-run.sh`와 같은 매개변수)을 쓰고, 결과는 `build/loadtest/remote-results*.md`에 쌓인다. 서버를 만드는 방법은 [infra/README.md](../infra/README.md)의 "부하 측정용 k6 서버"를 본다.

```bash
terraform -chdir=infra apply -var git_ref=<커밋> -var loadtest_enabled=true
```

```bash
loadtest/remote-run.sh reserve hot perf 100
```

```bash
loadtest/remote-run.sh seed-scale
loadtest/remote-run.sh read slots 10
```

- 측정 스크립트는 서버가 받은 커밋의 `loadtest/`를 쓴다. 고친 뒤에는 `loadtest/remote-run.sh sync <브랜치>`로 두 서버에 반영한다(앱 이미지는 바뀌지 않는다).
- 측정 중에는 Prometheus와 Grafana를 끈다(`monitoring off`는 `use-db`가 자동으로 한다). 켜려면 `loadtest/remote-run.sh monitoring on`.
- 앱은 컨테이너에서 실행되고(힙 1GB, 풀 10) DB도 같은 서버의 컨테이너다. 로컬 측정과 같은 설정이다.
- CPU 열은 앱 / DB / k6 서버의 코어 수다. 앱과 DB는 컨테이너의 CPU 시간 차이를 k6가 걸린 시간으로 나눈 값이다.

측정 결과:

- [기준선 (2026-11-27)](results/2026-11-27-baseline.md)
- [아웃박스 적용 후 취소 (2026-11-27)](results/2026-11-27-outbox.md)
- [비관적 락 적용 전후 (2026-11-29)](results/2026-11-29-pessimistic-lock.md)
- [낙관적 락 적용 전후 (2026-11-29)](results/2026-11-29-optimistic-lock.md)
- [조건부 UPDATE 적용 전후 (2026-11-30)](results/2026-11-30-conditional-update.md)
- [Redis 분산락 비교와 몰린 회차의 영향 (2026-12-01)](results/2026-12-01-redis-lock.md)
- [회차별 동시 실행 제한 비교 (2026-12-01)](results/2026-12-01-slot-gate.md)
- [조회 기준선 (2026-12-01)](results/2026-12-01-read-baseline.md)
- [N+1 해결 전후 비교 (2026-12-01)](results/2026-12-01-n-plus-one.md)
- [커서 페이지네이션 전후 비교 (2026-12-01)](results/2026-12-01-cursor-pagination.md)
- [주기 작업 쿼리 개선 (2026-12-01)](results/2026-12-01-sweep-query.md)
- [회차 목록 캐시 (2026-12-01)](results/2026-12-01-slot-list-cache.md)
- [배포 환경 재측정 (2026-12-02)](results/2026-12-02-deployed.md)
- [예약 신청 탐색 (2026-11-27)](results/2026-11-27-reserve-exploration.md)

`run.sh`는 1회 실행마다 jar 빌드, 앱 기동(18080 포트, 힙 1GB), 시드, 워밍업, 측정, 불변식 확인, 앱 종료를 수행한다. 결과는 `build/loadtest/results.md`에 한 줄씩 쌓이고, 앱 로그는 `build/loadtest/app.log`에 남는다(실행마다 덮어씀).

| 인자 | 값 |
|---|---|
| 시나리오 | `reserve` 예약 신청 / `cancel` 대기자가 있는 회차의 예약 취소 / `mixed` 몰린 회차의 영향(아래) |
| 분포 | `hot` 회차 1개에 집중 / `spread` 회차 100개에 분산 |
| 동시 사용자 | k6 VU 수 |
| 프로필 | `perf` 모든 요청이 성공하는 정원(기본값) / `limit` 정원이 작아 초과 여부를 확인(reserve만) |

| 환경 변수 | 기본값 | 설명 |
|---|---|---|
| `ITERATIONS` | reserve perf 5000, limit 3000, cancel 1000 | 측정 요청 수 |
| `POOL` | 10 | DB 커넥션 풀 크기 |
| `BUILD` | 1 | `0`이면 jar 빌드 생략 |
| `JAR` | `build/libs`의 jar | 실행할 jar 지정 |

## 몰린 회차의 영향 (`mixed`)

회차 1개에 예약이 몰리는 동안, 다른 회차 100개에 보내는 예약이 얼마나 느려지는지 잰다.

```bash
loadtest/run.sh mixed hot 100
```

| 항목 | 내용 |
|---|---|
| 다른 회차 | 회차 2-101에 초당 `RATE`건(기본 30)을 `DURATION`초(기본 30) 동안 보낸다. 응답이 늦어져도 같은 속도로 보낸다 |
| 몰린 회차 | 동시 사용자 N명이 회차 1에 `DURATION`초 동안 계속 예약한다. `0`이면 몰림 없이 기준값을 잰다 |
| 프로필 | `perf` 몰린 회차의 요청이 모두 성공 / `limit` 정원 100석이 차서 대부분 거절 |

결과는 `build/loadtest/results-mixed.md`에 쌓인다. `타`로 시작하는 열이 다른 회차, `몰림`으로 시작하는 열이 몰린 회차다. `타 미전송`은 k6가 보낼 사용자를 더 만들지 못해 보내지 못한 요청 수다.

## 조회 성능

대량 데이터에서 조회 API를 잰다. 데이터는 `waitlist_scale` DB에 따로 만들며(회차 5만, 예약 112만, 대기 26만, 알림 126만), 만드는 데 약 6분이 걸리고, 만든 날부터 30일 동안 그대로 쓴다(그 뒤에는 회차의 시작 시각이 지나 주기 작업이 데이터를 바꾼다). 분포는 `seed-scale.sql` 위쪽에 적혀 있다.

```bash
loadtest/scale-seed.sh
```

요청 1건의 SQL 수, 응답 크기, 순차 요청의 응답 시간은 다음으로 확인한다. 실행한 SQL은 `build/loadtest/read-sql/`에 남는다.

```bash
loadtest/read-profile.sh
```

주요 SQL의 실행 계획은 다음으로 확인한다.

```bash
docker exec -i waitlist-postgres psql -U slot -d waitlist_scale < loadtest/explain-scale.sql
```

뒤쪽 페이지를 읽는 방법(OFFSET, OR 커서, 행 비교 커서)의 실행 계획은 다음으로 비교한다.

```bash
docker exec -i waitlist-postgres psql -U slot -d waitlist_scale < loadtest/explain-pagination.sql
```

동시 요청의 처리량과 지연은 API별로 잰다. 커밋 1개면 기준값, 2개면 전후 비교다. 결과는 `build/loadtest/compare-read.md`에 쌓인다.

```bash
SUITE=read loadtest/compare.sh <커밋> [<커밋>]
```

일부 API만 잴 때는 `APIS`에 아래 이름을 띄어 적는다. 예: `APIS="slots slot"`

| API | 동시 사용자 | 내용 |
|---|---|---|
| `slots` | 10 | 회차 목록 50건 |
| `slot` | 10 | 회차 상세 |
| `myReservations` | 10 | 예약이 200건인 사용자의 내 예약 |
| `myWaitlist` | 10 | 대기 이력이 200건인 사용자의 내 대기 |
| `myNotifications` | 10 | 같은 사용자의 내 알림 |
| `operatorSlots` | 2 | 회차가 1,000개인 운영자의 회차 목록 |

실행마다 앱 기동 → 워밍업(15초) → 측정(30초)을 수행한다. 오류는 200이 아닌 응답이다.

## 조건

아래는 쓰기 시나리오(`reserve`, `cancel`, `mixed`)의 조건이다.

- 데이터는 `waitlist_load` DB에만 만든다. 실행마다 비우고 다시 채운다
- 사용자 15,000명(측정 10,000 / 워밍업 5,000), 배경 회차 2,000개(예약 20,000건, 대기 10,000건)
- 측정은 고정된 요청 수를 보낸다. 사용자당 회차 1건 제약이 있고 데이터가 늘면 조회 비용이 달라지므로, 실행마다 같은 일을 하게 한다
- 인증 토큰은 k6가 직접 서명한다. 로그인(BCrypt) 비용이 측정에 섞이지 않게 한다
- `409`는 정상 거절로 세고, 오류에는 그 밖의 응답과 타임아웃만 포함한다

## 결과 열

| 열 | 의미 |
|---|---|
| 정원 초과 | (확정 + 기회) - 정원. 0이어야 한다 |
| 미발급 빈자리 | 대기자가 있는데 기회가 발급되지 않은 빈자리. 0이어야 한다 |
| 알림 누락 | 기회를 받았는데 알림이 없는 대기. 0이어야 한다 |
| 중복 | 같은 사용자가 같은 회차에 활성 상태를 둘 이상 가진 수. 0이어야 한다 |
| 수 불일치 | 회차에 저장된 점유·대기 수가 실제와 다른 회차 수. 개수를 저장하는 앱(조건부 UPDATE)은 0이어야 한다. 그 밖의 빌드에서는 의미가 없다 |
| 풀 타임아웃 로그 | 커넥션을 얻지 못했다는 로그 줄 수 |
| CPU 코어 | 측정 중 평균 사용 코어 수 (앱 / DB 컨테이너 / k6 / Redis 컨테이너) |
| DB 롤백 | 측정 중 롤백된 트랜잭션 수. 409 거절과 충돌 재시도를 포함 |
| DB 교착 | 측정 중 DB가 감지한 교착 수 |
