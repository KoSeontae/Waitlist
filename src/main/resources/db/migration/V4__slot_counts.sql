-- 조건부 UPDATE가 판단에 쓰는 값이다. 잠금 대기 뒤에 다시 확인되는 것은 갱신 대상 행의 값뿐이라,
-- 예약·대기 테이블을 세는 대신 회차 행에 둔다.
ALTER TABLE slot ADD COLUMN occupied_count INT NOT NULL DEFAULT 0; -- 확정 예약 + 진행 중인 기회
ALTER TABLE slot ADD COLUMN waiting_count INT NOT NULL DEFAULT 0;

UPDATE slot s
SET occupied_count = (SELECT count(*) FROM reservation r WHERE r.slot_id = s.id AND r.status = 'CONFIRMED')
                   + (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'OFFERED'),
    waiting_count  = (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'WAITING');

-- 운영자가 정원을 줄이면 점유 수가 정원을 넘을 수 있어 상한은 두지 않는다.
ALTER TABLE slot ADD CONSTRAINT ck_slot_counts CHECK (occupied_count >= 0 AND waiting_count >= 0);
