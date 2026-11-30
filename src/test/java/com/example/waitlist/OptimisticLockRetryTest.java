package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.example.waitlist.global.time.DbTime;

/** 예약 처리가 회차를 읽은 직후에 다른 커넥션이 같은 회차의 버전을 올리면, 커밋이 실패하고 다시 실행돼야 한다. */
@TestPropertySource(properties = {
		"app.concurrency.max-retries=2",
		"app.concurrency.retry-delay-ms=1"
})
class OptimisticLockRetryTest extends ApiTestSupport {

	@Autowired
	DataSource dataSource;

	@MockitoSpyBean
	DbTime dbTime;

	String alice;
	long slotId;

	@BeforeEach
	void setUpSlot() throws Exception {
		String operator = signupAndLogin("operator@test.com", "OPERATOR");
		alice = signupAndLogin("alice@test.com", "USER");
		slotId = createSlot(operator, 1);
	}

	@Test
	void 커밋_전에_회차가_바뀌면_처음부터_다시_실행해_성공한다() throws Exception {
		AtomicInteger attempts = interfere(1);

		mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andExpect(status().isCreated());

		assertThat(attempts.get()).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation", Integer.class)).isEqualTo(1);
		// 방해한 변경 1번과 성공한 예약 1번
		assertThat(jdbc.queryForObject("SELECT version FROM slot WHERE id = ?", Long.class, slotId)).isEqualTo(2);
	}

	@Test
	void 재시도를_모두_써도_충돌하면_503이고_아무것도_저장하지_않는다() throws Exception {
		AtomicInteger attempts = interfere(Integer.MAX_VALUE);

		mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("SLOT_BUSY"));

		assertThat(attempts.get()).isEqualTo(3);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation", Integer.class)).isZero();
	}

	/** 처음 times번의 시도에서, 회차를 읽은 뒤에 호출되는 현재 시각 조회에 끼어들어 버전을 올린다. */
	private AtomicInteger interfere(int times) {
		AtomicInteger attempts = new AtomicInteger();
		doAnswer((InvocationOnMock invocation) -> {
			if (attempts.incrementAndGet() <= times) {
				// 요청의 트랜잭션과 별개인 커넥션이라 바로 커밋된다
				try (Connection other = dataSource.getConnection(); Statement statement = other.createStatement()) {
					statement.executeUpdate("UPDATE slot SET version = version + 1 WHERE id = " + slotId);
				}
			}
			return invocation.callRealMethod();
		}).when(dbTime).now();
		return attempts;
	}

}
