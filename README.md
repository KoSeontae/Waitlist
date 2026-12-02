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
