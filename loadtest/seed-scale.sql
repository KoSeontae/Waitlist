-- 조회 성능 측정용 대량 시드. 모든 테이블을 비우므로 waitlist_scale DB에서만 실행한다.
-- 난수 없이 식으로 만들어 실행할 때마다 같은 분포가 된다(시각은 실행 시점 기준).
--
-- 회차 50,000개: 앞의 90%는 지난 1년에 시작한 회차, 나머지 10%는 30-90일 뒤에 시작하는 회차. 정원 20
-- 만든 날부터 30일 동안은 회차의 시작 시각이 지나지 않아 주기 작업이 데이터를 바꾸지 않는다
-- 사용자 id: 1..500 이용이 많은 사용자, 501..100000 일반 사용자, 100001..100100 운영자
--   100001은 회차를 많이 가진 운영자(50개마다 1개)다
-- 예약: 회차마다 확정 10-20건과 취소 3건. 그중 2건의 자리는 이용이 많은 사용자에게 돌아간다
-- 대기: 지난 회차는 끝난 이력 5건, 앞으로의 마감 회차는 기회 1건과 대기 10건, 모든 앞으로의 회차에 취소 이력 1건
-- 알림: 예약마다 1건, 기회마다 1건

DO $$
BEGIN
    IF current_database() <> 'waitlist_scale' THEN
        RAISE EXCEPTION 'seed-scale.sql은 waitlist_scale DB에서만 실행할 수 있습니다 (현재: %)', current_database();
    END IF;
END $$;

\set slots 50000
\set past 45000

BEGIN;

TRUNCATE notification, reservation, waitlist_entry, slot, users RESTART IDENTITY CASCADE;

-- 대기 항목에 승계 중단 시각이 있는 스키마(V7 이후)면, 임시 기본값으로 넣은 뒤 회차의 값으로 채운다
SELECT EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'waitlist_entry' AND column_name = 'offer_stop_at') AS has_offer_stop \gset
\if :has_offer_stop
ALTER TABLE waitlist_entry ALTER COLUMN offer_stop_at SET DEFAULT 'epoch';
\endif

INSERT INTO users (email, password_hash, name, role, created_at)
SELECT 'scale' || n || '@example.test', 'not-used', '사용자' || n, 'USER', now() - interval '500 days'
FROM generate_series(1, 100000) AS n
ORDER BY n;

INSERT INTO users (email, password_hash, name, role, created_at)
SELECT 'operator' || n || '@example.test', 'not-used', '운영자' || n, 'OPERATOR', now() - interval '500 days'
FROM generate_series(1, 100) AS n
ORDER BY n;

-- id 순서와 시작 시각 순서가 같다
INSERT INTO slot (owner_id, title, start_at, capacity, waitlist_limit, created_at)
SELECT CASE WHEN n % 50 = 0 THEN 100001 ELSE 100002 + n % 99 END,
       '회차 ' || n, start_at, 20, 20, start_at - interval '110 days'
FROM (SELECT n,
             CASE WHEN n <= :past
                  THEN now() - interval '365 days' + n * (interval '364 days' / :past)
                  ELSE now() + interval '30 days' + (n - :past) * (interval '60 days' / (:slots - :past))
             END AS start_at
      FROM generate_series(1, :slots) AS n) AS s
ORDER BY n;

-- 확정 예약: 지난 회차 20건, 앞으로의 짝수 회차 19건(남은 1석은 기회), 홀수 회차 10건
INSERT INTO reservation (slot_id, user_id, status, created_at)
SELECT s.id,
       CASE WHEN k <= 2 THEN (s.id * 2 + k) % 500 + 1 ELSE 501 + (s.id * 23 + k) % 99500 END,
       'CONFIRMED', s.start_at - interval '100 days' + k * interval '1 hour'
FROM slot s
CROSS JOIN LATERAL generate_series(1, CASE WHEN s.id <= :past THEN 20 WHEN s.id % 2 = 0 THEN 19 ELSE 10 END) AS k
ORDER BY s.id, k;

-- 취소 예약 3건. 3번째는 운영자 취소
INSERT INTO reservation (slot_id, user_id, status, canceled_by, created_at, canceled_at)
SELECT s.id, 501 + (s.id * 23 + k) % 99500, 'CANCELED', CASE WHEN k = 23 THEN 'OPERATOR' ELSE 'USER' END,
       s.start_at - interval '100 days' + k * interval '1 hour',
       s.start_at - interval '99 days' + k * interval '1 hour'
FROM slot s
CROSS JOIN generate_series(21, 23) AS k
ORDER BY s.id, k;

