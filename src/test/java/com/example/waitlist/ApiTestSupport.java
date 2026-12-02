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

import com.example.waitlist.slot.SlotListCache;
import com.jayway.jsonpath.JsonPath;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
abstract class ApiTestSupport {

	@Autowired
	protected MockMvc mockMvc;

	@Autowired
	protected JdbcTemplate jdbc;

	@Autowired
	protected SlotListCache slotListCache;

	@BeforeEach
	void cleanDatabase() {
		jdbc.execute("TRUNCATE notification, reservation, waitlist_entry, slot, users RESTART IDENTITY CASCADE");
		slotListCache.clear();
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

	/** 모든 테스트가 끝날 때, 대기 중인 항목의 승계 중단 시각이 회차의 설정과 같은지 확인한다. */
	@AfterEach
	void verifyOfferStopTimes() {
		List<Map<String, Object>> mismatched = jdbc.queryForList("""
				SELECT w.id, w.offer_stop_at, s.start_at, s.offer_stop_before_min
				FROM waitlist_entry w JOIN slot s ON s.id = w.slot_id
				WHERE w.status = 'WAITING'
				  AND w.offer_stop_at <> s.start_at - s.offer_stop_before_min * interval '1 minute'
				""");
		assertThat(mismatched).as("승계 중단 시각이 회차와 다른 대기").isEmpty();
	}

	/** 시간이 지난 상황을 만들려고 시작 시각을 앞당긴다. 대기 항목에 복사한 승계 중단 시각도 함께 맞춘다. */
	protected void startSlotMinutesAgo(long slotId, int minutes) {
		jdbc.update("UPDATE slot SET start_at = now() - ? * interval '1 minute' WHERE id = ?", minutes, slotId);
		jdbc.update("""
				UPDATE waitlist_entry w SET offer_stop_at = s.start_at - s.offer_stop_before_min * interval '1 minute'
				FROM slot s WHERE s.id = w.slot_id AND s.id = ?
				""", slotId);
	}

	/** 가입은 항상 일반 사용자라, 운영자는 가입한 뒤 DB에서 역할을 바꿔 만든다. */
	protected void signup(String email, String role) throws Exception {
		mockMvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"password1234\",\"name\":\"n\"}"))
				.andExpect(status().isCreated());
		if (!"USER".equals(role)) {
			jdbc.update("UPDATE users SET role = ? WHERE email = ?", role, email);
		}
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
