package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "app.lock.lease-ms=300")
class FixedLeaseExpiryTest extends LockExpiryScenario {

	@Test
	void 고정_임대_시간이_처리보다_짧으면_정원을_넘는다() throws Exception {
		Outcome outcome = reserveWhileFirstRequestIsSlow();

		writeReport("추가: 고정 임대 시간 만료 (한계 확인)", 1, outcome.confirmed() - 1,
				"임대 300ms, 처리 %dms, 정원 1에 확정 %d건".formatted(SLOW_MILLIS, outcome.confirmed()));
		assertThat(outcome.statuses()).containsExactly(201, 201);
		assertThat(outcome.confirmed()).isEqualTo(2);
	}

}
