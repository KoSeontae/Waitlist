-- 비관적 락·Redis 분산락 빌드는 회차에 저장한 점유 수와 대기 수를 갱신하지 않았으므로, 실제 행 수로 다시 채운다.
UPDATE slot s
SET occupied_count = (SELECT count(*) FROM reservation r WHERE r.slot_id = s.id AND r.status = 'CONFIRMED')
                   + (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'OFFERED'),
    waiting_count  = (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'WAITING');

-- 낙관적 락에서만 쓰던 값이다.
ALTER TABLE slot DROP COLUMN version;
