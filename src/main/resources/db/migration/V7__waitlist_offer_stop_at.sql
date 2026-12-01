-- 신청이 마감된 대기를 찾을 때 회차를 읽지 않도록, 대기 항목에 회차의 승계 중단 시각을 둔다.
-- 회차의 승계 중단 시점이 바뀌면 앱이 대기 중인 항목의 값도 함께 바꾼다.
ALTER TABLE waitlist_entry ADD COLUMN offer_stop_at TIMESTAMPTZ;

UPDATE waitlist_entry w
SET offer_stop_at = s.start_at - s.offer_stop_before_min * interval '1 minute'
FROM slot s
WHERE s.id = w.slot_id;

ALTER TABLE waitlist_entry ALTER COLUMN offer_stop_at SET NOT NULL;

-- 대기 중인 항목만 담아, 시각이 지난 항목이 없으면 아무 행도 읽지 않는다.
CREATE INDEX ix_waitlist_offer_stop ON waitlist_entry (offer_stop_at) WHERE status = 'WAITING';
