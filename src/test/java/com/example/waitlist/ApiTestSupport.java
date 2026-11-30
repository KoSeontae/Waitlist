package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
abstract class ApiTestSupport {

	@Autowired
	protected MockMvc mockMvc;

	@Autowired
	protected JdbcTemplate jdbc;

	@BeforeEach
	void cleanDatabase() {
		jdbc.execute("TRUNCATE notification, reservation, waitlist_entry, slot, users RESTART IDENTITY CASCADE");
	}

	/** 모든 테스트가 끝날 때, 회차에 저장된 점유·대기 수가 실제 행 수와 같은지 확인한다. */
	@AfterEach
	void verifySlotCounts() {
		List<Map<String, Object>> mismatched = jdbc.queryForList("""
				SELECT s.id, s.occupied_count, a.occupied, s.waiting_count, a.waiting
				FROM slot s,
				LATERAL (SELECT
				    (SELECT count(*) FROM reservation r WHERE r.slot_id = s.id AND r.status = 'CONFIRMED')
				  + (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'OFFERED') AS occupied,
				    (SELECT count(*) FROM waitlist_entry w WHERE w.slot_id = s.id AND w.status = 'WAITING') AS waiting
				) a
				WHERE s.occupied_count <> a.occupied OR s.waiting_count <> a.waiting
				""");
		assertThat(mismatched).as("저장된 점유·대기 수가 실제와 다른 회차").isEmpty();
	}

	protected void signup(String email, String role) throws Exception {
		mockMvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"password1234\",\"name\":\"n\",\"role\":\""
						+ role + "\"}"))
				.andExpect(status().isCreated());
	}

	protected String login(String email) throws Exception {
		String body = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"password1234\"}"))
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.accessToken");
	}

	protected String signupAndLogin(String email, String role) throws Exception {
		signup(email, role);
		return login(email);
	}

	protected long createSlot(String operatorToken, Instant startAt, int capacity, String extraFields)
			throws Exception {
		String body = "{\"title\":\"필라테스\",\"startAt\":\"" + startAt + "\",\"capacity\":" + capacity
				+ (extraFields.isEmpty() ? "" : "," + extraFields) + "}";
		String response = mockMvc.perform(post("/operator/slots").header("Authorization", bearer(operatorToken))
				.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return idOf(response);
	}

	protected long createSlot(String operatorToken, int capacity) throws Exception {
		return createSlot(operatorToken, Instant.now().plus(2, ChronoUnit.DAYS), capacity, "");
	}

	protected static long idOf(String json) {
		return ((Number) JsonPath.read(json, "$.id")).longValue();
	}

	protected static String bearer(String token) {
		return "Bearer " + token;
	}

}
