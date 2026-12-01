-- 조회 API와 주기 작업이 실행하는 주요 SQL의 실행 계획. waitlist_scale DB에서 실행한다.
-- 앱은 값을 바인드 변수로 넘기므로, 값을 직접 쓴 아래 계획과 다를 수 있다.
--
-- 사용법: docker exec -i waitlist-postgres psql -U slot -d waitlist_scale < loadtest/explain-scale.sql

\set explain 'EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)'
\pset footer off

-- 첫 페이지의 커서는 모든 항목보다 앞선 위치다
\set newest '\'9999-12-31T00:00:00Z\', 9223372036854775807'

\echo '## 회차 목록 첫 페이지'
SELECT clock_timestamp() AS now_value \gset
:explain SELECT * FROM slot WHERE (start_at, id) > (:'now_value', 9223372036854775807) ORDER BY start_at, id LIMIT 21;
\echo '## 내 예약 첫 페이지'
:explain SELECT * FROM reservation r JOIN slot s ON s.id = r.slot_id WHERE r.user_id = 4 AND (r.created_at, r.id) < (:newest) ORDER BY r.created_at DESC, r.id DESC LIMIT 21;
\echo '## 내 대기 첫 페이지'
:explain SELECT * FROM waitlist_entry w JOIN slot s ON s.id = w.slot_id WHERE w.user_id = 4 AND (w.created_at, w.id) < (:newest) ORDER BY w.created_at DESC, w.id DESC LIMIT 21;
\echo '## 대기 순번 (한 페이지의 대기 중인 항목 전체)'
SELECT string_agg(id::text, ',') AS waiting_ids FROM waitlist_entry WHERE user_id = 4 AND status = 'WAITING' \gset
:explain SELECT w.id, count(a.id) + 1 FROM waitlist_entry w LEFT JOIN waitlist_entry a ON a.slot_id = w.slot_id AND a.status = 'WAITING' AND (a.created_at < w.created_at OR (a.created_at = w.created_at AND a.id < w.id)) WHERE w.id IN (:waiting_ids) GROUP BY w.id;
\echo '## 내 알림 첫 페이지'
:explain SELECT * FROM notification WHERE user_id = 4 AND channel = 'IN_APP' AND (created_at, id) < (:newest) ORDER BY created_at DESC, id DESC LIMIT 21;
\echo '## 운영자 회차 목록 첫 페이지'
:explain SELECT * FROM slot WHERE owner_id = 100001 AND (start_at, id) < (:newest) ORDER BY start_at DESC, id DESC LIMIT 21;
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