-- 지난 회차의 대기 이력 5건. 1번은 이용이 많은 사용자
INSERT INTO waitlist_entry (slot_id, user_id, status, offered_at, expires_at, resolved_at, created_at)
SELECT s.id,
       CASE WHEN k = 101 THEN (s.id * 2 + 3) % 500 + 1 ELSE 501 + (s.id * 23 + k) % 99500 END,
       CASE WHEN k = 101 THEN 'ACCEPTED' WHEN k <= 103 THEN 'EXPIRED' ELSE 'CANCELED' END,
       CASE WHEN k <= 103 THEN s.start_at - interval '90 days' END,
       CASE WHEN k <= 103 THEN s.start_at - interval '90 days' + interval '30 minutes' END,
       s.start_at - interval '90 days' + interval '30 minutes',
       s.start_at - interval '95 days' + k * interval '1 minute'
FROM slot s
CROSS JOIN generate_series(101, 105) AS k
WHERE s.id <= :past
ORDER BY s.id, k;

-- 앞으로의 회차: 취소 이력 1건
INSERT INTO waitlist_entry (slot_id, user_id, status, resolved_at, created_at)
SELECT s.id, 501 + (s.id * 23 + 130) % 99500, 'CANCELED',
       s.start_at - interval '94 days', s.start_at - interval '95 days'
FROM slot s
WHERE s.id > :past
ORDER BY s.id;

-- 앞으로의 짝수(마감) 회차: 기회 1건. 만료 작업이 측정 중에 상태를 바꾸지 않도록 만료 시각을 멀리 둔다
INSERT INTO waitlist_entry (slot_id, user_id, status, offered_at, expires_at, created_at)
SELECT s.id, 501 + (s.id * 23 + 100) % 99500, 'OFFERED', now() - interval '1 minute', s.start_at,
       s.start_at - interval '95 days'
FROM slot s
WHERE s.id > :past AND s.id % 2 = 0
ORDER BY s.id;

-- 앞으로의 짝수 회차: 대기 10건. 1번은 이용이 많은 사용자
INSERT INTO waitlist_entry (slot_id, user_id, status, created_at)
SELECT s.id,
       CASE WHEN k = 101 THEN (s.id * 2 + 3) % 500 + 1 ELSE 501 + (s.id * 23 + k) % 99500 END,
       'WAITING', s.start_at - interval '95 days' + k * interval '1 minute'
FROM slot s
CROSS JOIN generate_series(101, 110) AS k
WHERE s.id > :past AND s.id % 2 = 0
ORDER BY s.id, k;

INSERT INTO notification (user_id, type, slot_id, channel, status, read_at, created_at)
SELECT r.user_id,
       CASE WHEN r.canceled_by = 'OPERATOR' THEN 'RESERVATION_CANCELED_BY_OPERATOR' ELSE 'RESERVATION_CONFIRMED' END,
       r.slot_id,
       CASE WHEN r.canceled_by = 'OPERATOR' THEN 'SMS' ELSE 'IN_APP' END,
       'SENT', CASE WHEN r.id % 2 = 0 THEN r.created_at + interval '1 hour' END, r.created_at
FROM reservation r
ORDER BY r.id;

INSERT INTO notification (user_id, type, slot_id, waitlist_entry_id, channel, status, created_at)
SELECT w.user_id, 'OFFER_GRANTED', w.slot_id, w.id, 'IN_APP', 'SENT', w.offered_at
FROM waitlist_entry w
WHERE w.offered_at IS NOT NULL
ORDER BY w.id;

UPDATE slot s
SET occupied_count = coalesce(r.confirmed, 0) + coalesce(w.offered, 0),
    waiting_count  = coalesce(w.waiting, 0)
FROM slot t
LEFT JOIN (SELECT slot_id, count(*) AS confirmed FROM reservation WHERE status = 'CONFIRMED' GROUP BY slot_id) r
       ON r.slot_id = t.id
LEFT JOIN (SELECT slot_id,
                  count(*) FILTER (WHERE status = 'OFFERED') AS offered,
                  count(*) FILTER (WHERE status = 'WAITING') AS waiting
           FROM waitlist_entry GROUP BY slot_id) w
       ON w.slot_id = t.id
WHERE s.id = t.id;

\if :has_offer_stop
UPDATE waitlist_entry w
SET offer_stop_at = s.start_at - s.offer_stop_before_min * interval '1 minute'
FROM slot s
WHERE s.id = w.slot_id;
ALTER TABLE waitlist_entry ALTER COLUMN offer_stop_at DROP DEFAULT;
\endif

COMMIT;

-- 운영 중인 DB처럼 죽은 행을 정리하고 통계를 만든다
VACUUM (FULL, ANALYZE) slot;
VACUUM (ANALYZE) users, reservation, waitlist_entry, notification;
