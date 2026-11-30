package com.example.waitlist.global.lock;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;

import lombok.extern.slf4j.Slf4j;

/**
 * 같은 회차의 좌석·대기·설정을 바꾸는 처리를 Redis 락으로 한 번에 하나씩 실행한다.
 *
 * <p>락은 트랜잭션을 시작하기 전에 얻고, 커밋이나 롤백이 끝난 뒤에 푼다. 커밋 전에 풀면 다음 요청이 이전 값을 읽는다.
 * 락을 기다리는 동안에는 DB 커넥션을 잡지 않는다.
 *
 * <p>DB에는 회차 잠금이 없다. 처리 중에 락이 사라지면(고정 임대 시간 만료, Redis 장애 등) 동시 실행을 막지 못한다.
 */
@Slf4j
@Component
public class SlotLock {

	private final RedissonClient redisson;
	private final TransactionTemplate transactionTemplate;
	private final long waitMillis;
	private final long leaseMillis;

	SlotLock(RedissonClient redisson, TransactionTemplate transactionTemplate,
			@Value("${app.lock.wait-ms}") long waitMillis, @Value("${app.lock.lease-ms}") long leaseMillis) {
		this.redisson = redisson;
		this.transactionTemplate = transactionTemplate;
		this.waitMillis = waitMillis;
		this.leaseMillis = leaseMillis;
	}

	public static String key(Long slotId) {
		return "waitlist:slot-lock:" + slotId;
	}

	/** 회차 락을 잡고 새 트랜잭션에서 실행한다. */
	public <T> T execute(Long slotId, Supplier<T> action) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("회차 락은 트랜잭션을 시작하기 전에 얻어야 합니다");
		}
		RLock lock = redisson.getLock(key(slotId));
		acquire(lock, slotId);
		try {
			return transactionTemplate.execute(status -> action.get());
		}
		finally {
			release(lock, slotId);
		}
	}

	public void run(Long slotId, Runnable action) {
		execute(slotId, () -> {
			action.run();
			return null;
		});
	}

	private void acquire(RLock lock, Long slotId) {
		boolean acquired;
		try {
			// 임대 시간이 -1이면 처리하는 동안 Redisson이 만료 시간을 계속 연장한다
			acquired = lock.tryLock(waitMillis, leaseMillis > 0 ? leaseMillis : -1, TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new BusinessException(ErrorCode.SLOT_BUSY);
		}
		catch (RedisException e) {
			log.warn("회차 {} 락을 요청하지 못했습니다. Redis 상태를 확인하세요", slotId, e);
			throw new BusinessException(ErrorCode.SLOT_BUSY);
		}
		if (!acquired) {
			throw new BusinessException(ErrorCode.SLOT_BUSY);
		}
	}

	// 여기서 실패해도 트랜잭션 결과는 이미 정해졌으므로, 예외를 던지지 않고 기록만 한다
	private void release(RLock lock, Long slotId) {
		try {
			lock.unlock();
		}
		catch (IllegalMonitorStateException e) {
			log.warn("회차 {} 락이 처리가 끝나기 전에 만료됐습니다", slotId);
		}
		catch (RedisException e) {
			log.warn("회차 {} 락을 풀지 못했습니다. 만료 시간이 지나면 풀립니다", slotId, e);
		}
	}

}
