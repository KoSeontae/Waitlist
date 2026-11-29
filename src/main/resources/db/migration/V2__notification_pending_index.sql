-- 발송을 기다리는 문자만 담는 작은 인덱스. 발송 작업이 주기적으로 조회한다.
CREATE INDEX ix_notification_pending_sms ON notification (id) WHERE channel = 'SMS' AND status = 'PENDING';
