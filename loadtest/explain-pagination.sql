-- 뒤쪽 페이지를 읽는 세 가지 방법의 실행 계획: OFFSET, OR로 풀어 쓴 커서 조건, 두 값을 묶어 비교하는 커서 조건.
-- waitlist_scale DB에서 실행한다. 앞으로의 회차 5,000개 중 4,001번째부터, 운영자의 회차 1,000개 중 901번째부터 읽는다.
--
-- 사용법: docker exec -i waitlist-postgres psql -U slot -d waitlist_scale < loadtest/explain-pagination.sql

\set explain 'EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)'
\pset footer off

SELECT clock_timestamp() AS now_value \gset

-- 4,000번째 회차의 위치
SELECT start_at AS t, id AS i FROM slot WHERE start_at > :'now_value' ORDER BY start_at, id OFFSET 3999 LIMIT 1 \gset
\echo '## 회차 목록: OFFSET'
:explain SELECT * FROM slot WHERE start_at > :'now_value' ORDER BY start_at, id OFFSET 4000 LIMIT 21;
\echo '## 회차 목록: OR 커서'
:explain SELECT * FROM slot WHERE start_at > :'t' OR (start_at = :'t' AND id > :i) ORDER BY start_at, id LIMIT 21;
\echo '## 회차 목록: 행 비교 커서'
:explain SELECT * FROM slot WHERE (start_at, id) > (:'t', :i) ORDER BY start_at, id LIMIT 21;

-- 운영자의 900번째 회차의 위치
SELECT start_at AS t, id AS i FROM slot WHERE owner_id = 100001 ORDER BY start_at DESC, id DESC OFFSET 899 LIMIT 1 \gset
\echo '## 운영자 회차 목록: OFFSET'
:explain SELECT * FROM slot WHERE owner_id = 100001 ORDER BY start_at DESC, id DESC OFFSET 900 LIMIT 21;
\echo '## 운영자 회차 목록: OR 커서'
:explain SELECT * FROM slot WHERE owner_id = 100001 AND (start_at < :'t' OR (start_at = :'t' AND id < :i)) ORDER BY start_at DESC, id DESC LIMIT 21;
\echo '## 운영자 회차 목록: 행 비교 커서'
:explain SELECT * FROM slot WHERE owner_id = 100001 AND (start_at, id) < (:'t', :i) ORDER BY start_at DESC, id DESC LIMIT 21;
