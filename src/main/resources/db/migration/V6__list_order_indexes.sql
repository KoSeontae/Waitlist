-- 목록의 커서 페이지네이션: 조회 조건 뒤에 정렬에 쓰는 시각과 id를 담아, 다음 페이지의 시작 위치를 인덱스에서
-- 바로 찾고 따로 정렬하지 않게 한다. 앞 열이 같은 기존 인덱스는 바꾼다.
DROP INDEX ix_slot_start;
CREATE INDEX ix_slot_start ON slot (start_at, id);

DROP INDEX ix_slot_owner_start;
CREATE INDEX ix_slot_owner_start ON slot (owner_id, start_at, id);

DROP INDEX ix_reservation_user;
CREATE INDEX ix_reservation_user ON reservation (user_id, created_at, id);

DROP INDEX ix_waitlist_user;
CREATE INDEX ix_waitlist_user ON waitlist_entry (user_id, created_at, id);

DROP INDEX ix_notification_user;
CREATE INDEX ix_notification_user ON notification (user_id, channel, created_at, id);
