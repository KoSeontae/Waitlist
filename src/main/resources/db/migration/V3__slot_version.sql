-- 낙관적 락: 회차의 좌석·대기·설정을 바꾼 트랜잭션이 커밋할 때마다 올라간다.
ALTER TABLE slot ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
