package com.example.waitlist;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** 회차를 잠그지 않는 경로(수락)와, 서로 다른 테이블에 쓰는 요청(예약과 대기 신청)이 겹치는 경우를 확인한다. */
@Tag("concurrency")
class ConditionalUpdateRaceTest extends ConcurrencyTestSupport {

	@Test
	void 같은_기회의_수락과_거절이_겹치면_한_쪽만_처리된다() throws Exception {
		int trials = 40;
		TestUser bob = newUser("bob");
		TestUser carol = newUser("carol");
		int violations = 0;
		int acceptWon = 0;

		for (int trial = 0; trial < trials; trial++) {
			long slotId = insertSlot(1);
			OfferedRow offer = insertOffered(slotId, bob.id(), 600);
			insertWaiting(slotId, carol.id(), 1);

			// 거절은 회차를 먼저 잠그느라 늦으므로, 수락을 조금 늦춰 두 순서가 모두 나오게 한다
			long acceptAt = nanosFromNow(jitterNanos(20) / 1_000_000.0);
			List<Response> responses = race(List.<Callable<Response>>of(() -> {
				sleepUntil(acceptAt);
				return call(authed(bob.token(), post("/waitlist/" + offer.id() + "/accept")));
			}, () -> call(authed(bob.token(), post("/waitlist/" + offer.id() + "/decline")))));

			int accept = responses.get(0).status();
			int decline = responses.get(1).status();
			String status = jdbc.queryForObject("SELECT status FROM waitlist_entry WHERE id = ?", String.class,
					offer.id());
			int reservations = count("SELECT count(*) FROM reservation WHERE slot_id = ? AND status = 'CONFIRMED'",
					slotId);
			boolean carolOffered = offeredUsers(slotId).contains(carol.id());
			boolean acceptedOnly = accept == 200 && decline == 409 && "ACCEPTED".equals(status) && reservations == 1
					&& !carolOffered;
			boolean declinedOnly = accept == 409 && decline == 204 && "CANCELED".equals(status) && reservations == 0
					&& carolOffered;
			acceptWon += acceptedOnly ? 1 : 0;
			if (!(acceptedOnly || declinedOnly) || occupied(slotId) != 1) {
				violations++;
			}
		}

		report("추가: 수락과 거절 동시", trials, violations, "직렬 실행과 다른 결과 %d건, 수락이 처리된 시도 %d건"
				.formatted(violations, acceptWon));
	}

	@Test
	void 같은_사용자의_예약과_대기_신청이_겹쳐도_활성_상태는_하나다() throws Exception {
		int trials = 40;
		int requestsEach = 4;
		TestUser bob = newUser("bob");
		int violations = 0;
		int serverErrors = 0;

		for (int trial = 0; trial < trials; trial++) {
			long slotId = insertSlot(1);
			List<Callable<Response>> requests = new ArrayList<>();
			for (int i = 0; i < requestsEach; i++) {
				requests.add(() -> call(authed(bob.token(), post("/slots/" + slotId + "/reservations"))));
				requests.add(() -> call(authed(bob.token(), post("/slots/" + slotId + "/waitlist"))));
			}

			List<Response> responses = race(requests);

			int active = count("""
					SELECT (SELECT count(*) FROM reservation WHERE slot_id = ? AND status = 'CONFIRMED')
					     + (SELECT count(*) FROM waitlist_entry WHERE slot_id = ? AND status IN ('WAITING', 'OFFERED'))
					""", slotId, slotId);
			serverErrors += (int) responses.stream().filter(r -> r.status() >= 500).count();
			if (active != 1) {
				violations++;
			}
		}

		report("추가: 같은 사용자의 예약과 대기 신청 동시", trials, violations,
				"요청 %d건씩, 활성 상태가 1건이 아닌 시도 %d건, 5xx %d건".formatted(requestsEach * 2, violations, serverErrors));
	}

}
