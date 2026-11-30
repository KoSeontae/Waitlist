package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "app.lock.watchdog-timeout-ms=300")
class LockWatchdogTest extends LockExpiryScenario {

	@Test
	void 자동_연장을_쓰면_처리가_만료_시간보다_길어도_정원을_지킨다() throws Exception {
		Outcome outcome = reserveWhileFirstRequestIsSlow();

		assertThat(outcome.statuses()).containsExactly(201, 409);
		report("추가: 락 자동 연장", 1, outcome.confirmed() - 1,
				"만료 300ms, 처리 %dms, 정원 1에 확정 %d건".formatted(SLOW_MILLIS, outcome.confirmed()));
	}

}
