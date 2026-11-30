package com.example.waitlist;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.example.waitlist.slot.SlotOccupancy;

/** DB에는 회차 잠금이 없다. 처리하는 시간이 Redis 락의 만료 시간보다 길 때 어떻게 되는지 확인한다. */
abstract class LockExpiryScenario extends ConcurrencyTestSupport {

	static final int SLOW_MILLIS = 1500;

	@MockitoSpyBean
	SlotOccupancy occupancy;

	record Outcome(List<Integer> statuses, int confirmed) {
	}

	/** 정원 1인 회차에서 첫 예약이 좌석 수를 읽은 뒤 멈춰 있는 동안, 두 번째 예약이 들어온다. */
	Outcome reserveWhileFirstRequestIsSlow() throws Exception {
		long slotId = insertSlot(1);
		TestUser bob = newUser("bob");
		TestUser carol = newUser("carol");
		CountDownLatch firstHasCounted = new CountDownLatch(1);
		AtomicBoolean first = new AtomicBoolean(true);
		doAnswer(invocation -> {
			Object occupied = invocation.callRealMethod();
			if (first.getAndSet(false)) {
				firstHasCounted.countDown();
				Thread.sleep(SLOW_MILLIS);
			}
			return occupied;
		}).when(occupancy).occupied(anyLong());

		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<Response> slow = executor
					.submit(() -> call(authed(bob.token(), post("/slots/" + slotId + "/reservations"))));
			if (!firstHasCounted.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException("첫 요청이 좌석 수를 읽지 않았습니다");
			}
			Response second = call(authed(carol.token(), post("/slots/" + slotId + "/reservations")));

			List<Integer> statuses = List.of(slow.get(30, TimeUnit.SECONDS).status(), second.status());
			return new Outcome(statuses,
					count("SELECT count(*) FROM reservation WHERE slot_id = ? AND status = 'CONFIRMED'", slotId));
		}
		finally {
			executor.shutdownNow();
		}
	}

}
