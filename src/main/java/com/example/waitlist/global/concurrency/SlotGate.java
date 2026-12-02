package com.example.waitlist.global.concurrency;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * 회차 행을 바꾸는 처리가 회차마다 동시에 DB에 들어가는 수를 제한한다. 제한이 없으면 한 회차에 몰린 요청이 행 잠금을
 * 기다리며 커넥션 풀을 모두 차지해, 다른 회차의 요청까지 커넥션을 기다린다.
 *
 * <p>차례는 트랜잭션을 시작하기 전에 기다리므로 대기하는 요청은 커넥션을 잡지 않는다. 먼저 온 요청부터 들어간다.
 *
 * <p>정합성은 이 클래스가 아니라 조건부 UPDATE와 행 잠금이 보장한다. 제한은 앱 인스턴스마다 따로 적용된다.
 */
@Component
public class SlotGate {

	private final Map<Long, Gate> gates = new ConcurrentHashMap<>();
	private final TransactionTemplate transactionTemplate;
	private final int permits;
	private final long waitMillis;
	private final AtomicInteger waiting = new AtomicInteger();
	private final Timer waitTime;
	private final Counter rejected;

	SlotGate(TransactionTemplate transactionTemplate, @Value("${app.slot-gate.permits}") int permits,
			@Value("${app.slot-gate.wait-ms}") long waitMillis, MeterRegistry meterRegistry) {
		if (permits < 1) {
			throw new IllegalArgumentException("app.slot-gate.permits는 1 이상이어야 합니다: " + permits);
		}
		this.transactionTemplate = transactionTemplate;
		this.permits = permits;
		this.waitMillis = waitMillis;
		Gauge.builder("waitlist.slot.gate.waiting", waiting, AtomicInteger::get)
				.description("회차의 차례를 기다리는 처리 수")
				.register(meterRegistry);
		this.waitTime = Timer.builder("waitlist.slot.gate.wait")
				.description("회차의 차례를 기다린 시간")
				.publishPercentileHistogram()
				.register(meterRegistry);
		this.rejected = Counter.builder("waitlist.slot.gate.rejected")
				.description("차례를 얻지 못해 거절한 처리 수")
				.register(meterRegistry);
	}

	/** 회차의 차례를 얻은 뒤 새 트랜잭션에서 실행하고, 트랜잭션이 끝나면 차례를 넘긴다. */
	public <T> T execute(Long slotId, Supplier<T> action) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("회차의 차례는 트랜잭션을 시작하기 전에 기다려야 합니다");
		}
		Gate gate = join(slotId);
		try {
			enter(gate.semaphore);
			try {
				return transactionTemplate.execute(status -> action.get());
			}
			finally {
				gate.semaphore.release();
			}
		}
		finally {
			leave(slotId);
		}
	}

	public void run(Long slotId, Runnable action) {
		execute(slotId, () -> {
			action.run();
			return null;
		});
	}

	/** 실행 중이거나 대기 중인 요청이 있는 회차 수. */
	public int activeSlots() {
		return gates.size();
	}

	private Gate join(Long slotId) {
		return gates.compute(slotId, (id, current) -> {
			Gate gate = current != null ? current : new Gate(new Semaphore(permits, true));
			gate.users++;
			return gate;
		});
	}

	// 쓰는 요청이 없는 회차는 지운다. 지우지 않으면 요청받은 회차 수만큼 계속 쌓인다
	private void leave(Long slotId) {
		gates.computeIfPresent(slotId, (id, gate) -> --gate.users == 0 ? null : gate);
	}

	private void enter(Semaphore semaphore) {
		Timer.Sample sample = Timer.start();
		boolean entered = false;
		waiting.incrementAndGet();
		try {
			entered = semaphore.tryAcquire(waitMillis, TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		finally {
			waiting.decrementAndGet();
			sample.stop(waitTime);
		}
		if (!entered) {
			rejected.increment();
			throw new BusinessException(ErrorCode.SLOT_BUSY);
		}
	}

	private static final class Gate {

		private final Semaphore semaphore;
		private int users; // gates의 compute 안에서만 읽고 바꾼다

		private Gate(Semaphore semaphore) {
			this.semaphore = semaphore;
		}

	}

}
