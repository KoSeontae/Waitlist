package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * 목록 조회가 항목마다 SQL을 다시 실행하지 않는지와, 한 번에 읽은 값이 항목에 맞게 담기는지 확인한다. SQL 수에는
 * JdbcTemplate으로 보내는 현재 시각 조회가 들어가지 않는다.
 */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class ListQueryTest extends ApiTestSupport {

	@Autowired
	EntityManagerFactory entityManagerFactory;

	String operator;
	String alice;
	String bob;
	String carol;
	long first;
	long second;
	long third;

	@BeforeEach
	void setUpSlots() throws Exception {
		operator = signupAndLogin("operator@test.com", "OPERATOR");
		alice = signupAndLogin("alice@test.com", "USER");
		bob = signupAndLogin("bob@test.com", "USER");
		carol = signupAndLogin("carol@test.com", "USER");
		first = slotStartingIn(1, 1);
		second = slotStartingIn(2, 1);
		third = slotStartingIn(3, 2);

		// first: 마감, bob과 carol 순으로 대기. second: 마감, carol만 대기. third: 2석 중 1석 예약
		reserve(first, alice);
		reserve(second, alice);
		reserve(third, alice);
		apply(first, bob);
		apply(first, carol);
		apply(second, carol);
	}

	@Test
	void 회차_목록은_회차_수와_관계없이_SQL_2개로_회차별_수를_보여준다() throws Exception {
		assertThat(statementsFor("/slots", alice)).isEqualTo(2);
		// 두 번째부터는 회차 정보를 캐시에서 읽어 수만 조회한다
		assertThat(statementsFor("/slots", alice)).isEqualTo(1);

		mockMvc.perform(get("/slots").header("Authorization", bearer(alice)))
				.andExpect(jsonPath("$.items[*].id").value(contains((int) first, (int) second, (int) third)))
				.andExpect(jsonPath("$.items[*].occupied").value(contains(1, 1, 1)))
				.andExpect(jsonPath("$.items[*].remaining").value(contains(0, 0, 1)))
				.andExpect(jsonPath("$.items[*].waitingCount").value(contains(2, 1, 0)));
	}

	@Test
	void 운영자_회차_목록은_회차_수와_관계없이_SQL_2개다() throws Exception {
		assertThat(statementsFor("/operator/slots", operator)).isEqualTo(2);

		mockMvc.perform(get("/operator/slots").header("Authorization", bearer(operator)))
				.andExpect(jsonPath("$.items[*].waitingCount").value(contains(0, 1, 2)));
	}

	@Test
	void 내_예약은_예약_수와_관계없이_SQL_1개다() throws Exception {
		assertThat(statementsFor("/me/reservations", alice)).isEqualTo(1);
	}

	@Test
	void 내_대기는_대기_수와_관계없이_SQL_2개로_회차별_순번을_보여준다() throws Exception {
		assertThat(statementsFor("/me/waitlist", carol)).isEqualTo(2);

		// 최근에 신청한 것부터 보여준다
		mockMvc.perform(get("/me/waitlist").header("Authorization", bearer(carol)))
				.andExpect(jsonPath("$.items[*].slotId").value(contains((int) second, (int) first)))
				.andExpect(jsonPath("$.items[*].position").value(contains(1, 2)));
	}

	private long statementsFor(String path, String token) throws Exception {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		mockMvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk());
		return statistics.getPrepareStatementCount();
	}

	private long slotStartingIn(int days, int capacity) throws Exception {
		return createSlot(operator, Instant.now().plus(days, ChronoUnit.DAYS), capacity, "");
	}

	private void reserve(long slotId, String token) throws Exception {
		mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(token)))
				.andExpect(status().isCreated());
	}

	private void apply(long slotId, String token) throws Exception {
		mockMvc.perform(post("/slots/" + slotId + "/waitlist").header("Authorization", bearer(token)))
				.andExpect(status().isCreated());
	}

}
