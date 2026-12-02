package com.example.waitlist.waitlist;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import com.example.waitlist.global.concurrency.SlotGate;
import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.time.DbTime;
import com.example.waitlist.notification.Notifier;
import com.example.waitlist.notification.NotificationType;
import com.example.waitlist.slot.Slot;
import com.example.waitlist.slot.SlotRepository;
import com.example.waitlist.slot.SlotSeats;
import com.example.waitlist.slot.SlotService;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class SuccessionService {

	private final SlotService slotService;
	private final SlotRepository slotRepository;
	private final WaitlistEntryRepository waitlistEntryRepository;
	private final DbTime dbTime;
	private final Notifier notifier;
	private final SlotGate slotGate;
	private final MeterRegistry meterRegistry;

	/** 빈자리 수만큼 순번대로 기회를 제공한다. 호출자의 트랜잭션이 회차 행을 잠근 상태에서 실행해야 한다. */
	public int fillVacancies(Slot slot) {
		Instant now = dbTime.now();
		SlotSeats seats = slotService.findSeats(slot.getId());
		if (slot.isBlockedOverCapacity() && seats.getOccupied() <= slot.getCapacity()) {
			slot.releaseOverCapacity();
		}
		if (slot.isBlocked() || !now.isBefore(slot.offerStopAt())) {
			return 0;
		}
		int offers = Math.min(slot.getCapacity() - seats.getOccupied(), seats.getWaiting());
		if (offers <= 0) {
			return 0;
		}

		List<WaitlistEntry> next = waitlistEntryRepository.findBySlotIdAndStatusOrderByCreatedAtAscIdAsc(
				slot.getId(), WaitlistStatus.WAITING, PageRequest.of(0, offers));
		Instant expiresAt = earlier(now.plus(slot.getAcceptLimitMin(), ChronoUnit.MINUTES), slot.offerStopAt());
		next.forEach(entry -> {
			entry.offer(now, expiresAt);
			notifier.notify(entry.getUser().getId(), NotificationType.OFFER_GRANTED, slot.getId(), entry.getId());
		});
		slotRepository.addCounts(slot.getId(), next.size(), -next.size());
		return next.size();
	}

	/** 만료된 기회와 승계 중단 시점이 지난 대기를 정리하고, 생긴 빈자리를 다음 대기자에게 넘긴다. */
	public int sweep() {
		Set<Long> slotIds = new LinkedHashSet<>();
		waitlistEntryRepository.findSlotIdsWithExpiredOffers().forEach(id -> slotIds.add(id.longValue()));
		waitlistEntryRepository.findSlotIdsPastOfferStop().forEach(id -> slotIds.add(id.longValue()));

		int processed = 0;
		for (Long slotId : slotIds) {
			try {
				slotGate.run(slotId, () -> processDue(slotId));
				processed++;
				countSwept("processed");
			}
			catch (ConcurrencyFailureException e) {
				countSwept("deferred");
				log.info("회차 {}가 동시에 변경되어 다음 주기에 다시 처리합니다", slotId);
			}
			catch (BusinessException e) {
				countSwept("deferred");
				log.info("회차 {}에 요청이 몰려 다음 주기에 다시 처리합니다", slotId);
			}
			catch (RuntimeException e) {
				countSwept("failed");
				log.warn("회차 {} 만료 처리에 실패했습니다", slotId, e);
			}
		}
		return processed;
	}

	// 처음 발생할 때 만들면 수집하는 쪽이 첫 증가분을 놓치므로, 시작할 때 0으로 등록한다
	@PostConstruct
	void registerSweepCounters() {
		List.of("processed", "deferred", "failed").forEach(this::sweptCounter);
	}

	private void countSwept(String outcome) {
		sweptCounter(outcome).increment();
	}

	// 만료 처리가 다룬 회차 수. 처리 시간은 스케줄 작업 지표(tasks.scheduled.execution)로 본다
	private Counter sweptCounter(String outcome) {
		return meterRegistry.counter("waitlist.sweep.slots", "outcome", outcome);
	}

	private void processDue(Long slotId) {
		Slot slot = slotService.lockSlot(slotId);
		Instant now = dbTime.now();

		int expired = 0;
		for (WaitlistEntry entry : waitlistEntryRepository
				.findBySlotIdAndStatusAndExpiresAtLessThanEqual(slotId, WaitlistStatus.OFFERED, now)) {
			// 수락은 회차를 잠그지 않으므로, 아직 OFFERED일 때만 만료시킨다
			if (waitlistEntryRepository.expireIfDue(entry.getId(), now) == 1) {
				notifier.notify(entry.getUser().getId(), NotificationType.OFFER_EXPIRED, slotId, entry.getId());
				expired++;
			}
		}
		if (expired > 0) {
			slotRepository.addCounts(slotId, -expired, 0);
		}

		if (!now.isBefore(slot.offerStopAt())) {
			List<WaitlistEntry> waiting = waitlistEntryRepository.findBySlotIdAndStatus(slotId, WaitlistStatus.WAITING);
			waiting.forEach(entry -> {
				entry.resolve(WaitlistStatus.EXPIRED, now);
				notifier.notify(entry.getUser().getId(), NotificationType.SUCCESSION_CLOSED, slotId, entry.getId());
			});
			if (!waiting.isEmpty()) {
				slotRepository.addCounts(slotId, 0, -waiting.size());
			}
		}
		fillVacancies(slot);
	}

	private static Instant earlier(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

}
