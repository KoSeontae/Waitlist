package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.jayway.jsonpath.JsonPath;

class CursorPaginationApiTest extends ApiTestSupport {

	String operator;
	String alice;
	String bob;

	@BeforeEach
	void setUpUsers() throws Exception {
		operator = signupAndLogin("operator@test.com", "OPERATOR");
		alice = signupAndLogin("alice@test.com", "USER");
		bob = signupAndLogin("bob@test.com", "USER");
	}

	@Test
	void 내_예약은_최신순으로_이어서_읽는다() throws Exception {
		List<Long> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(reserve(createSlot(operator, 1), alice));
		}

		List<List<Long>> pages = readPages("/me/reservations", alice, 2);

		assertThat(pages).extracting(List::size).containsExactly(2, 2, 1);
		assertThat(pages.stream().flatMap(List::stream)).containsExactlyElementsOf(created.reversed());
	}

	@Test
	void 항목_수가_한_페이지와_같으면_다음_커서가_없다() throws Exception {
		reserve(createSlot(operator, 1), alice);
		reserve(createSlot(operator, 1), alice);

		mockMvc.perform(get("/me/reservations?limit=2").header("Authorization", bearer(alice)))
				.andExpect(jsonPath("$.items.length()").value(2))
				.andExpect(jsonPath("$.nextCursor").value(nullValue()));
	}

	@Test
	void 다음_페이지를_읽기_전에_새_항목이_생겨도_겹치거나_빠지지_않는다() throws Exception {
		long first = reserve(createSlot(operator, 1), alice);
		long second = reserve(createSlot(operator, 1), alice);
		long third = reserve(createSlot(operator, 1), alice);
		String page = read("/me/reservations?limit=2", alice);
		assertThat(ids(page)).containsExactly(third, second);

		reserve(createSlot(operator, 1), alice);

		assertThat(ids(read("/me/reservations?limit=2&cursor=" + nextCursor(page), alice))).containsExactly(first);
	}

	@Test
	void 시각이_같은_항목은_id_순서로_나눠_읽는다() throws Exception {
		insertNotifications("alice@test.com", 5, "'2026-01-01T00:00:00.123456Z'");
		List<Long> expected = jdbc.queryForList("SELECT id FROM notification ORDER BY id DESC", Long.class);

		List<List<Long>> pages = readPages("/me/notifications", alice, 2);

		assertThat(pages.stream().flatMap(List::stream)).containsExactlyElementsOf(expected);
	}

	@Test
	void 한_페이지는_기본_20개이고_1개에서_100개_사이로_맞춘다() throws Exception {
		insertNotifications("alice@test.com", 101, "now() - n * interval '1 second'");

		assertThat(ids(read("/me/notifications", alice))).hasSize(20);
		assertThat(ids(read("/me/notifications?limit=1000", alice))).hasSize(100);
		assertThat(ids(read("/me/notifications?limit=0", alice))).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "not-a-cursor!", "abc", "2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z_x",
			"+999999999-01-01T00:00:00Z_1" })
	void 잘못된_커서는_400이다(String raw) throws Exception {
		// 앞의 두 값은 그대로, 나머지는 커서와 같은 방식으로 감싸 보낸다
		String cursor = raw.startsWith("2026") || raw.startsWith("+")
				? Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8))
				: raw;

		mockMvc.perform(get("/me/reservations").param("cursor", cursor).header("Authorization", bearer(alice)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 숫자가_아닌_개수는_400이다() throws Exception {
		mockMvc.perform(get("/me/reservations?limit=many").header("Authorization", bearer(alice)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 회차_목록은_시작이_빠른_순으로_읽고_지난_회차는_빼며_같은_시각은_id_순이다() throws Exception {
		long later = createSlot(operator, Instant.now().plus(3, ChronoUnit.DAYS), 1, "");
		long sameTimeA = createSlot(operator, 1);
		long sameTimeB = createSlot(operator, 1);
		long past = createSlot(operator, 1);
		jdbc.update("UPDATE slot SET start_at = now() + interval '1 day' WHERE id IN (?, ?)", sameTimeA, sameTimeB);
		jdbc.update("UPDATE slot SET start_at = now() - interval '1 day' WHERE id = ?", past);

		List<List<Long>> pages = readPages("/slots", alice, 1);

		assertThat(pages.stream().flatMap(List::stream)).containsExactly(sameTimeA, sameTimeB, later);

		// 커서가 지난 시각을 가리켜도 지난 회차는 나오지 않는다
		String pastCursor = Base64.getUrlEncoder().withoutPadding()
				.encodeToString("2020-01-01T00:00:00Z_0".getBytes(StandardCharsets.UTF_8));
		assertThat(ids(read("/slots?cursor=" + pastCursor, alice))).containsExactly(sameTimeA, sameTimeB, later);
	}

	@Test
	void 운영자_회차_목록은_자기_회차만_시작이_늦은_순으로_읽는다() throws Exception {
		String otherOperator = signupAndLogin("other@test.com", "OPERATOR");
		long near = createSlot(operator, Instant.now().plus(1, ChronoUnit.DAYS), 1, "");
		long far = createSlot(operator, Instant.now().plus(5, ChronoUnit.DAYS), 1, "");
		createSlot(otherOperator, 1);
		long middle = createSlot(operator, Instant.now().plus(3, ChronoUnit.DAYS), 1, "");

		List<List<Long>> pages = readPages("/operator/slots", operator, 2);

		assertThat(pages).extracting(List::size).containsExactly(2, 1);
		assertThat(pages.stream().flatMap(List::stream)).containsExactly(far, middle, near);
	}

	@Test
	void 내_대기는_다음_페이지에서도_순번을_보여준다() throws Exception {
		List<Long> entries = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			long slotId = createSlot(operator, 1);
			// 다른 사람이 예약해 회차를 마감시킨다
			reserve(slotId, signupAndLogin("holder" + i + "@test.com", "USER"));
			entries.add(apply(slotId, bob));
		}

		String page = read("/me/waitlist?limit=2", bob);
		mockMvc.perform(get("/me/waitlist?limit=2&cursor=" + nextCursor(page)).header("Authorization", bearer(bob)))
				.andExpect(jsonPath("$.items[*].id").value(contains(entries.get(0).intValue())))
				.andExpect(jsonPath("$.items[*].position").value(contains(1)))
				.andExpect(jsonPath("$.nextCursor").value(nullValue()));
	}

	/** 다음 커서가 없을 때까지 읽어 페이지별 id를 돌려준다. */
	private List<List<Long>> readPages(String path, String token, int limit) throws Exception {
		List<List<Long>> pages = new ArrayList<>();
		String cursor = null;
		do {
			String body = read(path + "?limit=" + limit + (cursor == null ? "" : "&cursor=" + cursor), token);
			pages.add(ids(body));
			cursor = nextCursor(body);
			assertThat(pages).as("커서가 끝나지 않습니다").hasSizeLessThan(20);
		}
		while (cursor != null);
		return pages;
	}

	private String read(String path, String token) throws Exception {
		return mockMvc.perform(get(path).header("Authorization", bearer(token)))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
	}

	private static List<Long> ids(String body) {
		List<Number> ids = JsonPath.read(body, "$.items[*].id");
		return ids.stream().map(Number::longValue).toList();
	}

	private static String nextCursor(String body) {
		return JsonPath.read(body, "$.nextCursor");
	}

	// createdAt은 n(1부터)을 쓸 수 있는 SQL 식이다
	private void insertNotifications(String email, int count, String createdAt) {
		jdbc.update("""
				INSERT INTO notification (user_id, type, channel, status, created_at)
				SELECT u.id, 'RESERVATION_CONFIRMED', 'IN_APP', 'SENT', %s
				FROM users u, generate_series(1, ?) AS n
				WHERE u.email = ?
				""".formatted(createdAt), count, email);
	}

	private long reserve(long slotId, String token) throws Exception {
		String body = mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(token)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return idOf(body);
	}

	private long apply(long slotId, String token) throws Exception {
		String body = mockMvc.perform(post("/slots/" + slotId + "/waitlist").header("Authorization", bearer(token)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return idOf(body);
	}

}
