package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;

import com.example.waitlist.global.concurrency.SlotGate;
import com.zaxxer.hikari.HikariDataSource;

@TestPropertySource(properties = { "app.slot-gate.permits=1", "app.slot-gate.wait-ms=2000" })
class SlotGateTest extends ApiTestSupport {

	@Autowired
	MeterRegistry meterRegistry;

	@Autowired
	SlotGate slotGate;

	@Autowired
	TransactionTemplate transactionTemplate;

	@Autowired
	DataSource dataSource;

	private final ExecutorService executor = Executors.newCachedThreadPool();
	private final CountDownLatch release = new CountDownLatch(1);

	@AfterEach
	void releaseHolder() {
		release.countDown(); // 단언이 실패해도 차례를 잡은 스레드가 남지 않게 한다
		executor.shutdown();
	}

	@Test
	void 같은_회차는_차례를_기다리고_다른_회차는_바로_처리한다() throws Exception {
		String operator = signupAndLogin("operator@test.com", "OPERATOR");
		long busySlot = createSlot(operator, 10);
		long otherSlot = createSlot(operator, 10);
		List<String> users = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			users.add(signupAndLogin("user" + i + "@test.com", "USER"));
		}
		Future<?> holder = holdTurn(busySlot);

		List<Future<Integer>> waiting = users.subList(0, 3).stream()
				.map(user -> executor.submit(() -> reserveStatus(busySlot, user)))
				.toList();
		Thread.sleep(500);

		assertThat(waiting).noneMatch(Future::isDone);
		// 차례를 잡은 트랜잭션 1개 외에는 커넥션을 쓰지 않는다
		assertThat(dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections())
				.isLessThanOrEqualTo(1);
		assertThat(reserveStatus(otherSlot, users.get(3))).isEqualTo(201);

		release.countDown();
		holder.get(5, TimeUnit.SECONDS);
		for (Future<Integer> response : waiting) {
			assertThat(response.get(10, TimeUnit.SECONDS)).isEqualTo(201);
		}
		assertThat(slotGate.activeSlots()).isZero();
	}

	@Test
	void 대기_시간_안에_차례가_오지_않으면_503으로_거절한다() throws Exception {
		long slotId = createSlot(signupAndLogin("operator@test.com", "OPERATOR"), 1);
		String user = signupAndLogin("user@test.com", "USER");
		Future<?> holder = holdTurn(slotId);
		double rejectedBefore = meterRegistry.get("waitlist.slot.gate.rejected").counter().count();

		mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(user)))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("SLOT_BUSY"));

		assertThat(meterRegistry.get("waitlist.slot.gate.rejected").counter().count()).isEqualTo(rejectedBefore + 1);
		assertThat(meterRegistry.get("waitlist.slot.gate.waiting").gauge().value()).isZero();

		release.countDown();
		holder.get(5, TimeUnit.SECONDS);
		assertThat(reserveStatus(slotId, user)).isEqualTo(201);
		assertThat(slotGate.activeSlots()).isZero();
	}

	@Test
	void 수락은_회차의_차례를_기다리지_않는다() throws Exception {
		long slotId = createSlot(signupAndLogin("operator@test.com", "OPERATOR"), 1);
		String alice = signupAndLogin("alice@test.com", "USER");
		String bob = signupAndLogin("bob@test.com", "USER");
		long reservation = idOf(mockMvc
				.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andReturn().getResponse().getContentAsString());
		long entry = idOf(mockMvc
				.perform(post("/slots/" + slotId + "/waitlist").header("Authorization", bearer(bob)))
				.andReturn().getResponse().getContentAsString());
		mockMvc.perform(delete("/reservations/" + reservation).header("Authorization", bearer(alice)))
				.andExpect(status().isNoContent());
		holdTurn(slotId);

		mockMvc.perform(post("/waitlist/" + entry + "/accept").header("Authorization", bearer(bob)))
				.andExpect(status().isOk());
	}

	@Test
	void 처리가_실패해도_차례를_넘긴다() {
		assertThatThrownBy(() -> slotGate.run(1L, () -> {
			throw new IllegalStateException("실패");
		})).hasMessage("실패");

		assertThat(slotGate.execute(1L, () -> "다음 처리")).isEqualTo("다음 처리");
		assertThat(slotGate.activeSlots()).isZero();
	}

	@Test
	void 트랜잭션_안에서는_차례를_기다리지_않는다() {
		assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> slotGate.run(1L, () -> {
		}))).isInstanceOf(IllegalStateException.class);

		assertThat(slotGate.activeSlots()).isZero();
	}

	/** 다른 스레드가 회차의 차례를 잡고, {@code release}가 열릴 때까지 놓지 않는다. */
	private Future<?> holdTurn(long slotId) throws InterruptedException {
		CountDownLatch entered = new CountDownLatch(1);
		Future<?> holder = executor.submit(() -> slotGate.run(slotId, () -> {
			entered.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
		return holder;
	}

	private int reserveStatus(long slotId, String token) throws Exception {
		return mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(token)))
				.andReturn().getResponse().getStatus();
	}

}
