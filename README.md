# Waitlist

예약 취소로 발생한 빈자리를 대기자에게 자동으로 승계해 주는 예약 관리 서비스.

정원이 있는 수업·시설에서 취소가 발생하면, 대기 순서에 따라 다음 사용자에게 예약 기회를 제공하고 제한 시간 안에 수락하지 않으면 다음 대기자에게 넘긴다.

## 핵심 개념

| 용어 | 설명 |
|---|---|
| 회차 (Slot) | 정원이 있는 예약 단위. 특정 일시에 열리는 수업·공연·시설 이용 시간대 |
| 예약 (Reservation) | `CONFIRMED` / `CANCELED` |
| 대기 (WaitlistEntry) | `WAITING` → `OFFERED` → `ACCEPTED` / `EXPIRED` / `CANCELED` |
| 승계 | 빈자리가 순번대로 대기자에게 넘어가 예약으로 확정되는 과정 |
| 중단 (BLOCKED) | 회차의 승계, 신규 예약, 대기 신청을 모두 멈춘 상태 (운영자 수동 / 정원 초과 자동) |

## 기술 스택

Java 21, Spring Boot 4.1.1, Spring Security + JWT, Spring Data JPA, PostgreSQL 16, Flyway, Caffeine, Micrometer + Prometheus + Grafana, Testcontainers

개발·운영: Docker, GitHub Actions, Terraform(AWS), k6

## 측정과 개선

같은 조건에서 전후를 번갈아 3회씩 쟀다. 선택하지 않은 안(비관적 락, 낙관적 락, Redis 분산락)도 같은 조건으로 재서 결과 문서에 남겼다. 채택 기준을 먼저 정한 단계(동시 실행 제한, 캐시)는 기준과 충족 여부를 그대로 적었다. 동시 실행 제한은 처리량 기준을 일부 충족하지 못했고, 그 손실을 확인하고 선택했다.

| 문제 | 측정으로 확인한 것 | 해결 | 재측정 |
|---|---|---|---|
| 동시에 몰리면 정원 초과와 빈자리 미발급 | 기준선 12회 중 6회 정원 초과, 취소는 동시 사용자가 풀 크기(10) 이상이면 풀 교착 | 조건부 UPDATE로 좌석을 확보하고, 회차별 동시 실행을 제한(`SlotGate`) | 이후 모든 측정에서 불변식 위반과 교착 0건. 조건부 UPDATE로 예약 처리량 43-51%, 정원 초과 집중 3.8배 |
| 인기 회차 1개가 다른 회차를 느리게 함 | 동시 100명이 몰리면 다른 회차의 p95가 22ms에서 1,295ms(58배) | 회차별 동시 실행 제한(허용 2, 대기 10초 후 `503`) | 다른 회차의 p95 25ms(1.2배). 대부분 거절 조건 598ms에서 43ms |
| 목록 API의 N+1 | 요청 1건에 SQL 152-3,001개. 회차 1,000개 운영자 목록 p50 3.5초 | 회차에 점유·대기 수를 저장하고 한 번에 조회 | 처리량 12-18배, 운영자 목록 p50 46ms |
| 목록이 계속 커짐 | 내 예약·알림 등 전체 반환 | 커서 페이지네이션(행 비교 + 복합 인덱스) | 첫 페이지 처리량 1.8-5.5배, 4,001번째 페이지 SQL 2.9ms에서 0.2ms |
| 주기 작업이 회차 5만 행을 읽음 | 마감 회차 조회 37ms | 대기 항목에 중단 시각을 두고 부분 인덱스 | 0.11ms |
| 회차 목록이 요청마다 DB를 읽음 | 상한을 먼저 재서 5.9배(채택 기준 1.5배) | 회차 정보만 앱 메모리(Caffeine)에 5초 캐시, 좌석 수는 매번 조회 | 처리량 266.7에서 558.1 req/s(2.1배) |
| 배포 환경에서도 같은가 | - | Terraform으로 AWS에 서버를 만들고, 같은 VPC의 k6 서버로 측정 | 54회 모두 불변식 위반·오류 0건, 다른 회차의 p95는 몰림 없음의 1.4-2.3배 |

각 단계의 방법, 한계, 트레이드오프는 [loadtest/README.md](loadtest/README.md)의 측정 결과 문서에 있다. 로컬 측정은 앱, DB, k6가 한 노트북에서 CPU를 나눠 쓰므로 절대 수치가 아니라 상대 비교다.

## 실행

사전 준비: JDK 21, Docker

```bash
docker compose up -d
./gradlew bootRun
```

- API 문서(Swagger UI): http://localhost:8080/swagger-ui.html
- 헬스체크: http://localhost:8080/actuator/health

JDK 없이 앱까지 컨테이너로 실행할 수 있다. 개발용 기본 비밀키를 쓰므로 이 컴퓨터에서만 접속된다.

