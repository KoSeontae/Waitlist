package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.waitlist.global.lock.SlotLock;
import com.zaxxer.hikari.HikariDataSource;

@TestPropertySource(properties = "app.lock.wait-ms=2000")
class SlotLockTest extends ApiTestSupport {

	@Autowired
	SlotLock slotLock;

	@Autowired
	RedissonClient redisson;

	@Autowired
	TransactionTemplate transactionTemplate;

	@Autowired
	DataSource dataSource;

	@Test
	void 커밋이_끝난_뒤에_락을_푼다() {
		RLock lock = redisson.getLock(SlotLock.key(1L));
		boolean[] lockedAtCommit = new boolean[1];

		slotLock.run(1L, () -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				lockedAtCommit[0] = lock.isLocked();
			}
		}));

		assertThat(lockedAtCommit[0]).isTrue();
		assertThat(lock.isLocked()).isFalse();
	}

	@Test
	void 처리가_실패해도_락을_푼다() {
		assertThatThrownBy(() -> slotLock.run(1L, () -> {
			throw new IllegalStateException("실패");
		})).hasMessage("실패");

		assertThat(redisson.getLock(SlotLock.key(1L)).isLocked()).isFalse();
	}

	@Test
	void 트랜잭션_안에서는_락을_얻지_않는다() {
		assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> slotLock.run(1L, () -> {
		}))).isInstanceOf(IllegalStateException.class);

		assertThat(redisson.getLock(SlotLock.key(1L)).isLocked()).isFalse();
	}

	@Test
	void 대기_시간_안에_락을_얻지_못하면_503으로_거절한다() throws Exception {
		long slotId = createSlot(signupAndLogin("operator@test.com", "OPERATOR"), 1);
		String user = signupAndLogin("user@test.com", "USER");
		RLock lock = redisson.getLock(SlotLock.key(slotId));
		// 락은 스레드 단위로 다시 얻을 수 있으므로, 요청과 다른 스레드가 잡고 있어야 한다
		ExecutorService holder = Executors.newSingleThreadExecutor();
		try {
			holder.submit(() -> lock.lock()).get(5, TimeUnit.SECONDS);

			mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(user)))
					.andExpect(status().isServiceUnavailable())
					.andExpect(jsonPath("$.code").value("SLOT_BUSY"));

			holder.submit(() -> lock.unlock()).get(5, TimeUnit.SECONDS);
			mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(user)))
					.andExpect(status().isCreated());
		}
		finally {
			lock.forceUnlock(); // 단언이 실패해도 다음 테스트에 락이 남지 않게 한다
			holder.shutdownNow();
		}
	}

	@Test
	void 락을_기다리는_요청은_DB_커넥션을_잡지_않는다() throws Exception {
		long slotId = createSlot(signupAndLogin("operator@test.com", "OPERATOR"), 10);
		List<String> users = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			users.add(signupAndLogin("user" + i + "@test.com", "USER"));
		}
		RLock lock = redisson.getLock(SlotLock.key(slotId));
		ExecutorService holder = Executors.newSingleThreadExecutor();
		ExecutorService clients = Executors.newFixedThreadPool(users.size());
		try {
			holder.submit(() -> lock.lock()).get(5, TimeUnit.SECONDS);
			List<Future<Integer>> responses = users.stream()
					.map(user -> clients.submit(() -> mockMvc
							.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(user)))
							.andReturn().getResponse().getStatus()))
					.toList();
			Thread.sleep(500);

			assertThat(responses).noneMatch(Future::isDone);
			assertThat(dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections())
					.isZero();

			holder.submit(() -> lock.unlock()).get(5, TimeUnit.SECONDS);
			for (Future<Integer> response : responses) {
				assertThat(response.get(10, TimeUnit.SECONDS)).isEqualTo(201);
			}
		}
		finally {
			lock.forceUnlock();
			holder.shutdownNow();
			clients.shutdownNow();
		}
	}

}
