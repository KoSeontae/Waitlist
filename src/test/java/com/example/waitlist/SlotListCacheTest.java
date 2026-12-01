package com.example.waitlist;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

/** 회차 목록 캐시가 회차 정보만 담고, 앱에서 바꾼 내용은 바로, 그 밖의 변경은 만료 뒤에 보여주는지 확인한다. */
@TestPropertySource(properties = "app.slot-list-cache.ttl-ms=2000")
class SlotListCacheTest extends ApiTestSupport {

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
	void 점유_수와_대기_수는_캐시하지_않아_바로_반영된다() throws Exception {
		long slotId = createSlot(operator, 1);
		list("").andExpect(jsonPath("$.items[0].remaining").value(1));

		mockMvc.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andExpect(status().isCreated());
		mockMvc.perform(post("/slots/" + slotId + "/waitlist").header("Authorization", bearer(bob)))
				.andExpect(status().isCreated());

		list("").andExpect(jsonPath("$.items[0].occupied").value(1))
				.andExpect(jsonPath("$.items[0].remaining").value(0))
				.andExpect(jsonPath("$.items[0].waitingCount").value(1));
	}

	@Test
	void 회차를_만들거나_바꾸면_다음_조회에_바로_반영된다() throws Exception {
		long first = createSlot(operator, 1);
		list("").andExpect(jsonPath("$.items[*].id").value(contains((int) first)));

		long second = createSlot(operator, 1);
		list("").andExpect(jsonPath("$.items[*].id").value(contains((int) first, (int) second)));

		operate(first, "/block");
		list("").andExpect(jsonPath("$.items[0].status").value("BLOCKED"));
		operate(first, "/unblock");
		list("").andExpect(jsonPath("$.items[0].status").value("OPEN"));
		mockMvc.perform(patch("/operator/slots/" + first).header("Authorization", bearer(operator))
				.contentType(MediaType.APPLICATION_JSON).content("{\"capacity\":5}"))
				.andExpect(status().isOk());
		list("").andExpect(jsonPath("$.items[0].capacity").value(5));
	}

	@Test
	void 앱을_거치지_않은_회차_변경은_만료_시간이_지나면_반영된다() throws Exception {
		long slotId = createSlot(operator, 1);
		list("").andExpect(jsonPath("$.items[0].title").value("필라테스"));

		// 다른 앱 인스턴스가 바꾼 경우와 같다
		jdbc.update("UPDATE slot SET title = '요가' WHERE id = ?", slotId);

		list("").andExpect(jsonPath("$.items[0].title").value("필라테스"));
		Thread.sleep(2100);
		list("").andExpect(jsonPath("$.items[0].title").value("요가"));
	}

	@Test
	void 캐시에_담은_뒤_시작한_회차는_빼고_다음_페이지는_이어진다() throws Exception {
		long first = createSlot(operator, 1);
		long second = createSlot(operator, 1);
		String body = list("?limit=1").andReturn().getResponse().getContentAsString();
		String next = JsonPath.read(body, "$.nextCursor");

		startSlotMinutesAgo(first, 1);

		list("?limit=1").andExpect(jsonPath("$.items").value(empty()))
				.andExpect(jsonPath("$.nextCursor").value(next));
		list("?limit=1&cursor=" + next).andExpect(jsonPath("$.items[*].id").value(contains((int) second)));
	}

	private ResultActions list(String query) throws Exception {
		return mockMvc.perform(get("/slots" + query).header("Authorization", bearer(alice)))
				.andExpect(status().isOk());
	}

	private void operate(long slotId, String action) throws Exception {
		mockMvc.perform(post("/operator/slots/" + slotId + action).header("Authorization", bearer(operator)))
				.andExpect(status().isOk());
	}

}