```bash
docker compose --profile app up -d --build
```

컨테이너로 실행하면 상태 확인과 지표는 앱의 관리 포트(8081)에서만 열리며, 이 포트는 컨테이너 밖에 공개하지 않는다.

환경 변수로 설정을 바꿀 수 있다.

| 변수 | 기본값 | 설명 |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5433/waitlist` | DB 주소 |
| `DB_USERNAME` / `DB_PASSWORD` | `slot` / `slot` | DB 계정 |
| `JWT_SECRET` | 로컬 개발용 값 | 배포 시 반드시 변경 |
| `BOOTSTRAP_OPERATOR_EMAIL` / `BOOTSTRAP_OPERATOR_PASSWORD` | 없음 | 앱이 시작할 때 만들 운영자 1명. 둘 다 정해야 한다. 회원가입으로는 운영자가 될 수 없다 |
| `SLOT_GATE_PERMITS` | `2` | 회차 하나에서 동시에 DB로 들어가는 처리 수. 커넥션 풀 크기(10)보다 작아야 한다 |
| `SLOT_LIST_CACHE_TTL_MS` | `5000` | 회차 목록의 회차 정보를 앱 메모리에 두는 시간(ms). 점유 수와 대기 수는 담지 않는다. `0`이면 매번 DB에서 읽는다 |

## 계정과 배포 설정

- 회원가입(`POST /auth/signup`)은 항상 일반 사용자를 만든다. 운영자는 `BOOTSTRAP_OPERATOR_*` 환경 변수로 정한 1명이 앱 시작 때 만들어진다. 이미 있는 계정은 바꾸지 않는다.
- 배포에서는 `SPRING_PROFILES_ACTIVE=prod`로 실행한다. 이 설정에서는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`이 없으면 앱이 시작하지 않고, 개발용 `JWT_SECRET`도 거부한다.

## 모니터링

앱, Prometheus, Grafana를 함께 실행한다. 모두 이 컴퓨터에서만 접속된다.

```bash
docker compose --profile app --profile monitoring up -d --build
```

- Grafana: http://localhost:3000 (첫 화면이 대시보드, 로그인 없이 볼 수 있다)
- Prometheus: http://localhost:9090

요청, JVM, 커넥션 풀 지표에 더해 다음 지표를 남긴다.

| 지표 | 내용 |
|---|---|
| `waitlist.slot.gate.waiting` | 회차별 동시 실행 제한 앞에서 기다리는 처리 수 |
| `waitlist.slot.gate.wait` | 차례를 기다린 시간 |
| `waitlist.slot.gate.rejected` | 차례를 얻지 못해 `503`으로 거절한 수 |
| `waitlist.sweep.slots` | 만료 처리가 다룬 회차 수(`processed` / `deferred` / `failed`) |
| `waitlist.sms.pending` | 발송을 기다리는 문자 수 |
| `cache.gets{cache="slotList"}` | 회차 목록 캐시의 적중과 실패 |

부하 측정을 할 때는 모니터링 컨테이너를 끈다.

## 배포

AWS(서울)에 서버 1대로 배포하는 Terraform 코드가 `infra/`에 있다. 사용 방법과 비용은 [infra/README.md](infra/README.md)를 본다.

## CI

`dev`, `main`으로의 PR과 푸시마다 GitHub Actions가 실행된다([ci.yml](.github/workflows/ci.yml)).

1. 단위·통합 테스트와 동시성 시나리오
2. 컨테이너 이미지를 만들고 DB와 함께 띄워, 상태 확인과 지표를 점검

## 테스트

Docker가 필요하다(Testcontainers가 PostgreSQL 컨테이너를 띄운다).

```bash
./gradlew test
```

동시성 시나리오 재현 테스트는 따로 실행한다. 결과는 `build/concurrency-report.md`에 기록된다. 동시성 제어를 적용한 코드는 모든 시나리오를 통과해야 한다.

```bash
./gradlew concurrencyTest
```

부하 테스트는 [loadtest/README.md](loadtest/README.md)를 따른다.

## 구조

```
com.example.waitlist
├─ global        오류 처리, 보안(JWT), DB 시각, 회차별 동시 실행 제한, OpenAPI 설정
├─ user          회원가입, 로그인
├─ slot          회차 생성·조회, 운영자 중단·설정 변경·조회
├─ reservation   예약, 예약 취소 (사용자 / 운영자)
├─ waitlist      대기, 승계, 수락·거절, 만료 스케줄러
└─ notification  알림 (앱 내 / 문자 모의 발송)
```

## 브랜치 전략

- 작업마다 `dev`에서 브랜치를 만들어 작업하고 `dev`로 PR을 보낸다
- `main`은 `dev`에서 서비스 동작을 확인한 뒤 마지막에 병합한다
