package com.example.waitlist.waitlist;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.waitlist.global.concurrency.SlotGate;
import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;
import com.example.waitlist.global.page.Cursor;
import com.example.waitlist.global.page.CursorPage;
import com.example.waitlist.global.page.PageParams;
import com.example.waitlist.global.time.DbTime;
import com.example.waitlist.notification.NotificationType;
import com.example.waitlist.notification.Notifier;
import com.example.waitlist.reservation.Reservation;
import com.example.waitlist.reservation.ReservationDtos.ReservationResponse;
import com.example.waitlist.reservation.ReservationRepository;
import com.example.waitlist.slot.Slot;
import com.example.waitlist.slot.SlotRepository;
import com.example.waitlist.slot.SlotSeats;
import com.example.waitlist.slot.SlotService;
import com.example.waitlist.user.UserRepository;
import com.example.waitlist.waitlist.WaitlistDtos.WaitlistResponse;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WaitlistService {

	private static final int CLAIM_ATTEMPTS = 3;

	private final WaitlistEntryRepository waitlistEntryRepository;
	private final ReservationRepository reservationRepository;
	private final SuccessionService successionService;
	private final Notifier notifier;
	private final SlotRepository slotRepository;
	private final SlotService slotService;
	private final UserRepository userRepository;
	private final DbTime dbTime;
	private final SlotGate slotGate;

	public WaitlistResponse apply(Long slotId, Long userId) {
		return slotGate.execute(slotId, () -> applyInTurn(slotId, userId));
	}

	private WaitlistResponse applyInTurn(Long slotId, Long userId) {
		joinQueue(slotId, userId);
		if (waitlistEntryRepository.existsActiveParticipation(slotId, userId)) {
			throw new BusinessException(ErrorCode.ALREADY_ACTIVE);
		}

		// 회차 행이 잠긴 뒤의 시각을 써야 대기 순서가 처리 순서와 같다
		WaitlistEntry entry = waitlistEntryRepository.save(WaitlistEntry.wait(slotService.findSlot(slotId),
				userRepository.getReferenceById(userId), dbTime.now()));
		return WaitlistResponse.from(entry, positions(List.of(entry)).get(entry.getId()));
	}

	public void cancel(Long entryId, Long userId) {
		Long slotId = findSlotId(entryId);
		slotGate.run(slotId, () -> cancelInTurn(slotId, entryId, userId));
	}

	private void cancelInTurn(Long slotId, Long entryId, Long userId) {
		Slot slot = slotService.lockSlot(slotId);
		WaitlistEntry entry = findOwned(entryId, userId);
		if (entry.getStatus() == WaitlistStatus.CANCELED) {
			return;
		}
		if (entry.getStatus() != WaitlistStatus.WAITING) {
			throw new BusinessException(ErrorCode.INVALID_STATE);
		}
		// WAITING 상태는 회차를 잠근 처리만 바꾼다
		entry.resolve(WaitlistStatus.CANCELED, dbTime.now());
		slotRepository.addCounts(slot.getId(), 0, -1);
	}

	/**
	 * 회차를 잠그지 않는다. 수락은 점유 수를 바꾸지 않아, 기회의 상태만 조건부로 바꾸면 된다. 회차 행을 기다릴 일이
	 * 없으므로 회차의 차례도 기다리지 않는다.
	 */
	@Transactional
	public ReservationResponse accept(Long entryId, Long userId) {
		WaitlistEntry entry = findOwned(entryId, userId);
		switch (entry.getStatus()) {
			case ACCEPTED -> {
				return acceptedReservation(entryId);
			}
			case EXPIRED -> throw new BusinessException(ErrorCode.OFFER_EXPIRED);
			case OFFERED -> {
			}
			default -> throw new BusinessException(ErrorCode.INVALID_STATE);
		}

		Instant now = dbTime.now();
		if (waitlistEntryRepository.acceptIfOffered(entryId, now) == 0) {
			// 만료 시각이 지났거나, 그 사이에 다른 처리가 상태를 바꿨다
			return switch (waitlistEntryRepository.findStatus(entryId)) {
				case ACCEPTED -> acceptedReservation(entryId);
				case OFFERED, EXPIRED -> throw new BusinessException(ErrorCode.OFFER_EXPIRED);
				default -> throw new BusinessException(ErrorCode.INVALID_STATE);
			};
		}
		Reservation reservation = reservationRepository
				.save(Reservation.confirm(entry.getSlot(), entry.getUser(), entry.getId(), now));
		notifier.notify(userId, NotificationType.RESERVATION_CONFIRMED, entry.getSlot().getId(), entry.getId());
		return ReservationResponse.from(reservation);
	}

	public void decline(Long entryId, Long userId) {
		Long slotId = findSlotId(entryId);
		slotGate.run(slotId, () -> declineInTurn(slotId, entryId, userId));
	}

	private void declineInTurn(Long slotId, Long entryId, Long userId) {
		Slot slot = slotService.lockSlot(slotId);
		WaitlistEntry entry = findOwned(entryId, userId);
		if (entry.getStatus() == WaitlistStatus.CANCELED) {
			return;
		}
		if (entry.getStatus() != WaitlistStatus.OFFERED
				|| waitlistEntryRepository.declineIfOffered(entryId, dbTime.now()) == 0) {
			throw new BusinessException(ErrorCode.INVALID_STATE); // 0이면 그 사이에 수락됐다
		}
		slotRepository.addCounts(slot.getId(), -1, 0);
		successionService.fillVacancies(slot);
	}

	@Transactional(readOnly = true)
	public CursorPage<WaitlistResponse> listMine(Long userId, PageParams page) {
		Cursor before = page.cursorOr(Cursor.newest());
		return CursorPage.of(
				waitlistEntryRepository.findPageByUser(userId, before.time(), before.id(), page.fetchLimit()), page,
				entry -> new Cursor(entry.getCreatedAt(), entry.getId()), this::toResponses);
	}

	private List<WaitlistResponse> toResponses(List<WaitlistEntry> entries) {
		Map<Long, Integer> positions = positions(entries);
		return entries.stream()
				.map(entry -> WaitlistResponse.from(entry, positions.get(entry.getId())))
				.toList();
	}

	/** 대기 한 자리를 조건부 UPDATE로 확보한다. 확보하지 못하면 이유를 확인해 거절한다. */
	private void joinQueue(Long slotId, Long userId) {
		for (int attempt = 0; attempt < CLAIM_ATTEMPTS; attempt++) {
			if (slotRepository.joinWaitlistIfFull(slotId) == 1) {
				return;
			}
			SlotSeats seats = slotService.findSeats(slotId);
			if (seats.getBlocked()) {
				throw new BusinessException(ErrorCode.SLOT_BLOCKED);
			}
			if (seats.getClosed()) {
				throw new BusinessException(ErrorCode.APPLICATION_CLOSED);
			}
			if (waitlistEntryRepository.existsActiveParticipation(slotId, userId)) {
				throw new BusinessException(ErrorCode.ALREADY_ACTIVE);
			}
			if (seats.getWaiting() == 0 && seats.getOccupied() < seats.getCapacity()) {
				throw new BusinessException(ErrorCode.SLOT_NOT_FULL);
			}
			if (seats.getWaiting() >= seats.getWaitlistLimit()) {
				throw new BusinessException(ErrorCode.WAITLIST_FULL);
			}
			// UPDATE와 조회 사이에 상태가 바뀌었으므로 다시 시도한다
		}
		throw new BusinessException(ErrorCode.SLOT_BUSY);
	}

	private Long findSlotId(Long entryId) {
		return waitlistEntryRepository.findSlotId(entryId)
				.orElseThrow(() -> new BusinessException(ErrorCode.WAITLIST_NOT_FOUND));
	}

	private WaitlistEntry findOwned(Long entryId, Long userId) {
		WaitlistEntry entry = waitlistEntryRepository.findById(entryId)
				.orElseThrow(() -> new BusinessException(ErrorCode.WAITLIST_NOT_FOUND));
		if (!entry.getUser().getId().equals(userId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		return entry;
	}

	private ReservationResponse acceptedReservation(Long entryId) {
		return reservationRepository.findByWaitlistEntryId(entryId).map(ReservationResponse::from)
				.orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE));
	}

	/** 대기 중인 항목의 id별 순번. 대기 중이 아닌 항목은 담지 않는다. */
	private Map<Long, Integer> positions(List<WaitlistEntry> entries) {
		List<Long> waitingIds = entries.stream()
				.filter(entry -> entry.getStatus() == WaitlistStatus.WAITING)
				.map(WaitlistEntry::getId)
				.toList();
		if (waitingIds.isEmpty()) {
			return Map.of();
		}
		return waitlistEntryRepository.findPositions(waitingIds).stream()
				.collect(Collectors.toMap(WaitlistPosition::getId, p -> (int) p.getPosition()));
	}

}
