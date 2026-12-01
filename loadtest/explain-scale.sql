-- 조회 API와 주기 작업이 실행하는 주요 SQL의 실행 계획. waitlist_scale DB에서 실행한다.
-- 앱은 값을 바인드 변수로 넘기므로, 값을 직접 쓴 아래 계획과 다를 수 있다.
--
-- 사용법: docker exec -i waitlist-postgres psql -U slot -d waitlist_scale < loadtest/explain-scale.sql

\set explain 'EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)'
\pset footer off

SELECT id AS entry_id, slot_id AS entry_slot, created_at AS entry_created
FROM waitlist_entry WHERE user_id = 4 AND status = 'WAITING' ORDER BY id LIMIT 1 \gset

\echo '## 회차 목록'
:explain SELECT * FROM slot WHERE start_at > clock_timestamp() ORDER BY start_at LIMIT 50;
\echo '## 회차 목록 (앱처럼 현재 시각을 값으로 넘긴 경우)'
SELECT clock_timestamp() AS now_value \gset
:explain SELECT * FROM slot WHERE start_at > :'now_value' ORDER BY start_at LIMIT 50;
\echo '## 점유 수 세기 (회차마다)'
:explain SELECT count(id) FROM reservation WHERE slot_id = 45002 AND status = 'CONFIRMED';
\echo '## 내 예약'
:explain SELECT * FROM reservation WHERE user_id = 4 ORDER BY created_at DESC, id DESC;
\echo '## 내 대기'
:explain SELECT * FROM waitlist_entry WHERE user_id = 4 ORDER BY created_at DESC, id DESC;
\echo '## 대기 순번 (대기 중인 항목마다)'
:explain SELECT count(id) FROM waitlist_entry WHERE slot_id = :entry_slot AND status = 'WAITING' AND (created_at < :'entry_created' OR (created_at = :'entry_created' AND id < :entry_id));
\echo '## 내 알림'
:explain SELECT * FROM notification WHERE user_id = 4 AND channel = 'IN_APP' ORDER BY created_at DESC, id DESC;
\echo '## 운영자 회차 목록'
:explain SELECT * FROM slot WHERE owner_id = 100001 ORDER BY start_at DESC;
\echo '## 운영자 예약자 목록'
:explain SELECT * FROM reservation r JOIN users u ON u.id = r.user_id WHERE r.slot_id = 45000 ORDER BY r.created_at, r.id;
\echo '## 운영자 승계 이력'
:explain SELECT * FROM waitlist_entry w JOIN users u ON u.id = w.user_id WHERE w.slot_id = 45000 AND w.offered_at IS NOT NULL ORDER BY w.offered_at, w.id;
\echo '## 주기 작업: 만료된 기회가 있는 회차 (10초마다)'
:explain SELECT DISTINCT slot_id FROM waitlist_entry WHERE status = 'OFFERED' AND expires_at <= clock_timestamp();
\echo '## 주기 작업: 신청이 마감된 대기 회차 (10초마다)'
:explain SELECT DISTINCT w.slot_id FROM waitlist_entry w JOIN slot s ON s.id = w.slot_id WHERE w.status = 'WAITING' AND s.start_at - s.offer_stop_before_min * interval '1 minute' <= clock_timestamp();
\echo '## 주기 작업: 발송할 문자 (5초마다)'
:explain SELECT * FROM notification WHERE channel = 'SMS' AND status = 'PENDING' ORDER BY id LIMIT 100;
