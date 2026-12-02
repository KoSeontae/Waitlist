package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * 취소 요청 하나가 커넥션 하나만으로 알림까지 만들 수 있는지 확인한다. 요청이 커넥션을 쥔 채 두 번째를 요청하면,
 * 동시 요청이 풀 크기 이상일 때 서로 기다리는 교착이 생긴다. 남은 커넥션을 1개로 만들면 요청 하나로 재현된다.
 */
@TestPropertySource(properties = {
		"spring.datasource.hikari.maximum-pool-size=2",
		"spring.datasource.hikari.connection-timeout=1000"
})
class NotificationConnectionTest extends ApiTestSupport {

	@Autowired
	DataSource dataSource;

	@Test
	void 남은_커넥션이_1개여도_취소하면_다음_대기자에게_알림이_생긴다() throws Exception {
		String operator = signupAndLogin("operator@test.com", "OPERATOR");
		String alice = signupAndLogin("alice@test.com", "USER");
		String bob = signupAndLogin("bob@test.com", "USER");
		long slotId = createSlot(operator, 1);
		long aliceReservation = idOf(mockMvc
				.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString());
		mockMvc.perform(post("/slots/" + slotId + "/waitlist").header("Authorization", bearer(bob)))
				.andExpect(status().isCreated());

		try (Connection occupiedByOther = dataSource.getConnection()) {
			mockMvc.perform(delete("/reservations/" + aliceReservation).header("Authorization", bearer(alice)))
					.andExpect(status().isNoContent());
		}

		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM notification WHERE slot_id = ? AND type = 'OFFER_GRANTED'", Integer.class, slotId))
				.isEqualTo(1);
	}

}
