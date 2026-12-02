package com.example.waitlist.reservation;

import java.time.Instant;
import java.util.List;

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
import com.example.waitlist.reservation.ReservationDtos.ReservationResponse;
import com.example.waitlist.slot.Slot;
import com.example.waitlist.slot.SlotRepository;
import com.example.waitlist.slot.SlotSeats;
import com.example.waitlist.slot.SlotService;
import com.example.waitlist.user.UserRepository;
import com.example.waitlist.waitlist.SuccessionService;
import com.example.waitlist.waitlist.WaitlistEntryRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ReservationService {

	private static final int CLAIM_ATTEMPTS = 3;

	private final ReservationRepository reservationRepository;
	private final WaitlistEntryRepository waitlistEntryRepository;
	private final SlotRepository slotRepository;
	private final SlotService slotService;
	private final SuccessionService successionService;
	private final Notifier notifier;
	private final UserRepository userRepository;
	private final DbTime dbTime;
	private final SlotGate slotGate;

	public ReservationResponse reserve(Long slotId, Long userId) {
		return slotGate.execute(slotId, () -> reserveInTurn(slotId, userId));
	}

	private ReservationResponse reserveInTurn(Long slotId, Long userId) {
		claimSeat(slotId, userId);
		// 회차 행이 잠긴 뒤에 확인하므로, 같은 사용자의 앞선 요청이 남긴 결과가 보인다
		if (waitlistEntryRepository.existsActiveParticipation(slotId, userId)) {
			throw new BusinessException(ErrorCode.ALREADY_ACTIVE);
		}

		Reservation reservation = Reservation.confirm(slotService.findSlot(slotId),
				userRepository.getReferenceById(userId), null, dbTime.now());
		return ReservationResponse.from(reservationRepository.save(reservation));
	}

	public void cancel(Long reservationId, Long userId) {
		Long slotId = findSlotId(reservationId);
		slotGate.run(slotId, () -> cancelInTurn(slotId, reservationId, userId));
	}

	private void cancelInTurn(Long slotId, Long reservationId, Long userId) {
		Reservation reservation = find(reservationId);
		if (!reservation.getUser().getId().equals(userId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		if (reservation.getStatus() == ReservationStatus.CANCELED) {
			return;
		}

		Instant now = dbTime.now();
		if (reservationRepository.cancelIfConfirmed(reservationId, CanceledBy.USER, now) == 0) {
			return; // 동시에 온 다른 취소가 먼저 처리했다
		}
		slotRepository.addCounts(slotId, -1, 0);
		Slot slot = slotService.findSlot(slotId);
		if (!now.isBefore(slot.cancelDeadline())) {
			throw new BusinessException(ErrorCode.CANCEL_DEADLINE_PASSED); // 위의 변경은 롤백된다
		}
		successionService.fillVacancies(slot);
	}

	public void cancelByOperator(Long reservationId, Long operatorId) {
		Long slotId = findSlotId(reservationId);
		slotGate.run(slotId, () -> cancelByOperatorInTurn(slotId, reservationId, operatorId));
	}

	private void cancelByOperatorInTurn(Long slotId, Long reservationId, Long operatorId) {
		Reservation reservation = find(reservationId);
		if (!slotRepository.existsByIdAndOwnerId(slotId, operatorId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		if (reservation.getStatus() == ReservationStatus.CANCELED) {
			return;
		}

		if (reservationRepository.cancelIfConfirmed(reservationId, CanceledBy.OPERATOR, dbTime.now()) == 0) {
			return;
		}
		slotRepository.addCounts(slotId, -1, 0);
		notifier.notify(reservation.getUser().getId(), NotificationType.RESERVATION_CANCELED_BY_OPERATOR,
				slotId, null);
		successionService.fillVacancies(slotService.findSlot(slotId));
	}

	@Transactional(readOnly = true)
	public CursorPage<ReservationResponse> listMine(Long userId, PageParams page) {
		Cursor before = page.cursorOr(Cursor.newest());
		return CursorPage.of(
				reservationRepository.findPageByUser(userId, before.time(), before.id(), page.fetchLimit()), page,
				reservation -> new Cursor(reservation.getCreatedAt(), reservation.getId()),
				reservations -> reservations.stream().map(ReservationResponse::from).toList());
	}

	/** 자리 하나를 조건부 UPDATE로 확보한다. 확보하지 못하면 이유를 확인해 거절한다. */
	private void claimSeat(Long slotId, Long userId) {
		for (int attempt = 0; attempt < CLAIM_ATTEMPTS; attempt++) {
			if (slotRepository.occupySeatIfAvailable(slotId) == 1) {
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
			if (seats.getWaiting() > 0 || seats.getOccupied() >= seats.getCapacity()) {
				throw new BusinessException(ErrorCode.SLOT_FULL);
			}
			// UPDATE와 조회 사이에 자리가 생겼으므로 다시 시도한다
		}
		throw new BusinessException(ErrorCode.SLOT_BUSY);
	}

	private Long findSlotId(Long reservationId) {
		return reservationRepository.findSlotId(reservationId)
				.orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
	}

	private Reservation find(Long reservationId) {
		return reservationRepository.findById(reservationId)
				.orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
	}

}
